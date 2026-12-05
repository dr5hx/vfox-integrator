package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InterruptedIOException

/** Applies eligible project settings. SDK registration and terminal environment are independent. */
internal object VfoxProjectSync {
    suspend fun refresh(project: Project, activatedSdk: String? = null) = withContext(Dispatchers.IO) {
        if (project.isDisposed) return@withContext
        val basePath = project.basePath ?: return@withContext
        val declared = VfoxProjectSdks.declaredTools(basePath, VfoxService.getInstance().versions())
        if (declared.isEmpty()) return@withContext

        // Optional plugin descriptors contribute only the adapters the IDE can load. Don't resolve
        // extensions at all on an opt-out or a declaration without an installed home.
        val adapters by lazy { VfoxProjectInitializer.EP_NAME.extensionList.filterNotNull().associateBy { it.integration } }
        val settings = VfoxSettings.getInstance()
        for (integration in VfoxProjectIntegration.entries) {
            if (!integration.acceptsActivation(activatedSdk)) continue
            val requested = declared.filterKeys { it in integration.tools }
            if (requested.isEmpty()) continue
            val target = requested.entries.joinToString(", ") { (tool, selection) -> "$tool@${selection.version}" }
            applyWithAudit(target) {
                when {
                    project.isDisposed -> Outcome.skipped("project closed")
                    !integration.isEnabled(settings) -> Outcome.skipped("integration disabled")
                    else -> {
                        val homes = requested.resolvedHomes().filterValues { File(it).isDirectory }
                        if (homes.isEmpty()) Outcome.skipped("no installed home matches declaration")
                        else adapters[integration]?.apply(project, homes) ?: unavailable(integration)
                    }
                }
            }
        }
    }

    private fun unavailable(integration: VfoxProjectIntegration): Outcome = integration.idePluginId?.let {
        Outcome.skipped("required IDE plugin unavailable ($it)")
    } ?: Outcome.skipped("project SDK integration unavailable")

    private suspend fun applyWithAudit(target: String, apply: suspend () -> Outcome) {
        val audit = VfoxActionExecutor.plugin
        audit.runSuspending("apply project $target", summarize = { it }) {
            try {
                apply()
            } catch (e: LinkageError) {
                // Missing descriptors are skipped before a write. An API mismatch while running an
                // adapter is a failure, not confirmation that no setting changed.
                thisLogger().debug("vfox: [action=${audit.currentId}] IDE integration incompatible", e)
                Outcome.failed("IDE integration incompatible (${e.javaClass.simpleName})")
            } catch (e: Exception) {
                if (e is CancellationException || e is InterruptedException || e is InterruptedIOException) throw e
                thisLogger().debug("vfox: [action=${audit.currentId}] could not apply project settings", e)
                Outcome.failed("could not write settings (${e.javaClass.simpleName})")
            }
        }
    }
}
