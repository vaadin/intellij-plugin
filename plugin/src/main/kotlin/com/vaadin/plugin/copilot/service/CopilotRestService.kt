package com.vaadin.plugin.copilot.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectRootManager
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

        val openProjects = ProjectManager.getInstance().openProjects.asList()
        val location = copilotRequest.projectBasePath
        val locationKey = realPathOrNull(location)?.toString() ?: location
        val match = findProjectForLocation(location, openProjects, WslPathMapping.forProjects(openProjects))

        if (match == null) {
            // Not a plugin failure: the application is running from a directory that is not open in
            // this IDE. Copilot keeps sending requests, so warn once per location until it matches.
            if (unmatchedLocations.add(locationKey)) {
                LOG.warn(
                    "Requested project location $location does not match any of opened projects: " +
                        openProjects.mapNotNull { it.basePath }.joinToString { it })
            }
            sendStatus(HttpResponseStatus.BAD_REQUEST, false, context.channel())
            return null
        }
        unmatchedLocations.remove(locationKey)

        val wsl = match.wsl
        val data = if (wsl == null) copilotRequest.data else toWindowsPaths(copilotRequest.data, wsl)
        val handlerResponse = CopilotPluginUtil.createCommandHandler(copilotRequest.command, match.project, data).run()
        if (handlerResponse.data == null) {
            sendStatus(handlerResponse.status, HttpUtil.isKeepAlive(request), context.channel())
        } else {
            val gson = Gson()
            val json =
                if (wsl == null) gson.toJson(handlerResponse.data)
                else gson.toJson(toLinuxPaths(gson.toJsonTree(handlerResponse.data), wsl))
            val buff: ByteBuf = Unpooled.copiedBuffer(json, Charset.forName("UTF-8"))
            sendResponse(request, context, response("application/json", buff))
        }
        return null
    }

    override fun isMethodSupported(method: HttpMethod): Boolean {
        return method === HttpMethod.POST
    }

    /** An opened project matching a requested location, and the WSL mapping it was found through, if any. */
    internal data class LocationMatch(val project: Project, val wsl: WslPathMapping?)

    companion object {
        private val unmatchedLocations: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * Finds the opened project that the requested [location] belongs to, see [findProjectForPath].
         *
         * An application running in WSL reports the Linux path of its location. When [location] matches no project as
         * is, it is looked up through each of the [wslMappings] in turn.
         *
         * @param location the requested project location, as reported by the application
         * @param projects the candidate projects
         * @param wslMappings the WSL distributions the [projects] are located in
         * @return the matching project and the mapping it was found through, or `null` if none matches
         */
        internal fun findProjectForLocation(
            location: String,
            projects: Iterable<Project>,
            wslMappings: List<WslPathMapping>,
        ): LocationMatch? {
            realPathOrNull(location)
                ?.let { findProjectForPath(it, projects) }
                ?.let {
                    return LocationMatch(it, null)
                }
            for (wsl in wslMappings) {
                realPathOrNull(wsl.toWindowsPath(location))
                    ?.let { findProjectForPath(it, projects) }
                    ?.let {
                        return LocationMatch(it, wsl)
                    }
            }
            return null
        }

        /** Converts the Linux file paths in the request [data] of an application running in WSL to Windows paths. */
        internal fun toWindowsPaths(data: Map<String, Any>, wsl: WslPathMapping): Map<String, Any> =
            data.mapValues { (key, value) ->
                when {
                    key == "file" && value is String -> wsl.toWindowsPath(value) ?: value
                    key == "files" && value is Collection<*> ->
                        value.map { if (it is String) wsl.toWindowsPath(it) ?: it else it }
                    else -> value
                }
            }

        /** Converts the paths in a response to an application running in WSL to Linux paths. */
        internal fun toLinuxPaths(json: JsonElement, wsl: WslPathMapping): JsonElement =
            when {
                json.isJsonObject ->
                    JsonObject().apply {
                        json.asJsonObject.entrySet().forEach { (k, v) -> add(k, toLinuxPaths(v, wsl)) }
                    }
                json.isJsonArray -> JsonArray().apply { json.asJsonArray.forEach { add(toLinuxPaths(it, wsl)) } }
                json.isJsonPrimitive && json.asJsonPrimitive.isString ->
                    wsl.toLinuxPath(json.asString)?.let { JsonPrimitive(it) } ?: json
                else -> json
            }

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
                    else ProjectRootManager.getInstance(project).contentRoots.map { it.path }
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
