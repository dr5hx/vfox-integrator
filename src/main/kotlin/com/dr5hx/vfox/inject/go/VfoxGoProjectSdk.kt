package com.dr5hx.vfox.inject.go

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxPathUtil
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.commitProjectSetting
import com.dr5hx.vfox.inject.localAbsolutePath
import com.goide.sdk.GoSdkService
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import java.io.File

/** Applies the project-level GOROOT. Loaded only through the Go plugin's optional descriptor. */
internal class VfoxGoProjectSdk : VfoxProjectInitializer {
    override val integration = VfoxProjectIntegration.GO

    override suspend fun apply(project: Project, homes: Map<String, String>): Outcome {
        val home = homes.getValue(integration.tools.single())
        if (!File(home, "bin").isDirectory) return Outcome.failed("invalid Go installation")
        val (currentPath, currentUrl) = readAction {
            if (project.isDisposed) return@readAction null
            val sdk = GoSdkService.getInstance(project).getSdk(null)
            sdk.homePath to sdk.homeUrl
        } ?: return Outcome.skipped("project closed")
        if (!currentPath.isNullOrBlank() && (!currentUrl.startsWith("file://") || localAbsolutePath(currentPath) == null)) {
            return Outcome.skipped("non-local Go SDK retained")
        }
        if (VfoxPathUtil.sameRealPath(currentPath, home)) return Outcome.skipped("Go SDK already matches")

        return commitProjectSetting(project, writeAction = true) {
            val service = GoSdkService.getInstance(project)
            val current = service.getSdk(null)
            if (current.homePath != currentPath || current.homeUrl != currentUrl) {
                Outcome.skipped("Go SDK changed while applying")
            } else {
                service.setSdkHomePath(home)
                Outcome.succeeded("Go SDK updated")
            }
        }
    }
}
