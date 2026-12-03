package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxSdkRelease
import com.intellij.icons.AllIcons
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.icons.IconWrapperWithToolTip
import javax.swing.Icon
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

    fun testARowIconIsSetPerPaintAndReachesTheAccessibleNameThroughItsTooltip() {
        val marked = "21-oracle"
        val renderer = catalogRenderer<VfoxSdkRelease>(icon = { release ->
            if (release.version == marked) IconWrapperWithToolTip(AllIcons.General.GreenCheckmark) { "Installed plugin" } else null
        }) { it.version to it.note }
        val list = JList<VfoxSdkRelease>()
        val painted = renderer.getListCellRendererComponent(list, VfoxSdkRelease(marked, "LTS"), 0, false, false)
        assertEquals(marked + " LTS, Installed plugin", painted.accessibleContext.accessibleName)
        // Cells are reused, so the next row must not inherit the previous row's mark.
        val plain = renderer.getListCellRendererComponent(list, VfoxSdkRelease("22-oracle"), 1, false, true) as SimpleColoredComponent
        assertNull(plain.icon)
        assertEquals("22-oracle", plain.accessibleContext.accessibleName)
    }

    fun testThePluginListKeepsManagersTheRegistryDoesNotCarry() {
        // One row per plugin, with every installed manager present even when the catalog left it out,
        // and installed managers listed ahead of the catalog.
        assertEquals(listOf("bun", "java", "dart", "nodejs"), pluginEntries(listOf("nodejs", "dart", "nodejs"), listOf("java", "bun")))
        assertEquals(listOf("java"), pluginEntries(emptyList(), listOf("java")))
        assertEquals(listOf("dart"), pluginEntries(listOf("dart"), emptyList()))
        // A manager the catalog also carries keeps its one row, in the installed group.
        assertEquals(listOf("java", "dart"), pluginEntries(listOf("java", "dart"), listOf("java")))
    }

    fun testAnInstalledRowNamesItsOwnReleaseAndTheRegistrysOnlyWhenThatIsNewer() {
        // Installed and current: only the local release.
        assertEquals(message("manage.dialog.installedVersion", "0.6.6"),
            pluginRowSummary(installed = true, known = true, local = "0.6.6", catalog = "0.6.6"))
        // Installed and behind: both releases.
        assertEquals(message("manage.dialog.installedUpdate", "0.6.6", "0.6.7"),
            pluginRowSummary(installed = true, known = true, local = "0.6.6", catalog = "0.6.7"))
        // A registry older than the local install is not an update, and an unknown local version says so.
        assertEquals(message("manage.dialog.installedVersion", "0.6.7"),
            pluginRowSummary(installed = true, known = true, local = "0.6.7", catalog = "0.6.6"))
        assertEquals(message("manage.dialog.versionUnavailable"),
            pluginRowSummary(installed = true, known = true, local = null, catalog = "0.6.6"))
        // A catalog row names what installing it would fetch, and says so when the registry cannot be read.
        assertEquals(message("manage.dialog.registryVersion", "0.6.7"),
            pluginRowSummary(installed = false, known = true, local = null, catalog = "0.6.7"))
        assertEquals(message("manage.dialog.registryUnavailable"),
            pluginRowSummary(installed = false, known = true, local = null, catalog = null))
        // Until the lookup answers, both kinds of row say they are still checking.
        assertEquals(message("manage.dialog.registryLoading"),
            pluginRowSummary(installed = true, known = false, local = null, catalog = null))
        assertEquals(message("manage.dialog.registryLoading"),
            pluginRowSummary(installed = false, known = false, local = null, catalog = null))
    }

    fun testEveryRowActionIsOfferedOnlyWhereItApplies() {
        val update = pluginRowActions("java", setOf("java"))
        assertEquals(listOf("manage.updatePlugin", "manage.removePlugin"), update.map { it.titleKey })
        assertEquals(listOf(VfoxOperation.UpdatePlugin("java"), VfoxOperation.RemovePlugin("java")), update.map { it.operation })
        val install = pluginRowActions("dart", setOf("java"))
        assertEquals(listOf("manage.dialog.installPlugin"), install.map { it.titleKey })
        assertEquals(listOf(VfoxOperation.AddPlugin("dart")), install.map { it.operation })
        // An installed plugin is never offered its own install, and an absent one is never updated or removed.
        assertEquals(2, update.size)
        assertEquals(1, install.size)
    }
}
