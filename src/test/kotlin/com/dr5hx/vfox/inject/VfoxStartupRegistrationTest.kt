package com.dr5hx.vfox.inject

import com.dr5hx.vfox.VfoxStartupActivity
import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.core.VfoxServiceImpl
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxSdk
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

class VfoxStartupRegistrationTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    fun testRegisteredJdkUsesTheSameProjectWriteAndAuditAsBuildTools() = runBlocking {
        val root = File(checkNotNull(project.basePath))
        val createdRoot = root.mkdirs()
        val declaration = File(root, ".tool-versions")
        check(!declaration.exists())
        val settings = VfoxSettings.getInstance()
        val state = settings.state
        val oldOptions = Triple(state.applyProjectSdkDefaults, state.writeLogFile, settings.isRegistrationEnabled("java"))
        val service = VfoxService.getInstance() as VfoxServiceImpl
        val previousScan = service.lastScan()
        val previousSdk = readAction { ProjectRootManager.getInstance(project).projectSdk }
        val version = VfoxSdkVersion("java", "project-sync-test", home = System.getProperty("java.home"))
        val scan = VfoxScan(sdks = listOf(VfoxSdk("java", listOf(version))))
        try {
            state.writeLogFile = true
            state.applyProjectSdkDefaults = false
            settings.setRegistrationEnabled("java", true)
            declaration.writeText("java ${version.version}\n")
            service.record(scan)
            VfoxStartupActivity.registerScan(project, scan)
            val audit = VfoxActionExecutor.plugin
            val parent = audit.runSuspending("test SDK project activation") {
                val id = checkNotNull(audit.currentId)
                VfoxProjectSync.refresh(project, "java")
                assertSame(previousSdk, readAction { ProjectRootManager.getInstance(project).projectSdk })
                state.applyProjectSdkDefaults = true
                VfoxProjectSync.refresh(project, "java")
                assertEquals(version.displayName, readAction { ProjectRootManager.getInstance(project).projectSdk?.name })
                VfoxProjectSync.refresh(project, "java")
                id
            }
            val results = checkNotNull(VfoxLog.logFile()).useLines { lines ->
                lines.filter { "parent=$parent] op: apply project java@project-sync-test" in it && " in " in it }.toList()
            }
            assertEquals(results.toString(), 3, results.size)
            assertTrue(results[0], "skipped" in results[0] && "integration disabled" in results[0])
            assertTrue(results[1], "succeeded" in results[1] && "project SDK updated (java)" in results[1])
            assertTrue(results[2], "skipped" in results[2] && "already matches" in results[2])
        } finally {
            withContext(Dispatchers.EDT) {
                WriteAction.run<RuntimeException> {
                    ProjectRootManager.getInstance(project).setProjectSdk(previousSdk)
                    val table = ProjectJdkTable.getInstance()
                    table.allJdks.filter { it.name == version.displayName }.forEach(table::removeJdk)
                }
            }
            declaration.delete()
            if (createdRoot) root.delete()
            service.record(previousScan ?: VfoxScan())
            state.applyProjectSdkDefaults = oldOptions.first
            state.writeLogFile = oldOptions.second
            settings.setRegistrationEnabled("java", oldOptions.third)
        }
    }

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
