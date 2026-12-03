package com.dr5hx.vfox.inject

import com.dr5hx.vfox.model.VfoxSdkVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/** Checks which home the project JDK, Node runtime and Go SDK initializers will use. */
class VfoxProjectSdksTest {

    @Test
    fun `the project link is preferred over a store version`() {
        val dir = createTempDirectory("vfox-psdks-link").toFile()
        val storage = createTempDirectory("vfox-psdks-store").toFile()
        try {
            val store = File(storage, "cache/nodejs/v-18.20.8/nodejs-18.20.8").apply { mkdirs() }
            val link = File(dir, ".vfox/sdks/nodejs")
            link(link, store)

            val installed = listOf(VfoxSdkVersion("nodejs", "18.20.8", home = store.absolutePath))
            // The link path is what the project and the IDE use, so it is what a write should target.
            assertEquals(link.absolutePath, VfoxProjectSdks.declaredHome(dir.absolutePath, "nodejs", installed))
        } finally {
            dir.deleteRecursively()
            storage.deleteRecursively()
        }
    }

    @Test
    fun `a project link is preferred only while it matches the effective declaration`() {
        val dir = createTempDirectory("vfox-psdks-change").toFile()
        try {
            val store = File(dir, "cache/nodejs/v-18.20.8/nodejs-18.20.8").apply { mkdirs() }
            val newer = File(dir, "cache/nodejs/v-22.1.0/nodejs-22.1.0").apply { mkdirs() }
            val link = File(dir, ".vfox/sdks/nodejs")
            link(link, store)
            val installed = listOf(
                VfoxSdkVersion("nodejs", "18.20.8", home = store.absolutePath),
                VfoxSdkVersion("nodejs", "22.1.0", home = newer.absolutePath),
            )
            val declaration = File(dir, ".tool-versions")
            declaration.writeText("nodejs 18")
            assertEquals(link.absolutePath, VfoxProjectSdks.declaredHome(dir.absolutePath, "nodejs", installed))
            declaration.writeText("nodejs 22")
            assertEquals(newer.absolutePath, VfoxProjectSdks.declaredHome(dir.absolutePath, "nodejs", installed))
            java.nio.file.Files.delete(link.toPath())
            link(link, newer)
            assertEquals(link.absolutePath, VfoxProjectSdks.declaredHome(dir.absolutePath, "nodejs", installed))
            declaration.writeText("nodejs 99")
            assertNull(VfoxProjectSdks.declaredHome(dir.absolutePath, "nodejs", installed))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a declared version binds to the installed release`() {
        val dir = createTempDirectory("vfox-psdks-prefix").toFile()
        try {
            File(dir, ".vfox.toml").writeText("[tools]\njava = \"11\"\n")
            val installed = listOf(
                VfoxSdkVersion("java", "11.0.16+8-librca", home = "/opt/java/11"),
                VfoxSdkVersion("java", "17.0.2+9-librca", home = "/opt/java/17"),
            )
            // A declaration of `11` has to resolve to the installed `11.0.16+8-librca`, or no write
            // would ever happen for a project that does not pin the exact build.
            assertEquals("/opt/java/11", VfoxProjectSdks.declaredHome(dir.absolutePath, "java", installed))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `nothing is declared for an SDK the project does not mention`() {
        val dir = createTempDirectory("vfox-psdks-none").toFile()
        try {
            File(dir, ".vfox.toml").writeText("[tools]\nnodejs = \"18.20.8\"\n")
            val installed = listOf(VfoxSdkVersion("java", "11.0.16", home = "/opt/java/11"))
            // The project says nothing about Java, so no Java write may be made.
            assertNull(VfoxProjectSdks.declaredHome(dir.absolutePath, "java", installed))
            assertNull(VfoxProjectSdks.declaredHome(dir.absolutePath, "golang", installed))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an uninstalled declaration yields nothing to write`() {
        val dir = createTempDirectory("vfox-psdks-uninstalled").toFile()
        try {
            File(dir, ".vfox.toml").writeText("[tools]\njava = \"99\"\n")
            val installed = listOf(VfoxSdkVersion("java", "11.0.16", home = "/opt/java/11"))
            // Nothing installed matches, so there is no home to point the project at.
            assertNull(VfoxProjectSdks.declaredHome(dir.absolutePath, "java", installed))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `multiple declarations choose a registered Project SDK without affecting dedicated runtimes`() {
        val dir = createTempDirectory("vfox-psdks-multiple").toFile()
        try {
            File(dir, ".tool-versions").writeText("nodejs 22\ngolang 1.24\nkotlin 2.2\npython 3.12\njava 21\n")
            val installed = listOf(
                VfoxSdkVersion("nodejs", "22.14.0", home = "/opt/node/22"),
                VfoxSdkVersion("golang", "1.24.3", home = "/opt/go/1.24"),
                VfoxSdkVersion("kotlin", "2.2.0", home = "/opt/kotlin/2.2"),
                VfoxSdkVersion("python", "3.12.9", home = "/opt/python/3.12"),
                VfoxSdkVersion("java", "21.0.6", home = "/opt/java/21"),
                VfoxSdkVersion("java", "25.0.1", home = "/opt/java/25"),
            )
            val basePath = dir.absolutePath
            val homes = VfoxProjectSdks.declaredHomes(basePath, installed)
            assertEquals("/opt/java/21", VfoxProjectSdks.selectProjectSdk(homes) { _, home -> home })
            assertEquals("/opt/python/3.12", VfoxProjectSdks.selectProjectSdk(homes) { sdk, home ->
                home.takeUnless { sdk == "java" }
            })
            assertEquals("/opt/kotlin/2.2", VfoxProjectSdks.selectProjectSdk(homes) { sdk, home ->
                home.takeIf { sdk == "kotlin" }
            })
            assertNull(VfoxProjectSdks.selectProjectSdk(homes) { sdk, home ->
                home.takeIf { sdk == "nodejs" || sdk == "golang" }
            })
            assertEquals("/opt/node/22", VfoxProjectSdks.declaredHome(basePath, "nodejs", installed))
            assertEquals("/opt/go/1.24", VfoxProjectSdks.declaredHome(basePath, "golang", installed))
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Creates a directory link at [link] pointing to [target].
     *
     * Windows needs a junction (a plain symlink requires Developer Mode or elevation); POSIX uses a
     * symlink. Both are what vfox itself creates, and both resolve through `canonicalFile`.
     */
    private fun link(link: File, target: File) {
        link.parentFile.mkdirs()
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        if (isWindows) {
            ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, target.absolutePath)
                .redirectErrorStream(true)
                .start()
                .waitFor()
        } else {
            java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath())
        }
        check(link.canonicalFile == target.canonicalFile) {
            "could not create a link at ${link.absolutePath} -> ${target.absolutePath}"
        }
    }
}
