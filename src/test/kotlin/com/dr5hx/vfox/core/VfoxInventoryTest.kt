package com.dr5hx.vfox.core

import com.dr5hx.vfox.core.VfoxServiceImpl.Discovery
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxScanIssue
import com.dr5hx.vfox.model.VfoxSdk
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

class VfoxInventoryTest : BasePlatformTestCase() {
    private val installed = VfoxScan(sdks = listOf(VfoxSdk("java", listOf(VfoxSdkVersion("java", "21")))))

    fun testConcurrentOpensShareOnePublicationButForcedRefreshAndExpiredEntriesAreFresh() = runBlocking {
        val service = VfoxServiceImpl()
        var publications = 0
        ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(VfoxService.SCAN_COMPLETED, VfoxScanListener { publications++ })
        var discoveries = 0
        var now = 0L
        var executable = "cli-A"
        val release = CompletableDeferred<Unit>()
        suspend fun load(force: Boolean = false) = service.loadScan(force, executable, { now }) {
            discoveries++
            release.await()
            Discovery(installed, executable)
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { load() }
        val second = async(start = CoroutineStart.UNDISPATCHED) { load() }
        release.complete(Unit)
        assertFalse(first.await().reused)
        assertTrue(second.await().reused)
        assertEquals(1, publications)
        now += TimeUnit.SECONDS.toNanos(59)
        assertTrue(load().reused)
        now += TimeUnit.SECONDS.toNanos(1)
        assertFalse(load().reused) // A cache hit must not extend the TTL.
        executable = "cli-B"
        assertFalse(load().reused)
        assertFalse(load(force = true).reused)
        assertEquals("cli-B", service.executablePath())
        try {
            service.loadScan(false, "cli-C") { throw CancellationException("closed") }
            fail("expected cancellation")
        } catch (_: CancellationException) {
            assertSame(installed, service.lastScan())
            assertEquals("cli-B", service.executablePath())
        }
        assertEquals(4, discoveries)
        assertEquals(discoveries, publications)
    }

    fun testInventoryLogsActualOutcomesAndDoesNotCacheFailuresOrCancellation() = runBlocking {
        val service = VfoxServiceImpl()
        val settings = VfoxSettings.getInstance().state
        val previous = settings.writeLogFile
        settings.writeLogFile = true
        val audit = VfoxActionExecutor.plugin
        try {
            val parent = audit.runSuspending("inventory regression") {
                val id = checkNotNull(audit.currentId)
                service.loadScan(false, null) { Discovery(VfoxScan(issue = VfoxScanIssue.HOME_NOT_FOUND)) }
                service.loadScan(false, null) { Discovery(VfoxScan(error = "invalid config")) }
                val failed = service.lastScan()
                try {
                    service.loadScan(false, null) { throw CancellationException("project closed") }
                    fail("cancellation must reach the caller")
                } catch (_: CancellationException) {
                    assertSame(failed, service.lastScan())
                }
                service.loadScan(false, null) { Discovery(installed) }
                service.loadScan(false, null) { error("cache should be warm") }
                id
            }
            val log = checkNotNull(VfoxLog.logFile()).readLines()
            val results = log.filter { "parent=$parent] op: startup inventory" in it && " in " in it }
            assertEquals(5, results.size)
            listOf("skipped" to "HOME_NOT_FOUND", "failed" to "invalid config", "cancelled" to "project closed",
                "succeeded" to "SDKs=1 versions=1", "skipped" to "using cached inventory: versions=1").forEachIndexed { i, (status, detail) ->
                assertTrue(results[i], "  $status in " in results[i] && results[i].endsWith(detail))
            }
            val id = results[3].substringAfter("[action=").substringBefore(' ')
            assertTrue(log.any { "[action=$id] scan:" in it })
        } finally {
            settings.writeLogFile = previous
        }
    }
}
