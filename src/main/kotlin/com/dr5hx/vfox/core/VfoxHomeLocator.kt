package com.dr5hx.vfox.core

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Resolves the shared installation and the per-user configuration used by vfox. */
class VfoxHomeLocator(
    private val environment: (String) -> String? = { System.getenv(it) },
    private val userHome: String = System.getProperty("user.home"),
) {
    fun sharedHome(): File = environment("VFOX_HOME")?.takeIf { it.isNotEmpty() }?.let(::File) ?: locateUserHome()

    fun locateHome(): File? = sharedHome().takeIf { it.isDirectory }

    fun locateUserHome(): File = File(userHome, ".version-fox").takeUnless { missing(it) } ?: File(userHome, ".vfox")

    fun locateSdkRoot(home: File): File {
        val shared = readStorageSdkPath(home)
        val user = locateUserHome()
        val override = if (user != home) readStorageSdkPath(user) else null
        return override ?: shared ?: File(home, CACHE_DIR)
    }

    fun locatePluginRoot(home: File): File = File(home, "plugin")

    fun sdkRootCandidates(storageRoot: File, sdk: String): List<File> = listOf(
        File(storageRoot, sdk.lowercase()),
        File(File(storageRoot, CACHE_DIR), sdk.lowercase()),
    )

    /** Native commands select a single registry per SDK. Even an empty direct registry wins. */
    private fun registryEntries(home: File, sdk: String): List<File> {
        require(sdk.isNotEmpty() && sdk != "." && sdk != ".." && sdk.none { it in "/\\:" })
        val storage = locateSdkRoot(home)
        if (!storage.isAbsolute) throw IOException("Cannot resolve relative SDK storage for a vfox command: $storage")
        for (registry in sdkRootCandidates(storage, sdk)) {
            if (missing(registry)) continue
            return Files.newDirectoryStream(registry.toPath()).use { stream ->
                stream.map { it.toFile() }.filter { it.name.startsWith("v-") }.onEach {
                    if (it.name == "v-") throw IOException("Missing version name in $it")
                }
            }
        }
        return emptyList()
    }

    /** Includes interrupted and incomplete entries removed by the native plugin removal cascade. */
    fun storedVersionNames(home: File, sdk: String): Set<String> =
        registryEntries(home, sdk).mapTo(linkedSetOf()) { it.name.removePrefix("v-") }

    fun installedVersionNames(home: File, sdk: String, lookupPluginName: () -> String? = { null }): Set<String> {
        val metadataName = lazy(LazyThreadSafetyMode.NONE) { lookupPluginName()?.takeIf(VfoxManagement::isSdkName) }
        return registryEntries(home, sdk).filter { runtimeHome(it, sdk.lowercase(), metadataName = metadataName) != null }
            .mapTo(linkedSetOf()) { it.name.removePrefix("v-") }
    }

    internal fun runtimeHome(entry: File, sdk: String, historicalScan: Boolean = false, metadataName: Lazy<String?>? = null): File? {
        val version = entry.name.removePrefix("v-")
        if (version.isEmpty() || !entry.isDirectory) return null
        val pending = entry.resolveSibling(".${entry.name}.installing").toPath()
        if (!Files.notExists(pending, NOFOLLOW_LINKS)) return null
        return findPayload(entry, sdk, version, historicalScan, metadataName)?.takeIf { Files.notExists(pending, NOFOLLOW_LINKS) }
    }

    private fun findPayload(entry: File, sdk: String, version: String, historicalScan: Boolean, metadataName: Lazy<String?>?): File? {
        val payload = entry.resolve("$sdk-$version")
        if (payload.isDirectory) return payload
        // An aliased plugin records its metadata name in the installation receipt.
        val receipt = entry.resolve(".vfox-receipt.json")
        if (receipt.isFile) {
            val name = runCatching { Json.stringAt(Json.parseObject(receipt.readText()), "sdk") }.getOrNull()
            if (!name.isNullOrEmpty() && name.none { it in "/\\:" }) {
                return entry.resolve("$name-$version").takeIf { it.isDirectory }
            }
        }
        if (!historicalScan) {
            // Old alias installs predate receipts. The native plugin name distinguishes its runtime from additions.
            val name = metadataName?.value ?: return null
            return entry.resolve("$name-$version").takeIf { it.isDirectory }
        }
        // Receiptless aliased installations still have a version-suffixed payload. Only use this
        // heuristic for IDE discovery, where vfox info can refine the resulting home.
        val nested = entry.listFiles()?.singleOrNull { it.isDirectory && it.name.endsWith("-$version") }
        if (nested != null) return nested
        // Older flat installs expose their executables directly in the version home or its bin directory.
        return entry.takeIf { it.resolve("bin").isDirectory || it.resolve(sdk).isFile || it.resolve("$sdk.exe").isFile }
    }

    private fun readStorageSdkPath(home: File): File? {
        val config = home.resolve("config.yaml")
        if (missing(config)) return null
        return try {
            parseStorageSdkPath(Files.readString(config.toPath()))?.let(::File)
        } catch (failure: YAMLException) {
            throw IOException("Cannot parse $config", failure)
        }
    }

    // Windows can report a missing child even when its parent is a file or a dangling link.
    private fun missing(file: File): Boolean {
        if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return false
        val parent = file.absoluteFile.parentFile ?: return true
        if (!parent.isDirectory && !missing(parent)) throw IOException("Cannot access directory $parent")
        return true
    }

    companion object {
        const val CACHE_DIR = "cache"

        fun parseStorageSdkPath(yaml: String): String? {
            val options = LoaderOptions().apply { isAllowDuplicateKeys = false }
            val document = Yaml(SafeConstructor(options)).load<Any?>(yaml) ?: return null
            if (document !is Map<*, *>) throw IOException("Expected a vfox config mapping")
            val storage = document["storage"] ?: return null
            if (storage !is Map<*, *>) throw IOException("Expected a storage mapping")
            val value = storage["sdkPath"] ?: return null
            if (value !is String) throw IOException("Expected a storage.sdkPath string")
            return value.takeIf { it.isNotEmpty() }
        }
    }
}
