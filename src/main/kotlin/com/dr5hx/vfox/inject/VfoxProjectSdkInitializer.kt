package com.dr5hx.vfox.inject

import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.thisLogger
import kotlinx.coroutines.CancellationException
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager

/**
 * Points the *project's* project-SDK slot at the SDK the project declares in vfox.
 *
 * The project SDK is the one the IDE, the build tools and the module compiler read as "this
 * project's SDK" — for a JVM project that is its JDK. It defaults to whatever was chosen before, so
 * a project whose `.vfox.toml` says `java = "11"` still builds against another JDK even though the
 * right one is registered and selectable. This makes the default correct instead of merely
 * available.
 *
 * Lives in the base plugin because it uses only platform APIs: the SDK is looked up through
 * [VfoxProjectSdks], which resolves its `SdkType` by class name and returns null where this product
 * has no such kind, and the write is [ProjectRootManager.setProjectSdk]. Nothing is written when the
 * project declares no SDK this product knows, or when the project already has it.
 *
 * The *Use the SDK versions declared by each project* setting can disable this write while still
 * allowing SDKs to be registered as candidates.
 */
class VfoxProjectSdkInitializer : VfoxProjectInitializer {

    override suspend fun apply(project: Project, declaredHomes: Map<String, String>) {
        if (project.isDisposed || !VfoxSettings.getInstance().applyProjectSdkDefaults) return

        val (wanted, targetHome) = try {
            VfoxProjectSdks.projectSdkFor(declaredHomes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            thisLogger().debug("vfox: could not resolve the project's SDK", e)
            return
        } ?: return

        // Resolve links off the EDT so a project-local link counts as the same SDK home.
        val (current, currentHome) = ReadAction.compute<Pair<Sdk?, String?>?, RuntimeException> {
            if (project.isDisposed) return@compute null
            val sdk = ProjectRootManager.getInstance(project).projectSdk
            sdk to sdk?.homePath
        } ?: return
        if (current?.sdkType == wanted.sdkType && VfoxPathUtil.sameRealPath(currentHome, targetHome)) return

        try {
            project.writeSdkDefault {
                val rootManager = ProjectRootManager.getInstance(project)
                if (rootManager.projectSdk !== current || current?.homePath != currentHome ||
                    wanted.homePath != targetHome) return@writeSdkDefault
                if (wanted !in ProjectJdkTable.getInstance().allJdks) return@writeSdkDefault
                rootManager.setProjectSdk(wanted)
                thisLogger().info("vfox: set the project SDK to ${wanted.name}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            thisLogger().debug("vfox: could not set the project SDK", e)
        }
    }
}
