package com.vaadin.plugin.copilot.service

import com.google.gson.JsonParser
import com.intellij.openapi.util.io.FileUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WslPathMappingTest {

    private val wsl = WslPathMapping("\\\\wsl.localhost\\Debian")

    @Test
    fun linuxPathIsMappedToUncShare() {
        assertEquals("//wsl.localhost/Debian/home/user/app", independent(wsl.toWindowsPath("/home/user/app")))
        assertNull(wsl.toWindowsPath("relative/path"))
    }

    @Test
    fun uncPathIsMappedBackToLinuxPathInAnySeparatorStyle() {
        assertEquals("/home/user/app", wsl.toLinuxPath("\\\\wsl.localhost\\Debian\\home\\user\\app"))
        assertEquals("/home/user/app", wsl.toLinuxPath("//WSL.localhost/debian/home/user/app"))
        assertEquals("/", wsl.toLinuxPath("//wsl.localhost/Debian"))
    }

    @Test
    fun pathOutsideDistributionIsNotMapped() {
        assertNull(wsl.toLinuxPath("//wsl.localhost/Debian2/home/user/app"))
        assertNull(wsl.toLinuxPath("//wsl.localhost/Ubuntu/home/user/app"))
        assertNull(wsl.toLinuxPath("C:\\Users\\user\\app"))
    }

    @Test
    fun requestFilePathsAreMappedToUncShare() {
        val data =
            mapOf(
                "file" to "/home/user/app/src/View.java",
                "files" to listOf("/home/user/app/a.css"),
                "content" to "/home/user/app/not-a-path",
                "line" to 3)

        val mapped = CopilotRestService.toWindowsPaths(data, wsl)

        assertEquals("//wsl.localhost/Debian/home/user/app/src/View.java", independent(mapped["file"] as String))
        assertEquals(
            listOf("//wsl.localhost/Debian/home/user/app/a.css"),
            (mapped["files"] as List<*>).map { independent(it as String) })
        assertEquals("/home/user/app/not-a-path", mapped["content"])
        assertEquals(3, mapped["line"])
    }

    @Test
    fun responsePathsAreMappedBackToLinuxPaths() {
        val json =
            JsonParser.parseString(
                """{"basePath":"//wsl.localhost/Debian/home/user/app",
                   |"modules":[{"roots":["\\\\wsl.localhost\\Debian\\home\\user\\app\\web"],"name":"web"}],
                   |"other":"C:/Users/user","count":2}"""
                    .trimMargin())

        val mapped = CopilotRestService.toLinuxPaths(json, wsl)

        assertEquals(
            JsonParser.parseString(
                """{"basePath":"/home/user/app","modules":[{"roots":["/home/user/app/web"],"name":"web"}],
                   |"other":"C:/Users/user","count":2}"""
                    .trimMargin()),
            mapped)
    }

    private fun independent(path: String?) = path?.let { FileUtil.toSystemIndependentName(it) }
}
