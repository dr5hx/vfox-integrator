package com.dr5hx.vfox.settings

import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil

class VfoxSettingsConfigurableTest : BasePlatformTestCase() {
    fun testProjectSdkSynchronizationIsEnabledByDefault() {
        assertTrue(VfoxSettings.State().applyProjectSdkDefaults)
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
