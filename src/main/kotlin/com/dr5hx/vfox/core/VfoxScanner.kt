package com.dr5hx.vfox.core

import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxScanIssue
import com.dr5hx.vfox.model.VfoxSdk
import com.dr5hx.vfox.model.VfoxSdkVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private val ansiSgr = Regex("""\x1B\[[0-9;:]*m""")

/** Reads `sdk -> version` lines from `vfox current`, including its colored output. */
internal fun parseCurrent(output: String): Map<String, String> = buildMap {
    for (line in ansiSgr.replace(output, "").lineSequence()) {
        val parts = line.split("->")
        if (parts.size != 2) continue
        val name = parts[0].trim()
        val version = parts[1].trim()
        if (name.isNotEmpty() && version.isNotEmpty() && version != "N/A") put(name, version)
    }
}

/**
 * Enumerates every SDK version vfox has installed on this machine.
 *
 * Two sources are combined, CLI first and disk second, because each alone is incomplete:
 *
 *  * `vfox info <sdk>@<version> --json` is authoritative — it yields the real home directory and
 *    the exact environment variables vfox would export (`JAVA_HOME`, `GOROOT`, ...). But it needs
 *    the vfox executable, and costs one process per version.
 *  * Scanning the `v-<version>` directories needs nothing but the filesystem, so SDKs stay visible
 *    even when vfox is not on `PATH` (or when it is present but the CLI has moved on).
 *
 * The version list always comes from disk (fast, and matches what `vfox list` reports); the CLI is
 * then consulted per version to enrich it with home and environment details.
 *
 * [enumerateSdks] checks `<storage>/<sdk>/v-<version>/` as well as the nested
 * `<storage>/cache/<sdk>/v-<version>/` layout found on older installations.
 */
class VfoxScanner(
    private val locator: VfoxHomeLocator = VfoxHomeLocator(),
    private val runner: VfoxCommandRunner = VfoxCliRunner(),
) {

    suspend fun scan(): VfoxScan = withContext(Dispatchers.IO) {
        val home = locator.locateHome()
            ?: return@withContext VfoxScan(error = "vfox home directory not found", issue = VfoxScanIssue.HOME_NOT_FOUND)

        val storageRoot = try {
            locator.locateSdkRoot(home)
        } catch (failure: IOException) {
            return@withContext VfoxScan(home = home.absolutePath, error = failure.toString())
        }
        val sdks = enumerateSdks(storageRoot, locator.locatePluginRoot(home))

        if (sdks.isEmpty()) {
            return@withContext VfoxScan(
                home = home.absolutePath,
                sdkRoot = storageRoot.absolutePath,
                error = "No installed SDKs found under ${storageRoot.absolutePath}",
                issue = VfoxScanIssue.EMPTY_STORAGE,
            )
        }

        val activeVersions = VfoxProjectResolver(runner).localSelections(locator.locateUserHome())
            .associate { it.sdk to it.version }
        // Read-only info probes may overlap, but never start a process for every release at once.
        // awaitAll preserves inventory order regardless of which subprocess finishes first.
        val versions = coroutineScope {
            sdks.flatMap { sdk -> sdk.versions.map { disk ->
                async(infoDispatcher) { runInterruptible { enrich(disk) } }
            } }.awaitAll()
        }.groupBy { it.sdk }
        val result = sdks.map { sdk ->
            val declared = activeVersions[sdk.name]
            sdk.copy(globalDeclaration = declared, versions = versions.getValue(sdk.name)
                .sortedWith(VERSION_ORDER_BY_VERSION).map { it.copy(active = declared == it.version) })
        }
        VfoxScan(home = home.absolutePath, sdkRoot = storageRoot.absolutePath, sdks = result)
    }

    /**
     * Discovers SDK names and their installed versions from disk.
     *
     * SDK names come from the plugin directory (which lists every SDK vfox knows about) unioned
     * with the SDK directories that actually exist, so an SDK remains visible even if its plugin was
     * removed.
     */
    private fun enumerateSdks(storageRoot: File, pluginRoot: File): List<VfoxSdk> {
        val names = LinkedHashSet<String>()
        pluginRoot.listFiles()?.filter { it.isDirectory }?.forEach { names += it.name }
        for (dir in listOf(File(storageRoot, VfoxHomeLocator.CACHE_DIR), storageRoot)) {
            dir.listFiles()?.filter { it.isDirectory }?.forEach { names += it.name }
        }

        // Release catalogues can be large. Only parse them for SDKs with an installed payload.
        val installed = names.sorted().associateWith { installedVersions(storageRoot, it) }.filterValues { it.isNotEmpty() }
        val notes = installed.keys.associateWith { pluginNotes(pluginRoot, it) }
        VfoxLog.query(
            "labels",
            notes.entries.filter { it.value.isNotEmpty() }.joinToString(", ") { "${it.key} ${it.value.size}" }
                .ifEmpty { "none" } + " from .available.cache",
        )
        return installed.map { (name, versions) ->
            val labels = notes.getValue(name)
            VfoxSdk(name, versions.map { it.copy(note = labels[it.version].orEmpty()) })
        }
    }

    /** Merges installed versions from both directory layouts, keeping each version once per SDK. */
    private fun installedVersions(storageRoot: File, sdk: String): List<VfoxSdkVersion> {
        val seen = LinkedHashSet<String>()
        val versions = ArrayList<VfoxSdkVersion>()

        for (sdkDir in locator.sdkRootCandidates(storageRoot, sdk)) {
            if (!sdkDir.isDirectory) continue
            for (entry in sdkDir.listFiles().orEmpty()) {
                if (!entry.name.startsWith(VERSION_PREFIX)) continue
                val version = entry.name.removePrefix(VERSION_PREFIX)
                val payload = locator.runtimeHome(entry, sdk, historicalScan = true) ?: continue
                if (seen.add(version)) {
                    versions += VfoxSdkVersion(sdk, version, home = payload.absolutePath, vendor = vendor(sdk, version, payload))
                }
            }
        }
        return versions
    }

    /**
     * Enriches a version with its home and environment via `vfox info --json`, falling back to the
     * on-disk layout when the CLI is unavailable or the version is not resolvable.
     */
    private fun enrich(disk: VfoxSdkVersion): VfoxSdkVersion {
        val json = runner.run(listOf("info", "${disk.sdk}@${disk.version}", "--json"), workingDirectory = null) ?: return disk
        return parseInfo(disk.sdk, disk.version, json)?.copy(note = disk.note, vendor = disk.vendor) ?: disk
    }

    /**
     * Who built an installed release, for the SDKs whose releases come from more than one place.
     *
     * Only java qualifies: its plugin names every release after the distribution, so the name
     * answers it without reading anything, and the installed JDK's own `release` file answers it
     * for a version vfox linked under a name this table cannot read. Every other SDK's plugin
     * offers a single flavour, so there is nothing to tell apart and nothing is read.
     */
    private fun vendor(sdk: String, version: String, home: File): String {
        if (sdk != JAVA) return ""
        return jdkVendor(version).takeIf { it.isNotEmpty() } ?: vendorFromRelease(home).orEmpty()
    }

    companion object {
        private val infoDispatcher = Dispatchers.IO.limitedParallelism(2)
        private const val VERSION_PREFIX = "v-"

        /** The one SDK whose releases are built by many vendors, and so the only one labelled. */
        private const val JAVA = "java"

        /** Orders discovered versions newest-first by their version string. */
        private val VERSION_ORDER_BY_VERSION = Comparator<VfoxSdkVersion> { a, b ->
            compareVersions(b.version, a.version)
        }

        /** Compares two vfox version strings segment by segment, numerically where possible. */
        fun compareVersions(a: String, b: String): Int {
            val aParts = a.split('.', '-', '+')
            val bParts = b.split('.', '-', '+')
            for (i in 0 until maxOf(aParts.size, bParts.size)) {
                val x = aParts.getOrNull(i) ?: ""
                val y = bParts.getOrNull(i) ?: ""
                val xn = x.toIntOrNull()
                val yn = y.toIntOrNull()
                val cmp = when {
                    xn != null && yn != null -> xn.compareTo(yn)
                    xn != null -> 1
                    yn != null -> -1
                    else -> x.compareTo(y)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }

        /**
         * Parses `vfox info <sdk>@<version> --json`.
         *
         * Returns null when the document is not the expected shape (vfox prints a plain-text error
         * to stdout for unknown versions).
         */
        fun parseInfo(sdk: String, version: String, json: String): VfoxSdkVersion? {
            val root = runCatching { Json.parseObject(json) }.getOrNull() ?: return null
            val home = Json.stringAt(root, "home") ?: return null
            val env = Json.objectAt(root, "env")
            return VfoxSdkVersion(
                sdk = sdk,
                version = Json.stringAt(root, "version") ?: version,
                home = home,
                paths = Json.stringListAt(env, "paths"),
                variables = Json.stringMapAt(env, "variables"),
            )
        }
    }
}
