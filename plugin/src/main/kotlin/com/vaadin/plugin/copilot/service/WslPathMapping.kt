package com.vaadin.plugin.copilot.service

import com.intellij.execution.wsl.WslPath
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil

/**
 * Maps paths between a WSL distribution and the Windows UNC share the IDE sees it through.
 *
 * An application running in WSL reports Linux paths such as `/home/user/app`, while the IDE on Windows opens the same
 * directory as `\\wsl.localhost\Debian\home\user\app`.
 *
 * @param windowsRoot the UNC root of the distribution, e.g. `\\wsl.localhost\Debian`, in any separator style
 */
internal class WslPathMapping(windowsRoot: String) {

    private val root: String = FileUtil.toSystemIndependentName(windowsRoot).trimEnd('/')

    /**
     * Returns the Windows path of [linuxPath], or `null` if it is not an absolute Linux path.
     *
     * @param linuxPath a path as seen inside the distribution
     * @return the path through the distribution's UNC share, with system dependent separators
     */
    fun toWindowsPath(linuxPath: String): String? =
        if (linuxPath.startsWith("/")) FileUtil.toSystemDependentName(root + linuxPath) else null

    /**
     * Returns the Linux path of [windowsPath], or `null` if it does not lie in this distribution.
     *
     * @param windowsPath a path through the distribution's UNC share, in any separator style
     * @return the path as seen inside the distribution
     */
    fun toLinuxPath(windowsPath: String): String? {
        val path = FileUtil.toSystemIndependentName(windowsPath)
        if (!path.startsWith(root, ignoreCase = true)) return null
        val rest = path.substring(root.length)
        return when {
            rest.isEmpty() -> "/"
            rest.startsWith("/") -> rest
            else -> null
        }
    }

    override fun equals(other: Any?): Boolean = other is WslPathMapping && root.equals(other.root, ignoreCase = true)

    override fun hashCode(): Int = root.lowercase().hashCode()

    companion object {
        /**
         * Returns the mappings of the WSL distributions the [projects] are located in.
         *
         * Empty when the IDE does not run on Windows or no project is located in WSL.
         */
        fun forProjects(projects: Iterable<Project>): List<WslPathMapping> {
            if (!SystemInfo.isWindows) return emptyList()
            return projects
                .mapNotNull { it.basePath }
                .mapNotNull { WslPath.parseWindowsUncPath(FileUtil.toSystemDependentName(it)) }
                .map { WslPathMapping(it.wslRoot) }
                .distinct()
        }
    }
}
