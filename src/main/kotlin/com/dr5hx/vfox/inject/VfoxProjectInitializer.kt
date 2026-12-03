package com.dr5hx.vfox.inject

import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project

/**
 * A per-project step that runs once vfox SDKs have been scanned and registered.
 *
 * Registration alone is not enough for an integration that has to *consult* what was registered and
 * then act on the project — pointing the project's Node.js interpreter at the version it declares,
 * say. Running that as its own start-up activity would race the scan that has to happen first, so it
 * is contributed here and invoked by [com.dr5hx.vfox.VfoxStartupActivity] after registration.
 *
 * Implementations live in the per-product config files, because they reference bundled-plugin APIs
 * that exist only in some products (`vfox-node.xml` in WebStorm and IDEA Ultimate, not DataGrip).
 * A config file that is never merged means the implementation class is never loaded.
 *
 * Implementations must be idempotent and must never throw: start-up must not fail because a project
 * could not be adjusted.
 */
interface VfoxProjectInitializer {

    /** Applies this integration to [project]. Called off the EDT, after SDKs are registered. */
    suspend fun apply(project: Project, declaredHomes: Map<String, String>)

    companion object {
        @JvmField
        val EP_NAME: ExtensionPointName<VfoxProjectInitializer> =
            ExtensionPointName.create("com.dr5hx.vfox.projectInitializer")

        /** Every initializer contributed by the product's merged config files. */
        fun all(): List<VfoxProjectInitializer> = EP_NAME.extensionList.filterNotNull()
    }
}

/** Commit a prepared default while the project is still open and the user still opts in. */
internal suspend fun Project.writeSdkDefault(update: () -> Unit) {
    withContext(Dispatchers.EDT) {
        WriteAction.run<RuntimeException> {
            if (!isDisposed && VfoxSettings.getInstance().applyProjectSdkDefaults) update()
        }
    }
}
