package com.vaadin.plugin.copilot.service

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CopilotRestServiceTest {

    @TempDir lateinit var tempDir: Path

    private fun find(requested: Path, vararg basePaths: String?): String? =
        CopilotRestService.findProjectForPath(requested.toRealPath(), basePaths.asList()) { it }

    @Test
    fun exactMatchIsFound() {
        val root = Files.createDirectories(tempDir.resolve("root")).toString()
        val other = Files.createDirectories(tempDir.resolve("other")).toString()

        assertEquals(root, find(Path.of(root), other, root))
    }

    @Test
    fun submoduleOfOpenedProjectResolvesToThatProject() {
        val root = Files.createDirectories(tempDir.resolve("root")).toString()
        val submodule = Files.createDirectories(tempDir.resolve("root/web-module"))

        assertEquals(root, find(submodule, root))
    }

    @Test
    fun deepestContainingProjectWins() {
        val root = Files.createDirectories(tempDir.resolve("root")).toString()
        val nested = Files.createDirectories(tempDir.resolve("root/nested")).toString()
        val requested = Files.createDirectories(tempDir.resolve("root/nested/app"))

        assertEquals(nested, find(requested, root, nested))
        assertEquals(nested, find(requested, nested, root))
        assertEquals(nested, find(Path.of(nested), root, nested))
    }

    @Test
    fun siblingWithCommonNamePrefixDoesNotMatch() {
        val root = Files.createDirectories(tempDir.resolve("app")).toString()
        val requested = Files.createDirectories(tempDir.resolve("app-other"))

        assertNull(find(requested, root))
    }

    @Test
    fun projectsWithoutUsableBasePathAreSkipped() {
        val root = Files.createDirectories(tempDir.resolve("root")).toString()
        val missing = tempDir.resolve("missing").toString()

        assertEquals(root, find(Path.of(root), null, missing, "bad\u0000path", root))
    }
}
