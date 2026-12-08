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
        val home = localAbsolutePath(homes.getValue(tool)) ?: return Outcome.skipped("installation is not local")
        if (isWindowsUncPath(home.toRealPath().toString())) return Outcome.skipped("installation is not local")
        return applyHome(project, root, home)
    }

    protected abstract suspend fun applyHome(project: Project, root: Path, home: Path): Outcome
}

/** No host installation is written into a project opened through a Windows UNC path (including WSL). */
internal fun localAbsolutePath(value: String): Path? =
    Path.of(value).takeIf { it.isAbsolute && !isWindowsUncPath(it.toString()) }?.normalize()

internal fun isWindowsUncPath(value: String): Boolean =
    SystemInfo.isWindows && (value.startsWith("\\\\") || value.startsWith("//"))
