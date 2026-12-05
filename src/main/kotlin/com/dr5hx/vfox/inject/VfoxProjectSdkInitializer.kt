package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.intellij.openapi.application.readAction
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
 * The *Use the SDK versions declared by each project* setting can disable this write while still
 * allowing SDKs to be registered as candidates.
 */
internal class VfoxProjectSdkInitializer : VfoxProjectInitializer {
    override val integration = VfoxProjectIntegration.PROJECT_SDK

    override suspend fun apply(project: Project, homes: Map<String, String>): Outcome {
        val (tool, wanted, targetHome) = VfoxProjectSdks.projectSdkFor(homes)
            ?: return Outcome.skipped("no matching registered project SDK")
        // Resolve links off the EDT so a project-local link counts as the same SDK home.
        val (current, currentHome) = readAction {
            if (project.isDisposed) return@readAction null
            val sdk = ProjectRootManager.getInstance(project).projectSdk
            sdk to sdk?.homePath
        } ?: return Outcome.skipped("project closed")
        if (current?.sdkType == wanted.sdkType && VfoxPathUtil.sameRealPath(currentHome, targetHome)) {
            return Outcome.skipped("project SDK already matches ($tool)")
        }

        return commitProjectSetting(project, writeAction = true) {
            val rootManager = ProjectRootManager.getInstance(project)
            when {
                rootManager.projectSdk !== current || current?.homePath != currentHome ->
                    Outcome.skipped("project SDK changed while applying")
                wanted.homePath != targetHome || wanted !in ProjectJdkTable.getInstance().allJdks ->
                    Outcome.skipped("registered project SDK changed while applying")
                else -> {
                    rootManager.setProjectSdk(wanted)
                    Outcome.succeeded("project SDK updated ($tool)")
                }
            }
        }
    }
}
