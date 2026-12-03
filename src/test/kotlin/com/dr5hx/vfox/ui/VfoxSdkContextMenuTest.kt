package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxProjectResolver.Requirement
import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.Separator
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

class VfoxSdkContextMenuTest : BasePlatformTestCase() {
    private val older = VfoxSdkVersion("maven", "3.9.8", "/store/3.9.8", active = true)
    private val newer = VfoxSdkVersion("maven", "3.9.9", "/store/3.9.9")
    private val operations = mutableListOf<VfoxOperation>()
    private val installs = mutableListOf<String>()
    private val pluginUpdates = mutableListOf<String>()
    private val browser by lazy { VfoxSdkBrowser() }
    private var busy = false
    private val menu by lazy {
        VfoxSdkContextMenu(browser, { busy }, { operations.add(it) }, { installs.add(it) },
            { sdk, version -> operations.add(VfoxOperation.Uninstall(sdk, version)) }, { pluginUpdates.add(it) })
    }

    fun testVersionMenuOnlyActsOnTheRequestedVersionAndScope() {
        val direct = listOf(Requirement("maven", newer.version))
        browser.update(listOf(older, newer), direct, direct, true)
        val items = menuItems()
        assertEquals(listOf(message("manage.clearProject"), message("manage.setGlobal"), message("context.copyInstall"),
            message("context.uninstall", newer.version)), items.keys.toList())
        for (label in listOf(message("manage.clearProject"), message("manage.setGlobal"), message("context.uninstall", newer.version))) {
            val action = items.getValue(label)
            action.actionPerformed(event(action))
        }
        assertEquals(listOf(VfoxOperation.Select("maven", newer.version, VfoxScope.PROJECT, false),
            VfoxOperation.Select("maven", newer.version, VfoxScope.GLOBAL, true), VfoxOperation.Uninstall("maven", newer.version)), operations)

        selectVersion(older)
        val global = menuItems()
        assertEquals(message("manage.setProject"), global.keys.first())
        val clear = global.getValue(message("manage.clearGlobal"))
        clear.actionPerformed(event(clear))
        assertEquals(VfoxOperation.Select("maven", older.version, VfoxScope.GLOBAL, false), operations.last())
    }

    fun testMenuOpenedBeforeSelectionOrScopeChangesCannotActOnStaleState() {
        val direct = listOf(Requirement("maven", newer.version))
        browser.update(listOf(older, newer), direct, direct, true)
        val items = menuItems()
        val clear = items.getValue(message("manage.clearProject"))
        val remove = items.getValue(message("context.uninstall", newer.version))
        busy = true
        assertFalse(enabled(clear))
        assertTrue(enabled(items.getValue(message("context.copyInstall"))))
        busy = false
        selectVersion(older)
        assertFalse(enabled(remove))
        remove.actionPerformed(event(remove))
        selectVersion(newer)
        browser.update(listOf(older, newer), emptyList(), emptyList(), true)
        assertFalse(enabled(clear))
        clear.actionPerformed(event(clear))
        assertTrue(operations.isEmpty())
    }

    fun testFamilyAndBlankSpaceHaveNoVersionOperations() {
        browser.update(listOf(older, newer), emptyList(), projectAvailable = true)
        val tree = browser.tree
        val family = tree.selectionPath!!.parentPath
        tree.selectionPath = family
        val items = menuItems()
        assertEquals(listOf(message("context.install", "Maven"), message("context.updatePlugin"),
            message("context.collapse")), items.keys.toList())
        items.values.first().let { it.actionPerformed(event(it)) }
        assertEquals(listOf("maven"), installs)
        val refresh = items.getValue(message("context.updatePlugin"))
        refresh.actionPerformed(event(refresh))
        assertEquals(listOf("maven"), pluginUpdates)
        items.values.last().let { it.actionPerformed(event(it)) }
        assertFalse(tree.isExpanded(family))
        assertTrue(menuItems().containsKey(message("context.expand")))
        tree.clearSelection()
        assertNull(menu.actionsForSelection())
    }

    fun testProjectLinkAndInstallationAreLabeledSeparatelyAndUnavailableScopeIsDisabled() {
        val link = newer.copy(home = "/project/.vfox/sdks/maven", scope = VfoxScope.PROJECT, storageHome = newer.home)
        browser.update(listOf(link), emptyList(), projectAvailable = false)
        val items = menuItems()
        assertTrue(items.containsKey(message("context.copyProject")))
        assertTrue(items.containsKey(message("context.copyInstall")))
        assertFalse(enabled(items.getValue(message("manage.setProject"))))
        assertTrue(enabled(items.getValue(message("manage.setGlobal"))))
        browser.update(listOf(newer.copy(home = null)), emptyList())
        assertFalse(menuItems().containsKey(message("context.copyInstall")))
    }

    private fun menuItems() = requireNotNull(menu.actionsForSelection()).childActionsOrStubs
        .filterNot { it is Separator }.associateBy { it.templatePresentation.text }

    private fun selectVersion(version: VfoxSdkVersion) {
        val family = (browser.tree.model.root as DefaultMutableTreeNode).firstChild as DefaultMutableTreeNode
        val node = family.children().asSequence().filterIsInstance<DefaultMutableTreeNode>().single { it.userObject == version }
        browser.tree.selectionPath = TreePath(node.path)
    }

    private fun event(action: AnAction) = AnActionEvent.createEvent(action, DataContext.EMPTY_CONTEXT,
        action.templatePresentation.clone(), ActionPlaces.TOOLWINDOW_POPUP, ActionUiKind.POPUP, null)

    private fun enabled(action: AnAction): Boolean = event(action).let { action.update(it); it.presentation.isEnabled }
}
