package com.dr5hx.vfox.settings

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxCliRunner
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.inject.SdkInjectors
import com.dr5hx.vfox.inject.VfoxSdkCatalog
import com.dr5hx.vfox.ui.selectableText
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.fields.ExtendableTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import javax.swing.JComponent

class VfoxSettingsConfigurable : Configurable {

    private var detectionScope: CoroutineScope? = null

    private val vfoxExecutable = TextFieldWithBrowseButton(ExtendableTextField(30).apply {
        emptyText.text = message("settings.executable.auto")
        accessibleContext.accessibleDescription = emptyText.text
    }).apply {
        val descriptor = FileChooserDescriptorFactory.singleFile()
            .withTitle(message("settings.executable.chooserTitle"))
        addBrowseFolderListener(null, descriptor)
    }

    private val sdkCheckboxes = SdkInjectors.registrablePlugins().associateWith { plugin ->
        JBCheckBox(VfoxSdkCatalog.titleFor(plugin))
    }
    private val injectTerminalEnv = JBCheckBox(message("settings.buildTools.terminal"))
    private val injectGradleJvm = JBCheckBox(message("settings.buildTools.gradle"))
    private val injectMavenHome = JBCheckBox(message("settings.buildTools.maven"))
    private val injectRunConfigEnv = JBCheckBox(message("settings.buildTools.runConfig"))
    private val applyProjectSdkDefaults = JBCheckBox(message("settings.buildTools.projectSdks"))
    private val notifyOnDetect = JBCheckBox(message("settings.detection.notify"))
    private val writeLogFile = JBCheckBox(message("settings.detection.logFile"))

    override fun getDisplayName(): String = message("settings.displayName")

    override fun createComponent(): JComponent {
        detectionScope?.cancel()
        reset()
        val detectedLabel = message("settings.executable.detected")
        val detectedPath = selectableText(message("settings.executable.searching"), detectedLabel)
        val scope = CoroutineScope(Dispatchers.EDT + ModalityState.current().asContextElement())
        detectionScope = scope
        scope.launch {
            val path = runInterruptible(Dispatchers.IO) { VfoxCliRunner.locateExecutable()?.absolutePath }
            detectedPath.text = path ?: message("settings.executable.notFoundHint")
            detectedPath.caretPosition = 0
        }
        return panel {
            group(message("settings.section.location")) {
                row(message("settings.executable.label")) {
                    cell(vfoxExecutable).align(AlignX.FILL)
                }
                row(detectedLabel) {
                    cell(detectedPath).align(AlignX.FILL)
                }
            }
            group(message("settings.section.candidates")) {
                if (sdkCheckboxes.isEmpty()) {
                    row { comment(message("settings.candidates.none")) }
                } else {
                    sdkCheckboxes.values.chunked(3).forEach { boxes ->
                        row { boxes.forEach { cell(it) } }.layout(RowLayout.PARENT_GRID)
                    }
                }
            }
            group(message("settings.section.buildTools")) {
                row { cell(injectTerminalEnv) }
                row { cell(injectGradleJvm) }
                row { cell(injectMavenHome) }
                row { cell(injectRunConfigEnv) }
                row { cell(applyProjectSdkDefaults).comment(message("settings.buildTools.note")) }
            }
            group(message("settings.section.detection")) {
                row { cell(notifyOnDetect) }
                row { cell(writeLogFile) }
                val logLabel = message("settings.detection.logFilePath")
                row(logLabel) {
                    cell(selectableText(VfoxLog.logFilePath(), logLabel)).align(AlignX.FILL)
                }
            }
        }
    }

    override fun disposeUIResources() {
        detectionScope?.cancel()
        detectionScope = null
    }

    override fun isModified(): Boolean {
        val state = VfoxSettings.getInstance().state
        return vfoxExecutable.text.trim() != state.vfoxExecutable.orEmpty() ||
            sdkCheckboxes.any { (plugin, box) -> box.isSelected != (plugin !in state.disabledSdks) } ||
            injectTerminalEnv.isSelected != state.injectTerminalEnv ||
            injectGradleJvm.isSelected != state.injectGradleJvm ||
            injectMavenHome.isSelected != state.injectMavenHome ||
            injectRunConfigEnv.isSelected != state.injectRunConfigEnv ||
            applyProjectSdkDefaults.isSelected != state.applyProjectSdkDefaults ||
            notifyOnDetect.isSelected != state.notifyOnDetect ||
            writeLogFile.isSelected != state.writeLogFile
    }

    override fun apply() = VfoxActionExecutor.plugin.run("save settings", recordStart = false, action = ::saveSettings)

    private fun saveSettings() {
        val settings = VfoxSettings.getInstance()
        val state = settings.state
        state.vfoxExecutable = vfoxExecutable.text.trim()
        sdkCheckboxes.forEach { (plugin, box) -> settings.setRegistrationEnabled(plugin, box.isSelected) }
        state.injectTerminalEnv = injectTerminalEnv.isSelected
        state.injectGradleJvm = injectGradleJvm.isSelected
        state.injectMavenHome = injectMavenHome.isSelected
        state.injectRunConfigEnv = injectRunConfigEnv.isSelected
        state.applyProjectSdkDefaults = applyProjectSdkDefaults.isSelected
        state.notifyOnDetect = notifyOnDetect.isSelected
        state.writeLogFile = writeLogFile.isSelected
    }

    override fun reset() {
        val settings = VfoxSettings.getInstance()
        val state = settings.state
        vfoxExecutable.text = state.vfoxExecutable.orEmpty()
        sdkCheckboxes.forEach { (plugin, box) -> box.isSelected = settings.isRegistrationEnabled(plugin) }
        injectTerminalEnv.isSelected = state.injectTerminalEnv
        injectGradleJvm.isSelected = state.injectGradleJvm
        injectMavenHome.isSelected = state.injectMavenHome
        injectRunConfigEnv.isSelected = state.injectRunConfigEnv
        applyProjectSdkDefaults.isSelected = state.applyProjectSdkDefaults
        notifyOnDetect.isSelected = state.notifyOnDetect
        writeLogFile.isSelected = state.writeLogFile
    }
}
