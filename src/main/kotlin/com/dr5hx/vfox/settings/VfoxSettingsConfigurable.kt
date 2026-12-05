package com.dr5hx.vfox.settings

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxCliRunner
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.inject.SdkInjectors
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.VfoxSdkCatalog
import com.dr5hx.vfox.ui.selectableText
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.fields.ExtendableTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import javax.swing.JComponent
import kotlin.reflect.KMutableProperty1

class VfoxSettingsConfigurable internal constructor(isPluginEnabled: (String) -> Boolean) : Configurable {
    constructor() : this({ id -> PluginManagerCore.getPlugin(PluginId.getId(id))?.isEnabled == true })

    private class Toggle(
        key: String,
        private val auditName: String,
        private val property: KMutableProperty1<VfoxSettings.State, Boolean>,
        shortKey: String? = null,
    ) {
        val checkbox = JBCheckBox(message(shortKey ?: key)).apply {
            if (shortKey != null) {
                val fullLabel = message(key)
                toolTipText = fullLabel
                accessibleContext.accessibleName = fullLabel
            }
        }

        fun isModified(state: VfoxSettings.State): Boolean = checkbox.isSelected != property.get(state)

        fun load(state: VfoxSettings.State) {
            checkbox.isSelected = property.get(state)
        }

        fun save(state: VfoxSettings.State): String? {
            if (!isModified(state)) return null
            val value = checkbox.isSelected
            property.set(state, value)
            return "$auditName=$value"
        }
    }

    private data class IntegrationRow(val label: String, val options: List<Toggle>)

    private val audit = VfoxActionExecutor.plugin
    private var detectionScope: CoroutineScope? = null
    private var detectionJob: Job? = null

    private val vfoxExecutable = TextFieldWithBrowseButton(ExtendableTextField(30).apply {
        emptyText.text = message("settings.executable.auto")
        accessibleContext.accessibleDescription = message("settings.executable.overrideNote")
    }).apply {
        val descriptor = FileChooserDescriptorFactory.singleFile()
            .withTitle(message("settings.executable.chooserTitle"))
        addBrowseFolderListener(null, descriptor)
    }
    private val executableStatus = selectableText("", message("settings.executable.detected")).apply { wrapStyleWord = true }

    private val sdkCheckboxes = SdkInjectors.registrablePlugins().associateWith { plugin ->
        JBCheckBox(VfoxSdkCatalog.titleFor(plugin))
    }
    private val projectSdks = Toggle("settings.buildTools.projectSdks", "project SDK defaults", VfoxSettings.State::applyProjectSdkDefaults)
    private val terminal = Toggle("settings.buildTools.terminal", "vfox terminal environment", VfoxSettings.State::injectTerminalEnv)
    private val notifications = Toggle("settings.detection.notify", "scan notifications", VfoxSettings.State::notifyOnDetect,
        "settings.option.scanNotifications")
    private val logging = Toggle("settings.detection.logFile", "plugin logging", VfoxSettings.State::writeLogFile,
        "settings.option.writeLog")
    private val integrations = buildList {
        if (isPluginEnabled(checkNotNull(VfoxProjectIntegration.GRADLE.idePluginId))) {
            add(IntegrationRow("Gradle", listOf(
                Toggle("settings.buildTools.gradle", "vfox Gradle JVM", VfoxSettings.State::injectGradleJvm,
                    "settings.option.gradleJvm"),
                Toggle("settings.buildTools.gradleDistribution", "vfox Gradle distribution", VfoxSettings.State::injectGradleDistribution,
                    "settings.option.distribution"),
            )))
        }
        if (isPluginEnabled(checkNotNull(VfoxProjectIntegration.MAVEN.idePluginId))) {
            add(IntegrationRow("Maven", listOf(Toggle("settings.buildTools.maven", "vfox Maven home",
                VfoxSettings.State::injectMavenHome, "settings.option.installation"))))
        }
        if (isPluginEnabled(checkNotNull(VfoxProjectIntegration.DENO.idePluginId))) {
            add(IntegrationRow("Deno", listOf(Toggle("settings.buildTools.deno", "vfox Deno path",
                VfoxSettings.State::injectDenoPath, "settings.option.executable"))))
        }
        if (isPluginEnabled(checkNotNull(VfoxProjectIntegration.TERRAFORM.idePluginId))) {
            add(IntegrationRow("Terraform", listOf(Toggle("settings.buildTools.terraform", "vfox Terraform path",
                VfoxSettings.State::injectTerraformPath, "settings.option.executable"))))
        }
        if (isPluginEnabled("com.intellij.java")) {
            add(IntegrationRow(message("settings.row.runDebug"), listOf(Toggle("settings.buildTools.runConfig",
                "vfox Run/Debug environment", VfoxSettings.State::injectRunConfigEnv, "settings.option.environment"))))
        }
    }
    private val toggles = listOf(projectSdks, terminal) + integrations.flatMap { it.options } + listOf(notifications, logging)

    override fun getDisplayName(): String = message("settings.displayName")

    override fun createComponent(): JComponent {
        detectionScope?.cancel()
        loadSettings()
        detectionScope = CoroutineScope(Dispatchers.EDT + ModalityState.current().asContextElement())
        refreshExecutableStatus()
        return panel {
            row(message("settings.executable.detected")) { cell(executableStatus).align(AlignX.FILL) }
            group(message("settings.section.common")) {
                row { cell(projectSdks.checkbox).comment(message("settings.common.sdkNote")) }
                row { cell(terminal.checkbox) }
            }
            collapsibleGroup(message("settings.section.advanced")) {
                if (integrations.isNotEmpty()) group(message("settings.section.buildTools")) {
                    integrations.forEach { integration ->
                        row(integration.label) { integration.options.forEach { cell(it.checkbox) } }.layout(RowLayout.LABEL_ALIGNED)
                    }
                    row { comment(message("settings.buildTools.note")) }
                }
                if (sdkCheckboxes.isNotEmpty()) group(message("settings.section.candidates")) {
                    sdkCheckboxes.values.chunked(3).forEach { boxes ->
                        row { boxes.forEach { cell(it) } }.layout(RowLayout.PARENT_GRID)
                    }
                }.topGap(TopGap.SMALL)
                group(message("settings.section.detection")) {
                    row(message("settings.executable.label")) {
                        cell(vfoxExecutable).align(AlignX.FILL).comment(message("settings.executable.overrideNote"))
                    }
                    row(message("settings.row.diagnostics")) {
                        cell(notifications.checkbox)
                        cell(logging.checkbox)
                    }.layout(RowLayout.LABEL_ALIGNED)
                    val logLabel = message("settings.detection.logFilePath")
                    row(logLabel) { cell(selectableText(VfoxLog.logFilePath(), logLabel)).align(AlignX.FILL) }
                }.topGap(TopGap.SMALL)
            }.apply {
                expanded = false
                addExpandedListener { opened ->
                    audit.run<Outcome>("toggle advanced settings", recordStart = false, summarize = { it }) {
                        Outcome.succeeded(if (opened) "expanded" else "collapsed")
                    }
                }
            }
        }
    }

    private fun refreshExecutableStatus() {
        val scope = detectionScope ?: return
        detectionJob?.cancel()
        executableStatus.text = message("settings.executable.searching")
        val configured = VfoxSettings.getInstance().state.vfoxExecutable
        detectionJob = scope.launch {
            val path = runInterruptible(Dispatchers.IO) { VfoxCliRunner.locateExecutable(configured)?.absolutePath }
            executableStatus.text = path ?: message("settings.executable.notFoundHint")
            executableStatus.caretPosition = 0
        }
    }

    override fun disposeUIResources() {
        if (detectionScope != null && isModified) {
            audit.run("edit settings", recordStart = false, summarize = { it }) {
                Outcome.cancelled("closed with unsaved changes")
            }
        }
        detectionScope?.cancel()
        detectionScope = null
        detectionJob = null
    }

    override fun isModified(): Boolean {
        val settings = VfoxSettings.getInstance()
        val state = settings.state
        return vfoxExecutable.text.trim() != state.vfoxExecutable.orEmpty() ||
            sdkCheckboxes.any { (plugin, box) -> box.isSelected != settings.isRegistrationEnabled(plugin) } ||
            toggles.any { it.isModified(state) }
    }

    override fun apply() {
        audit.run("save settings", recordStart = false, summarize = { it }, action = ::saveSettings)
    }

    private fun saveSettings(): Outcome {
        val settings = VfoxSettings.getInstance()
        val state = settings.state
        val changes = buildList {
            val configured = vfoxExecutable.text.trim()
            if (configured != state.vfoxExecutable.orEmpty()) {
                state.vfoxExecutable = configured
                add(if (configured.isEmpty()) "vfox CLI=automatic" else "vfox CLI=custom")
                refreshExecutableStatus()
            }
            sdkCheckboxes.forEach { (plugin, box) ->
                if (settings.isRegistrationEnabled(plugin) != box.isSelected) {
                    settings.setRegistrationEnabled(plugin, box.isSelected)
                    add("SDK registration $plugin=${box.isSelected}")
                }
            }
            toggles.mapNotNullTo(this) { it.save(state) }
        }
        return if (changes.isEmpty()) Outcome.skipped("no settings changed") else Outcome.succeeded(changes.joinToString(", "))
    }

    override fun reset() {
        if (detectionScope == null || !isModified) {
            loadSettings()
        } else audit.run("reset settings", recordStart = false, summarize = { it }) {
            loadSettings()
            Outcome.succeeded("discarded unsaved changes")
        }
    }

    private fun loadSettings() {
        val settings = VfoxSettings.getInstance()
        vfoxExecutable.text = settings.state.vfoxExecutable.orEmpty()
        sdkCheckboxes.forEach { (plugin, box) -> box.isSelected = settings.isRegistrationEnabled(plugin) }
        toggles.forEach { it.load(settings.state) }
    }
}
