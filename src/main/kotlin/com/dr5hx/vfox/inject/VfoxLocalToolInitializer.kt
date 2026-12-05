package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.nio.file.Path

/** Adapter base for settings that store a local installation rather than an IDE SDK reference. */
internal abstract class VfoxLocalToolInitializer(final override val integration: VfoxProjectIntegration) : VfoxProjectInitializer {
    private val tool = integration.tools.single()

    final override suspend fun apply(project: Project, homes: Map<String, String>): Outcome {
        val root = project.basePath?.let(::localAbsolutePath) ?: return Outcome.skipped("project is not local")
        // Store the installation rather than a link that can change or disappear on unuse.
        val path = localAbsolutePath(homes.getValue(tool))?.toFile()?.canonicalPath?.let(::localAbsolutePath)
            ?: return Outcome.skipped("installation is not local")
        return applyHome(project, root, path)
    }

    protected abstract suspend fun applyHome(project: Project, root: Path, home: Path): Outcome
}

/** No host installation is written into a project opened through a Windows UNC path (including WSL). */
internal fun localAbsolutePath(value: String): Path? =
    Path.of(value).takeIf { it.isAbsolute && !isWindowsUncPath(it.toString()) }?.normalize()

internal fun isWindowsUncPath(value: String): Boolean =
    SystemInfo.isWindows && (value.startsWith("\\\\") || value.startsWith("//"))
