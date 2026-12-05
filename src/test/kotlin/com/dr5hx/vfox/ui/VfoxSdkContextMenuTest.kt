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
    private val wrapperUpdates = mutableListOf<String>()
    private var hasWrapper = false
    private val browser by lazy { VfoxSdkBrowser() }
    private var busy = false
    private val menu by lazy {
        VfoxSdkContextMenu(browser, { busy }, { operations.add(it) }, { installs.add(it) },
            { sdk, version -> operations.add(VfoxOperation.Uninstall(sdk, version)) }, { pluginUpdates.add(it) },
            { hasWrapper }, { wrapperUpdates.add(it) })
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

    fun testManualCandidatesAreOfferedWithoutChangingTheProjectSelection() {
        val dart = VfoxSdkVersion("dart", "3.9.0", "/store/dart")
        val opened = mutableListOf<VfoxSdkVersion>()
        val candidateMenu = VfoxSdkContextMenu(browser, { busy }, { operations.add(it) }, { installs.add(it) },
            { _, _ -> error("not an uninstall") }, { error("not a plugin update") },
            showManualCandidates = { opened.add(it) })
        browser.update(listOf(dart, newer), emptyList(), projectAvailable = true)
        val action = checkNotNull(candidateMenu.actionsForSelection()).childActionsOrStubs
            .single { it.templatePresentation.text == message("candidate.view") }
        assertTrue(enabled(action))
        action.actionPerformed(event(action))
        assertEquals(listOf(dart), opened)
        assertTrue(operations.isEmpty())
        busy = true
        assertFalse(enabled(action))
        busy = false
        selectVersion(newer)
        assertFalse(enabled(action))
        action.actionPerformed(event(action))
        assertEquals(listOf(dart), opened)
        assertFalse(checkNotNull(candidateMenu.actionsForSelection()).childActionsOrStubs.any {
            it.templatePresentation.text == message("candidate.view")
        })
    }

    fun testMavenWrapperIsAnIndependentProjectActionAndCannotUseAStaleSelection() {
        hasWrapper = true
        browser.update(listOf(newer, older), emptyList(), projectAvailable = true)
        selectVersion(newer)
        val label = message("context.mavenWrapper", newer.version)
        val action = menuItems().getValue(label)
        action.actionPerformed(event(action))
        assertEquals(listOf(newer.version), wrapperUpdates)
        assertTrue(operations.isEmpty())
        hasWrapper = false
        assertFalse(enabled(action))
        assertFalse(menuItems().containsKey(label))
        hasWrapper = true
        selectVersion(older)
        assertFalse(enabled(action))
        action.actionPerformed(event(action))
        assertEquals(listOf(newer.version), wrapperUpdates)
        browser.update(listOf(VfoxSdkVersion("gradle", "8.14.1", "/store/gradle")), emptyList(), projectAvailable = true)
        assertFalse(menuItems().containsKey(message("context.mavenWrapper", "8.14.1")))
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
        val root = browser.tree.model.root as DefaultMutableTreeNode
        val node = root.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
            .single { it.userObject == version }
        browser.tree.selectionPath = TreePath(node.path)
    }

    private fun event(action: AnAction) = AnActionEvent.createEvent(action, DataContext.EMPTY_CONTEXT,
        action.templatePresentation.clone(), ActionPlaces.TOOLWINDOW_POPUP, ActionUiKind.POPUP, null)

    private fun enabled(action: AnAction): Boolean = event(action).let { action.update(it); it.presentation.isEnabled }
}
