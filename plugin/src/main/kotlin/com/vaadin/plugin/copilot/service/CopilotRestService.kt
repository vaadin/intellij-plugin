package com.vaadin.plugin.copilot.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.google.gson.Gson
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ModuleRootManager
import com.vaadin.plugin.copilot.CommandRequest
import com.vaadin.plugin.copilot.CopilotPluginUtil
import com.vaadin.plugin.copilot.RestUtil
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.*
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.ide.RestService
import org.jetbrains.io.response

class CopilotRestService : RestService() {

    private val LOG: Logger = Logger.getInstance(CopilotRestService::class.java)

    override fun getServiceName(): String {
        return RestUtil.getServiceName()
    }

    override fun execute(
        urlDecoder: QueryStringDecoder,
        request: FullHttpRequest,
        context: ChannelHandlerContext,
    ): String? {
        val charset = HttpUtil.getCharset(request, Charset.defaultCharset())
        val copilotRequest: CommandRequest = jacksonObjectMapper().readValue(request.content().toString(charset))

        if (copilotRequest.projectBasePath == null) {
            sendStatus(HttpResponseStatus.BAD_REQUEST, false, context.channel())
            return null
        }

        val projectBasePath = realPathOrNull(copilotRequest.projectBasePath)
        val project =
            projectBasePath?.let { findProjectForPath(it, ProjectManager.getInstance().openProjects.asList()) }

        if (project == null) {
            // Not a plugin failure: the application is running from a directory that is not open in
            // this IDE. Copilot keeps sending requests, so warn once per location until it matches.
            if (unmatchedLocations.add(projectBasePath?.toString() ?: copilotRequest.projectBasePath)) {
                LOG.warn(
                    "Requested project location ${copilotRequest.projectBasePath} does not match any of opened projects: " +
                        ProjectManager.getInstance().openProjects.mapNotNull { it.basePath }.joinToString { it })
            }
            sendStatus(HttpResponseStatus.BAD_REQUEST, false, context.channel())
            return null
        }
        unmatchedLocations.remove(projectBasePath.toString())

        val handlerResponse =
            CopilotPluginUtil.createCommandHandler(copilotRequest.command, project, copilotRequest.data).run()
        if (handlerResponse.data == null) {
            sendStatus(handlerResponse.status, HttpUtil.isKeepAlive(request), context.channel())
        } else {
            val json = Gson().toJson(handlerResponse.data)
            val buff: ByteBuf = Unpooled.copiedBuffer(json, Charset.forName("UTF-8"))
            sendResponse(request, context, response("application/json", buff))
        }
        return null
    }

    override fun isMethodSupported(method: HttpMethod): Boolean {
        return method === HttpMethod.POST
    }

    companion object {
        private val unmatchedLocations: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * Finds the opened project that [requestedPath] belongs to.
         *
         * A project whose base path equals [requestedPath] wins. Otherwise a project with a module whose content root
         * equals [requestedPath] is returned. This covers a submodule of an opened project that has its own `.idea`
         * directory, from which Copilot reports the submodule directory as the project location. A directory that only
         * lies under a project's base path, without being one of its modules, does not match.
         *
         * @param requestedPath the real path of the requested project location
         * @param projects the candidate projects
         * @return the matching project, or `null` if [requestedPath] is not a project or module location
         */
        internal fun findProjectForPath(requestedPath: Path, projects: Iterable<Project>): Project? {
            val openProjects = projects.filterNot { it.isDisposed }
            return openProjects.firstOrNull { realPathOrNull(it.basePath) == requestedPath }
                ?: openProjects.firstOrNull { hasModuleAt(it, requestedPath) }
        }

        private fun hasModuleAt(project: Project, path: Path): Boolean {
            // Compared as real paths, because a content root may be registered through a symlink.
            val contentRoots =
                ReadAction.compute<List<String>, RuntimeException> {
                    if (project.isDisposed) emptyList()
                    else
                        ModuleManager.getInstance(project).modules.flatMap { module ->
                            ModuleRootManager.getInstance(module).contentRoots.map { it.path }
                        }
                }
            return contentRoots.any { realPathOrNull(it) == path }
        }

        private fun realPathOrNull(path: String?): Path? =
            try {
                path?.let { Path.of(it).toRealPath() }
            } catch (_: IOException) {
                null
            } catch (_: InvalidPathException) {
                null
            }
    }
}
