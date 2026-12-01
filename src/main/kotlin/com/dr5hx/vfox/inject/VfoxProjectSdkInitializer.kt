package com.dr5hx.vfox.inject

import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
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
 * Gated behind the *Set each project's IDE SDKs* setting (off by default), since it is one of the
 * integrations that writes a project's own configuration rather than only offering candidates.
 */
class VfoxProjectSdkInitializer : VfoxProjectInitializer {

    override fun apply(project: Project) {
        if (project.isDisposed || !VfoxSettings.getInstance().applyProjectSdkDefaults) return
        val basePath = project.basePath ?: return

        val wanted = try {
            VfoxProjectSdks.projectSdkFor(basePath)
        } catch (e: Exception) {
            thisLogger().debug("vfox: could not resolve the project's SDK", e)
            return
        } ?: return

        // Resolve links off the EDT so a project-local link counts as the same SDK home.
        val (current, target) = ReadAction.compute<Pair<String?, String?>?, RuntimeException> {
            if (project.isDisposed) return@compute null
            ProjectRootManager.getInstance(project).projectSdk?.homePath to wanted.homePath
        } ?: return
        if (VfoxPathUtil.sameRealPath(current, target)) return

        try {
            project.writeSdkDefault {
                val rootManager = ProjectRootManager.getInstance(project)
                if (rootManager.projectSdk?.homePath != current || wanted.homePath != target) return@writeSdkDefault
                if (wanted !in ProjectJdkTable.getInstance().allJdks) return@writeSdkDefault
                rootManager.setProjectSdk(wanted)
                thisLogger().info("vfox: set the project SDK to ${wanted.name}")
            }
        } catch (e: Exception) {
            thisLogger().debug("vfox: could not set the project SDK", e)
        }
    }
}
