package com.dr5hx.vfox.core

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.model.VfoxScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class VfoxScopeLinksTest {
    @get:Rule val temp = TemporaryFolder()
    private val user by lazy { temp.newFolder("user") }
    private val project by lazy { temp.newFolder("project") }
    private val storage by lazy { temp.newFolder("cache") }
    private val activate = VfoxOperation.Select("demo", "1", VfoxScope.PROJECT, true)

    private fun checkLinks(operation: VfoxOperation, global: String? = null) =
        checkManagedLinks(operation, project, user, storage, global)

    private fun conflictAt(path: File, action: () -> Unit) {
        val error = assertThrows(IllegalStateException::class.java, action)
        assertEquals(message("manage.linkConflict", path.toPath()), error.message)
    }

    private fun link(directory: File, target: File) {
        directory.parentFile.mkdirs()
        if (File.separatorChar == '\\') {
            val process = ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", directory.path, target.path)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
        } else Files.createSymbolicLink(directory.toPath(), target.toPath())
    }

    @Test fun `project and global directories must have different identities even before sdks exists`() {
        assertFalse(projectScopeAvailable(null, user))
        assertFalse(projectScopeAvailable(user, user))
        assertFalse(projectScopeAvailable(temp.root, File(temp.root, ".vfox")))
        assertTrue(projectScopeAvailable(project, user))
        val alias = File(project, ".vfox")
        link(alias, user)
        try {
            assertFalse(projectScopeAvailable(alias, user))
            assertFalse(projectScopeAvailable(project, user))
        } finally { Files.delete(alias.toPath()) }
    }

    @Test fun `project sdk directory itself can alias global sdks`() {
        val global = File(user, "sdks").apply { mkdir() }
        val alias = File(project, ".vfox/sdks")
        link(alias, global)
        try { assertFalse(projectScopeAvailable(project, user)) } finally { Files.delete(alias.toPath()) }
    }

    @Test fun `allow absent and linked entries but protect files and directories under a linked parent`() {
        File(storage, "demo/v-1/demo-1").mkdirs()
        File(storage, "demo/v-1/add-helper-1").mkdirs()
        val real = temp.newFolder("links")
        val alias = File(project, ".vfox/sdks")
        link(alias, real)
        try {
            File(real, "notes").writeText("unrelated")
            checkLinks(activate)
            val main = File(alias, "demo")
            link(main, storage)
            try {
                checkLinks(activate)
                val addition = File(alias, "add-helper")
                addition.writeText("keep")
                conflictAt(addition) { checkLinks(activate) }
                assertEquals("keep", addition.readText())
            } finally { Files.delete(main.toPath()) }
            main.mkdir()
            conflictAt(main) { checkLinks(activate) }
        } finally { Files.delete(alias.toPath()) }
    }

    @Test fun `plugin removal and unset use declared package and uninstall protects replacement additions`() {
        for ((version, addition) in listOf("1" to "first", "2" to "second")) {
            File(storage, "cache/demo/v-$version/demo-$version").mkdirs()
            File(storage, "cache/demo/v-$version/$addition-$version").mkdirs()
        }
        val links = File(user, "sdks").apply { mkdir() }
        val second = File(links, "second").apply { mkdir() }
        checkLinks(VfoxOperation.RemovePlugin("demo"), "1")
        checkLinks(VfoxOperation.Uninstall("demo", "1"), "2")
        conflictAt(second) { checkLinks(VfoxOperation.Uninstall("demo", "1"), "1") }
        conflictAt(second) { checkLinks(VfoxOperation.RemovePlugin("demo"), "2") }
        conflictAt(second) { checkLinks(activate.copy(scope = VfoxScope.GLOBAL, activate = false, expectedDeclaration = "2"), "2") }
    }

    @Test fun `an uninspectable installation path fails closed`() {
        val malformed = File(storage, "demo").apply { writeText("not a directory") }
        conflictAt(malformed) { checkLinks(activate) }
    }
}
