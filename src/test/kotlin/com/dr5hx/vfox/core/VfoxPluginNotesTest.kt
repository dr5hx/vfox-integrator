package com.dr5hx.vfox.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * The label vfox prints beside a release lives only in the plugin's own cached version list.
 *
 * `vfox info <sdk>@<version> --json` does not carry it, so the only way the tool window can show an
 * `LTS` among installed versions is to read that file. The file is framed by Go's gob encoding, and
 * a release may carry bundled additions, so these fixtures reproduce both — the gob bytes, and the
 * nested record shape nodejs uses for its npm companion.
 */
class VfoxPluginNotesTest {

    /** A release record exactly as the plugins write it, with optional bundled additions. */
    private fun release(version: String, note: String, additions: String = "") =
        """{"Version":"$version","Name":"java","Note":"$note","Additions":[$additions]}"""

    /** An addition record, which has no additions of its own — the shape that must not be read as a release. */
    private fun addition(version: String) =
        """{"Version":"$version","Name":"npm","Note":""}"""

    /** Wraps [records] in the gob framing that surrounds them in a real cache file. */
    private fun cache(vararg records: String): ByteArray {
        // gob's type header and record framing contain bytes that are not valid text.
        val out = StringBuilder()
        out.append('\u0003').append("gob").append('\u0001').append('\u0000')
        for (record in records) out.append('\u000f').append('\u0000').append(record)
        out.append('\u007f').append('\u0000')
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    @Test
    fun `reads each release label past the gob framing`() {
        val notes = parsePluginNotes(cache(release("25.0.2+10", "LTS"), release("27.0.1", ""), release("26.0.2+10", "JavaFX")))
        assertEquals(mapOf("25.0.2+10" to "LTS", "27.0.1" to "", "26.0.2+10" to "JavaFX"), notes)
    }

    @Test
    fun `keeps a label that contains a comma`() {
        // The java plugin writes "LTS, JavaFX" when a release is both.
        assertEquals("LTS, JavaFX", parsePluginNotes(cache(release("21.0.2+14-librca", "LTS, JavaFX")))["21.0.2+14-librca"])
    }

    @Test
    fun `a bundled addition is not mistaken for a release`() {
        // nodejs nests an npm record inside each release; only the release may appear in the result.
        val notes = parsePluginNotes(cache(release("26.14.0", "LTS", addition("11.21.3")), release("26.13.1", "LTS", addition("11.20.0"))))
        assertEquals(mapOf("26.14.0" to "LTS", "26.13.1" to "LTS"), notes)
    }

    @Test
    fun `releases after an addition stay readable`() {
        // Advancing into the addition must not swallow the release that follows it.
        val json = cache(
            release("3.0.0", "", addition("1.0.0")),
            release("2.0.0", "LTS"),
            release("1.0.0", "stable", addition("0.9.0")),
        )
        assertEquals(mapOf("3.0.0" to "", "2.0.0" to "LTS", "1.0.0" to "stable"), parsePluginNotes(json))
    }

    @Test
    fun `returns nothing for bytes that hold no records`() {
        assertTrue(parsePluginNotes("not a version list".toByteArray()).isEmpty())
        assertTrue(parsePluginNotes(ByteArray(0)).isEmpty())
    }

    @Test
    fun `reads the note file the plugin keeps beside its own files`() {
        val root = createTempDirectory("vfox-notes").toFile()
        try {
            File(root, "java").mkdirs()
            File(root, "java/.available.cache").writeBytes(cache(release("25.0.2+10", "LTS")))
            assertEquals(mapOf("25.0.2+10" to "LTS"), pluginNotes(root, "java"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `an SDK with no cached list has no labels`() {
        val root = createTempDirectory("vfox-notes").toFile()
        try {
            assertEquals(emptyMap<String, String>(), pluginNotes(root, "java"))
            // A name that could escape the plugin directory is refused rather than read.
            assertEquals(emptyMap<String, String>(), pluginNotes(root, "../java"))
            assertEquals(emptyMap<String, String>(), pluginNotes(root, "a/b"))
        } finally {
            root.deleteRecursively()
        }
    }
}
