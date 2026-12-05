package com.dr5hx.vfox.inject.node

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxPathUtil
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.commitProjectSetting
import com.dr5hx.vfox.inject.isWindowsUncPath
import com.intellij.javascript.nodejs.interpreter.NodeJsInterpreterManager
import com.intellij.javascript.nodejs.interpreter.NodeJsInterpreterRef
import com.intellij.javascript.nodejs.interpreter.local.NodeJsLocalInterpreter
import com.intellij.javascript.nodejs.interpreter.local.NodeJsLocalInterpreterManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import java.io.File

/**
 * Points the *project's* Node.js interpreter at the version the project declares in vfox.
 *
 * Node is not modelled as the project's SDK, so this is separate from the project-SDK write: the
 * JavaScript plugin keeps the selection in [NodeJsInterpreterManager]. Without this a project whose
 * `.vfox.toml` says `nodejs = "18.20.8"` keeps whatever interpreter was chosen before — often the
 * machine-wide one — even though the right one is registered and selectable.
 *
 * The shared project resolver prefers a matching `.vfox/sdks/nodejs` link over the store path.
 * Nothing is written when the project has no Node.js declaration or already uses that executable.
 *
 * Runs as a [VfoxProjectInitializer] rather than its own start-up activity, so it is guaranteed to
 * run *after* the scan registered the interpreters — the one it selects has to exist in the IDE's
 * list before it can be selected.
 *
 * Lives in `vfox-node.xml`, merged only where the JavaScript plugin is present.
 */
internal class VfoxNodeProjectInterpreter : VfoxProjectInitializer {
    override val integration = VfoxProjectIntegration.NODE

    override suspend fun apply(project: Project, homes: Map<String, String>): Outcome {
        val binary = NodeBinary.inHome(File(homes.getValue(integration.tools.single())))
            ?: return Outcome.failed("invalid Node.js installation")
        val (current, interpreter) = readAction {
            if (project.isDisposed) return@readAction null
            val ref = NodeJsInterpreterManager.getInstance(project).interpreterRef
            ref to ref.resolve(project)
        } ?: return Outcome.skipped("project closed")
        val resolvedPath = (interpreter as? NodeJsLocalInterpreter)?.interpreterSystemDependentPath
        if (interpreter != null && (resolvedPath == null || isWindowsUncPath(resolvedPath))) {
            return Outcome.skipped("existing non-local or alternate runtime retained")
        }
        if (VfoxPathUtil.sameRealPath(resolvedPath, binary.absolutePath)) return Outcome.skipped("Node.js interpreter already matches")
        val registered = registeredInterpreter(binary) ?: return Outcome.skipped("no matching registered Node.js interpreter")

        return commitProjectSetting(project, writeAction = true) {
            val manager = NodeJsInterpreterManager.getInstance(project)
            when {
                manager.interpreterRef != current -> Outcome.skipped("Node.js interpreter changed while applying")
                registered !in NodeJsLocalInterpreterManager.getInstance().interpreters ->
                    Outcome.skipped("registered Node.js interpreter changed while applying")
                else -> {
                    manager.setInterpreterRef(NodeJsInterpreterRef.create(registered))
                    Outcome.succeeded("Node.js interpreter updated")
                }
            }
        }
    }

    /**
     * The registered interpreter for [binary], or null when it is not in the IDE's list.
     *
     * Matched on the executable's **real** path, so a link and the store directory it points at find
     * the same registered entry whichever spelling was added. Returns the entry the manager holds
     * rather than a freshly built one, so the reference written to the project matches a path the
     * IDE can actually resolve.
     */
    private suspend fun registeredInterpreter(binary: File): NodeJsLocalInterpreter? {
        val interpreters = readAction { NodeJsLocalInterpreterManager.getInstance().interpreters.toList() }
        val target = VfoxPathUtil.canonical(binary.absolutePath)
        return interpreters.firstOrNull { VfoxPathUtil.canonical(it.interpreterSystemDependentPath) == target }
    }
}
