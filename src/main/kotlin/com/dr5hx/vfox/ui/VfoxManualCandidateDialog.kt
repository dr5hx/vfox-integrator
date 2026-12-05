package com.dr5hx.vfox.ui

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxManualCandidateList
import com.dr5hx.vfox.inject.VfoxManualCandidates
import com.dr5hx.vfox.inject.VfoxManualPath
import com.dr5hx.vfox.inject.VfoxSdkCatalog
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ListSelectionModel

/** Only copies a chosen local path. The IDE setting that might use it is not part of this action. */
internal suspend fun pickAndCopyManualCandidate(
    version: VfoxSdkVersion,
    choose: (VfoxManualCandidateList) -> VfoxManualPath?,
    copy: (String) -> Unit,
): Outcome {
    val candidates = withContext(Dispatchers.IO) { VfoxManualCandidates.resolve(version) }
        ?: return Outcome.skipped("no local candidate path found")
    if (candidates.paths.isEmpty()) return Outcome.skipped("no local candidate path found")
    val selected = withContext(Dispatchers.EDT) { choose(candidates) }
        ?: return Outcome.cancelled("no candidate selected")
    val stillAvailable = selected in candidates.paths && withContext(Dispatchers.IO) {
        selected in VfoxManualCandidates.resolve(version)?.paths.orEmpty()
    }
    if (!stillAvailable) return Outcome.skipped("candidate path changed or no longer exists")
    withContext(Dispatchers.EDT) { copy(selected.path) }
    return Outcome.succeeded("copied ${selected.command ?: selected.kind.name.lowercase()}")
}

internal fun chooseManualCandidate(project: Project, version: VfoxSdkVersion, candidates: VfoxManualCandidateList): VfoxManualPath? {
    if (project.isDisposed) return null
    val names = candidates.paths.map { path ->
        val label = message(path.kind.messageKey)
        path.command?.let { "$label · $it" } ?: label
    }
    val counts = names.groupingBy { it }.eachCount()
    val labels = names.mapIndexed { index, name ->
        if (counts.getValue(name) == 1) name else {
            val suffix = candidates.paths[index].path.replace('\\', '/').trimEnd('/').split('/').takeLast(2).joinToString("/")
            "$name · $suffix"
        }
    }
    val choices = JBList(labels).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        selectedIndex = 0
        accessibleContext.accessibleName = message("candidate.title")
    }
    val path = selectableText(candidates.paths.first().path, message("candidate.selectedPath")).apply { wrapStyleWord = false }
    choices.addListSelectionListener {
        path.text = candidates.paths.getOrNull(choices.selectedIndex)?.path.orEmpty()
        path.caretPosition = 0
    }
    val dialog = object : DialogWrapper(project) {
        init {
            title = message("candidate.dialogTitle", VfoxSdkCatalog.titleFor(version.sdk), version.version)
            setOKButtonText(message("candidate.copy"))
            setCancelButtonText(message("candidate.close"))
            init()
            choices.addListSelectionListener { isOKActionEnabled = choices.selectedIndex >= 0 }
        }

        override fun getPreferredFocusedComponent(): JComponent = choices

        override fun createCenterPanel(): JComponent = JPanel(VerticalLayout(JBUI.scale(8))).apply {
            preferredSize = JBUI.size(510, 260)
            val hint = message(candidates.destinationKey)
            add(selectableText(hint, hint).apply { isFocusable = false; wrapStyleWord = true })
            val note = message("candidate.manualOnly")
            add(selectableText(note, note).apply { isFocusable = false; wrapStyleWord = true })
            add(JBScrollPane(choices).apply {
                preferredSize = JBUI.size(500, 113)
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            })
            add(JLabel(message("candidate.selectedPath")).apply {
                labelFor = path
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            })
            add(path)
        }
    }
    return if (dialog.showAndGet()) candidates.paths.getOrNull(choices.selectedIndex) else null
}
