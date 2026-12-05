package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxProjectResolver
import com.dr5hx.vfox.core.VfoxProjectResolver.Requirement
import com.dr5hx.vfox.inject.VfoxManualCandidates
import com.dr5hx.vfox.inject.VfoxSdkCatalog
import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.roots.ui.componentsList.components.ScrollablePanel
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.KeyboardFocusManager
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTree
import javax.swing.ToolTipManager
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

internal data class VfoxScopeAction(val label: String, val operation: VfoxOperation.Select, val enabled: Boolean)

internal val VfoxScope.icon: Icon get() = when (this) {
    VfoxScope.GLOBAL -> AllIcons.General.Web
    VfoxScope.PROJECT -> AllIcons.Toolwindows.ToolWindowProject
}

private enum class ActiveScopes(val icon: Icon, val labelKey: String) {
    GLOBAL(VfoxScope.GLOBAL.icon, "toolwindow.detail.active"),
    PROJECT(VfoxScope.PROJECT.icon, "toolwindow.detail.projectActive"),
    BOTH(IconLoader.getIcon("/icons/globalAndProject.svg", VfoxSdkBrowser::class.java), "toolwindow.detail.bothActive");

    val label: String get() = VfoxBundle.message(labelKey)
}

/** Installed SDK families and versions with their scope selections and IDE integration. */
internal class VfoxSdkBrowser(
    private val onShowManualCandidates: ((VfoxSdkVersion) -> Unit)? = null,
    private val onSelect: ((VfoxOperation.Select) -> Unit)? = null,
) {
    private class Family(val sdk: String, val preview: VfoxSdkVersion?) {
        override fun toString(): String = VfoxSdkCatalog.titleFor(sdk)
    }

    private val root = DefaultMutableTreeNode()
    private val model = DefaultTreeModel(root)
    private var requirements = emptyMap<String, Requirement>()
    private var localProject = emptyMap<String, String>()
    private var globalSelections = emptyMap<String, Requirement>()
    private var hasProject = false
    private var actionsEnabled = true
    private val scopeLinks = mutableMapOf<VfoxOperation.Select, ActionLink>()
    private var manualCandidatesLink: ActionLink? = null
    private val inspector = ScrollablePanel(VerticalLayout(JBUI.scale(8))).apply {
        border = JBUI.Borders.empty(12, 16)
    }
    val tree: Tree = object : Tree(model) {
        override fun getScrollableTracksViewportWidth(): Boolean = true

        override fun getToolTipText(event: MouseEvent): String? {
            val path = rowAt(event.x, event.y) ?: return null
            val item = (path.lastPathComponent as DefaultMutableTreeNode).userObject
            val version = when (item) {
                is VfoxSdkVersion -> item
                is Family -> item.preview.takeUnless { isExpanded(path) }
                else -> null
            } ?: return null
            val home = (item as? VfoxSdkVersion)?.home
            if (isCompactList(width)) {
                val lines = listOfNotNull(
                    listOf(VfoxSdkCatalog.titleFor(version.sdk), version.version, version.vendor, version.note)
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    activeScopes(version)?.label,
                    VfoxBundle.message("toolwindow.detail.requested").takeIf { matchesProjectDeclaration(version) },
                    VfoxBundle.message("browser.globalDeclaration").takeIf { matchesGlobalDeclaration(version) },
                    home,
                )
                return lines.joinToString("<br>", "<html>", "</html>", transform = StringUtil::escapeXmlEntities)
            }
            val scope = activeScopes(version)?.label ?: return home
            return if (home == null) scope else "<html>${StringUtil.escapeXmlEntities(scope)}<br>${StringUtil.escapeXmlEntities(home)}</html>"
        }
    }.apply {
        isRootVisible = false
        showsRootHandles = true
        selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        rowHeight = maxOf(JBUI.scale(28), getFontMetrics(font).height + JBUI.scale(8))
        border = JBUI.Borders.empty(4, 8)
        accessibleContext.accessibleName = VfoxBundle.message("toolwindow.installed")
        cellRenderer = VersionRenderer()
    }
    val preferredFocus: JComponent get() = tree

    private val detailPane = JBScrollPane(inspector).apply {
        border = JBUI.Borders.empty()
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
    }
    val component: OnePixelSplitter = object : OnePixelSplitter(true, STACKED_SPLIT_KEY, 0.52f) {
        override fun doLayout() {
            val wide = width >= JBUI.scale(680)
            if (orientation == wide) {
                val key = if (wide) SIDE_BY_SIDE_SPLIT_KEY else STACKED_SPLIT_KEY
                val saved = PropertiesComponent.getInstance().getFloat(key, if (wide) 0.43f else 0.52f)
                splitterProportionKey = key
                orientation = !wide
                proportion = saved
            }
            super.doLayout()
        }
    }.apply {
        firstComponent = JBScrollPane(tree).apply {
            border = JBUI.Borders.empty()
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        }
        secondComponent = detailPane
        minimumSize = JBUI.emptySize()
    }

    init {
        detailPane.isVisible = false
        ToolTipManager.sharedInstance().registerComponent(tree)
        TreeSpeedSearch.installOn(tree, true) { path ->
            when (val item = (path.lastPathComponent as DefaultMutableTreeNode).userObject) {
                // The vendor is searchable too, so `temurin` finds a JDK the tree labels that way.
                is VfoxSdkVersion -> "${item.sdk} ${VfoxSdkCatalog.titleFor(item.sdk)} ${item.version} ${item.vendor}"
                is Family -> "${item.sdk} $item"
                else -> ""
            }
        }
        tree.addTreeSelectionListener { showDetails() }
    }

    private fun rowAt(x: Int, y: Int): TreePath? {
        if (!tree.contains(x, y)) return null
        val path = tree.getClosestPathForLocation(x, y) ?: return null
        val bounds = tree.getPathBounds(path) ?: return null
        return path.takeIf { y in bounds.y until bounds.y + bounds.height }
    }

    fun selectContextRow(x: Int, y: Int): Boolean {
        val path = rowAt(x, y)
        tree.selectionPath = path
        return path != null
    }

    val selectedVersion: VfoxSdkVersion? get() = selectedItem() as? VfoxSdkVersion
    val selectedSdk: String? get() = selectedVersion?.sdk ?: (selectedItem() as? Family)?.sdk

    fun setActionsEnabled(enabled: Boolean) {
        actionsEnabled = enabled
        manualCandidatesLink?.isEnabled = enabled
        selectedVersion?.let { version ->
            for (action in scopeActions(version)) scopeLinks[action.operation]?.let { configureLink(it, action) }
        }
    }

    fun scopeActions(version: VfoxSdkVersion): List<VfoxScopeAction> {
        val local = localProject[version.sdk]?.takeIf { declared ->
            declared == version.version || (requirements[version.sdk]?.version == declared && isRequested(version))
        }
        val global = globalSelections[version.sdk]?.takeIf { it.effectiveVersion == version.version }?.version
        fun action(scope: VfoxScope, declared: String?, key: String) = VfoxScopeAction(
            VfoxBundle.message(key),
            VfoxOperation.Select(version.sdk, version.version, scope, declared == null, declared ?: version.version),
            actionsEnabled && (scope == VfoxScope.GLOBAL || hasProject),
        )
        return buildList {
            val exactProject = local == version.version
            val exactGlobal = global == version.version
            add(action(VfoxScope.PROJECT, local?.takeIf { exactProject }, if (exactProject) "manage.clearProject" else "manage.setProject"))
            add(action(VfoxScope.GLOBAL, global?.takeIf { exactGlobal }, if (exactGlobal) "manage.clearGlobal" else "manage.setGlobal"))
            // A declaration such as “3.9” can be pinned to this release or cleared as written.
            if (local != null && !exactProject) add(action(VfoxScope.PROJECT, local, "manage.clearDeclaration"))
            if (global != null && !exactGlobal) add(action(VfoxScope.GLOBAL, global, "manage.clearGlobalDeclaration"))
        }
    }

    private fun selectedItem(): Any? = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject

    /** Refreshing preserves expanded families and the selected installation, even if its flags changed. */
    fun update(
        versions: List<VfoxSdkVersion>, requested: List<Requirement>,
        direct: List<Requirement> = emptyList(), projectAvailable: Boolean = false,
        globalDeclarations: List<Requirement> = versions.filter { it.active }.map { Requirement(it.sdk, it.version) },
    ) {
        val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        val focusedAction = scopeLinks.entries.firstOrNull { it.value === focusOwner }?.key
        val familyVersions = versions.groupBy { it.sdk }
        globalSelections = globalDeclarations.associate { declaration ->
            val available = familyVersions[declaration.sdk].orEmpty().map { it.version }
            declaration.sdk to declaration.copy(resolved = VfoxProjectResolver.matchInstalled(declaration.version, available))
        }
        localProject = direct.associate { it.sdk to it.version }
        hasProject = projectAvailable
        val selected = selectedItem()
        val firstLoad = root.childCount == 0
        val expanded = root.children().asSequence().filterIsInstance<DefaultMutableTreeNode>()
            .filter { tree.isExpanded(TreePath(it.path)) }.map { (it.userObject as Family).sdk }.toSet()
        requirements = requested.associateBy { it.sdk }
        root.removeAllChildren()
        var selection: TreePath? = null
        val reopen = mutableListOf<TreePath>()
        val initial = versions.firstOrNull(::isRequested) ?: versions.firstOrNull(::isGloballySelected) ?: versions.firstOrNull()
        var initialPath: TreePath? = null
        for ((sdk, releases) in familyVersions) {
            val preview = releases.firstOrNull(::isRequested) ?: releases.firstOrNull(::isGloballySelected) ?: releases.singleOrNull()
            val family = DefaultMutableTreeNode(Family(sdk, preview))
            root.add(family)
            val familyPath = TreePath(family.path)
            if (sdk in expanded) reopen += familyPath
            if (selected is Family && selected.sdk == sdk) selection = familyPath
            for (version in releases) {
                val node = DefaultMutableTreeNode(version, false)
                family.add(node)
                if (version === initial) initialPath = TreePath(node.path)
                if (selected is VfoxSdkVersion && selected.sdk == sdk && selected.version == version.version) {
                    selection = TreePath(node.path)
                }
            }
        }
        model.reload()
        tree.expandPath(TreePath(root.path))
        reopen.forEach(tree::expandPath)
        val next = selection ?: if (firstLoad || selected != null) initialPath else null
        if (next != null) {
            tree.selectionPath = next
            tree.scrollPathToVisible(next)
        } else {
            showDetails()
        }
        if (focusedAction != null) {
            val nextLink = scopeLinks[focusedAction] ?: scopeLinks.entries.firstOrNull { it.key.scope == focusedAction.scope }?.value
            nextLink?.requestFocusInWindow()
        }
    }

    private fun isGloballySelected(version: VfoxSdkVersion): Boolean = globalSelections[version.sdk]?.effectiveVersion == version.version

    private fun isRequested(version: VfoxSdkVersion): Boolean = requirements[version.sdk]?.effectiveVersion == version.version

    private fun matchesGlobalDeclaration(version: VfoxSdkVersion): Boolean =
        isGloballySelected(version) && globalSelections[version.sdk]?.version != version.version

    private fun matchesProjectDeclaration(version: VfoxSdkVersion): Boolean =
        isRequested(version) && localProject[version.sdk] != version.version

    private fun isCompactList(width: Int): Boolean = width in 1 until JBUI.scale(380)

    private fun activeScopes(version: VfoxSdkVersion): ActiveScopes? {
        val global = globalSelections[version.sdk]?.version == version.version
        val project = localProject[version.sdk] == version.version
        return when {
            global && project -> ActiveScopes.BOTH
            global -> ActiveScopes.GLOBAL
            project -> ActiveScopes.PROJECT
            else -> null
        }
    }

    private inner class VersionRenderer : ColoredTreeCellRenderer() {
        init {
            isIconOnTheRight = true
            iconTextGap = JBUI.scale(8)
        }

        // A screen reader announces the scope itself. The platform icon name describes only its shape.
        override fun getIconToolTipText(): String? = null

        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            val node = value as? DefaultMutableTreeNode
            val secondary = if (selected) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes.GRAY_ATTRIBUTES
            val version = when (val item = node?.userObject) {
                is Family -> {
                    append(item.toString(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    val preview = item.preview.takeUnless { expanded }
                    if (preview == null) append("   " + VfoxBundle.message("toolwindow.versionCount", node.childCount), secondary)
                    else append("   ${preview.version}", secondary)
                    preview
                }
                is VfoxSdkVersion -> {
                    append(item.version, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    // Who built it, then the support label vfox prints for it: a JDK has to say
                    // which of the twenty-odd builds of one Java version this is.
                    if (item.vendor.isNotEmpty()) append("   ${item.vendor}", secondary)
                    if (item.note.isNotEmpty()) append("   ${item.note}", secondary)
                    item
                }
                else -> null
            }
            val active = version?.let(::activeScopes)
            icon = active?.icon
            val compact = isCompactList(tree.width)
            val globalMatch = version != null && matchesGlobalDeclaration(version)
            val projectMatch = version != null && matchesProjectDeclaration(version)
            setAccessibleStatusText(listOfNotNull(
                active?.label,
                VfoxBundle.message("browser.globalDeclaration").takeIf { compact && globalMatch },
                VfoxBundle.message("toolwindow.detail.requested").takeIf { compact && projectMatch },
            ).joinToString(" · ").ifEmpty { null })
            if (compact && (globalMatch || projectMatch)) {
                val key = when {
                    globalMatch && projectMatch -> "browser.badge.both"
                    globalMatch -> "browser.global"
                    else -> "browser.badge.project"
                }
                append("   " + VfoxBundle.message(key), secondary)
            } else {
                if (globalMatch) append("   " + VfoxBundle.message("browser.globalDeclaration"), secondary)
                if (projectMatch) append("   " + VfoxBundle.message("toolwindow.detail.requested"), secondary)
            }
        }
    }

    private fun showDetails() {
        scopeLinks.clear()
        manualCandidatesLink = null
        inspector.removeAll()
        val node = tree.lastSelectedPathComponent as? DefaultMutableTreeNode
        detailPane.isVisible = node != null
        when (val item = node?.userObject) {
            is Family -> showFamily(item, node)
            is VfoxSdkVersion -> showVersion(item)
        }
        inspector.revalidate()
        inspector.repaint()
        detailPane.viewport.viewPosition = java.awt.Point()
    }

    private fun addTitle(title: String) {
        inspector.add(selectableText(title, title).apply { font = JBFont.h3(); isFocusable = false })
    }

    private fun showFamily(family: Family, node: DefaultMutableTreeNode) {
        addTitle(family.toString())
        val children = node.children().asSequence().filterIsInstance<DefaultMutableTreeNode>()
            .associateBy { (it.userObject as VfoxSdkVersion).version }
        val local = localProject[family.sdk]
        val requested = requirements[family.sdk]
        val project = if (local == null || requested?.version == local) requested else Requirement(family.sdk, local)
        val scopes = JPanel(GridBagLayout()).apply { isOpaque = false }
        var row = 0
        fun selection(scope: VfoxScope, label: String, declaration: Requirement?, inherited: Boolean = false, fromGlobal: Boolean = false, unavailable: Boolean = false) {
            val target = children[declaration?.effectiveVersion]
            val values = JPanel(VerticalLayout(JBUI.scale(2))).apply { isOpaque = false }
            val heading = JBLabel(label).apply {
                icon = scope.icon
                iconTextGap = JBUI.scale(6)
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            }
            val note = when {
                unavailable -> VfoxBundle.message("browser.unavailable")
                declaration == null -> VfoxBundle.message("browser.unselected")
                fromGlobal && target != null && declaration.version == declaration.effectiveVersion -> VfoxBundle.message("browser.fromGlobal")
                fromGlobal -> VfoxBundle.message("browser.globalValue", declaration.version)
                inherited && target != null && declaration.version == declaration.effectiveVersion -> VfoxBundle.message("browser.inheritedExact")
                inherited -> VfoxBundle.message("browser.inherited", declaration.version)
                target == null || declaration.version != declaration.effectiveVersion -> VfoxBundle.message("browser.declared", declaration.version)
                else -> null
            }
            if (note != null) values.add(selectableText(note, "$label — $note").apply { isFocusable = false; wrapStyleWord = true })
            if (!unavailable && declaration != null) {
                if (target == null) {
                    val missing = VfoxBundle.message("browser.notInstalled")
                    values.add(selectableText(missing, "$label — $missing").apply { isFocusable = false })
                } else {
                    val version = (target.userObject as VfoxSdkVersion).version
                    val link = ActionLink(version) {
                        val path = TreePath(target.path)
                        tree.selectionPath = path
                        tree.scrollPathToVisible(path)
                        tree.requestFocusInWindow()
                    }.apply {
                        accessibleContext.accessibleName = VfoxBundle.message("browser.showVersion", label, family, version)
                        toolTipText = accessibleContext.accessibleName
                    }
                    heading.labelFor = link
                    values.add(link)
                }
            }
            val constraints = GridBagConstraints().apply {
                gridx = 0
                gridy = row++
                anchor = GridBagConstraints.FIRST_LINE_START
                insets = JBUI.insets(if (gridy == 0) 0 else 8, 0, 0, 12)
            }
            scopes.add(heading, constraints)
            constraints.gridx = 1
            constraints.weightx = 1.0
            constraints.fill = GridBagConstraints.HORIZONTAL
            constraints.insets.right = 0
            scopes.add(values, constraints)
        }
        val global = globalSelections[family.sdk]
        selection(VfoxScope.PROJECT, VfoxBundle.message("browser.project"), project ?: global, inherited = local == null,
            fromGlobal = project == null && global != null, unavailable = !hasProject)
        selection(VfoxScope.GLOBAL, VfoxBundle.message("browser.global"), global)
        inspector.add(scopes)
    }

    private fun showVersion(version: VfoxSdkVersion) {
        val title = "${VfoxSdkCatalog.titleFor(version.sdk)} · ${version.version}"
        val support = VfoxSdkCatalog.shortLabel(VfoxSdkCatalog.supportFor(version.sdk))
        val details = listOf(version.vendor, version.note, support).filter { it.isNotBlank() }.joinToString(" · ")
        inspector.add(JPanel(VerticalLayout(JBUI.scale(2))).apply {
            isOpaque = false
            add(selectableText(title, title).apply { font = JBFont.h3(); isFocusable = false })
            add(selectableText(details, details).apply {
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
                wrapStyleWord = true
                isFocusable = false
            })
        })
        onSelect?.let { select -> inspector.add(versionScopes(version, select)) }
        val homeLabel = if (version.scope == VfoxScope.PROJECT) "toolwindow.path.project" else "toolwindow.path.install"
        version.home?.let { addPath(VfoxBundle.message(homeLabel), it) }
        version.storageHome?.takeIf { it != version.home }?.let { addPath(VfoxBundle.message("toolwindow.path.install"), it) }
        if (VfoxManualCandidates.isOffered(version.sdk)) onShowManualCandidates?.let { show ->
            val link = ActionLink(VfoxBundle.message("candidate.view")) {
                if (actionsEnabled && selectedVersion == version) show(version)
            }.apply { isEnabled = actionsEnabled }
            manualCandidatesLink = link
            inspector.add(link)
        }
    }

    private fun versionScopes(version: VfoxSdkVersion, select: (VfoxOperation.Select) -> Unit): JPanel {
        val choices = scopeActions(version).groupBy { it.operation.scope }
        return JPanel(GridBagLayout()).apply {
            isOpaque = false
            for ((index, scope) in listOf(VfoxScope.PROJECT, VfoxScope.GLOBAL).withIndex()) {
                val name = VfoxBundle.message(if (scope == VfoxScope.PROJECT) "browser.project" else "browser.global")
                val status = scopeSummary(version, scope)
                val actions = choices[scope].orEmpty()
                val heading = JBLabel(name, scope.icon, JBLabel.LEADING).apply { iconTextGap = JBUI.scale(4) }
                val content = JPanel(VerticalLayout(JBUI.scale(3))).apply {
                    isOpaque = false
                    add(selectableText(status, "$name — $status").apply { isFocusable = false; wrapStyleWord = true })
                    add(JPanel(HorizontalLayout(JBUI.scale(8))).apply {
                        isOpaque = false
                        for (action in actions) {
                            val key = when {
                                !action.operation.activate -> "browser.scope.clear"
                                actions.size > 1 -> "browser.scope.pin"
                                else -> "browser.scope.use"
                            }
                            val link = ActionLink(VfoxBundle.message(key)) {
                                if (selectedVersion == version && scopeActions(version).any { it.operation == action.operation && it.enabled }) {
                                    select(action.operation)
                                }
                            }.apply { accessibleContext.accessibleName = action.label }
                            configureLink(link, action)
                            scopeLinks[action.operation] = link
                            add(link)
                        }
                    })
                }
                val position = GridBagConstraints().apply {
                    gridx = 0
                    gridy = index
                    anchor = GridBagConstraints.FIRST_LINE_START
                    insets = JBUI.insets(if (index == 0) 0 else 8, 0, 0, 10)
                }
                add(heading, position)
                position.gridx = 1
                position.weightx = 1.0
                position.fill = GridBagConstraints.HORIZONTAL
                position.insets.right = 0
                add(content, position)
            }
        }
    }

    private fun scopeSummary(version: VfoxSdkVersion, scope: VfoxScope): String {
        val global = globalSelections[version.sdk]
        if (scope == VfoxScope.PROJECT && !hasProject) return VfoxBundle.message("browser.unavailable")
        val declared = if (scope == VfoxScope.PROJECT) localProject[version.sdk] else global?.version
        if (declared == version.version) return VfoxBundle.message("browser.scope.active")
        if (declared != null) return VfoxBundle.message("browser.declared", declared)
        if (scope == VfoxScope.PROJECT) {
            requirements[version.sdk]?.let { return VfoxBundle.message("browser.inherited", it.version) }
            global?.let { return VfoxBundle.message("browser.scope.usesGlobal", it.version) }
        }
        return VfoxBundle.message("browser.unselected")
    }

    private fun configureLink(link: ActionLink, action: VfoxScopeAction) {
        link.isEnabled = action.enabled
        link.toolTipText = when {
            action.operation.scope == VfoxScope.PROJECT && !hasProject -> VfoxBundle.message("manage.projectUnavailable")
            !actionsEnabled -> VfoxBundle.message("browser.busy")
            else -> action.label
        }
        link.accessibleContext.accessibleDescription = link.toolTipText
    }

    private fun addPath(label: String, value: String) {
        val path = selectableText(value, label)
        inspector.add(JPanel(BorderLayout(0, JBUI.scale(2))).apply {
            isOpaque = false
            add(JBLabel(label).apply { labelFor = path; foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }, BorderLayout.NORTH)
            add(path, BorderLayout.CENTER)
        })
    }

    private companion object {
        const val STACKED_SPLIT_KEY = "vfox.sdkBrowser.split"
        const val SIDE_BY_SIDE_SPLIT_KEY = "vfox.sdkBrowser.split.wide"
    }
}

/** Paths and diagnostic messages can be read at dock width and copied with the normal text shortcuts. */
internal fun selectableText(value: String, name: String) = JBTextArea(value).apply {
    isEditable = false
    isOpaque = false
    lineWrap = true
    border = JBUI.Borders.empty()
    font = JBFont.label()
    accessibleContext.accessibleName = name
    caretPosition = 0
}
