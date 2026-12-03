package com.dr5hx.vfox

import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.inject.InjectResult
import com.dr5hx.vfox.inject.SdkInjectorRegistry
import com.dr5hx.vfox.inject.SdkInjectors
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.settings.VfoxSettings
import com.dr5hx.vfox.ui.VfoxNotifier
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Scans vfox once at IDE start-up and registers the discovered SDKs.
 *
 * Runs as a [ProjectActivity] so it executes off the EDT and can be cancelled; it is deliberately
 * cheap when there is nothing to do (no vfox, or no enabled integrations).
 *
 * Registration is followed by the [VfoxProjectInitializer]s — the per-project integrations that have
 * to act *after* the SDKs exist (pointing the project's Node.js interpreter at the version it
 * declares, for instance). They run here rather than as their own start-up activities so they cannot
 * race the registration they depend on.
 */
class VfoxStartupActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        val settings = VfoxSettings.getInstance()
        val service = VfoxService.getInstance()

        // The scan always runs. The registration toggles decide only what is written into the IDE's
        // SDK tables — not whether vfox is looked at. Skipping the scan when every kind is turned off
        // would leave the tool window permanently empty and, worse, silently starve the build-tool
        // integrations (terminal `PATH`, Gradle's JVM, Maven's home), which read the scanned versions
        // rather than registering SDKs of their own.
        val scan = service.rescan()
        if (scan.isEmpty) {
            scan.error?.let {
                thisLogger().info("vfox: nothing to register ($it)")
                VfoxNotifier.reportScan(scan, project = project)
            }
            refreshIntegrations(project)
            return
        }

        val offered = SdkInjectors.registrablePlugins()
        if (settings.allRegistrationsDisabled(offered)) {
            thisLogger().debug("vfox: all SDK registrations disabled; scanned but registering nothing")
            refreshIntegrations(project)
            return
        }

        val counts = registerScan(project, scan)
        thisLogger().info(
            "vfox: registered ${counts[InjectResult.ADDED] ?: 0} new SDK(s), " +
                "${counts[InjectResult.ALREADY_PRESENT] ?: 0} already present"
        )
        VfoxNotifier.reportScan(scan, registered = counts, project = project)
        refreshIntegrations(project)
    }

    companion object {
        /** Register the scan before applying project defaults. The SDK tables require EDT writes. */
        internal suspend fun registerScan(project: Project, scan: VfoxScan): Map<InjectResult, Int> {
            if (scan.isEmpty) return emptyMap()
            return withContext(Dispatchers.EDT) {
                if (project.isDisposed) return@withContext emptyMap()
                SdkInjectorRegistry.registerAll(scan.allVersions(), VfoxSettings.getInstance()::isRegistrationEnabled)
                    .also(VfoxLog::registration)
            }
        }

        /** Apply the enabled project defaults after a rescan and any opted-in SDK registration.
         * Call from IO without a read action. The initializers perform IDE writes on the EDT.
         */
        fun refreshIntegrations(project: Project) {
            if (project.isDisposed || !VfoxSettings.getInstance().applyProjectSdkDefaults) return
            for (initializer in VfoxProjectInitializer.all()) {
                try {
                    initializer.apply(project)
                } catch (e: Exception) {
                    thisLogger().debug("vfox: project initializer ${initializer.javaClass.name} failed", e)
                }
            }
        }
    }
}
