package com.dr5hx.vfox.core

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * The plugin's cached version list, beside the plugin's own files.
 *
 * vfox rewrites it whenever `vfox search` refreshes a plugin, so it reflects what the vfox the user
 * runs believes about that SDK — not a second network source this plugin maintains.
 */
private const val CACHE_FILE = ".available.cache"

/** A cached list larger than this is not a plugin's version list; the largest seen is under 100 KB. */
private const val CACHE_LIMIT = 4L * 1024 * 1024

private val recordStart = "{\"Version\":\"".toByteArray(StandardCharsets.UTF_8)
private val nameSeparator = "\",\"Name\":\"".toByteArray(StandardCharsets.UTF_8)
private val noteSeparator = "\",\"Note\":\"".toByteArray(StandardCharsets.UTF_8)

/**
 * Follows a release's note: `,"Additions":[`. An addition record instead carries `"Name":"npm"` there,
 * which is how one is told from a release.
 */
private val additionsTail = ",\"Additions\":".toByteArray(StandardCharsets.UTF_8)

/** The byte that closes a JSON string; a release's note ends at the first one after it starts. */
private val quote = "\"".toByteArray(StandardCharsets.UTF_8)

/**
 * Reads the support label — `LTS`, `stable`, `JavaFX` — vfox prints beside each release of [sdk],
 * keyed by version.
 *
 * `vfox info <sdk>@<version> --json` does not report a release's label, but the plugin keeps its own
 * version list on disk and every release record in it carries a `Note`. Reading that file costs
 * nothing where calling `vfox search` once per SDK would add a process per family to every scan.
 *
 * The file wraps its records in Go's gob encoding, whose framing bytes are not text, so records are
 * picked out of the raw bytes instead of decoding the file. Each record is JSON:
 *
 *     {"Version":"<release>","Name":"<sdk>","Note":"<label>","Additions":[{"Version":"<npm>",...
 *
 * A record's note is the text between `","Note":"` and its closing quote — taken as text rather than
 * as a delimiter, so a label containing a comma such as `LTS, JavaFX` survives whole. Records whose
 * note is not followed by `,"Additions":[` are the SDK's bundled additions (nodejs records its npm
 * companion that way), not releases, and are skipped.
 *
 * Returns an empty map when the cache is missing or unreadable. The label is decoration: a plugin
 * whose list was never fetched (such as one whose registry is not the default) simply has none.
 */
internal fun pluginNotes(pluginRoot: File, sdk: String): Map<String, String> {
    if (!VfoxManagement.isSdkName(sdk)) return emptyMap()
    val cache = File(File(pluginRoot, sdk), CACHE_FILE)
    if (!cache.isFile || cache.length() > CACHE_LIMIT) return emptyMap()
    val bytes = try {
        cache.readBytes()
    } catch (_: IOException) {
        return emptyMap()
    }
    return parsePluginNotes(bytes)
}

/** Extracts `version -> note` from a plugin's cached version list; see [pluginNotes]. */
internal fun parsePluginNotes(bytes: ByteArray): Map<String, String> {
    val notes = LinkedHashMap<String, String>()
    var cursor = 0
    while (true) {
        val versionStart = bytes.indexOf(recordStart, cursor) ?: break
        val versionFrom = versionStart + recordStart.size
        // Resume just inside this record, so a struct of another shape cannot hide the ones after.
        cursor = versionFrom
        val nameStart = bytes.indexOf(nameSeparator, versionFrom) ?: continue
        val noteStart = bytes.indexOf(noteSeparator, nameStart + nameSeparator.size) ?: continue
        val noteFrom = noteStart + noteSeparator.size
        val noteEnd = bytes.indexOf(quote, noteFrom) ?: break
        cursor = noteEnd + 1
        if (!bytes.startsWith(additionsTail, cursor)) continue
        val version = String(bytes, versionFrom, nameStart - versionFrom, StandardCharsets.UTF_8)
        if (version.isEmpty()) continue
        notes[version] = String(bytes, noteFrom, noteEnd - noteFrom, StandardCharsets.UTF_8)
    }
    return notes
}

/** The first index at or after [from] where [pattern] appears, or null when it does not. */
private fun ByteArray.indexOf(pattern: ByteArray, from: Int): Int? {
    if (pattern.isEmpty()) return null
    for (i in from.coerceAtLeast(0)..(size - pattern.size)) {
        var matched = true
        for (j in pattern.indices) {
            if (this[i + j] != pattern[j]) {
                matched = false
                break
            }
        }
        if (matched) return i
    }
    return null
}

/** Whether [pattern] sits at [from] exactly. */
private fun ByteArray.startsWith(pattern: ByteArray, from: Int): Boolean {
    if (from < 0 || from + pattern.size > size) return false
    for (j in pattern.indices) {
        if (this[from + j] != pattern[j]) return false
    }
    return true
}
