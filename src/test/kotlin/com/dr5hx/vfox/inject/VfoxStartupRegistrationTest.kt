package com.dr5hx.vfox.inject

import com.dr5hx.vfox.VfoxStartupActivity
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxSdk
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class VfoxStartupRegistrationTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    fun testStartupRegistersRealJdkOnceAndLogsItsResult() = runBlocking {
        val startup = VfoxStartupActivity()
        val state = VfoxSettings.getInstance().state
        val disabled = state.disabledSdks.toSet()
        val defaults = state.applyProjectSdkDefaults
        val balloons = state.notifyOnDetect
        val logging = state.writeLogFile
        val version = VfoxSdkVersion("java", "startup-test", home = System.getProperty("java.home"))
        val scan = VfoxScan(sdks = listOf(VfoxSdk("java", listOf(version))))
        val table = ProjectJdkTable.getInstance()
        try {
            state.writeLogFile = true
            state.applyProjectSdkDefaults = false
            state.notifyOnDetect = false
            val parent = VfoxActionExecutor.plugin.runSuspending("startup registration regression") {
                val id = checkNotNull(VfoxActionExecutor.plugin.currentId)
                withContext(Dispatchers.IO) {
                    startup.completeStartup(project, VfoxScan())
                    state.disabledSdks.addAll(VfoxSdkCatalog.registrablePlugins())
                    startup.completeStartup(project, scan)
                    state.disabledSdks.remove("java")
                    startup.completeStartup(project, scan)
                    startup.completeStartup(project, scan)

                    var cancel = false
                    val injector = object : SdkInjector {
                        override val sdkName = "java"
                        override suspend fun register(version: VfoxSdkVersion): InjectResult {
                            if (cancel) throw CancellationException("project closed")
                            return InjectResult.FAILED
                        }
                    }
                    withContext(Dispatchers.EDT) {
                        ExtensionTestUtil.maskExtensions(SdkInjector.EP_NAME, listOf(injector), testRootDisposable)
                    }
                    startup.completeStartup(project, scan)
                    cancel = true
                    try {
                        startup.completeStartup(project, scan)
                        fail("registration cancellation must reach the caller")
                    } catch (_: CancellationException) {
                        // The caller is still active; the action log must say cancelled, not failed.
                    }
                }
                id
            }
            val lines = checkNotNull(VfoxLog.logFile()).readLines().filter {
                "parent=$parent] op: startup SDK registration" in it && " in " in it
            }
            assertEquals(lines.toString(), 6, lines.size)
            assertTrue(lines[0], "skipped" in lines[0] && "empty inventory" in lines[0])
            assertTrue(lines[1], "skipped" in lines[1] && "disabled" in lines[1])
            assertTrue(lines[2], "succeeded" in lines[2] && "1 added" in lines[2])
            assertTrue(lines[3], "succeeded" in lines[3] && "1 already present" in lines[3])
            assertTrue(lines[4], "failed in" in lines[4] && "1 failed" in lines[4])
            assertTrue(lines[5], "cancelled in" in lines[5] && "project closed" in lines[5])
        } finally {
            withContext(Dispatchers.EDT) {
                WriteAction.run<RuntimeException> {
                    table.allJdks.filter { it.name == version.displayName }.forEach(table::removeJdk)
                }
            }
            state.disabledSdks.clear()
            state.disabledSdks.addAll(disabled)
            state.applyProjectSdkDefaults = defaults
            state.notifyOnDetect = balloons
            state.writeLogFile = logging
        }
    }
}
