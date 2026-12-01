package com.dr5hx.vfox.ui

import com.dr5hx.vfox.core.VfoxSdkRelease
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import javax.swing.JList

class VfoxCatalogRendererTest : BasePlatformTestCase() {
    fun testFirstPaintAndReusedRowExposeTheVisibleVersionAndSupportNote() {
        val renderer = catalogRenderer<VfoxSdkRelease> { it.version to it.note }
        val list = JList<VfoxSdkRelease>()
        val first = renderer.getListCellRendererComponent(list, VfoxSdkRelease("21-oracle", "LTS"), 0, false, false)
        assertEquals("21-oracle LTS", first.accessibleContext.accessibleName)
        val second = renderer.getListCellRendererComponent(list, VfoxSdkRelease("22-oracle"), 1, true, true)
        assertEquals("22-oracle", second.accessibleContext.accessibleName)
    }
}
