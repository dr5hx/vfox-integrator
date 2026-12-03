package com.dr5hx.vfox.inject.node

import com.dr5hx.vfox.inject.InjectResult
import com.dr5hx.vfox.inject.SdkInjector
import com.dr5hx.vfox.inject.VfoxPathUtil
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.javascript.nodejs.interpreter.local.NodeJsLocalInterpreter
import com.intellij.javascript.nodejs.interpreter.local.NodeJsLocalInterpreterManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Registers vfox Node installations as Node.js interpreters.
 *
 * Node is not modelled as a platform `Sdk`; the JavaScript plugin keeps its own list of local
 * interpreters in [NodeJsLocalInterpreterManager]. That manager's list is replaced wholesale by
 * `setInterpreters`, so existing interpreters are read back and merged rather than overwritten —
 * dropping them would silently break every project that already points at one.
 *
 * Lives in `vfox-node.xml`, merged only where the JavaScript plugin is present.
 */
class NodeInterpreterInjector : SdkInjector {

    override val sdkName: String = "nodejs"

    override suspend fun register(version: VfoxSdkVersion): InjectResult = registerVersions(listOf(version)).single()

    override suspend fun registerVersions(versions: List<VfoxSdkVersion>): List<InjectResult> {
        val paths = versions.map { NodeBinary.forVersion(it)?.absolutePath }
        if (paths.all { it == null }) return paths.map { InjectResult.SKIPPED }
        val manager = NodeJsLocalInterpreterManager.getInstance()
        // getInterpreters() also searches PATH and other version managers. Do this once for the
        // batch, on a cancellable worker read, and never again for a warm, unchanged list.
        val snapshot = readAction { manager.interpreters.map { it.interpreterSystemDependentPath } }
        return mergeNodePaths(paths, snapshot) { expected, additions ->
            withContext(Dispatchers.EDT) {
                val current = manager.interpreters
                val homes = current.map { it.interpreterSystemDependentPath }
                if (homes != expected) homes else {
                    val merged = current + additions.map(::NodeJsLocalInterpreter)
                    WriteAction.run<RuntimeException> { manager.interpreters = merged }
                    null
                }
            }
        }
    }
}

/** A changed model is compared again off EDT; null from [commit] means the merge succeeded. */
internal suspend fun mergeNodePaths(
    paths: List<String?>,
    snapshot: List<String>,
    commit: suspend (expected: List<String>, additions: List<String>) -> List<String>?,
): List<InjectResult> {
    val canonical = HashMap<String, String>()
    fun key(path: String) = canonical.getOrPut(path) { VfoxPathUtil.canonical(path) }
    var current = snapshot
    while (true) {
        val known = current.mapTo(hashSetOf(), ::key)
        val additions = ArrayList<String>()
        val results = paths.map { path ->
            when {
                path == null -> InjectResult.SKIPPED
                !known.add(key(path)) -> InjectResult.ALREADY_PRESENT
                else -> { additions += path; InjectResult.ADDED }
            }
        }
        if (additions.isEmpty()) return results
        current = commit(current, additions) ?: return results
    }
}
