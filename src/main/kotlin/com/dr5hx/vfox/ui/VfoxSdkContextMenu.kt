package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.buildtools.VfoxMavenWrapper
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.inject.VfoxManualCandidates
import com.dr5hx.vfox.inject.VfoxSdkCatalog
import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.PopupHandler
import java.awt.Component
import java.awt.datatransfer.StringSelection
import javax.swing.Icon

/** Both input methods open the same native menu for the row that invoked it. */
internal class VfoxSdkContextMenu(
    private val browser: VfoxSdkBrowser,
    private val busy: () -> Boolean,
    private val select: (VfoxOperation.Select) -> Unit,
    private val install: (String) -> Unit,
    private val uninstall: (String, String) -> Unit,
    private val updatePlugin: (String) -> Unit,
    private val hasMavenWrapper: () -> Boolean = { false },
    private val updateMavenWrapper: (String) -> Unit = {},
    private val showManualCandidates: ((VfoxSdkVersion) -> Unit)? = null,
) {
    fun installOnTree(parent: Disposable) {
        val tree = browser.tree
        tree.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                if (browser.selectContextRow(x, y)) show(x, y)
            }
        })
        DumbAwareAction.create(message("context.actions")) {
            val path = tree.selectionPath ?: return@create
            tree.scrollPathToVisible(path)
            val bounds = tree.getPathBounds(path) ?: return@create
            show(bounds.x, bounds.y + bounds.height)
        }.registerCustomShortcutSet(CustomShortcutSet.fromString("shift F10", "CONTEXT_MENU"), tree, parent)
    }

    private fun show(x: Int, y: Int) {
        val group = actionsForSelection() ?: return
        val popup = ActionManager.getInstance().createActionPopupMenu(ActionPlaces.TOOLWINDOW_POPUP, group)
        popup.setTargetComponent(browser.tree)
        popup.component.show(browser.tree, x, y)
    }

    fun actionsForSelection(): DefaultActionGroup? {
        browser.selectedVersion?.let { return versionActions(it) }
        val sdk = browser.selectedSdk ?: return null
        val tree = browser.tree
        val expanded = tree.isExpanded(tree.selectionPath)
        fun sameFamily() = browser.selectedSdk == sdk && browser.selectedVersion == null
        return DefaultActionGroup().apply {
            add(action(message("context.install", VfoxSdkCatalog.titleFor(sdk)), { !busy() && sameFamily() }) { install(sdk) })
            // The plugin behind this SDK can be refreshed in place, the way a version is replaced.
            add(action(message("context.updatePlugin"), { !busy() && sameFamily() }) { updatePlugin(sdk) })
            add(action(message(if (expanded) "context.collapse" else "context.expand"), {
                sameFamily() && tree.isExpanded(tree.selectionPath) == expanded
            }) {
                if (expanded) tree.collapsePath(tree.selectionPath) else tree.expandPath(tree.selectionPath)
            })
        }
    }

    private fun versionActions(target: VfoxSdkVersion): DefaultActionGroup {
        fun current() = browser.selectedVersion?.takeIf { it.sdk == target.sdk && it.version == target.version }
        return DefaultActionGroup().apply {
            for (choice in browser.scopeActions(target)) {
                val description = if (!busy() && !choice.enabled && choice.operation.scope == VfoxScope.PROJECT) {
                    message("manage.projectUnavailable")
                } else null
                add(action(choice.label, {
                    val row = current()
                    !busy() && row != null && browser.scopeActions(row).any { it.enabled && it.operation == choice.operation }
                }, description, choice.operation.scope.icon) { select(choice.operation) })
            }
            if (target.sdk == "maven" && VfoxMavenWrapper.isReleaseVersion(target.version) && hasMavenWrapper()) {
                add(action(message("context.mavenWrapper", target.version), {
                    !busy() && current() != null && hasMavenWrapper()
                }) { updateMavenWrapper(target.version) })
            }
            if (VfoxManualCandidates.isOffered(target.sdk)) showManualCandidates?.let { show ->
                add(action(message("candidate.view"), { !busy() && current() == target }) { show(target) })
            }
            addSeparator()
            val installPath = installationPath(target)
            val projectPath = target.home?.takeIf { target.scope == VfoxScope.PROJECT }
            if (installPath != null) add(copyAction(message("context.copyInstall"), installPath) {
                current()?.let(::installationPath) == installPath
            })
            if (projectPath != null && projectPath != installPath) add(copyAction(message("context.copyProject"), projectPath) {
                current()?.takeIf { it.scope == VfoxScope.PROJECT }?.home == projectPath
            })
            if (installPath != null || projectPath != null) addSeparator()
            add(action(message("context.uninstall", target.version), { !busy() && current() != null }) {
                uninstall(target.sdk, target.version)
            })
        }
    }

    private fun installationPath(version: VfoxSdkVersion): String? =
        if (version.scope == VfoxScope.PROJECT) version.storageHome else version.home

    private fun copyAction(title: String, path: String, enabled: () -> Boolean) = action(title, enabled) {
        CopyPasteManager.getInstance().setContents(StringSelection(path))
    }

    private fun action(title: String, enabled: () -> Boolean, description: String? = null, icon: Icon? = null, perform: () -> Unit) =
        object : DumbAwareAction(title, description, icon) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) { e.presentation.isEnabled = enabled() }
            override fun actionPerformed(e: AnActionEvent) { if (enabled()) perform() }
        }
}
