package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.JavaDistribution
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxManagement.Companion.isSdkName
import com.dr5hx.vfox.core.VfoxManagement.Companion.isVersion
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxPlugin
import com.dr5hx.vfox.core.VfoxPluginCatalog
import com.dr5hx.vfox.core.VfoxSdkRelease
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.icons.IconWrapperWithToolTip
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Point
import java.awt.event.HierarchyEvent
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent

/**
 * The catalog's plugins plus every manager installed here, so one the registry does not carry stays visible.
 * Installed managers come first — they are the ones with something to do — and each group is alphabetical.
 */
internal fun pluginEntries(loaded: List<String>, installed: List<String>): List<String> =
    installed.distinct().sorted() + loaded.distinct().sorted().filterNot { it in installed }

/** One entry of a plugin row's menu: its caption key, its icon, and what the dialog leaves with. */
internal data class VfoxPluginRowAction(val titleKey: String, val icon: Icon?, val operation: VfoxOperation)

/**
 * A row's only meaningful actions: an installed manager refreshes its definition or goes away, and
 * anything else the catalog carries can be installed. Nothing offers what the row already is.
 */
internal fun pluginRowActions(id: String, installed: Set<String>): List<VfoxPluginRowAction> = if (id in installed) listOf(
    VfoxPluginRowAction("manage.updatePlugin", AllIcons.Actions.Refresh, VfoxOperation.UpdatePlugin(id)),
    VfoxPluginRowAction("manage.removePlugin", null, VfoxOperation.RemovePlugin(id)),
) else listOf(
    VfoxPluginRowAction("manage.dialog.installPlugin", AllIcons.Actions.Install, VfoxOperation.AddPlugin(id)),
)

/**
 * What a row says about versions. A catalog row names the release installing it would fetch; an
 * installed row names the release installed here, and the registry's too when that is genuinely newer.
 * [known] is false while the lookup is still running.
 */
internal fun pluginRowSummary(installed: Boolean, known: Boolean, local: String?, catalog: String?): String {
    if (!known) return message("manage.dialog.registryLoading")
    if (!installed) {
        return catalog?.let { message("manage.dialog.registryVersion", it) } ?: message("manage.dialog.registryUnavailable")
    }
    return local?.let { here ->
        catalog?.takeIf { VfoxPluginCatalog.updateAvailable(here, it) }
            ?.let { message("manage.dialog.installedUpdate", here, it) }
            ?: message("manage.dialog.installedVersion", here)
    } ?: message("manage.dialog.versionUnavailable")
}

/**
 * One list for the whole plugin lifecycle: the field narrows it, and a row's context menu adds,
 * refreshes or removes that manager. Installed managers are listed first, carry a check mark and name
 * the release installed here; the catalog rows below them name the release installing one would fetch.
 */
internal fun choosePluginOperation(
    project: Project,
    installed: List<String>,
    pluginInfo: (String) -> VfoxPlugin,
    registryVersion: (String) -> String?,
    catalog: () -> List<String>,
): VfoxOperation? {
    val names = installed.filter(::isSdkName).distinct().sorted()
    val installedIds = names.toSet()
    val dialog = object : CatalogDialog<String>(project, message("manage.dialog.plugins"), message("manage.dialog.name"), names, pluginInfo) {
        val catalogVersions = mutableMapOf<String, Pair<String?, String?>>()
        val pendingVersions = mutableMapOf<String, Job>()
        var pendingOperation: VfoxOperation? = null

        init {
            list.cellRenderer = catalogRenderer(icon = { id -> installedMark(id) }) { id -> id to catalogSummary(id) }
            setOKButtonText(message("manage.dialog.add"))
            init()
            // The registry is asked about a plugin only once its row is on screen.
            listPane.viewport.addChangeListener { loadVisibleVersions() }
            listPane.addHierarchyListener { event ->
                if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && listPane.isShowing) loadVisibleVersions()
            }
            list.addMouseListener(object : PopupHandler() {
                override fun invokePopup(comp: Component, x: Int, y: Int) {
                    if (selectRowAt(x, y)) showRowMenu(x, y)
                }
            })
            // Shift+F10 and the context menu key open the same menu for the selected row.
            rowMenuAction().registerCustomShortcutSet(CustomShortcutSet.fromString("shift F10", "CONTEXT_MENU"), list, disposable)
            selectionChanged()
        }

        /** An installed row names its own version; a catalog row names the version installing it would fetch. */
        fun catalogSummary(id: String): String {
            val versions = catalogVersions[id]
            return pluginRowSummary(id in installedIds, versions != null, versions?.first, versions?.second)
        }

        /** The check mark marks an installed manager; its tooltip is also what a screen reader announces. */
        fun installedMark(id: String): Icon? =
            if (id in installedIds) {
                IconWrapperWithToolTip(AllIcons.General.GreenCheckmark) { message("manage.dialog.installed") }
            } else null

        fun loadVersion(id: String) {
            if (id in catalogVersions || id in pendingVersions) return
            // Installed rows name both releases, so they read the local metadata and the registry; a
            // catalog row only needs the registry version it would fetch.
            val read = if (id in installedIds) {
                { val local = pluginInfo(id).version; local to registryVersion(id) }
            } else {
                { null to registryVersion(id) }
            }
            pendingVersions[id] = loadMetadata({ read() }) { value ->
                pendingVersions.remove(id)
                // A failed lookup is remembered as "both unknown", so the row stops saying it is still loading.
                catalogVersions[id] = value ?: (null to null)
                list.repaint()
            }
        }

        fun loadVisibleVersions() {
            if (!list.isShowing) return
            val first = list.firstVisibleIndex
            val last = list.lastVisibleIndex
            if (first >= 0) for (i in first..last) loadVersion(list.model.getElementAt(i))
            list.selectedValue?.let { loadVersion(it) }
        }

        fun selectRowAt(x: Int, y: Int): Boolean {
            val index = list.locationToIndex(Point(x, y))
            val bounds = if (index < 0) null else list.getCellBounds(index, index)
            if (bounds == null || !bounds.contains(x, y)) return false
            list.selectedIndex = index
            return true
        }

        /** Refresh or remove an installed manager, install one the catalog offers, for this row only. */
        fun showRowMenu(x: Int, y: Int) {
            val id = list.selectedValue ?: return
            val group = DefaultActionGroup().apply {
                for (choice in pluginRowActions(id, installedIds)) {
                    add(rowAction(message(choice.titleKey), choice.icon) { leaveWith(choice.operation) })
                }
            }
            val popup = ActionManager.getInstance().createActionPopupMenu(ActionPlaces.POPUP, group)
            popup.setTargetComponent(list)
            popup.component.show(list, x, y)
        }

        fun showSelectedRowMenu() {
            val index = list.selectedIndex
            if (index < 0) return
            val bounds = list.getCellBounds(index, index) ?: return
            list.scrollRectToVisible(bounds)
            showRowMenu(bounds.x + JBUI.scale(8), bounds.y + maxOf(bounds.height / 2, 1))
        }

        /** The menu acts on this row instead of adding one, so the dialog leaves with that operation. */
        fun leaveWith(operation: VfoxOperation) {
            pendingOperation = operation
            close(OK_EXIT_CODE)
        }

        fun rowMenuAction() = object : DumbAwareAction(message("manage.dialog.rowActions")) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun actionPerformed(e: AnActionEvent) = showSelectedRowMenu()
        }

        fun rowAction(title: String, icon: Icon? = null, perform: () -> Unit) = object : DumbAwareAction(title, null, icon) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun actionPerformed(e: AnActionEvent) = perform()
        }

        fun pluginToAdd(): String? = when {
            list.selectedValue?.let { it !in installedIds } == true -> list.selectedValue
            manualEntry.isSelected -> input.takeIf { isSdkName(it) && it !in installedIds }
            else -> input.takeIf { it in entries && it !in installedIds }
        }

        override fun selectionChanged() {
            super.selectionChanged()
            loadVisibleVersions()
        }

        override fun catalogRefreshed() {
            pendingVersions.values.forEach { it.cancel() }
            pendingVersions.clear()
            catalogVersions.clear()
            list.repaint()
        }
        override fun entriesFor(loaded: List<String>): List<String> = pluginEntries(loaded, names)
        override fun entryAllowed(entry: String) = isSdkName(entry)
        override fun matches(entry: String, text: String) = entry.contains(text, ignoreCase = true)
        override fun validSelection() = pluginToAdd() != null
        override fun readCatalog() = catalog
        override fun createCenterPanel(): JComponent = choices
        fun operation(): VfoxOperation = pendingOperation ?: VfoxOperation.AddPlugin(checkNotNull(pluginToAdd()))
    }
    return if (dialog.showAndGet()) dialog.operation() else null
}

internal fun chooseSdkInstall(
    project: Project,
    installedPlugins: List<String>,
    initialSdk: String?,
    installedVersions: Map<String, Set<String>>,
    pluginInfo: (String) -> VfoxPlugin,
    catalog: (String, JavaDistribution?) -> List<VfoxSdkRelease>,
): VfoxOperation.Install? {
    val names = installedPlugins.filter(::isSdkName).distinct().sorted()
    if (names.isEmpty()) return null
    val dialog = object : CatalogDialog<VfoxSdkRelease>(project, message("manage.dialog.install"), message("manage.dialog.version"), names, pluginInfo) {
        val distributions = ComboBox(JavaDistribution.entries.toTypedArray()).apply {
            renderer = catalogRenderer<JavaDistribution> { it.displayName to "" }
        }
        val providerRow = labeled(message("manage.dialog.distribution"), distributions)
        val onlyLts = JBCheckBox(message("manage.dialog.onlyLts"))
        val sdk get() = checkNotNull(installedId)
        val distribution get() = if (providerRow.isVisible) distributions.selectedItem as JavaDistribution else null

        init {
            catalogLabel.text = message("manage.dialog.installable")
            catalogLabel.isVisible = true
            plugins.selectedItem = initialSdk?.takeIf { it in names } ?: names.first()
            providerRow.isVisible = sdk == "java"
            onlyLts.isVisible = false
            fieldRow.add(onlyLts, BorderLayout.LINE_END)
            list.cellRenderer = catalogRenderer { release -> release.version to release.details() }
            onlyLts.addActionListener { refreshChoices() }
            manualEntry.addItemListener { onlyLts.isEnabled = !manualEntry.isSelected }
            distributions.addActionListener { changeSource() }
            plugins.addActionListener {
                providerRow.isVisible = (installedPlugin?.name ?: sdk) == "java"
                changeSource()
            }
            setOKButtonText(message("manage.dialog.install"))
            init()
            selectionChanged()
        }

        fun changeSource() {
            field.text = ""
            onlyLts.isSelected = false
            manualEntry.isSelected = false
            loadChoices()
        }

        override val catalogSourceReady get() = installedPlugin != null
        override fun installedInfoChanged(id: String) {
            if (id == installedId) {
                providerRow.isVisible = installedPlugin?.name == "java"
                loadChoices()
            }
        }

        override fun createCenterPanel() = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(JPanel(VerticalLayout(JBUI.scale(8))).apply {
                add(labeled(message("manage.dialog.installed"), plugins))
                add(providerRow)
            }, BorderLayout.NORTH)
            add(choices)
        }

        fun VfoxSdkRelease.details() = listOf(note, additions).filter { it.isNotBlank() }.joinToString("  ·  ")
        override fun entriesChanged() { onlyLts.isVisible = entries.any { it.isLts } }
        override fun entryAllowed(entry: VfoxSdkRelease) = !entry.installed && entry.version !in installedVersions[sdk].orEmpty()
        override fun matches(entry: VfoxSdkRelease, text: String): Boolean = (!onlyLts.isSelected || entry.isLts) &&
            (entry.version.contains(text, true) || entry.note.contains(text, true) || entry.additions.contains(text, true))

        fun version(): String? {
            if (!catalogSourceReady) return null
            if (!manualEntry.isSelected) list.selectedValue?.let { return it.version }
            val provider = distribution
            val candidate = if (provider == null) input.takeIf(::isVersion) else provider.manualVersion(input)
            if (candidate == null || candidate in installedVersions[sdk].orEmpty()) return null
            val listed = entries.firstOrNull { it.version == candidate }
            if (listed?.installed == true) return null
            if (manualEntry.isSelected) return candidate
            return listed?.takeIf { !onlyLts.isSelected || it.isLts }?.version
        }

        override fun validSelection() = version() != null
        override fun readCatalog(): () -> List<VfoxSdkRelease> {
            val selected = sdk
            val provider = distribution
            return { catalog(selected, provider) }
        }
    }
    return if (dialog.showAndGet()) VfoxOperation.Install(dialog.sdk, checkNotNull(dialog.version())) else null
}

private fun labeled(text: String, component: JComponent) = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
    add(JBLabel(text).apply { labelFor = component }, BorderLayout.LINE_START)
    add(component)
}

internal fun <T : Any> catalogRenderer(icon: ((T) -> Icon?)? = null, label: (T) -> Pair<String, String>) = object : ColoredListCellRenderer<T>() {
    override fun customizeCellRenderer(list: JList<out T>, value: T?, index: Int, selected: Boolean, hasFocus: Boolean) {
        if (value == null) return
        // Reused cells are cleared before every paint, so the mark is set here rather than kept on the renderer.
        icon?.invoke(value)?.let {
            setIcon(it)
            iconTextGap = JBUI.scale(4)
        }
        val (name, detail) = label(value)
        append(name)
        if (detail.isNotEmpty()) append(" $detail", if (selected) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes.GRAYED_ATTRIBUTES)
    }
}

private abstract class CatalogDialog<T : Any>(
    project: Project, titleText: String, fieldLabel: String,
    private val installedNames: List<String>, protected val pluginInfo: (String) -> VfoxPlugin,
) : DialogWrapper(project) {
    protected val field = JBTextField(28)
    protected val fieldRow = labeled(fieldLabel, field)
    protected val list = JBList<T>()
    protected val listPane = JBScrollPane(list)
    protected val plugins = ComboBox(installedNames.toTypedArray())
    private val installedInfo = mutableMapOf<String, VfoxPlugin>()
    protected val installedId get() = plugins.selectedItem as? String
    protected val installedPlugin get() = installedInfo[installedId]
    protected open val catalogSourceReady get() = true
    protected val manualEntry = JBCheckBox(message("manage.dialog.manualEntry"))
    protected val status = JBLabel().apply { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
    protected val refreshButton = JButton(message("manage.dialog.refresh"), AllIcons.Actions.Refresh).apply {
        isEnabled = false
        addActionListener { loadChoices(refresh = true) }
    }
    /** Caption above the list, for the page to name what the list holds. */
    protected val catalogLabel = JBLabel().apply { isVisible = false }
    private val audit = VfoxActionExecutor.plugin
    private val scope = CoroutineScope(Dispatchers.EDT + audit.captureContext())
    private var job: Job? = null
    protected var entries = emptyList<T>()
        private set
    protected val input: String get() = this.field.text.trim()
    private var requestedInstalledInfo = false

    protected val choices = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        add(JPanel(VerticalLayout(JBUI.scale(6))).apply {
            isOpaque = false
            add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                isOpaque = false
                add(fieldRow)
                add(refreshButton, BorderLayout.LINE_END)
            })
            add(catalogLabel)
        }, BorderLayout.NORTH)
        list.visibleRowCount = 8
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.accessibleContext.accessibleName = message("manage.dialog.suggestions", fieldLabel)
        add(listPane)
        add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            add(manualEntry, BorderLayout.LINE_START)
            add(status)
        }, BorderLayout.SOUTH)
    }

    init {
        title = titleText
        manualEntry.addItemListener {
            list.isEnabled = !manualEntry.isSelected
            status.isVisible = !manualEntry.isSelected
            updateRefreshButton()
            list.clearSelection()
            selectionChanged()
        }
        field.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = refreshChoices()
        })
        list.addListSelectionListener { if (!it.valueIsAdjusting) selectionChanged() }
        choices.addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                if (choices.isShowing) loadChoices() else {
                    job?.cancel()
                    job = null
                    updateRefreshButton()
                }
            }
        }
        plugins.renderer = catalogRenderer<String> { id ->
            val info = installedInfo[id]
            id to (info?.version ?: if (info != null) message("manage.dialog.versionUnavailable") else "")
        }
        // Size the popup for both the alias and its version before asynchronous lookups finish.
        plugins.prototypeDisplayValue = "${installedNames.maxByOrNull { it.length }.orEmpty()}     00.00.00"
        plugins.addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && plugins.isShowing && !requestedInstalledInfo) {
                requestedInstalledInfo = true
                val ids = listOfNotNull(installedId) + installedNames.filter { it != installedId }
                for (id in ids) loadMetadata({ pluginInfo(id) }) { result ->
                    installedInfo[id] = result ?: VfoxPlugin(id)
                    plugins.repaint()
                    installedInfoChanged(id)
                }
            }
        }
    }

    protected open fun installedInfoChanged(id: String) {}
    protected open fun entriesChanged() {}
    /** Entries beyond the ones the catalog loaded, merged before the list is built. */
    protected open fun entriesFor(loaded: List<T>): List<T> = loaded
    protected open fun catalogRefreshed() {}
    protected abstract fun entryAllowed(entry: T): Boolean
    protected abstract fun matches(entry: T, text: String): Boolean
    protected abstract fun validSelection(): Boolean
    protected abstract fun readCatalog(): () -> List<T>
    protected open fun selectionChanged() { isOKActionEnabled = validSelection() }
    override fun getPreferredFocusedComponent(): JComponent = field

    protected fun <R> loadMetadata(read: () -> R?, show: (R?) -> Unit): Job =
        scope.launch(ModalityState.stateForComponent(contentPanel).asContextElement()) {
            val result = try {
                runInterruptible(metadataIo) { read() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            show(result)
        }

    protected fun refreshChoices(selection: T? = null) {
        val text = input
        list.model = DefaultListModel<T>().apply { addAll(entries.filter { entryAllowed(it) && matches(it, text) }) }
        if (selection != null) list.setSelectedValue(selection, true)
        selectionChanged()
    }

    private fun updateRefreshButton() {
        refreshButton.isEnabled = choices.isShowing && catalogSourceReady && job == null && !manualEntry.isSelected
    }

    protected fun loadChoices(refresh: Boolean = false) {
        job?.cancel()
        job = null
        refreshButton.isEnabled = false
        if (!refresh) {
            entries = emptyList()
            entriesChanged()
            refreshChoices()
        }
        if (!choices.isShowing) return
        status.text = message("manage.dialog.loading")
        if (!catalogSourceReady) return
        val read = readCatalog()
        job = scope.launch(ModalityState.stateForComponent(choices).asContextElement()) {
            if (refresh) {
                audit.runSuspending("refresh catalog", summarize = { it }) { updateChoices(read, refresh) }
            } else updateChoices(read, refresh)
            job = null
            updateRefreshButton()
        }
    }

    private suspend fun updateChoices(read: () -> List<T>, refresh: Boolean): Outcome {
        val result = try {
            Result.success(runInterruptible(Dispatchers.IO) { read() }.distinct())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val loaded = result.getOrNull()
        status.text = message(when {
            loaded == null -> "manage.dialog.loadFailed"
            loaded.isEmpty() -> "manage.dialog.manual"
            else -> "manage.dialog.pick"
        })
        val selection = list.selectedValue
        if (refresh) catalogRefreshed()
        // Entries a page adds itself stay visible even when the catalog could not be read.
        entries = entriesFor(loaded.orEmpty())
        entriesChanged()
        refreshChoices(selection)
        return result.fold(
            onSuccess = { Outcome.succeeded("downloaded ${it.size} entries") },
            onFailure = { Outcome.failed(it.localizedMessage ?: it.javaClass.simpleName) },
        )
    }

    override fun dispose() {
        scope.cancel()
        super.dispose()
    }

    private companion object {
        val metadataIo = Dispatchers.IO.limitedParallelism(4)
    }
}
