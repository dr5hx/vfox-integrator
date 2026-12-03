package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.JavaDistribution
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxManagement.Companion.isSdkName
import com.dr5hx.vfox.core.VfoxManagement.Companion.isVersion
import com.dr5hx.vfox.core.VfoxOperation
import com.dr5hx.vfox.core.VfoxPlugin
import com.dr5hx.vfox.core.VfoxSdkRelease
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.awt.BorderLayout
import java.awt.event.HierarchyEvent
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent

internal fun choosePluginOperation(
    project: Project,
    installed: List<String>,
    pluginInfo: (String) -> VfoxPlugin,
    registryVersion: (String) -> String?,
    catalog: () -> List<String>,
): VfoxOperation? {
    val names = installed.filter(::isSdkName).distinct().sorted()
    val dialog = object : CatalogDialog<String>(project, message("manage.dialog.plugins"), message("manage.dialog.name"), names, pluginInfo) {
        val tabs = JTabbedPane()
        val adding get() = tabs.selectedIndex == 0
        val registryLabel = JBLabel()
        val versions = mutableMapOf<String, String?>()
        val pending = mutableSetOf<String>()

        init {
            list.cellRenderer = catalogRenderer { id -> id to versionText(id) }
            tabs.addTab(message("manage.dialog.add"), choices)
            tabs.addTab(message("manage.dialog.remove"), JPanel(VerticalLayout(JBUI.scale(8))).apply {
                add(labeled(message("manage.dialog.installed"), plugins))
                add(registryLabel)
            })
            tabs.setEnabledAt(1, names.isNotEmpty())
            tabs.addChangeListener {
                setOKButtonText(message(if (adding) "manage.dialog.add" else "manage.dialog.remove"))
                selectionChanged()
            }
            plugins.addActionListener { selectionChanged() }
            listPane.viewport.addChangeListener { if (list.isShowing) loadVisibleVersions() }
            setOKButtonText(message("manage.dialog.add"))
            init()
            selectionChanged()
        }

        fun versionText(id: String): String = versions[id] ?: if (id in versions) message("manage.dialog.versionUnavailable") else ""

        fun loadVersion(id: String) {
            if (id in versions || !pending.add(id)) return
            loadMetadata({ registryVersion(id) }) { value ->
                pending.remove(id)
                versions[id] = value
                list.repaint()
                if (!adding && installedPlugin?.name == id) updateRegistryLabel(id)
            }
        }

        fun loadVisibleVersions() {
            val first = list.firstVisibleIndex
            val last = list.lastVisibleIndex
            if (first >= 0) for (i in first..last) loadVersion(list.model.getElementAt(i))
            list.selectedValue?.let(::loadVersion)
        }

        fun updateRegistryLabel(id: String) {
            registryLabel.text = when {
                id !in versions -> message("manage.dialog.registryLoading")
                versions[id] == null -> message("manage.dialog.registryUnavailable")
                else -> message("manage.dialog.registryVersion", versions[id].orEmpty())
            }
        }

        override fun selectionChanged() {
            super.selectionChanged()
            if (adding) {
                if (list.isShowing) loadVisibleVersions()
            } else {
                val id = installedPlugin?.name
                if (id == null) registryLabel.text = message("manage.dialog.registryLoading") else {
                    updateRegistryLabel(id)
                    loadVersion(id)
                }
            }
        }

        override fun installedInfoChanged(id: String) { if (!adding && installedId == id) selectionChanged() }
        override fun createCenterPanel(): JComponent = tabs
        override fun entryAllowed(entry: String) = isSdkName(entry) && entry !in names
        override fun matches(entry: String, text: String) = entry.contains(text, ignoreCase = true)
        fun pluginToAdd(): String? = when {
            manualEntry.isSelected -> input.takeIf(::entryAllowed)
            list.selectedValue != null -> list.selectedValue
            else -> input.takeIf { it in entries && entryAllowed(it) }
        }
        override fun validSelection() = if (adding) pluginToAdd() != null else installedId != null
        override fun readCatalog() = catalog
        override fun getPreferredFocusedComponent(): JComponent = if (adding) field else plugins

        fun operation(): VfoxOperation = if (adding) VfoxOperation.AddPlugin(checkNotNull(pluginToAdd()))
            else VfoxOperation.RemovePlugin(checkNotNull(installedId))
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

internal fun <T : Any> catalogRenderer(label: (T) -> Pair<String, String>) = object : ColoredListCellRenderer<T>() {
    override fun customizeCellRenderer(list: JList<out T>, value: T?, index: Int, selected: Boolean, hasFocus: Boolean) {
        if (value == null) return
        val (name, detail) = label(value)
        append(name)
        if (detail.isNotEmpty()) append(" $detail", if (selected) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes.GRAYED_ATTRIBUTES)
    }
}

private abstract class CatalogDialog<T : Any>(
    project: Project, titleText: String, fieldLabel: String,
    private val installedNames: List<String>, private val pluginInfo: (String) -> VfoxPlugin,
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
    private val status = JBLabel().apply { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
    private val scope = CoroutineScope(Dispatchers.EDT + VfoxActionExecutor.plugin.captureContext())
    private var job: Job? = null
    protected var entries = emptyList<T>()
        private set
    protected val input: String get() = this.field.text.trim()
    private var requestedInstalledInfo = false

    protected val choices = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        add(fieldRow, BorderLayout.NORTH)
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
            list.clearSelection()
            selectionChanged()
        }
        field.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = refreshChoices()
        })
        list.addListSelectionListener { if (!it.valueIsAdjusting) selectionChanged() }
        choices.addHierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                if (choices.isShowing) loadChoices() else job?.cancel()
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
    protected abstract fun entryAllowed(entry: T): Boolean
    protected abstract fun matches(entry: T, text: String): Boolean
    protected abstract fun validSelection(): Boolean
    protected abstract fun readCatalog(): () -> List<T>
    protected open fun selectionChanged() { isOKActionEnabled = validSelection() }
    override fun getPreferredFocusedComponent(): JComponent = field

    protected fun <R> loadMetadata(read: () -> R?, show: (R?) -> Unit) {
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
    }

    protected fun refreshChoices() {
        val text = input
        list.model = DefaultListModel<T>().apply { addAll(entries.filter { entryAllowed(it) && matches(it, text) }) }
        selectionChanged()
    }

    protected fun loadChoices() {
        job?.cancel()
        entries = emptyList()
        entriesChanged()
        refreshChoices()
        if (!choices.isShowing) return
        status.text = message("manage.dialog.loading")
        if (!catalogSourceReady) return
        val read = readCatalog()
        job = scope.launch(ModalityState.stateForComponent(choices).asContextElement()) {
            entries = try {
                runInterruptible(Dispatchers.IO) { read() }.distinct()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            status.text = message(if (entries.isEmpty()) "manage.dialog.manual" else "manage.dialog.pick")
            entriesChanged()
            refreshChoices()
        }
    }

    override fun dispose() {
        scope.cancel()
        super.dispose()
    }

    private companion object {
        val metadataIo = Dispatchers.IO.limitedParallelism(4)
    }
}
