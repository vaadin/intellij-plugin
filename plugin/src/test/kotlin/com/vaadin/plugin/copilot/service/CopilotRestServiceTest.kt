package com.vaadin.plugin.copilot.service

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

    private fun find(path: Path) = CopilotRestService.findProjectForPath(path.toRealPath(), listOf(project))

    private fun execute(projectBasePath: String): HttpResponseStatus {
        val json = """{"command":"heartbeat","projectBasePath":${quote(projectBasePath)},"data":{}}"""
        val request =
            DefaultFullHttpRequest(
                HttpVersion.HTTP_1_1,
                HttpMethod.POST,
                "/vaadin/copilot",
                Unpooled.copiedBuffer(json, StandardCharsets.UTF_8))
        val channel = EmbeddedChannel(ChannelInboundHandlerAdapter())
        try {
            CopilotRestService().execute(QueryStringDecoder(request.uri()), request, channel.pipeline().firstContext())
            return channel.readOutbound<FullHttpResponse>().status()
        } finally {
            request.release()
            channel.finishAndReleaseAll()
        }
    }

    private fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
