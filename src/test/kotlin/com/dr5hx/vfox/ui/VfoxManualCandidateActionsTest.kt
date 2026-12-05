package com.dr5hx.vfox.ui

import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.inject.VfoxManualCandidateList
import com.dr5hx.vfox.inject.VfoxManualPath
import com.dr5hx.vfox.inject.VfoxManualPathKind
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory

class VfoxManualCandidateActionsTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    fun testCopyCancelMissingAndClipboardFailureAreAuditedWithoutLoggingPaths() = runBlocking {
        val dir = createTempDirectory("vfox-candidate-action").toFile()
        val executable = File(dir, if (SystemInfo.isWindows) "php.exe" else "php").apply {
            writeText("")
            if (!SystemInfo.isWindows) check(setExecutable(true))
        }
        val version = VfoxSdkVersion("php", "8.4.2", home = dir.path)
        val copied = ArrayList<String>()
        val settings = VfoxSettings.getInstance().state
        val oldLogging = settings.writeLogFile
        val audit = VfoxActionExecutor.plugin
        fun binary(choices: VfoxManualCandidateList): VfoxManualPath = choices.paths.single { it.kind == VfoxManualPathKind.EXECUTABLE }
        suspend fun run(choose: (VfoxManualCandidateList) -> VfoxManualPath?, copy: (String) -> Unit = { copied.add(it) }) =
            audit.runSuspending("copy manual candidate php@8.4.2", summarize = { it }) {
                pickAndCopyManualCandidate(version, choose, copy)
            }
        try {
            settings.writeLogFile = true
            val parent = audit.runSuspending("test manual candidate actions") {
                val id = checkNotNull(audit.currentId)
                assertEquals("succeeded", run(::binary) {
                    assertTrue(ApplicationManager.getApplication().isDispatchThread)
                    copied.add(it)
                }.status)
                assertEquals("cancelled", run({ null }).status)
                try {
                    run(::binary) { throw IllegalStateException("clipboard unavailable") }
                    fail("clipboard error must reach the caller")
                } catch (_: IllegalStateException) {
                    // The action executor records the error before the UI handles it.
                }
                assertEquals("skipped", run({ choices -> binary(choices).also { check(executable.delete()) } }).status)
                id
            }
            assertEquals(listOf(executable.canonicalPath), copied)
            val lines = checkNotNull(VfoxLog.logFile()).useLines { all ->
                all.filter { "parent=$parent] op: copy manual candidate php@8.4.2" in it }.toList()
            }
            assertEquals(lines.toString(), 8, lines.size)
            for ((pair, status) in lines.chunked(2).zip(listOf("succeeded", "cancelled", "failed", "skipped"))) {
                assertEquals(pair[0].substringAfter("[action=").substringBefore(']'), pair[1].substringAfter("[action=").substringBefore(']'))
                assertTrue(pair[1], "  $status in " in pair[1])
                assertFalse(pair[1], dir.name in pair[1])
            }
        } finally {
            settings.writeLogFile = oldLogging
            dir.deleteRecursively()
        }
    }
}
