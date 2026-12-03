package com.dr5hx.vfox.inject

import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkTypeId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Shared helpers for registering vfox versions as SDKs in the platform-wide [ProjectJdkTable].
 *
 * The table holds SDKs of every kind (not just JDKs, despite the name). Writes require a write
 * action, and registration must be idempotent across repeated scans.
 */
object SdkTableHelper {

    /** The home directory for [version], or null when it is unknown or does not exist on disk. */
    fun resolveHome(version: VfoxSdkVersion): String? {
        val home = version.home ?: return null
        return if (File(home).isDirectory) home else null
    }

    /** Creates an SDK of [type] named for [version], with its home and version string set. */
    fun createSdk(type: SdkTypeId, name: String, home: String, versionString: String?): Sdk {
        return WriteAction.compute<Sdk, Exception> {
            val sdk = ProjectJdkTable.getInstance().createSdk(name, type)
            sdk.sdkModificator.apply {
                this.homePath = home
                if (versionString != null) this.versionString = versionString
            }.commitChanges()
            sdk
        }
    }
}

/**
 * Snapshot model paths on EDT, then compare real paths and prepare the new SDK on the calling IO
 * worker. If the user edits the list during preparation, retry the comparison against the new list
 * before committing. No filesystem lookups are needed inside the final write action.
 */
internal suspend fun registerHome(
    home: String,
    registeredHomes: () -> List<String>,
    prepareAddition: suspend () -> (() -> Unit)?,
): InjectResult {
    val normalized = VfoxPathUtil.normalize(home)
    val canonical by lazy { VfoxPathUtil.canonical(home) }
    var paths = withContext(Dispatchers.EDT) { registeredHomes() }
    var add: (() -> Unit)? = null
    while (true) {
        if (paths.any { VfoxPathUtil.normalize(it) == normalized } || paths.any { VfoxPathUtil.canonical(it) == canonical }) {
            return InjectResult.ALREADY_PRESENT
        }
        val commit = add ?: prepareAddition()?.also { add = it } ?: return InjectResult.SKIPPED
        val changed = withContext(Dispatchers.EDT) {
            val current = registeredHomes()
            if (current != paths) current else {
                WriteAction.run<RuntimeException> { commit() }
                null
            }
        } ?: return InjectResult.ADDED
        paths = changed
    }
}

/** Small path helpers shared by the injectors. */
object VfoxPathUtil {

    /** Whether the default filesystem is case-insensitive (Windows, macOS). */
    val isCaseInsensitiveFs: Boolean by lazy {
        val os = System.getProperty("os.name").lowercase()
        os.contains("win") || os.contains("mac")
    }

    /** Normalizes a path for comparison: separators unified and case-folded on case-insensitive OSes. */
    fun normalize(path: String): String {
        val unified = path.replace('\\', '/').trimEnd('/')
        return if (isCaseInsensitiveFs) unified.lowercase() else unified
    }

    /**
     * The real path of [path]: links (junctions, symlinks) resolved and `.`/`..` collapsed, with
     * separators unified and case folded.
     *
     * This is what makes "the same file" detectable: a project's `.vfox/sdks/nodejs/node.exe` and
     * the store copy it points at are one file under two names, and only canonicalization says so.
     * A path that cannot be canonicalized (an invalid one, or a transient IO failure) falls back to
     * its literal normalized form rather than throwing, so a comparison always has an answer.
     */
    fun canonical(path: String): String =
        runCatching { File(path).canonicalFile.path }.getOrElse { path }.let { normalize(it) }

    /**
     * Whether [a] and [b] name the same file on disk.
     *
     * Compared through [canonical], so a link and its target compare equal while two distinct
     * directories never do. Two paths that do not exist still compare equal to each other when they
     * are spelled the same, so a dangling entry is not mistaken for a duplicate of something else.
     */
    fun sameRealPath(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return canonical(a) == canonical(b)
    }
}
