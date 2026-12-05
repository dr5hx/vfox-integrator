package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

class VfoxMavenWrapperUpdateTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    private val original = "# keep\ndistributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.8/apache-maven-3.9.8-bin.zip\nwrapperSha256Sum=keep\n"

    fun testConfirmedProjectChangeIsSavedAndAllResultsAreAudited() = fixture {
        val audit = VfoxActionExecutor.plugin
        val parent = audit.runSuspending("test wrapper menu") {
            val id = checkNotNull(audit.currentId)
            assertEquals("cancelled", update { _, _ -> false }.status)
            assertEquals(original, diskText())
            assertEquals("succeeded", update { from, to ->
                assertEquals("3.9.8", from)
                assertEquals("3.9.9", to)
                true
            }.status)
            assertEquals(original.replace("3.9.8", "3.9.9"), diskText())
            assertEquals("skipped", update { _, _ -> error("no prompt for an identical version") }.status)
            id
        }
        val lines = checkNotNull(VfoxLog.logFile()).useLines { sequence ->
            sequence.filter { "parent=$parent] op: update Maven Wrapper maven@3.9.9" in it }.toList()
        }
        assertEquals(lines.toString(), 6, lines.size)
        for ((pair, state) in lines.chunked(2).zip(listOf("cancelled", "succeeded", "skipped"))) {
            assertEquals(pair[0].substringAfter("[action=").substringBefore(']'), pair[1].substringAfter("[action=").substringBefore(']'))
            assertTrue(pair[0], pair[0].endsWith("  started"))
            assertTrue(pair[1], "  $state in " in pair[1])
            assertFalse(pair[1], "https://" in pair[1])
        }
    }

    fun testExternalChangeDuringConfirmationIsNotOverwritten() = fixture {
        val changed = "$original# another edit\n"
        val result = update { _, _ ->
            withContext(Dispatchers.IO) { writeText(changed) }
            true
        }
        assertEquals("skipped", result.status)
        assertEquals("Maven Wrapper file changed after confirmation", result.detail)
        assertEquals(changed, diskText())
    }

    fun testChecksumPinAndUnsavedDocumentAreNotTouched() = fixture {
        val pinned = "$original\ndistributionSha256Sum=keep\n"
        withContext(Dispatchers.IO) { writeText(pinned) }
        assertTrue(update { _, _ -> error("must not prompt for a pinned checksum") }.detail.contains("SHA-256"))
        assertEquals(pinned, diskText())
        val manager = FileDocumentManager.getInstance()
        val file = withContext(Dispatchers.IO) { LocalFileSystem.getInstance().refreshAndFindFileByIoFile(this@fixture)!! }
        val document = readAction { manager.getDocument(file)!! }
        withContext(Dispatchers.EDT) {
            WriteCommandAction.runWriteCommandAction(project, Runnable { document.insertString(0, "# unsaved\n") })
        }
        try {
            assertTrue(update { _, _ -> error("must not prompt for unsaved edits") }.detail.contains("save the Maven Wrapper file"))
            assertEquals(pinned, diskText())
        } finally {
            withContext(Dispatchers.EDT) { manager.saveDocumentAsIs(document) }
        }
    }

    fun testReadOnlyWrapperReportsFailureAndIsNotModified() = fixture {
        val file = withContext(Dispatchers.IO) { LocalFileSystem.getInstance().refreshAndFindFileByIoFile(this@fixture)!! }
        withContext(Dispatchers.EDT) { WriteAction.run<RuntimeException> { file.setWritable(false) } }
        try {
            val audit = VfoxActionExecutor.plugin
            val parent = audit.runSuspending("test read-only wrapper") {
                val id = checkNotNull(audit.currentId)
                val result = update { _, _ -> true }
                assertEquals("failed", result.status)
                assertEquals("Maven Wrapper file is read-only", result.detail)
                id
            }
            assertEquals(original, diskText())
            val line = checkNotNull(VfoxLog.logFile()).useLines { sequence ->
                sequence.single { "parent=$parent] op: update Maven Wrapper maven@3.9.9  failed in " in it }
            }
            assertTrue(line, "Maven Wrapper file is read-only" in line)
        } finally {
            withContext(Dispatchers.EDT) { WriteAction.run<RuntimeException> { file.setWritable(true) } }
        }
    }

    private suspend fun update(confirm: suspend (String, String) -> Boolean) = VfoxActionExecutor.plugin.runSuspending(
        "update Maven Wrapper maven@3.9.9", summarize = { it },
    ) { VfoxMavenWrapperUpdate.update(project, "3.9.9", confirm) }

    private suspend fun File.diskText(): String = withContext(Dispatchers.IO) { readText() }

    private fun fixture(block: suspend File.() -> Unit) = runBlocking {
        val state = VfoxSettings.getInstance().state
        val previous = state.writeLogFile
        val root = File(checkNotNull(project.basePath))
        val file = File(root, VfoxMavenWrapper.PROPERTIES_PATH)
        val created = listOf(root, file.parentFile.parentFile, file.parentFile).filter { it.mkdirs() }
        check(!file.exists())
        try {
            state.writeLogFile = true
            withContext(Dispatchers.IO) { file.writeText(original) }
            file.block()
        } finally {
            withContext(Dispatchers.IO) {
                LocalFileSystem.getInstance().findFileByIoFile(file)?.let { ManagingFS.getInstance().flushPendingUpdates(it) }
                file.delete()
                created.asReversed().forEach { it.delete() }
                LocalFileSystem.getInstance().refreshIoFiles(listOf(file))
            }
            state.writeLogFile = previous
        }
    }
}
