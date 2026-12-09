package com.vaadin.plugin.copilot.service

import com.google.gson.JsonParser
import com.intellij.openapi.util.io.FileUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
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
    fun mappingsOfSameDistributionAreEqualInAnySeparatorStyleAndCase() {
        val other = WslPathMapping("//WSL.localhost/debian/")

        assertEquals(wsl, other)
        assertEquals(wsl.hashCode(), other.hashCode())
        assertNotEquals(wsl, WslPathMapping("\\\\wsl.localhost\\Ubuntu"))
    }

    @Test
    fun responsePathsAreMappedBackToLinuxPaths() {
        val json =
            JsonParser.parseString(
                """{"basePath":"//wsl.localhost/Debian/home/user/app",
                   |"modules":[{"roots":["\\\\wsl.localhost\\Debian\\home\\user\\app\\web"],"name":"web"}],
                   |"other":"C:/Users/user","count":2}"""
                    .trimMargin())

        val mapped = wsl.toLinuxPaths(json)

        assertEquals(
            JsonParser.parseString(
                """{"basePath":"/home/user/app","modules":[{"roots":["/home/user/app/web"],"name":"web"}],
                   |"other":"C:/Users/user","count":2}"""
                    .trimMargin()),
            mapped)
    }

    private fun independent(path: String?) = path?.let { FileUtil.toSystemIndependentName(it) }
}
