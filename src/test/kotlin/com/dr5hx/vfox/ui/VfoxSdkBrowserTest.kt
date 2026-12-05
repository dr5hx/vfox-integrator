package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxProjectResolver.Requirement
import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.ide.util.PropertiesComponent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

class VfoxSdkBrowserTest : BasePlatformTestCase() {
    private val current = VfoxSdkVersion("nodejs", "22", "/store/node22", active = true)
    private val requested = VfoxSdkVersion("nodejs", "18", "/project/.vfox/sdks/nodejs",
        scope = VfoxScope.PROJECT, storageHome = "/store/node18")
    private val java = VfoxSdkVersion("java", "21", "/store/java21")
    private val requirements = listOf(Requirement("nodejs", "18"))

    fun testProjectVersionAndGlobalSelectionAreDistinctAndBothLinkPathsAreReadable() {
        val browser = VfoxSdkBrowser()
        browser.update(listOf(java, current, requested), requirements)
        val tree = browser.preferredFocus as JTree
        val path = tree.selectionPath!!
        assertSame(requested, (path.lastPathComponent as DefaultMutableTreeNode).userObject)
        val family = path.parentPath.lastPathComponent as DefaultMutableTreeNode
        val globalText = rowName(tree, family.getChildAt(0) as DefaultMutableTreeNode)
        val projectText = rowName(tree, family.getChildAt(1) as DefaultMutableTreeNode)
        assertTrue(globalText.contains(message("toolwindow.detail.active")))
        assertFalse(globalText.contains(message("toolwindow.detail.requested")))
        assertTrue(projectText.contains(message("toolwindow.detail.requested")))
        assertFalse(projectText.contains(message("toolwindow.detail.active")))
        val details = browser.component.secondComponent as JScrollPane
        val fields = UIUtil.findComponentsOfType(details, JTextArea::class.java)
        for (value in listOf(requested.home, requested.storageHome)) {
            val field = fields.single { it.text == value }
            assertTrue(field.lineWrap && field.isFocusable && !field.isEditable)
        }
    }

    fun testBothScopesOnOneVersionCanBeClearedIndependently() {
        val commands = mutableListOf<VfoxOperation.Select>()
        val browser = VfoxSdkBrowser { commands.add(it) }
        val local = listOf(Requirement("nodejs", "22"))
        browser.update(listOf(current), local, local, projectAvailable = true)
        val tree = browser.preferredFocus as JTree
        val node = tree.selectionPath!!.lastPathComponent as DefaultMutableTreeNode
        assertTrue(rowName(tree, node).contains(message("toolwindow.detail.bothActive")))
        assertEquals(current.version, row(tree, node).getCharSequence(false).toString())
        val links = UIUtil.findComponentsOfType(browser.component.secondComponent, ActionLink::class.java)
        links.single { it.accessibleContext.accessibleName == message("manage.clearGlobal") }.doClick()
        links.single { it.accessibleContext.accessibleName == message("manage.clearProject") }.doClick()
        assertEquals(listOf(
            VfoxOperation.Select("nodejs", "22", VfoxScope.GLOBAL, false),
            VfoxOperation.Select("nodejs", "22", VfoxScope.PROJECT, false),
        ), commands)
        browser.setActionsEnabled(false)
        assertTrue(links.none { it.isEnabled })
    }

    fun testInheritedProjectDeclarationOffersLocalActivation() {
        val commands = mutableListOf<VfoxOperation.Select>()
        val browser = VfoxSdkBrowser { commands.add(it) }
        browser.update(listOf(requested), requirements, emptyList(), projectAvailable = true)
        val links = UIUtil.findComponentsOfType(browser.component.secondComponent, ActionLink::class.java)
        links.single { it.accessibleContext.accessibleName == message("manage.setProject") }.doClick()
        assertEquals(VfoxOperation.Select("nodejs", "18", VfoxScope.PROJECT, true), commands.single())
        browser.update(listOf(requested), requirements, emptyList(), projectAvailable = false)
        assertFalse(UIUtil.findComponentsOfType(browser.component.secondComponent, ActionLink::class.java)
            .single { it.accessibleContext.accessibleName == message("manage.setProject") }.isEnabled)
    }

    fun testLocalVersionPrefixCanBeClearedWithoutClaimingAnExactActivation() {
        val commands = mutableListOf<VfoxOperation.Select>()
        val browser = VfoxSdkBrowser { commands.add(it) }
        val local = Requirement("nodejs", "18")
        val installed = requested.copy(version = "18.20.8")
        browser.update(listOf(installed), listOf(local.copy(resolved = installed.version)), listOf(local), true)
        val tree = browser.preferredFocus as JTree
        val rendered = row(tree, tree.selectionPath!!.lastPathComponent as DefaultMutableTreeNode)
        val text = rendered.getCharSequence(false).toString()
        assertTrue(text.contains(message("toolwindow.detail.requested")))
        assertFalse(text.contains(message("toolwindow.detail.projectActive")))
        assertNull(rendered.icon)
        UIUtil.findComponentsOfType(browser.component.secondComponent, ActionLink::class.java)
            .single { it.accessibleContext.accessibleName == message("manage.clearDeclaration") }.doClick()
        assertEquals(VfoxOperation.Select("nodejs", "18.20.8", VfoxScope.PROJECT, false, "18"), commands.single())
    }

    fun testDockWidthRearrangesThePanesWithoutChangingSelectionOrStoredProportions() {
        val properties = PropertiesComponent.getInstance()
        val narrowKey = "vfox.sdkBrowser.split"
        val wideKey = "vfox.sdkBrowser.split.wide"
        val saved = listOf(narrowKey, wideKey).associateWith { properties.getValue(it) }
        try {
            properties.setValue(narrowKey, "0.61")
            properties.setValue(wideKey, "0.41")
            val browser = VfoxSdkBrowser()
            browser.update(listOf(current, requested), requirements)
            val split = browser.component
            val initial = browser.tree.selectionPath
            split.setSize(JBUI.scale(350), JBUI.scale(580))
            split.doLayout()
            assertTrue(split.orientation)
            assertTrue(split.firstComponent.y < split.secondComponent.y)
            split.setSize(JBUI.scale(740), JBUI.scale(520))
            split.doLayout()
            assertFalse(split.orientation)
            assertTrue(split.firstComponent.x < split.secondComponent.x)
            assertEquals(0.41f, split.proportion, 0.001f)
            assertEquals(initial, browser.tree.selectionPath)
            split.setSize(JBUI.scale(350), JBUI.scale(580))
            split.doLayout()
            assertTrue(split.orientation)
            assertEquals(0.61f, split.proportion, 0.001f)
            assertSame(requested, browser.selectedVersion)
        } finally {
            saved.forEach { (key, value) -> if (value == null) properties.unsetValue(key) else properties.setValue(key, value) }
        }
    }

    fun testNarrowListCompactsBadgesWithoutHidingTheFullTooltip() {
        val browser = VfoxSdkBrowser()
        val installed = requested.copy(version = "18.20.8")
        val local = Requirement("nodejs", "18", resolved = installed.version)
        browser.update(listOf(installed), listOf(local), listOf(local), true, listOf(local))
        val tree = browser.tree
        tree.setSize(JBUI.scale(350), JBUI.scale(300))
        val path = tree.selectionPath!!
        val rendered = row(tree, path.lastPathComponent as DefaultMutableTreeNode)
        val text = rendered.getCharSequence(false).toString()
        assertTrue(text, text.contains(message("browser.badge.both")))
        assertFalse(text, text.contains(message("browser.globalDeclaration")))
        val bounds = tree.getPathBounds(path)!!
        val tip = tree.getToolTipText(MouseEvent(tree, MouseEvent.MOUSE_MOVED, 0, 0, bounds.x, bounds.y, 0, false))!!
        assertTrue(tip, tip.contains(message("browser.globalDeclaration")) && tip.contains(message("toolwindow.detail.requested")))
        assertTrue(tree.scrollableTracksViewportWidth)
        assertEquals(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER, (browser.component.firstComponent as JScrollPane).horizontalScrollBarPolicy)
    }

    fun testPrefixActionsAreGroupedWithTheMatchingScopeAndUseShortVisibleLabels() {
        val selected = mutableListOf<VfoxOperation.Select>()
        val browser = VfoxSdkBrowser { selected.add(it) }
        val installed = requested.copy(version = "18.20.8")
        val declared = Requirement("nodejs", "18", resolved = installed.version)
        browser.update(listOf(installed), listOf(declared), listOf(declared), true, listOf(declared))
        val links = UIUtil.findComponentsOfType(browser.component.secondComponent, ActionLink::class.java)
        fun link(key: String) = links.single { it.accessibleContext.accessibleName == message(key) }
        val projectPin = link("manage.setProject")
        val projectClear = link("manage.clearDeclaration")
        val globalPin = link("manage.setGlobal")
        val globalClear = link("manage.clearGlobalDeclaration")
        assertEquals(message("browser.scope.pin"), projectPin.text)
        assertEquals(message("browser.scope.clear"), globalClear.text)
        assertSame(projectPin.parent, projectClear.parent)
        assertSame(globalPin.parent, globalClear.parent)
        assertNotSame(projectPin.parent, globalPin.parent)
        projectPin.doClick()
        globalClear.doClick()
        assertEquals(listOf(
            VfoxOperation.Select("nodejs", installed.version, VfoxScope.PROJECT, true),
            VfoxOperation.Select("nodejs", installed.version, VfoxScope.GLOBAL, false, "18"),
        ), selected)
    }

    fun testRefreshRestoresExpansionAndSelectionWhenTheActiveVersionChanges() {
        val browser = VfoxSdkBrowser()
        browser.update(listOf(java, current, requested), requirements)
        val tree = browser.preferredFocus as JTree
        val root = tree.model.root as DefaultMutableTreeNode
        val javaFamily = root.firstChild as DefaultMutableTreeNode
        tree.expandPath(TreePath(javaFamily.path))
        tree.selectionPath = TreePath((javaFamily.firstChild as DefaultMutableTreeNode).path)

        val activeJava = java.copy(active = true)
        browser.update(listOf(current.copy(active = false), requested, activeJava), requirements)
        val selected = tree.selectionPath!!
        assertSame(activeJava, (selected.lastPathComponent as DefaultMutableTreeNode).userObject)
        assertTrue(tree.isExpanded(selected.parentPath))
        assertTrue(tree.isExpanded(TreePath((root.firstChild as DefaultMutableTreeNode).path)))

        tree.selectionPath = selected.parentPath
        assertTrue(browser.component.secondComponent.isVisible)
        browser.update(listOf(current, requested, java), requirements)
        assertEquals("Java", tree.selectionPath!!.lastPathComponent.toString())
    }

    fun testVersionRowShowsTheTagVfoxNamesForTheRelease() {
        val browser = VfoxSdkBrowser()
        val lts = current.copy(version = "20.20.2", note = "LTS")
        val plain = current.copy(version = "21.0.2", note = "")
        browser.update(listOf(lts, plain), emptyList())
        val tree = browser.tree
        val family = (tree.model.root as DefaultMutableTreeNode).firstChild as DefaultMutableTreeNode
        val nodes = (0 until family.childCount).map { family.getChildAt(it) as DefaultMutableTreeNode }
        fun node(version: String) = nodes.single { (it.userObject as VfoxSdkVersion).version == version }
        assertEquals("20.20.2   LTS", row(tree, node("20.20.2")).getCharSequence(false).toString())
        // The tag reaches a screen reader too, which the icon's own name cannot do.
        assertTrue(rowName(tree, node("20.20.2")).contains("LTS"))
        assertEquals("21.0.2", row(tree, node("21.0.2")).getCharSequence(false).toString())
        assertFalse(rowName(tree, node("21.0.2")).contains("LTS"))
    }

    fun testVersionRowNamesTheVendorBeforeTheSupportLabel() {
        val browser = VfoxSdkBrowser()
        val temurin = VfoxSdkVersion("java", "21.0.2+13-tem", "/store/java21", vendor = "Temurin", note = "LTS")
        val open = VfoxSdkVersion("java", "17.0.2+8", "/store/java17", vendor = "OpenJDK")
        val plain = VfoxSdkVersion("nodejs", "22", "/store/node22")
        browser.update(listOf(temurin, open, plain), emptyList())
        val tree = browser.tree
        val root = tree.model.root as DefaultMutableTreeNode
        val nodes = (0 until root.childCount).flatMap { family ->
            val node = root.getChildAt(family) as DefaultMutableTreeNode
            (0 until node.childCount).map { node.getChildAt(it) as DefaultMutableTreeNode }
        }
        fun node(version: String) = nodes.single { (it.userObject as VfoxSdkVersion).version == version }
        assertEquals("21.0.2+13-tem   Temurin   LTS", row(tree, node("21.0.2+13-tem")).getCharSequence(false).toString())
        assertEquals("17.0.2+8   OpenJDK", row(tree, node("17.0.2+8")).getCharSequence(false).toString())
        // An SDK whose releases all come from one place gains nothing.
        assertEquals("22", row(tree, node("22")).getCharSequence(false).toString())
    }

    fun testContextRowUsesFullWidthAndRejectsBlankOrOutsideCoordinates() {
        val browser = VfoxSdkBrowser()
        browser.update(listOf(current, requested), requirements)
        val tree = browser.tree
        tree.setSize(600, 400)
        val row = tree.getRowBounds(1)!!
        val blankX = tree.width - 1
        assertTrue(blankX > row.x + row.width)
        assertTrue(browser.selectContextRow(blankX, row.y + row.height / 2))
        assertSame(current, browser.selectedVersion)
        val family = tree.getRowBounds(0)!!
        assertTrue(browser.selectContextRow(blankX, family.y))
        assertEquals("nodejs", browser.selectedSdk)
        assertNull(browser.selectedVersion)
        val last = tree.getRowBounds(tree.rowCount - 1)!!
        assertFalse(browser.selectContextRow(blankX, last.y + last.height))
        assertNull(browser.selectedSdk)
        assertFalse(browser.selectContextRow(tree.width, row.y))
        assertFalse(browser.selectContextRow(-1, row.y))
    }

    fun testScopeDescriptorsMatchInspectorAndRespectAvailability() {
        val browser = VfoxSdkBrowser { }
        val installed = current.copy(version = "22.1", active = false)
        val prefix = Requirement("nodejs", "22")
        browser.update(listOf(installed), emptyList(), globalDeclarations = listOf(prefix))
        val actions = browser.scopeActions(installed)
        assertEquals(listOf(
            VfoxScopeAction(message("manage.setProject"), VfoxOperation.Select("nodejs", "22.1", VfoxScope.PROJECT, true), false),
            VfoxScopeAction(message("manage.setGlobal"), VfoxOperation.Select("nodejs", "22.1", VfoxScope.GLOBAL, true), true),
            VfoxScopeAction(message("manage.clearGlobalDeclaration"), VfoxOperation.Select("nodejs", "22.1", VfoxScope.GLOBAL, false, "22"), true),
        ), actions)
        val links = UIUtil.findComponentsOfType(browser.component.secondComponent, ActionLink::class.java)
        for (action in actions) {
            assertEquals(action.enabled, links.single { it.accessibleContext.accessibleName == action.label }.isEnabled)
        }
        assertEquals(message("manage.projectUnavailable"), links.single { !it.isEnabled }.toolTipText)
        browser.setActionsEnabled(false)
        assertTrue(browser.scopeActions(installed).none { it.enabled })
    }

    fun testFamilyLinksSelectTheVersionForEachScope() {
        val browser = VfoxSdkBrowser()
        val installed = requested.copy(version = "18.20.8")
        val inherited = Requirement("nodejs", "18", resolved = installed.version)
        browser.update(listOf(current, installed), listOf(inherited), projectAvailable = true)
        val tree = browser.tree
        val family = tree.selectionPath!!.parentPath
        val details = browser.component.secondComponent
        for (version in listOf(current, installed)) {
            tree.selectionPath = family
            tree.collapsePath(family)
            assertTrue(UIUtil.findComponentsOfType(details, JTextArea::class.java)
                .any { it.text == message("browser.inherited", "18") })
            UIUtil.findComponentsOfType(details, ActionLink::class.java).single { it.text == version.version }.doClick()
            assertSame(version, browser.selectedVersion)
            assertTrue(tree.isExpanded(family))
        }
    }

    fun testFamilyIdentifiesTheGlobalFallbackWithoutMarkingItActiveInTheProject() {
        val browser = VfoxSdkBrowser()
        browser.update(listOf(current), emptyList(), projectAvailable = true)
        val version = browser.tree.selectionPath!!
        assertFalse(rowName(browser.tree, version.lastPathComponent as DefaultMutableTreeNode).contains(message("toolwindow.detail.projectActive")))
        browser.tree.selectionPath = version.parentPath
        val detail = browser.component.secondComponent
        assertTrue(UIUtil.findComponentsOfType(detail, JTextArea::class.java).any { it.text == message("browser.fromGlobal") })
        assertEquals(2, UIUtil.findComponentsOfType(detail, ActionLink::class.java).count { it.text == current.version })
    }

    fun testFamilyShowsMissingDeclarationAndEmptyGlobalScope() {
        val browser = VfoxSdkBrowser()
        val missing = listOf(Requirement("java", "17"))
        browser.update(listOf(java), missing, missing, projectAvailable = true)
        browser.tree.selectionPath = browser.tree.selectionPath!!.parentPath
        val details = browser.component.secondComponent
        val text = UIUtil.findComponentsOfType(details, JTextArea::class.java).map { it.text }
        assertTrue(message("browser.declared", "17") in text)
        assertTrue(message("browser.notInstalled") in text)
        assertTrue(message("browser.unselected") in text)
        assertTrue(UIUtil.findComponentsOfType(details, ActionLink::class.java).isEmpty())
        browser.update(listOf(java), emptyList())
        assertTrue(UIUtil.findComponentsOfType(details, JTextArea::class.java).any { it.text == message("browser.unavailable") })
    }

    fun testActiveScopesHaveDistinctTrailingIconsWithLocalizedTooltipsAndAccessibleNames() {
        val browser = VfoxSdkBrowser()
        val tree = browser.tree
        val version = current.copy(active = false, home = "/store/a&b")
        val local = listOf(Requirement(version.sdk, version.version))
        tree.setSize(400, 300)
        fun verify(global: Boolean, project: Boolean, label: String?): Icon? {
            val direct = if (project) local else emptyList()
            browser.update(listOf(version), direct, direct, true, if (global) local else emptyList())
            val family = (tree.model.root as DefaultMutableTreeNode).firstChild as DefaultMutableTreeNode
            val node = family.firstChild as DefaultMutableTreeNode
            val path = TreePath(node.path)
            tree.expandPath(path.parentPath)
            val bounds = tree.getPathBounds(path)!!
            val renderer = row(tree, node)
            val icon = renderer.icon
            assertEquals(version.version, renderer.getCharSequence(false).toString())
            val tip = tree.getToolTipText(MouseEvent(tree, MouseEvent.MOUSE_MOVED,
                0, 0, bounds.x + bounds.width - 1, bounds.y + bounds.height / 2, 0, false))!!
            val name = tree.getAccessibleContext().getAccessibleChild(0).accessibleContext
                .getAccessibleChild(0).accessibleContext.accessibleName
            if (label == null) {
                assertNull(icon)
                assertEquals(version.home, tip)
                assertEquals(version.version, name)
            } else {
                assertNotNull(icon)
                assertTrue(tip, tip.contains(label))
                assertTrue(tip, tip.contains("a&amp;b"))
                assertTrue(name, name.contains(version.version) && name.contains(label))
            }
            tree.collapsePath(path.parentPath)
            assertSame(icon, row(tree, family).icon)
            tree.expandPath(path.parentPath)
            assertNull(row(tree, family).icon)
            return icon
        }
        val global = verify(true, false, message("toolwindow.detail.active"))!!
        val project = verify(false, true, message("toolwindow.detail.projectActive"))!!
        assertNotSame(global, project)
        val both = verify(true, true, message("toolwindow.detail.bothActive"))!!
        for (single in listOf(global, project)) {
            assertNotSame(single, both)
            assertEquals(single.iconWidth, both.iconWidth)
            assertEquals(single.iconHeight, both.iconHeight)
        }
        verify(false, false, null)
    }

    private fun row(tree: JTree, node: DefaultMutableTreeNode): SimpleColoredComponent {
        val path = TreePath(node.path)
        return tree.cellRenderer.getTreeCellRendererComponent(tree, node, false, tree.isExpanded(path),
            node.isLeaf, tree.getRowForPath(path), false) as SimpleColoredComponent
    }

    private fun rowName(tree: JTree, node: DefaultMutableTreeNode): String = row(tree, node).getAccessibleContext().accessibleName
}
