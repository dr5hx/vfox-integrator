package com.dr5hx.vfox.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import java.io.IOException
import org.junit.Test
import kotlin.io.path.createTempDirectory

class VfoxHomeLocatorTest {

    @Test
    fun `prefers VFOX_HOME when set`() {
        val temp = createTempDirectory("vfox-home").toFile()
        try {
            // VFOX_HOME is the only environment-based source, and the most explicit one.
            val locator = VfoxHomeLocator(
                environment = { if (it == "VFOX_HOME") temp.absolutePath else null },
                userHome = "/nonexistent",
            )
            assertEquals(temp.canonicalFile, locator.locateHome()?.canonicalFile)
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun `falls back to dot-vfox in user home`() {
        val userHome = createTempDirectory("fake-user-home").toFile()
        try {
            val dotVfox = java.io.File(userHome, ".vfox").apply { mkdirs() }
            val locator = VfoxHomeLocator(environment = { null }, userHome = userHome.absolutePath)
            assertEquals(dotVfox.canonicalFile, locator.locateHome()?.canonicalFile)
        } finally {
            userHome.deleteRecursively()
        }
    }

    @Test
    fun `per-user config prefers legacy home and is independent of shared root`() {
        val user = createTempDirectory("vfox-user").toFile()
        try {
            val shared = user.resolve("shared").apply { mkdir() }
            val locator = VfoxHomeLocator({ shared.path }, user.path)
            val modern = user.resolve(".vfox")
            assertEquals(modern, locator.locateUserHome())
            modern.mkdir()
            val legacy = user.resolve(".version-fox").apply { mkdir() }
            assertEquals(legacy, locator.locateUserHome())
            assertEquals(shared, locator.locateHome())
        } finally {
            user.deleteRecursively()
        }
    }

    @Test
    fun `returns null when no candidate exists`() {
        val locator = VfoxHomeLocator(environment = { null }, userHome = "/definitely/not/here")
        assertNull(locator.locateHome())
    }

    @Test
    fun `defaults SDK storage to the home cache when sdkPath is unset`() {
        val home = createTempDirectory("vfox-home").toFile()
        try {
            val locator = VfoxHomeLocator({ null }, home.path)
            val cache = home.resolve("cache")
            assertEquals(cache, locator.locateSdkRoot(home))

            home.resolve("config.yaml").writeText("storage:\n    sdkPath: \"\"\n")
            assertEquals(cache, locator.locateSdkRoot(home))
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun `parses storage sdkPath from config yaml`() {
        val yaml = """
            proxy:
                url: ""
            storage:
                sdkPath: "D:\\vfox"
            registry:
                address: ""
        """.trimIndent()
        assertEquals("D:\\vfox", VfoxHomeLocator.parseStorageSdkPath(yaml))
    }

    @Test
    fun `explicit new shared home never falls back to the user cache`() {
        val user = createTempDirectory("vfox-user").toFile()
        try {
            val shared = user.resolve("new.shared")
            val locator = VfoxHomeLocator({ shared.path }, user.path)
            locator.locateUserHome().resolve("cache/java/v-21").mkdirs()
            assertNull(locator.locateHome())
            assertEquals(shared, locator.sharedHome())
            assertEquals(emptySet<String>(), locator.storedVersionNames(shared, "java"))
        } finally {
            user.deleteRecursively()
        }
    }

    @Test
    fun `user override wins and empty user setting inherits shared path`() {
        val user = createTempDirectory("vfox-user").toFile()
        try {
            val shared = user.resolve("shared").apply { mkdir() }
            val locator = VfoxHomeLocator({ shared.path }, user.path)
            val config = locator.locateUserHome().apply { mkdir() }.resolve("config.yaml")
            val override = user.resolve("my.sdk #1")
            val base = user.resolve("shared.sdk")
            shared.resolve("config.yaml").writeText("storage: {sdkPath: '${base.path}'}")
            config.writeText("storage:\n  sdkPath: '${override.path}' # comment")
            assertEquals(override, locator.locateSdkRoot(shared))
            config.writeText("storage: {sdkPath: ''}")
            assertEquals(base, locator.locateSdkRoot(shared))
            config.writeText("storage: [")
            assertThrows(IOException::class.java) { locator.storedVersionNames(shared, "java") }
            config.writeText("storage: {sdkPath: '/one', sdkPath: '/two'}")
            assertThrows(IOException::class.java) { locator.storedVersionNames(shared, "java") }
            config.delete()
            config.mkdir()
            assertThrows(IOException::class.java) { locator.storedVersionNames(shared, "java") }
        } finally {
            user.deleteRecursively()
        }
    }

    @Test
    fun `parses unquoted storage sdkPath with forward slashes`() {
        val yaml = "storage:\n    sdkPath: /opt/vfox\n"
        assertEquals("/opt/vfox", VfoxHomeLocator.parseStorageSdkPath(yaml))
    }

    @Test
    fun `ignores a sdkPath key outside the storage block`() {
        val yaml = "other:\n    sdkPath: /should/not/match\n"
        assertNull(VfoxHomeLocator.parseStorageSdkPath(yaml))
    }

    @Test
    fun `returns null when storage block has no sdkPath`() {
        val yaml = "storage:\n    other: 1\n"
        assertNull(VfoxHomeLocator.parseStorageSdkPath(yaml))
    }

    @Test
    fun `skips comments and blank lines`() {
        val yaml = "# comment\nstorage:\n    # inner comment\n    sdkPath: D:/vfox\n"
        assertEquals("D:/vfox", VfoxHomeLocator.parseStorageSdkPath(yaml))
    }
}
