package com.dr5hx.vfox.settings

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.TitledSeparator
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseEvent
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingUtilities

class VfoxSettingsConfigurableTest : BasePlatformTestCase() {
    fun testProjectSdkSynchronizationIsEnabledByDefault() {
        assertTrue(VfoxSettings.State().applyProjectSdkDefaults)
    }

    fun testOnlyCommonOptionsAreVisibleUntilAdvancedIsExpanded() {
        val state = VfoxSettings.getInstance().state
        val oldLogging = state.writeLogFile
        val configurable = VfoxSettingsConfigurable { true }
        try {
            state.writeLogFile = true
            val page = configurable.createComponent()
            val boxes = UIUtil.findComponentsOfType(page, JCheckBox::class.java)
            val common = setOf(message("settings.buildTools.projectSdks"), message("settings.buildTools.terminal"))
            fun visibleOptions() = boxes.filter(::visibleInPage).map { it.accessibleContext.accessibleName }.toSet()
            assertEquals(common, visibleOptions())
            val customPath = UIUtil.findComponentsOfType(page, TextFieldWithBrowseButton::class.java).single()
            assertFalse(visibleInPage(customPath))

            val audit = VfoxActionExecutor.plugin
            val parent = audit.run("test advanced settings disclosure") {
                val id = checkNotNull(audit.currentId)
                toggleAdvanced(page)
                assertTrue(visibleOptions().containsAll(listOf(message("settings.buildTools.deno"), message("settings.detection.logFile"))))
                assertTrue(visibleInPage(customPath))
                toggleAdvanced(page)
                assertEquals(common, visibleOptions())
                assertFalse(visibleInPage(customPath))
                assertFalse(configurable.isModified)
                id
            }
            val lines = actionLines(parent)
            assertEquals(lines.toString(), 2, lines.size)
            assertTrue(lines[0], "op: toggle advanced settings  succeeded in " in lines[0] && lines[0].endsWith("expanded"))
            assertTrue(lines[1], "op: toggle advanced settings  succeeded in " in lines[1] && lines[1].endsWith("collapsed"))
        } finally {
            configurable.disposeUIResources()
            state.writeLogFile = oldLogging
        }
    }

    fun testSaveDoesNotTouchOptionsForUnavailablePlugins() {
        val state = VfoxSettings.getInstance().state
        val previous = Triple(state.injectDenoPath, state.injectMavenHome, state.injectTerminalEnv)
        val configurable = VfoxSettingsConfigurable { id -> id == "org.jetbrains.idea.maven" }
        try {
            state.injectDenoPath = true
            state.injectMavenHome = false
            val page = configurable.createComponent()
            toggleAdvanced(page)
            val boxes = UIUtil.findComponentsOfType(page, JCheckBox::class.java)
            assertTrue(boxes.none { it.accessibleContext.accessibleName == message("settings.buildTools.deno") })
            assertTrue(boxes.none { it.accessibleContext.accessibleName == message("settings.buildTools.gradleDistribution") })
            assertTrue(visibleInPage(option(page, "settings.buildTools.maven")))
            boxes.single { it.text == message("settings.buildTools.terminal") }.isSelected = !previous.third
            configurable.apply()
            assertTrue(state.injectDenoPath)
            assertFalse(state.injectMavenHome)
            assertEquals(!previous.third, state.injectTerminalEnv)
        } finally {
            configurable.disposeUIResources()
            state.injectDenoPath = previous.first
            state.injectMavenHome = previous.second
            state.injectTerminalEnv = previous.third
        }
    }

    fun testAdvancedControlsShareRowsAndFitAtNarrowSettingsWidth() {
        val configurable = VfoxSettingsConfigurable { true }
        try {
            val page = configurable.createComponent()
            toggleAdvanced(page)
            page.setSize(JBUI.scale(480), page.preferredSize.height)
            layout(page)

            fun assertPair(firstKey: String, secondKey: String) {
                val first = option(page, firstKey)
                val second = option(page, secondKey)
                val a = SwingUtilities.convertRectangle(first.parent, first.bounds, page)
                val b = SwingUtilities.convertRectangle(second.parent, second.bounds, page)
                assertEquals(a.y, b.y)
                assertFalse(a.intersects(b))
                for ((box, bounds) in listOf(first to a, second to b)) {
                    assertTrue(visibleInPage(box))
                    assertTrue("${box.text} clipped at ${bounds.width}px", bounds.width >= box.preferredSize.width)
                    assertTrue("${box.text} exceeds the page", bounds.x >= 0 && bounds.x + bounds.width <= page.width)
                    assertEquals(box.accessibleContext.accessibleName, box.toolTipText)
                }
            }
            assertPair("settings.buildTools.gradle", "settings.buildTools.gradleDistribution")
            assertPair("settings.detection.notify", "settings.detection.logFile")
        } finally {
            configurable.disposeUIResources()
        }
    }

    fun testSaveResetAndClosingAChangeAreLoggedWithoutRecordingTheExecutablePath() {
        val state = VfoxSettings.getInstance().state
        val oldLogging = state.writeLogFile
        val oldExecutable = state.vfoxExecutable
        val configurable = VfoxSettingsConfigurable()
        val unsavedPath = "D:/private/custom-vfox.exe"
        try {
            state.writeLogFile = true
            state.vfoxExecutable = null
            val page = configurable.createComponent()
            val field = UIUtil.findComponentsOfType(page, TextFieldWithBrowseButton::class.java).single()
            assertEquals(message("settings.executable.overrideNote"), field.textField.accessibleContext.accessibleDescription)
            assertTrue(UIUtil.findComponentsOfType(page, JLabel::class.java).any { it.text == message("settings.executable.label") })
            val audit = VfoxActionExecutor.plugin
            val parent = audit.run("test settings outcomes") {
                val id = checkNotNull(audit.currentId)
                configurable.apply()
                field.text = unsavedPath
                configurable.apply()
                field.text = ""
                configurable.apply()
                assertTrue(state.vfoxExecutable.isNullOrEmpty())
                field.text = unsavedPath
                configurable.reset()
                assertEquals("", field.text)
                field.text = unsavedPath
                configurable.disposeUIResources()
                assertTrue(state.vfoxExecutable.isNullOrEmpty())
                id
            }
            val lines = actionLines(parent)
            assertEquals(lines.toString(), 5, lines.size)
            assertTrue(lines[0], "op: save settings  skipped in " in lines[0] && lines[0].endsWith("no settings changed"))
            assertTrue(lines[1], "op: save settings  succeeded in " in lines[1] && lines[1].endsWith("vfox CLI=custom"))
            assertTrue(lines[2], "op: save settings  succeeded in " in lines[2] && lines[2].endsWith("vfox CLI=automatic"))
            assertTrue(lines[3], "op: reset settings  succeeded in " in lines[3])
            assertTrue(lines[4], "op: edit settings  cancelled in " in lines[4])
            assertTrue(lines.toString(), lines.none { unsavedPath in it })
        } finally {
            configurable.disposeUIResources()
            state.vfoxExecutable = oldExecutable
            state.writeLogFile = oldLogging
        }
    }

    private fun toggleAdvanced(page: JComponent) {
        val header = UIUtil.findComponentsOfType(page, TitledSeparator::class.java).single { separator ->
            UIUtil.findComponentsOfType(separator, JLabel::class.java).any { it.text == message("settings.section.advanced") }
        }
        header.dispatchEvent(MouseEvent(header, MouseEvent.MOUSE_RELEASED, 0, 0, 5, 5, 1, false, MouseEvent.BUTTON1))
    }

    private fun option(page: JComponent, key: String): JCheckBox = UIUtil.findComponentsOfType(page, JCheckBox::class.java)
        .single { it.accessibleContext.accessibleName == message(key) }

    private fun layout(component: Container) {
        component.doLayout()
        component.components.filterIsInstance<Container>().forEach(::layout)
    }

    private fun visibleInPage(component: Component): Boolean = generateSequence(component) { it.parent }.all { it.isVisible }

    private fun actionLines(parent: String): List<String> = checkNotNull(VfoxLog.logFile()).useLines { lines ->
        lines.filter { " parent=$parent] op: " in it }.toList()
    }

    fun testGradleDistributionHasItsOwnOptInAndSavingItIsLogged() {
        assertFalse(VfoxSettings.State().injectGradleDistribution)
        val state = VfoxSettings.getInstance().state
        val oldDistribution = state.injectGradleDistribution
        val oldJvm = state.injectGradleJvm
        val oldLogging = state.writeLogFile
        val configurable = VfoxSettingsConfigurable()
        try {
            state.injectGradleDistribution = false
            state.injectGradleJvm = false
            state.writeLogFile = true
            val panel = configurable.createComponent()
            val checkbox = option(panel, "settings.buildTools.gradleDistribution")
            checkbox.isSelected = true
            assertTrue(configurable.isModified)
            val audit = VfoxActionExecutor.plugin
            val parent = audit.run("test settings activation") {
                val id = checkNotNull(audit.currentId)
                configurable.apply()
                id
            }
            assertTrue(state.injectGradleDistribution)
            assertFalse(state.injectGradleJvm)
            assertFalse(configurable.isModified)
            val line = checkNotNull(VfoxLog.logFile()).useLines { lines ->
                lines.single { " parent=$parent] op: save settings  succeeded in " in it }
            }
            assertTrue(line, "vfox Gradle distribution=true" in line)
            checkbox.isSelected = false
            configurable.reset()
            assertTrue(checkbox.isSelected)
        } finally {
            configurable.disposeUIResources()
            state.injectGradleDistribution = oldDistribution
            state.injectGradleJvm = oldJvm
            state.writeLogFile = oldLogging
        }
    }

    fun testDenoAndTerraformOptInsAreIndependentAndAudited() {
        assertFalse(VfoxSettings.State().injectDenoPath)
        assertFalse(VfoxSettings.State().injectTerraformPath)
        val state = VfoxSettings.getInstance().state
        val previous = Triple(state.injectDenoPath, state.injectTerraformPath, state.writeLogFile)
        val configurable = VfoxSettingsConfigurable()
        try {
            state.injectDenoPath = false
            state.injectTerraformPath = false
            state.writeLogFile = true
            val panel = configurable.createComponent()
            val deno = option(panel, "settings.buildTools.deno")
            val terraform = option(panel, "settings.buildTools.terraform")
            val audit = VfoxActionExecutor.plugin
            val parent = audit.run("test path opt-ins") {
                val id = checkNotNull(audit.currentId)
                deno.isSelected = true
                assertTrue(configurable.isModified)
                configurable.apply()
                assertTrue(state.injectDenoPath)
                assertFalse(state.injectTerraformPath)
                deno.isSelected = false
                terraform.isSelected = true
                configurable.apply()
                assertFalse(state.injectDenoPath)
                assertTrue(state.injectTerraformPath)
                id
            }
            val lines = checkNotNull(VfoxLog.logFile()).useLines { all ->
                all.filter { " parent=$parent] op: save settings  succeeded in " in it }.toList()
            }
            assertEquals(lines.toString(), 2, lines.size)
            assertTrue(lines[0], "vfox Deno path=true" in lines[0] && "Terraform" !in lines[0])
            assertTrue(lines[1], "vfox Deno path=false" in lines[1] && "vfox Terraform path=true" in lines[1])
            terraform.isSelected = false
            configurable.reset()
            assertFalse(deno.isSelected)
            assertTrue(terraform.isSelected)
            assertFalse(configurable.isModified)
        } finally {
            configurable.disposeUIResources()
            state.injectDenoPath = previous.first
            state.injectTerraformPath = previous.second
            state.writeLogFile = previous.third
        }
    }

    fun testResetAndApplyPreserveTheChoiceBetweenAnExplicitExecutableAndAutoDetection() {
        val state = VfoxSettings.getInstance().state
        val previous = state.vfoxExecutable
        val configurable = VfoxSettingsConfigurable()
        try {
            state.vfoxExecutable = "/tools/selected/vfox"
            val panel = configurable.createComponent()
            val field = UIUtil.findComponentsOfType(panel, TextFieldWithBrowseButton::class.java).single()
            assertEquals(state.vfoxExecutable, field.text)
            assertFalse(configurable.isModified)

            field.text = ""
            assertTrue(configurable.isModified)
            configurable.reset()
            assertEquals("/tools/selected/vfox", field.text)

            field.text = ""
            configurable.apply()
            assertTrue(state.vfoxExecutable.isNullOrEmpty())
            assertFalse(configurable.isModified)
            field.text = "/tools/other/vfox"
            configurable.reset()
            assertEquals("", field.text)
        } finally {
            configurable.disposeUIResources()
            state.vfoxExecutable = previous
        }
    }
}
