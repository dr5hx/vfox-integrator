package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.VfoxStartupActivity
import com.dr5hx.vfox.core.VfoxCliRunner
import com.dr5hx.vfox.core.VfoxInstallation
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxManagement
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.inject.SdkInjectorRegistry
import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Connects the tool window's user gestures to vfox. All disk and process work runs off the EDT. */
internal class VfoxToolWindowActions(
    private val project: Project,
    private val scope: CoroutineScope,
    private val service: VfoxService,
    private val stateChanged: () -> Unit,
) {
    var running = false
        private set

    private val actions = VfoxActionExecutor.plugin

    fun select(operation: VfoxOperation.Select) = start(VfoxActionExecutor.nameOf(operation)) { _, _ -> operation }

    fun uninstall(sdk: String, version: String) = start("uninstall $sdk@$version") { _, _ -> VfoxOperation.Uninstall(sdk, version) }

    /** Refresh one installed plugin's definition. Installed SDK versions stay where they are. */
    fun updatePlugin(sdk: String) = start("update-plugin $sdk", Outcome.skipped("plugin not installed")) { installation, _ ->
        withContext(Dispatchers.IO) { installation.plugins() }.takeIf { sdk in it }?.let { VfoxOperation.UpdatePlugin(sdk) }
    }

    fun plugins() = start("manage plugins") { installation, cli ->
        val plugins = withContext(Dispatchers.IO) { installation.plugins() }
        pluginChooser(installation, cli, plugins)
    }

    private suspend fun pluginChooser(installation: VfoxInstallation, cli: VfoxManagement, plugins: List<String>): VfoxOperation? =
        choosePluginOperation(project, plugins, installation::pluginInfo, installation::registryVersion) {
            cli.availablePlugins(installation.workingDirectory)
        }

    fun install(family: String? = null, preferredSdk: String? = null) =
        start("install SDK${(family ?: preferredSdk)?.let { " $it" }.orEmpty()}") { installation, cli ->
        val plugins = withContext(Dispatchers.IO) { installation.plugins() }
        val add = when {
            family != null && family !in plugins -> {
                val title = message("manage.dialog.add")
                val answer = Messages.showOkCancelDialog(project, message("manage.addForSdk", family), title,
                    title, Messages.getCancelButton(), Messages.getQuestionIcon())
                if (answer != Messages.OK) return@start null
                VfoxOperation.AddPlugin(family)
            }
            plugins.isEmpty() -> pluginChooser(installation, cli, emptyList()) as? VfoxOperation.AddPlugin ?: return@start null
            else -> null
        }
        if (add != null) perform(add, installation, cli, emptySet())
        val names = when {
            family != null -> listOf(family)
            add != null -> listOf(add.sdk)
            else -> plugins
        }
        val installed = withContext(Dispatchers.IO) { names.associateWith(installation::versions) }
        chooseSdkInstall(project, names, preferredSdk, installed, installation::pluginInfo) { sdk, distribution ->
            cli.availableVersions(sdk, installation.workingDirectory, distribution)
        }
    }

    private fun start(
        name: String,
        noChoice: Outcome = Outcome.cancelled("no operation chosen"),
        choose: suspend (VfoxInstallation, VfoxManagement) -> VfoxOperation?,
    ) {
        if (running) {
            actions.run(name, summarize = { it }) { Outcome.skipped("another operation is running") }
            return
        }
        running = true
        stateChanged()
        scope.launch {
            try {
                actions.runSuspending(name, summarize = { it }) {
                    val (installation, cli) = withContext(Dispatchers.IO) {
                        val configured = VfoxSettings.getInstance().state.vfoxExecutable
                        val found = VfoxCliRunner.locateExecutable(configured) ?: error(message("manage.noExecutable"))
                        VfoxInstallation(runner = VfoxCliRunner(found)) to VfoxManagement(found)
                    }
                    val operation = choose(installation, cli) ?: return@runSuspending noChoice
                    val removedVersions = if (operation is VfoxOperation.RemovePlugin) {
                        withContext(Dispatchers.IO) { installation.storedVersions(operation.sdk) }
                    } else emptySet()
                    if (!confirm(operation, removedVersions)) {
                        return@runSuspending Outcome.cancelled("confirmation declined: ${VfoxActionExecutor.nameOf(operation)}")
                    }
                    perform(operation, installation, cli, removedVersions)
                    Outcome.succeeded(VfoxActionExecutor.nameOf(operation))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Messages.showErrorDialog(project, e.localizedMessage ?: e.javaClass.simpleName, message("manage.failed"))
            } finally {
                running = false
                stateChanged()
            }
        }
    }

    private fun confirm(operation: VfoxOperation, versions: Set<String>): Boolean {
        val (title, description) = when (operation) {
            is VfoxOperation.Uninstall -> message("manage.uninstall") to message("manage.confirmVersion", operation.sdk, operation.version)
            is VfoxOperation.UpdatePlugin -> message("manage.updatePlugin") to message("manage.confirmUpdate", operation.sdk)
            is VfoxOperation.RemovePlugin -> message("manage.removePlugin") to if (versions.isEmpty()) {
                message("manage.confirmEmptyPlugin", operation.sdk)
            } else message("manage.confirmPlugin", operation.sdk, versions.size, versions.joinToString(", "))
            else -> return true
        }
        return Messages.showOkCancelDialog(project, description, title, title, Messages.getCancelButton(), Messages.getWarningIcon()) == Messages.OK
    }

    private suspend fun perform(operation: VfoxOperation, installation: VfoxInstallation, cli: VfoxManagement, confirmed: Set<String>) =
        actions.runSuspending(VfoxActionExecutor.nameOf(operation)) { apply(operation, installation, cli, confirmed) }

    private suspend fun apply(operation: VfoxOperation, installation: VfoxInstallation, cli: VfoxManagement, confirmed: Set<String>) {
        val projectDirectory = project.basePath?.let(::File)
        withBackgroundProgress(project, operation.title()) {
            // A second IDE window can hold a stale selection or removal confirmation while the first is working.
            mutationLock.withLock {
                try {
                    runInterruptible(Dispatchers.IO) { installation.apply(operation, projectDirectory, confirmed, cli::apply) }
                } finally {
                    // vfox can write the declaration before a later hook or link fails. Publish actual disk state even then.
                    withContext(NonCancellable + Dispatchers.IO) {
                        try {
                            if (operation is VfoxOperation.Select && operation.scope == VfoxScope.PROJECT && projectDirectory != null) {
                                val paths = listOf(".vfox.toml", "vfox.toml", ".tool-versions", ".gitignore", ".vfox/sdks").map { File(projectDirectory, it) }
                                LocalFileSystem.getInstance().refreshIoFiles(paths)
                            }
                        } finally {
                            service.rescan()
                        }
                    }
                }
                if (operation is VfoxOperation.Select && operation.activate && operation.scope == VfoxScope.PROJECT &&
                    VfoxSettings.getInstance().applyProjectSdkDefaults && !project.isDisposed) {
                    service.lastScan()?.find(operation.sdk, operation.version)?.let { version ->
                        withContext(Dispatchers.EDT) {
                            if (!project.isDisposed) SdkInjectorRegistry.registerAll(listOf(version), VfoxSettings.getInstance()::isRegistrationEnabled)
                        }
                    }
                    withContext(Dispatchers.IO) { VfoxStartupActivity.refreshIntegrations(project) }
                }
            }
        }
    }

    private fun VfoxOperation.title(): String = when (this) {
        is VfoxOperation.Select -> message("manage.progress.select", "$sdk@$version")
        is VfoxOperation.Install -> message("manage.progress.install", "$sdk@$version")
        is VfoxOperation.Uninstall -> message("manage.progress.uninstall", "$sdk@$version")
        is VfoxOperation.AddPlugin -> message("manage.progress.add", sdk)
        is VfoxOperation.UpdatePlugin -> message("manage.progress.update", sdk)
        is VfoxOperation.RemovePlugin -> message("manage.progress.remove", sdk)
    }

    private companion object {
        val mutationLock = Mutex()
    }
}
