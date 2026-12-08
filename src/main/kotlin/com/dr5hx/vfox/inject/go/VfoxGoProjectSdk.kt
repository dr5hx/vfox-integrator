package com.dr5hx.vfox.inject.go

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxLocalToolInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.commitProjectSetting
import com.dr5hx.vfox.inject.localAbsolutePath
import com.goide.sdk.GoSdk
import com.goide.sdk.GoSdkService
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** Applies the project-level GOROOT. Loaded only through the Go plugin's optional descriptor. */
internal class VfoxGoProjectSdk : VfoxLocalToolInitializer(VfoxProjectIntegration.GO) {
    override suspend fun applyHome(project: Project, root: Path, home: Path): Outcome {
        if (!Files.isDirectory(home.resolve("bin"))) return Outcome.failed("invalid Go installation")
        val (currentPath, currentUrl) = readAction {
            if (project.isDisposed) return@readAction null
            val sdk = GoSdkService.getInstance(project).getSdk(null)
            sdk.homePath to sdk.homeUrl
        } ?: return Outcome.skipped("project closed")
        val currentHome = currentPath.takeIf { it.isNotBlank() }?.let(::localAbsolutePath)
        if (currentPath.isNotBlank() && (!currentUrl.startsWith("file://") || currentHome == null)) {
            return Outcome.skipped("non-local Go SDK retained")
        }
        if (currentHome == home) return Outcome.skipped("Go SDK already matches")

        val target = GoSdk.fromHomePath(home.invariantSeparatorsPathString, true)
        if (target == GoSdk.NULL) return Outcome.failed("invalid Go installation")
        val detail = if (home.startsWith(root)) "Go SDK updated to a project path" else "Go SDK updated"

        return commitProjectSetting(project, writeAction = true) {
            val service = GoSdkService.getInstance(project)
            val current = service.getSdk(null)
            if (current.homePath != currentPath || current.homeUrl != currentUrl) {
                Outcome.skipped("Go SDK changed while applying")
            } else {
                service.setSdk(target)
                Outcome.succeeded(detail)
            }
        }
    }
}
