package com.dr5hx.vfox.core

import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

class VfoxActionLoggingTest : BasePlatformTestCase() {
    fun testProcessOutputAndOperationShareAnIdInThePluginLog() {
        val state = VfoxSettings.getInstance().state
        val previous = state.writeLogFile
        state.writeLogFile = true
        try {
            val audit = VfoxActionExecutor.plugin
            val id = runBlocking {
                audit.runSuspending("test process logging") {
                    val actionId = checkNotNull(audit.currentId)
                    withContext(Dispatchers.IO) {
                        // The test runtime JDK gives us a real, portable process with stderr output.
                        val name = if (SystemInfo.isWindows) "java.exe" else "java"
                        val executable = File(System.getProperty("java.home"), "bin/$name")
                        VfoxCliRunner(executable).execute(listOf("-version"), null)
                    }
                    actionId
                }
            }
            val lines = checkNotNull(VfoxLog.logFile()).useLines { all ->
                all.filter { "[action=$id]" in it }.toList()
            }
            assertEquals(4, lines.size)
            assertTrue(lines[0], "op: test process logging  started" in lines[0])
            assertTrue(lines[1], lines[1].endsWith("cmd: vfox -version"))
            assertTrue(lines[2], "cmd: vfox -version -> exit 0 in " in lines[2] && "stderr=" in lines[2])
            assertTrue(lines[3], "op: test process logging  succeeded in " in lines[3])
        } finally {
            state.writeLogFile = previous
        }
    }
}
