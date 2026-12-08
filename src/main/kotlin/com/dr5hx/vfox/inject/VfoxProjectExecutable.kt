package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Path-only project settings must not replace remote/relative paths or change runtime selection. */
internal suspend fun VfoxProjectInitializer.updateLocalExecutable(
    project: Project,
    root: Path,
    home: Path,
    currentPath: () -> String,
    setPath: (String) -> Unit,
    blocked: () -> String? = { null },
): Outcome {
    blocked()?.let { return Outcome.skipped(it) }
    val command = integration.tools.single()
    val name = if (SystemInfo.isWindows) "$command.exe" else command
    val before = currentPath()
    if (before.isNotBlank() && before != command && before != name && !isLocalAbsolute(before)) {
        return Outcome.skipped("existing non-local or relative executable retained")
    }
    val executable = listOf(home.resolve(name), home.resolve("bin/$name"))
        .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
        ?.takeIf { !isWindowsUncPath(it.toRealPath().toString()) }
        ?: return Outcome.failed("installed version has no local $name executable")
    if (localAbsolutePath(before) == executable) {
        return Outcome.skipped("executable path already matches")
    }

    return commitProjectSetting(project) {
        blocked()?.let { return@commitProjectSetting Outcome.skipped(it) }
        when {
            currentPath() != before -> Outcome.skipped("executable path changed while applying")
            else -> {
                setPath(executable.toString())
                val detail = if (executable.startsWith(root)) "executable path updated to a project path" else "executable path updated"
                Outcome.succeeded(detail)
            }
        }
    }
}

private fun isLocalAbsolute(value: String): Boolean = try {
    localAbsolutePath(value) != null
} catch (_: InvalidPathException) {
    false
}
