package com.vaadin.plugin.copilot.service

import com.google.gson.JsonParser
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PsiTestUtil
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.QueryStringDecoder
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** Heavy, because the lookup resolves real paths and reads the module roots of a real project. */
class CopilotRestServiceTest : HeavyPlatformTestCase() {

    private lateinit var basePath: Path

    override fun setUp() {
        super.setUp()
        basePath = Files.createDirectories(Path.of(project.basePath!!)).toRealPath()
    }

    fun testProjectBasePathMatches() {
        assertSame(project, find(basePath))
    }

    fun testModuleOfOpenedProjectMatches() {
        val moduleDir = Files.createDirectories(basePath.resolve("web-module"))
        PsiTestUtil.addContentRoot(module, LocalFileSystem.getInstance().refreshAndFindFileByNioFile(moduleDir)!!)

        assertSame(project, find(moduleDir))
        assertEquals(HttpResponseStatus.OK, execute(moduleDir.toString()))
    }

    fun testModuleRegisteredThroughSymlinkMatches() {
        val realModule = Files.createDirectories(basePath.resolve("real-module"))
        val link =
            try {
                Files.createSymbolicLink(basePath.resolve("linked-module"), realModule)
            } catch (e: Exception) {
                // e.g. Windows without the privilege to create symlinks
                return
            }
        PsiTestUtil.addContentRoot(module, LocalFileSystem.getInstance().refreshAndFindFileByNioFile(link)!!)

        assertSame(project, find(link))
    }

    fun testProjectOpenedAtModuleLocationWinsOverParentProject() {
        val moduleDir = Files.createDirectories(basePath.resolve("web-module"))
        PsiTestUtil.addContentRoot(module, LocalFileSystem.getInstance().refreshAndFindFileByNioFile(moduleDir)!!)
        val moduleProject = projectStub(moduleDir.toString())

        assertSame(moduleProject, find(moduleDir, project, moduleProject))
        assertSame(moduleProject, find(moduleDir, moduleProject, project))
    }

    fun testProjectsWithoutUsableBasePathAreSkipped() {
        val projects = arrayOf(projectStub(null), projectStub(basePath.resolve("missing").toString()), project)

        assertSame(project, find(basePath, *projects))
    }

    fun testDirectoryUnderProjectThatIsNotAModuleDoesNotMatch() {
        val otherApp = Files.createDirectories(basePath.resolve("scratch/other-app"))

        assertNull(find(otherApp))
    }

    fun testUnknownOrMissingLocationIsRejectedWithoutError() {
        val unrelated = Files.createTempDirectory("copilot-unrelated")
        try {
            // TestLoggerFactory fails the test if this logs an error
            assertEquals(HttpResponseStatus.BAD_REQUEST, execute(unrelated.toString()))
            assertEquals(HttpResponseStatus.BAD_REQUEST, execute(basePath.resolve("missing").toString()))
        } finally {
            Files.delete(unrelated)
        }
    }

    fun testLinuxLocationOfWslApplicationMatchesThroughWslMapping() {
        // The parent directory stands in for the UNC share of the distribution the project is
        // located in
        val wsl = WslPathMapping(basePath.parent.toString())
        val linuxLocation = "/" + basePath.fileName

        assertEquals(
            CopilotRestService.LocationMatch(project, wsl),
            CopilotRestService.findProjectForLocation(linuxLocation, listOf(project), listOf(wsl)))
        assertNull(CopilotRestService.findProjectForLocation(linuxLocation, listOf(project), emptyList()))
        assertEquals(
            CopilotRestService.LocationMatch(project, null),
            CopilotRestService.findProjectForLocation(basePath.toString(), listOf(project), listOf(wsl)))
    }

    fun testRequestOfWslApplicationIsServedWithLinuxPaths() {
        val service = CopilotRestService { listOf(WslPathMapping(basePath.parent.toString())) }
        val linuxLocation = "/" + basePath.fileName

        val write = execute(linuxLocation, "write", """{"file":"$linuxLocation/view.css","content":"a {}"}""", service)
        assertEquals(HttpResponseStatus.OK, write.status())
        assertEquals("a {}", Files.readString(basePath.resolve("view.css")))

        val moduleDir = Files.createDirectories(basePath.resolve("web-module"))
        PsiTestUtil.addContentRoot(module, LocalFileSystem.getInstance().refreshAndFindFileByNioFile(moduleDir)!!)
        val modulePaths = execute(linuxLocation, "getModulePaths", service = service)
        val body = JsonParser.parseString(modulePaths.content().toString(StandardCharsets.UTF_8)).asJsonObject
        val contentRoots =
            body["project"].asJsonObject["modules"].asJsonArray.flatMap { it.asJsonObject["contentRoots"].asJsonArray }
        assertEquals(listOf("$linuxLocation/web-module"), contentRoots.map { it.asString })
    }

    private fun find(path: Path, vararg projects: Project = arrayOf(project)) =
        CopilotRestService.findProjectForPath(path.toRealPath(), projects.asList())

    /** An open project that has only a base path, for the cases a second real project is not needed for. */
    private fun projectStub(basePath: String?): Project =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
            when (method.name) {
                "getBasePath" -> basePath
                "isDisposed" -> false
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Project

    private fun execute(projectBasePath: String): HttpResponseStatus = execute(projectBasePath, "heartbeat").status()

    private fun execute(
        projectBasePath: String,
        command: String,
        data: String = "{}",
        service: CopilotRestService = CopilotRestService(),
    ): FullHttpResponse {
        val json = """{"command":"$command","projectBasePath":${quote(projectBasePath)},"data":$data}"""
        val request =
            DefaultFullHttpRequest(
                HttpVersion.HTTP_1_1,
                HttpMethod.POST,
                "/vaadin/copilot",
                Unpooled.copiedBuffer(json, StandardCharsets.UTF_8))
        val channel = EmbeddedChannel(ChannelInboundHandlerAdapter())
        try {
            service.execute(QueryStringDecoder(request.uri()), request, channel.pipeline().firstContext())
            return channel.readOutbound<FullHttpResponse>().copy()
        } finally {
            request.release()
            channel.finishAndReleaseAll()
        }
    }

    private fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
