package com.vaadin.plugin.copilot.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.google.gson.Gson
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.ProjectManager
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
            projectBasePath?.let { path ->
                findProjectForPath(path, ProjectManager.getInstance().openProjects.asList()) { it.basePath }
            }

        if (project == null) {
            // Not a plugin failure: the application is running from a directory that is not open in
            // this IDE.
            LOG.warn(
                "Requested project location ${copilotRequest.projectBasePath} does not match any of opened projects: " +
                    ProjectManager.getInstance().openProjects.mapNotNull { it.basePath }.joinToString { it })
            sendStatus(HttpResponseStatus.BAD_REQUEST, false, context.channel())
            return null
        }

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
        /**
         * Finds the project that contains [requestedPath].
         *
         * A project whose base path equals [requestedPath] wins. Otherwise the project with the deepest base path that
         * is an ancestor of [requestedPath] is returned. This covers a submodule of an opened project that has its own
         * `.idea` directory, from which Copilot reports the submodule directory as the project location.
         *
         * @param requestedPath the real path of the requested project location
         * @param projects the candidate projects
         * @param basePathOf returns the base path of a project, or `null` if it has none
         * @return the matching project, or `null` if no project contains [requestedPath]
         */
        internal fun <T> findProjectForPath(
            requestedPath: Path,
            projects: Iterable<T>,
            basePathOf: (T) -> String?
        ): T? =
            projects
                .mapNotNull { project -> realPathOrNull(basePathOf(project))?.let { project to it } }
                .filter { (_, basePath) -> requestedPath.startsWith(basePath) }
                .maxByOrNull { (_, basePath) -> basePath.nameCount }
                ?.first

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
