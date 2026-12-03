package com.dr5hx.vfox

import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.inject.InjectResult
import com.dr5hx.vfox.inject.SdkInjectorRegistry
import com.dr5hx.vfox.inject.VfoxProjectSdks
import com.dr5hx.vfox.inject.VfoxSdkCatalog
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.settings.VfoxSettings
import com.dr5hx.vfox.ui.VfoxNotifier
import kotlinx.coroutines.CancellationException
import com.intellij.openapi.application.ApplicationManager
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
        // Light test projects must not import the developer’s real JDKs into the fixture SDK table.
        if (ApplicationManager.getApplication().isUnitTestMode) return
        completeStartup(project, VfoxService.getInstance().startupScan())
    }

    internal suspend fun completeStartup(project: Project, scan: VfoxScan) {
        val settings = VfoxSettings.getInstance()

        // The scan always runs. The registration toggles decide only what is written into the IDE's
        // SDK tables — not whether vfox is looked at. Skipping the scan when every kind is turned off
        // would leave the tool window permanently empty and, worse, silently starve the build-tool
        // integrations (terminal `PATH`, Gradle's JVM, Maven's home), which read the scanned versions
        // rather than registering SDKs of their own.
        if (scan.isEmpty) {
            skipRegistration("empty inventory")
            scan.error?.let {
                thisLogger().info("vfox: nothing to register ($it)")
                VfoxNotifier.reportScan(scan, project = project)
            }
            refreshIntegrations(project)
            return
        }

        val offered = VfoxSdkCatalog.registrablePlugins()
        if (settings.allRegistrationsDisabled(offered)) {
            skipRegistration("all SDK registrations disabled")
            refreshIntegrations(project)
            return
        }

        val counts = VfoxActionExecutor.plugin.runSuspending("startup SDK registration", summarize = { counts ->
            val summary = VfoxLog.registrationLine(counts)
            when {
                InjectResult.FAILED in counts -> Outcome.failed(summary)
                counts.isEmpty() || counts.keys == setOf(InjectResult.SKIPPED) -> Outcome.skipped(summary)
                else -> Outcome.succeeded(summary)
            }
        }) { registerScan(project, scan) }
        thisLogger().info(
            "vfox: registered ${counts[InjectResult.ADDED] ?: 0} new SDK(s), " +
                "${counts[InjectResult.ALREADY_PRESENT] ?: 0} already present"
        )
        VfoxNotifier.reportScan(scan, registered = counts, project = project)
        refreshIntegrations(project)
    }

    private fun skipRegistration(reason: String) {
        VfoxActionExecutor.plugin.run("startup SDK registration", recordStart = false, summarize = { Outcome.skipped(reason) }) {}
    }

    companion object {
        /** Register the scan before applying project defaults. The SDK tables require EDT writes. */
        internal suspend fun registerScan(project: Project, scan: VfoxScan): Map<InjectResult, Int> {
            if (scan.isEmpty) return emptyMap()
            return withContext(Dispatchers.IO) {
                if (project.isDisposed) return@withContext emptyMap()
                SdkInjectorRegistry.registerAll(scan.allVersions(), VfoxSettings.getInstance()::isRegistrationEnabled)
                    .also(VfoxLog::registration)
            }
        }

        /** Apply the enabled project defaults after a rescan and any opted-in SDK registration.
         * Call from IO without a read action. The initializers perform IDE writes on the EDT.
         */
        suspend fun refreshIntegrations(project: Project) {
            if (project.isDisposed || !VfoxSettings.getInstance().applyProjectSdkDefaults) return
            val basePath = project.basePath ?: return
            val homes = VfoxProjectSdks.declaredHomes(basePath, VfoxService.getInstance().versions())
            if (homes.isEmpty()) return
            for (initializer in VfoxProjectInitializer.all()) {
                try {
                    initializer.apply(project, homes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    thisLogger().debug("vfox: project initializer ${initializer.javaClass.name} failed", e)
                }
            }
        }
    }
}
