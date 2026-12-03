package com.dr5hx.vfox.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import java.io.IOException
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Checks discovery against real directory trees on disk.
 *
 * This is the regression test for the layout bug that made the plugin see only golang. vfox puts
 * most SDKs under `<storage>/cache/<sdk>/v-<version>/` but at least one (golang) directly under
 * `<storage>/<sdk>/v-<version>/`; a scanner that assumes a single root silently finds only whatever
 * happens to live in that one place. The trees here mirror a real install closely — `v-` prefixes,
 * the nested `<sdk>-<version>` home directory, and a stray `.lock` file that must be ignored.
 *
 * The CLI runner is stubbed out so the test exercises enumeration, not `vfox info`.
 */
class VfoxScannerLayoutTest {

    /** A scratch install: a `home` directory plus the `vfox` storage root it points at. */
    private class Install(val dir: File) {
        val home: File = File(dir, "home")
        val storage: File = File(dir, "vfox")

        /** Builds `<root>/<sdk>/v-<version>/<sdk>-<version>/` and returns the nested home. */
        fun version(root: File, sdk: String, version: String): File {
            val nested = File(root, "$sdk/v-$version/$sdk-$version")
            nested.mkdirs()
            return nested
        }

        /** The `<storage>/cache` root, where most SDKs live. */
        val cache: File get() = File(storage, "cache")

        /**
         * Writes a `config.yaml` pointing SDK storage at [storage].
         *
         * The path is written the way vfox writes it — double-quoted with backslashes escaped —
         * because the parser under test is what has to cope with that, not a simplified form.
         */
        fun writeConfig() {
            home.mkdirs()
            val escaped = storage.absolutePath.replace("\\", "\\\\")
            File(home, "config.yaml").writeText("storage:\n    sdkPath: \"$escaped\"\n")
        }

        /** A locator pointed at [home] through `VFOX_HOME`, bypassing the real machine's state. */
        fun locator() = VfoxHomeLocator(
            environment = { if (it == "VFOX_HOME") home.absolutePath else null },
            userHome = home.absolutePath,
        )

        fun scan() = runBlocking { VfoxScanner(locator(), VfoxCommandRunner { _, _ -> null }).scan() }

        /** The plugin directory vfox would keep for [sdk], where that plugin caches its own state. */
        fun plugin(sdk: String): File = File(home, "plugin/$sdk").apply { mkdirs() }
    }

    /** A release record as the plugins write it, with optional bundled additions. */
    private fun release(version: String, note: String, addition: String = "") =
        """{"Version":"$version","Name":"java","Note":"$note","Additions":[$addition]}"""

    /** An addition record, which carries no additions of its own. */
    private fun addition(version: String) = """{"Version":"$version","Name":"npm","Note":""}"""

    /** Wraps [records] in the framing gob puts around them in a real cache file. */
    private fun cache(vararg records: String): ByteArray {
        // gob's type header and record framing are bytes, not text.
        val framing = byteArrayOf(3, 'g'.code.toByte(), 'o'.code.toByte(), 'b'.code.toByte(), 1, 0)
        val tail = byteArrayOf(127, 0)
        return framing + records.flatMap { it.toByteArray(Charsets.UTF_8).toList() }.toByteArray() + tail
    }

    private fun withInstall(body: (Install) -> Unit) {
        val dir = createTempDirectory("vfox-layout").toFile()
        try {
            body(Install(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `finds SDKs under cache and under the storage root`() = withInstall { install ->
        // The two shapes seen in the wild.
        install.version(install.cache, "nodejs", "24.14.0")
        install.version(install.cache, "java", "21.0.2")
        install.version(install.storage, "golang", "1.27.1")
        install.writeConfig()

        val scan = install.scan()

        val names = scan.sdks.map { it.name }
        assertEquals("all three SDKs should be found: $names", 3, scan.sdks.size)
        assertTrue("nodejs should be found under cache/: $names", names.contains("nodejs"))
        assertTrue("java should be found under cache/: $names", names.contains("java"))
        assertTrue("golang should be found at the storage root: $names", names.contains("golang"))
    }

    @Test
    fun `global activation follows user config across use and unuse in a shared install`() = withInstall { install ->
        install.version(install.cache, "nodejs", "24.21.0")
        install.version(install.cache, "nodejs", "20.20.2")
        install.writeConfig()
        val locator = install.locator()
        val user = locator.locateUserHome().apply { mkdirs() }
        val project = install.dir.resolve("project").apply { mkdir() }
        val selection = "[tools]\nnodejs = '20.20.2'\n"
        project.resolve(".vfox.toml").writeText(selection)
        install.home.resolve(".vfox.toml").writeText(selection)
        val runner = VfoxCommandRunner { args, _ -> if (args == listOf("current")) "nodejs -> 20.20.2" else null }
        val scanner = VfoxScanner(locator, runner)
        fun scan() = runBlocking { scanner.scan() }
        fun active() = scan().sdks.single().versions.filter { it.active }.map { it.version }

        assertEquals(emptyList<String>(), active())
        user.resolve(".tool-versions").writeText("nodejs 20.20.2\n")
        assertEquals(listOf("20.20.2"), active())
        val config = user.resolve("vfox.toml")
        config.writeText("[tools.nodejs]\nversion = '24.21.0'\n")
        assertEquals(listOf("24.21.0"), active())
        config.writeText("[tools]\nnodejs = '24'\n")
        val partial = scan().sdks.single()
        assertEquals("24", partial.globalDeclaration)
        assertEquals(null, partial.active)
        config.writeText("[tools]\nnodejs = '99'\n")
        assertEquals("99", scan().sdks.single().globalDeclaration)
        config.writeText("[tools]\n")
        assertEquals(null, scan().sdks.single().globalDeclaration)
        assertEquals(emptyList<String>(), active())
        assertEquals("20.20.2", VfoxProjectResolver(runner).localSelections(project).single().version)
    }

    @Test
    fun `labels installed versions from the plugin's cached list`() = withInstall { install ->
        install.version(install.cache, "java", "25.0.2+10")
        install.version(install.cache, "java", "21.0.7-graal")
        install.version(install.cache, "java", "17.0.2+8")
        install.version(install.cache, "nodejs", "24.21.0")
        install.writeConfig()
        // vfox keeps each release's label in the plugin's cached version list, framed in gob.
        // Each of these releases comes from a named distribution; the JDKs on disk have no release
        // file, so the vendor has to come from the version name alone.
        val java = install.plugin("java")
        java.resolve(".available.cache").writeBytes(cache(
            release("25.0.2+10", "LTS"),
            release("21.0.7-graal", "LTS"),
            release("17.0.2+8", ""),
            release("19.0.0", "LTS"),
        ))
        // nodejs nests its npm companion inside each release; that record must not become a row.
        install.plugin("nodejs").resolve(".available.cache").writeBytes(cache(
            release("24.21.0", "", addition("11.19.0")),
        ))

        val sdks = install.scan().sdks.associateBy { it.name }

        val javaVersions = sdks.getValue("java").versions.associate { it.version to it.note }
        assertEquals("LTS", javaVersions["25.0.2+10"])
        assertEquals("LTS", javaVersions["21.0.7-graal"])
        assertEquals("", javaVersions["17.0.2+8"])
        // A release the machine does not have must not appear just because the list names it.
        assertEquals(3, javaVersions.size)
        val nodejs = sdks.getValue("nodejs").versions
        assertEquals(listOf("24.21.0"), nodejs.map { it.version })
        assertEquals("", nodejs.single().note)
    }

    @Test
    fun `names the JDK vendor of an installed version and leaves other SDKs alone`() = withInstall { install ->
        install.version(install.cache, "java", "21.0.2+13")
        install.version(install.cache, "java", "21.0.7-graal")
        install.version(install.cache, "nodejs", "24.21.0")
        install.writeConfig()
        val java = install.plugin("java")
        java.resolve(".available.cache").writeBytes(cache(
            release("21.0.2+13", "LTS"),
            release("21.0.7-graal", "LTS"),
        ))

        val sdks = install.scan().sdks.associateBy { it.name }

        val javaVersions = sdks.getValue("java").versions.associate { it.version to it.vendor }
        assertEquals("OpenJDK", javaVersions["21.0.2+13"])
        assertEquals("GraalVM", javaVersions["21.0.7-graal"])
        // nodejs releases all come from one place, so nothing is labelled.
        assertEquals("", sdks.getValue("nodejs").versions.single().vendor)
    }

    @Test
    fun `reads every installed version, newest first`() = withInstall { install ->
        install.version(install.cache, "nodejs", "14.21.3")
        install.version(install.cache, "nodejs", "24.14.0")
        install.version(install.cache, "nodejs", "20.20.2")
        install.writeConfig()

        val nodejs = install.scan().sdks.first { it.name == "nodejs" }

        assertEquals("all three versions should be read", 3, nodejs.versions.size)
        // Newest first, compared numerically (24 > 20 > 14), not lexically.
        assertEquals(listOf("24.14.0", "20.20.2", "14.21.3"), nodejs.versions.map { it.version })
    }

    @Test
    fun `info probes overlap within a fixed budget and preserve order and metadata`() = withInstall { install ->
        (1..6).forEach { install.version(install.cache, "demo", it.toString()) }
        install.writeConfig()
        val slots = CountDownLatch(2)
        val peak = AtomicInteger()
        val active = AtomicInteger()
        val calls = AtomicInteger()
        val runner = VfoxCommandRunner { args, _ ->
            calls.incrementAndGet()
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            try {
                slots.countDown()
                assertTrue("expected two overlapping info probes", slots.await(5, TimeUnit.SECONDS))
                val release = args[1].substringAfter('@')
                """{"home":"/sdk/$release","env":{"variables":{"VERSION":"$release"}}}"""
            } finally { active.decrementAndGet() }
        }
        val versions = runBlocking { VfoxScanner(install.locator(), runner).scan() }.allVersions()
        assertEquals(6, calls.get())
        assertEquals(2, peak.get())
        assertEquals((6 downTo 1).map(Int::toString), versions.map { it.version })
        versions.forEach { assertEquals(it.version, it.variables["VERSION"]); assertEquals("/sdk/${it.version}", it.home) }
    }

    @Test
    fun `cancelling a scan interrupts running info probes`() = withInstall { install ->
        install.version(install.cache, "demo", "1")
        install.writeConfig()
        val started = CompletableDeferred<Unit>()
        val stopped = CountDownLatch(1)
        val runner = VfoxCommandRunner { _, _ ->
            started.complete(Unit)
            try { Thread.sleep(15_000); error("probe was not interrupted") } finally { stopped.countDown() }
        }
        runBlocking {
            withTimeout(5_000) {
                val scan = async { VfoxScanner(install.locator(), runner).scan() }
                started.await()
                scan.cancelAndJoin()
                assertEquals(0L, stopped.count)
            }
        }
    }

    @Test
    fun `a version is not listed twice when it exists in both layouts`() = withInstall { install ->
        // Deliberately place the same version in both candidate locations.
        install.version(install.cache, "java", "21.0.2")
        install.version(install.storage, "java", "21.0.2")
        install.writeConfig()

        val java = install.scan().sdks.first { it.name == "java" }

        assertEquals("a version present in both layouts must appear once", 1, java.versions.size)
    }

    @Test
    fun `interrupted installs are only included in removal confirmation`() = withInstall { install ->
        install.writeConfig()
        val registry = install.storage.resolve("demo")
        install.version(install.storage, "demo", "1.2")
        install.version(install.storage, "demo", "2.0")
        registry.resolve(".v-2.0.installing").writeText("")
        registry.resolve("v-3.0").mkdir()
        registry.resolve("v-4.0/demo-other").mkdirs()
        registry.resolve(".v-1.2.lock").writeText("")
        val locator = install.locator()
        assertEquals(listOf("1.2"), install.scan().sdks.single().versions.map { it.version })
        assertEquals(setOf("1.2"), locator.installedVersionNames(install.home, "demo"))
        assertEquals(setOf("1.2", "2.0", "3.0", "4.0"), locator.storedVersionNames(install.home, "demo"))
    }

    @Test
    fun `native commands use one registry even when direct registry is empty`() = withInstall { install ->
        install.writeConfig()
        install.version(install.cache, "demo", "old")
        val locator = install.locator()
        assertEquals(setOf("old"), locator.installedVersionNames(install.home, "demo"))
        val direct = install.storage.resolve("demo")
        direct.mkdir()
        assertEquals(emptySet<String>(), locator.storedVersionNames(install.home, "demo"))
        direct.delete()
        direct.writeText("not a registry")
        assertThrows(IOException::class.java) { locator.storedVersionNames(install.home, "demo") }
    }

    @Test
    fun `receipt aliases use the named payload and legacy flat homes remain discoverable`() = withInstall { install ->
        install.writeConfig()
        val alias = install.storage.resolve("alias/v-1.0")
        val payload = alias.resolve("demo-1.0").apply { mkdirs() }
        alias.resolve(".vfox-receipt.json").writeText("""{"sdk":"demo","version":"1.0"}""")
        val flat = install.storage.resolve("flat/v-2.0")
        flat.resolve("bin").mkdirs()
        val scanned = install.scan().sdks.associate { it.name to it.versions.single().home }
        assertEquals(mapOf("alias" to payload.absolutePath, "flat" to flat.absolutePath), scanned)
        assertEquals(setOf("1.0"), install.locator().installedVersionNames(install.home, "alias"))
        payload.delete()
        assertEquals(emptySet<String>(), install.locator().installedVersionNames(install.home, "alias"))
    }

    @Test
    fun `ignores lock files and stray directories`() = withInstall { install ->
        install.version(install.cache, "nodejs", "24.14.0")
        // Real installs leave these behind; neither is a version.
        val nodeDir = File(install.cache, "nodejs")
        File(nodeDir, ".v-20.20.2.lock").writeText("")
        File(nodeDir, "downloads").mkdirs()
        install.writeConfig()

        val nodejs = install.scan().sdks.first { it.name == "nodejs" }

        assertEquals(listOf("24.14.0"), nodejs.versions.map { it.version })
    }

    @Test
    fun `resolves the nested home directory for a version`() = withInstall { install ->
        val expected = install.version(install.cache, "nodejs", "24.14.0")
        install.writeConfig()

        val nodejs = install.scan().sdks.first { it.name == "nodejs" }.versions.first()

        assertEquals(
            "home should be the nested <sdk>-<version> directory",
            expected.absolutePath,
            nodejs.home,
        )
    }

    @Test
    fun `reports an error rather than an empty success when nothing is installed`() = withInstall { install ->
        install.writeConfig()

        val scan = install.scan()

        assertTrue("an empty scan should stay empty", scan.isEmpty)
        assertTrue("an empty scan should explain itself", scan.error != null)
    }
}
