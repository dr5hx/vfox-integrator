package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.VfoxStartupActivity
import com.dr5hx.vfox.buildtools.VfoxMavenWrapper
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxHomeLocator
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.core.VfoxProjectResolver
import com.dr5hx.vfox.core.VfoxScanListener
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.core.projectScopeAvailable
import com.dr5hx.vfox.inject.InjectResult
import com.dr5hx.vfox.inject.SdkInjectorRegistry
import com.dr5hx.vfox.inject.VfoxCandidates
import com.dr5hx.vfox.inject.VfoxProjectSync
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxScanIssue
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionButtonComponent
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ui.componentsList.components.ScrollablePanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import java.io.File
import javax.swing.Action
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

class VfoxToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = VfoxToolWindowPanel(project)
        val content = ContentFactory.getInstance().createContent(panel.component, null, false)
        content.setPreferredFocusedComponent { panel.preferredFocus }
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project): Boolean = true
}

private class VfoxToolWindowPanel(private val project: Project) : Disposable {
    private val audit = VfoxActionExecutor.plugin
    private val service = VfoxService.getInstance()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    private var loadJob: Job? = null
    private var scanning = false
    private var versions = emptyList<VfoxSdkVersion>()
    private var requirements = emptyList<VfoxProjectResolver.Requirement>()
    private var displayedScan: VfoxScan? = null
    private var hasMavenWrapper = false

    private val browser: VfoxSdkBrowser = VfoxSdkBrowser(
        onShowManualCandidates = { version -> if (!busy) actions.showManualCandidates(version) },
        onSelect = { op -> if (!busy) actions.select(op) },
    )
    private val actions = VfoxToolWindowActions(project, scope, service) { setControlsEnabled(!busy) }
    private val heading = JBLabel(message("toolwindow.installed")).apply { font = JBFont.h3() }
    private val status = JBLabel().apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        isVisible = false
    }
    private val empty = selectableText("", message("toolwindow.installed")).apply { wrapStyleWord = true }
    private val emptyInstall = ActionLink(message("manage.install")) { if (!busy) actions.install() }
    private val cards = CardLayout()
    private val body = JPanel(cards).apply {
        val emptyState = ScrollablePanel(VerticalLayout(JBUI.scale(8))).apply {
            border = JBUI.Borders.empty(16)
            add(empty)
            add(emptyInstall)
        }
        add(JBScrollPane(emptyState).apply { border = JBUI.Borders.empty() }, "empty")
        add(browser.component, "versions")
    }
    val component = JPanel(BorderLayout())
    val preferredFocus: JComponent get() = when {
        versions.isNotEmpty() -> browser.preferredFocus
        emptyInstall.isVisible && emptyInstall.isEnabled -> emptyInstall
        else -> empty
    }
    private val busy: Boolean get() = actions.running || scanning || loadJob?.isActive == true || displayedScan !== service.lastScan()

    init {
        val rescanAction = object : DumbAwareAction(message("toolwindow.action.rescan"), null, AllIcons.Actions.Refresh) {
            override fun actionPerformed(e: AnActionEvent) = rescan()
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) { e.presentation.isEnabled = !busy }
        }
        rescanAction.registerCustomShortcutSet(KeymapUtil.getActiveKeymapShortcuts(IdeActions.ACTION_REFRESH), component, this)
        val install = command(message("manage.install"), AllIcons.General.Add) { actions.install(preferredSdk = browser.selectedSdk) }
        val more = DefaultActionGroup(message("toolwindow.action.more"), true).apply {
            templatePresentation.icon = AllIcons.Actions.More
            add(command(message("manage.plugins")) { actions.plugins() })
            add(object : DumbAwareAction(message("toolwindow.action.register")) {
                override fun actionPerformed(e: AnActionEvent) = register()
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = versions.isNotEmpty() && !busy }
            })
            addSeparator()
            add(DumbAwareAction.create(message("toolwindow.action.details")) {
                audit.run("show scan details", summarize = { it }, action = ::showScanDetails)
            })
            add(DumbAwareAction.create(message("toolwindow.action.openLog")) {
                // Recording a start could create a missing file before we try to open it.
                audit.run("open log", recordStart = false, summarize = { it }, action = ::openLog)
            })
        }
        VfoxSdkContextMenu(browser, { busy }, actions::select, { sdk -> actions.install(family = sdk) }, actions::uninstall,
            actions::updatePlugin, { hasMavenWrapper }, actions::updateMavenWrapper,
            actions::showManualCandidates).installOnTree(this)
        val toolbar = ActionManager.getInstance().createActionToolbar("VfoxSdkBrowser", DefaultActionGroup(install, rescanAction, more), true)
        toolbar.targetComponent = component
        toolbar.setReservePlaceAutoPopupIcon(false)
        // Native toolbar buttons already handle Space and paint focus. Include them in Tab traversal.
        toolbar.component.addContainerListener(object : ContainerAdapter() {
            override fun componentAdded(e: ContainerEvent) {
                if (e.child is ActionButtonComponent) e.child.isFocusable = true
            }
        })
        toolbar.component.components.filter { it is ActionButtonComponent }.forEach { it.isFocusable = true }
        val summary = JPanel(VerticalLayout(JBUI.scale(2))).apply {
            isOpaque = false
            border = JBUI.Borders.emptyRight(8)
            add(heading)
            add(status)
        }
        component.add(JPanel(BorderLayout()).apply {
            val separator = JBUI.CurrentTheme.CustomFrameDecorations.separatorForeground()
            border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(separator), JBUI.Borders.empty(8, 12, 8, 4))
            add(summary, BorderLayout.CENTER)
            add(toolbar.component, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        component.add(body, BorderLayout.CENTER)

        // Subscribe before reading the cache so a scan finishing as the dock opens is always seen.
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(VfoxService.SCAN_COMPLETED, VfoxScanListener {
            scope.launch { render(service.lastScan()) }
        })
        render(service.lastScan())
    }

    private fun command(title: String, icon: Icon? = null, perform: () -> Unit): DumbAwareAction = object : DumbAwareAction(title, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) { e.presentation.isEnabled = !busy }
        override fun actionPerformed(e: AnActionEvent) { if (!busy) perform() }
    }

    private fun showStatus(value: String) {
        status.text = value
        status.isVisible = value.isNotEmpty()
    }

    private fun setControlsEnabled(enabled: Boolean) {
        browser.setActionsEnabled(enabled)
        emptyInstall.isEnabled = enabled
    }

    private fun render(scan: VfoxScan?) {
        loadJob?.cancel()
        loadJob = null
        setControlsEnabled(false)
        if (scan == null || scan.isEmpty) {
            displayedScan = scan
            hasMavenWrapper = false
            requirements = emptyList()
            versions = emptyList()
            browser.update(emptyList(), emptyList())
            showStatus("")
            empty.text = scan?.userMessage() ?: message(if (scan == null) "toolwindow.status.notScanned" else "toolwindow.empty")
            empty.caretPosition = 0
            emptyInstall.isVisible = scan != null && scan.issue != VfoxScanIssue.HOME_NOT_FOUND
            setControlsEnabled(!busy)
            cards.show(body, "empty")
            return
        }
        showStatus(message("toolwindow.status.scanning"))
        val basePath = project.basePath
        val installed = scan.allVersions()
        loadJob = scope.launch {
            // Reading version files and resolving junctions can block on disk.
            val (projectView, wrapper) = withContext(Dispatchers.IO) {
                val resolver = VfoxProjectResolver()
                val directory = basePath?.let(::File)?.takeIf { projectScopeAvailable(it, VfoxHomeLocator().locateUserHome()) }
                val links = directory?.let { resolver.projectCandidates(it.path, installed) }.orEmpty()
                val declarations = directory?.let { resolver.projectSelections(it.path, installed, links) }.orEmpty()
                Triple(VfoxCandidates.distinctByRealPath(installed + links), declarations, directory?.let(resolver::localSelections)) to
                    (directory?.resolve(VfoxMavenWrapper.PROPERTIES_PATH)?.isFile == true)
            }
            val (rows, requested, direct) = projectView
            displayedScan = scan
            hasMavenWrapper = wrapper
            versions = rows
            requirements = requested
            val globals = scan.sdks.mapNotNull { sdk -> sdk.globalDeclaration?.let { VfoxProjectResolver.Requirement(sdk.name, it) } }
            browser.update(rows, requested, direct.orEmpty(), direct != null, globals)
            setControlsEnabled(!actions.running && !scanning)
            showStatus(message("toolwindow.sdkCount", rows.distinctBy { it.sdk }.size) + " · " + message("toolwindow.versionCount", rows.size))
            cards.show(body, "versions")
        }
    }

    private fun rescan() {
        if (busy) {
            audit.run("manual rescan", summarize = { it }) { Outcome.skipped("tool window busy") }
            return
        }
        scanning = true
        setControlsEnabled(false)
        showStatus(message("toolwindow.status.scanning"))
        scope.launch {
            try {
                audit.runSuspending("manual rescan", summarize = { it }) {
                    val (scan, failedRegistrations) = withContext(Dispatchers.IO) {
                        val result = service.rescan() // Completion is delivered to every open window.
                        val failed = if (VfoxSettings.getInstance().applyProjectSdkDefaults) {
                            VfoxStartupActivity.registerScan(project, result)[InjectResult.FAILED] ?: 0
                        } else 0
                        VfoxProjectSync.refresh(project)
                        result to failed
                    }
                    val summary = "SDKs=${scan.sdks.size} versions=${scan.allVersions().size}"
                    scan.error?.let { Outcome.failed(it) }
                        ?: scan.issue?.let { Outcome.skipped(it.name) }
                        ?: if (failedRegistrations > 0) Outcome.failed("$summary; registration failed=$failedRegistrations")
                        else Outcome.succeeded(summary)
                }
            } finally {
                scanning = false
                setControlsEnabled(!busy)
            }
        }
    }

    private fun showScanDetails(): Outcome {
        val scan = displayedScan
        val text = buildList {
            scan?.home?.let { add(message("toolwindow.path.home") + "\n" + it) }
            scan?.sdkRoot?.let { add(message("toolwindow.path.storage") + "\n" + it) }
            if (requirements.isNotEmpty()) add(message("toolwindow.requirements") + "\n" + requirements.joinToString("\n") { it.describe() })
        }.joinToString("\n\n").ifEmpty { scan?.userMessage() ?: message("toolwindow.status.notScanned") }
        val title = message("toolwindow.action.details")
        object : DialogWrapper(project) {
            init { this.title = title; init() }
            override fun createCenterPanel(): JComponent = JBScrollPane(selectableText(text, title).apply {
                border = JBUI.Borders.empty(8)
            }).apply { preferredSize = JBUI.size(440, 200) }
            override fun createActions(): Array<Action> = arrayOf(okAction)
        }.show()
        return Outcome.succeeded(if (scan == null) "shown: not scanned" else "shown: requirements=${requirements.size}")
    }

    private fun openLog(): Outcome {
        val path = VfoxLog.logFilePath()
        val file = VfoxLog.logFile()
        val virtual = file?.takeIf { it.isFile }?.let { LocalFileSystem.getInstance().refreshAndFindFileByIoFile(it) }
        if (virtual != null) {
            FileEditorManager.getInstance(project).openFile(virtual)
            return Outcome.succeeded("opened $path")
        }
        Messages.showInfoMessage(project, message("toolwindow.log.missing", path), message("toolwindow.action.openLog"))
        return Outcome.skipped("log not available: $path")
    }

    private fun register() {
        if (versions.isEmpty() || busy) {
            audit.run("register SDKs", summarize = { it }) { Outcome.skipped("no versions or tool window busy") }
            return
        }
        val candidates = versions
        scope.launch {
            audit.runSuspending<Outcome>("register SDKs", summarize = { it }) {
                coroutineScope {
                    val counts = SdkInjectorRegistry.registerAll(candidates, VfoxSettings.getInstance()::isRegistrationEnabled)
                    val failed = counts[InjectResult.FAILED] ?: 0
                    val result = message("toolwindow.register.result", counts[InjectResult.ADDED] ?: 0, counts[InjectResult.ALREADY_PRESENT] ?: 0)
                    val title = message("toolwindow.action.register")
                    launch { VfoxProjectSync.refresh(project) }
                    if (failed > 0) Messages.showWarningDialog(project, result + "\n" + message("toolwindow.register.failed", failed, VfoxLog.logFilePath()), title)
                    else Messages.showInfoMessage(project, result, title)
                    val summary = VfoxLog.registrationLine(counts)
                    if (failed > 0) Outcome.failed(summary) else Outcome.succeeded(summary)
                }
            }
        }
    }

    override fun dispose() = scope.cancel()
}
