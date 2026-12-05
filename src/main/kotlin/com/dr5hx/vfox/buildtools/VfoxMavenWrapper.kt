package com.dr5hx.vfox.buildtools

import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException
import java.util.Properties

/** Plans a narrow edit of an existing Maven Wrapper, not a change to vfox or Maven home. */
internal object VfoxMavenWrapper {
    const val PROPERTIES_PATH = ".mvn/wrapper/maven-wrapper.properties"
    private const val VERSION = "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9]+(?:[.-][a-zA-Z0-9]+)*)?"
    private val versionPattern = Regex(VERSION)
    private val urlProperty = Regex("(?m)^[ \\t]*distributionUrl[ \\t]*=[ \\t]*([^ \\t\\r\\n]+)[ \\t]*$")
    private const val ARCHIVE_NAME = "apache-maven-($VERSION)(-bin\\.(?:zip|tar\\.gz))"
    private val repositoryPath = Regex("(.*/org/apache/maven/apache-maven/)($VERSION)/$ARCHIVE_NAME")
    private val archivePath = Regex("(.*/maven/maven-)([0-9]+)/($VERSION)/binaries/$ARCHIVE_NAME")

    fun isReleaseVersion(version: String): Boolean = versionPattern.matches(version) &&
        !version.endsWith("-SNAPSHOT", ignoreCase = true)

    sealed interface Plan {
        data class Edit(val from: String, val to: String, val range: IntRange, val value: String) : Plan
        data class Skip(val reason: String) : Plan
    }

    fun plan(text: String, version: String): Plan {
        if (!isReleaseVersion(version)) return Plan.Skip("not an exact Maven release version")
        var assignments = 0
        var checksumPinned = false
        val properties = object : Properties() {
            override fun put(key: Any, value: Any): Any? {
                if (key == "distributionUrl") assignments++
                if (key == "distributionSha256Sum" && (value as? String)?.isNotBlank() == true) checksumPinned = true
                return super.put(key, value)
            }
        }
        val body = text.removePrefix("\uFEFF")
        try {
            properties.load(StringReader(body))
        } catch (_: IllegalArgumentException) {
            return Plan.Skip("invalid Maven Wrapper properties")
        }
        val entry = urlProperty.findAll(body).singleOrNull()?.groups?.get(1)
        val value = properties.getProperty("distributionUrl")
        if (assignments != 1 || entry == null || value == null ||
            (entry.value != value && entry.value.replaceFirst("https\\:", "https:") != value)) {
            return Plan.Skip("expected one single-line distributionUrl assignment")
        }
        val url = try { URI(value) } catch (_: URISyntaxException) { null }
        val path = url?.rawPath
        if (url?.scheme != "https" || url.host == null || url.rawUserInfo != null ||
            url.rawQuery != null || url.rawFragment != null || path.isNullOrEmpty()) {
            return Plan.Skip("unsupported Maven distribution URL")
        }
        val (previous, replacement) = replacementPath(path, version) ?: return Plan.Skip("unsupported Maven distribution layout")
        if (previous == version) return Plan.Skip("Maven Wrapper already uses $version")
        if (checksumPinned) {
            return Plan.Skip("distribution SHA-256 is pinned; update the URL and checksum together")
        }
        val start = entry.range.first + (text.length - body.length)
        return Plan.Edit(previous, version, start until (start + entry.value.length), entry.value.dropLast(path.length) + replacement)
    }

    private fun replacementPath(path: String, version: String): Pair<String, String>? {
        repositoryPath.matchEntire(path)?.let {
            val (prefix, directory, fileVersion, suffix) = it.destructured
            if (directory != fileVersion) return null
            return fileVersion to "$prefix$version/apache-maven-$version$suffix"
        }
        archivePath.matchEntire(path)?.let {
            val (prefix, major, directory, fileVersion, suffix) = it.destructured
            if (directory != fileVersion || major != fileVersion.substringBefore('.')) return null
            return fileVersion to "$prefix${version.substringBefore('.')}/$version/binaries/apache-maven-$version$suffix"
        }
        return null
    }
}
