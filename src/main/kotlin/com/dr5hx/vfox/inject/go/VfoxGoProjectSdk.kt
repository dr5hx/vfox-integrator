package com.dr5hx.vfox.inject.go

import com.dr5hx.vfox.inject.VfoxPathUtil
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.inject.writeSdkDefault
import com.dr5hx.vfox.settings.VfoxSettings
import com.goide.sdk.GoSdkService
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.thisLogger
import kotlinx.coroutines.CancellationException
import com.intellij.openapi.project.Project

/**
 * Points the *project's* Go SDK at the Go version the project declares in vfox.
 *
 * Go does not use the platform's project-SDK slot; the Go plugin keeps a per-project selection in
 * [GoSdkService]. Without this a project whose `.vfox.toml` says `golang = "1.27.1"` keeps whatever
 * GOROOT was chosen before, even though the right one is registered and selectable.
 *
 * Runs as a [VfoxProjectInitializer] so it is guaranteed to run after the scan registered the SDK.
 * Nothing is written when the project declares no Go, or when it already points at the same GOROOT.
 *
 * Lives in `vfox-go.xml`, merged only where the Go plugin is present.
 */
class VfoxGoProjectSdk : VfoxProjectInitializer {

    override suspend fun apply(project: Project, declaredHomes: Map<String, String>) {
        if (project.isDisposed || !VfoxSettings.getInstance().applyProjectSdkDefaults) return
        val home = declaredHomes[GO_SDK] ?: return

        val current = ReadAction.compute<String?, RuntimeException> {
            if (project.isDisposed) null else GoSdkService.getInstance(project).getSdk(null)?.homePath
        }
        if (current != null && VfoxPathUtil.sameRealPath(current, home)) return

        try {
            project.writeSdkDefault {
                // setSdkHomePath writes the project-level GOROOT directly, which is what the
                // Settings → Go → GOROOT field reads; constructing a GoSdk would go through the
                // same path with more to go wrong.
                val service = GoSdkService.getInstance(project)
                if (service.getSdk(null)?.homePath != current) return@writeSdkDefault
                service.setSdkHomePath(home)
                thisLogger().info("vfox: set the project's Go SDK to $home")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            thisLogger().debug("vfox: could not set the project's Go SDK", e)
        }
    }

    private companion object {
        /** The vfox plugin name for Go. */
        const val GO_SDK = "golang"
    }
}
