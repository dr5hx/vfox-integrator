package com.dr5hx.vfox.inject

import com.dr5hx.vfox.inject.node.mergeNodePaths
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class VfoxRegistrationTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    fun testDuplicatePathsSkipPreparationAndConcurrentChangeDoesNotAddTwice() = runBlocking {
        val app = ApplicationManager.getApplication()
        val homes = mutableListOf<String>()
        val prepared = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var additions = 0
        fun snapshot(): List<String> {
            assertTrue(app.isDispatchThread)
            return homes.toList()
        }
        suspend fun register(wait: Boolean) = withContext(Dispatchers.IO) {
            registerHome("/sdk", ::snapshot) {
                assertFalse(app.isDispatchThread)
                if (wait) { prepared.complete(Unit); finish.await() }
                val commit: () -> Unit = {
                    assertTrue(app.isDispatchThread && app.isWriteAccessAllowed)
                    homes += "/sdk"
                    additions++
                }
                commit
            }
        }
        withTimeout(15_000) {
            val first = async { register(wait = true) }
            prepared.await()
            assertEquals(InjectResult.ADDED, register(wait = false))
            finish.complete(Unit)
            assertEquals(InjectResult.ALREADY_PRESENT, first.await())
        }
        assertEquals(InjectResult.ALREADY_PRESENT, registerHome("/sdk/", ::snapshot) { error("unnecessary SDK probe") })
        assertEquals(1, additions)
    }

    fun testNodeListMergedOnceWithoutLosingConcurrentEdits() = runBlocking {
        var snapshots = 0
        val outcomes = mergeNodePaths(listOf("/a", "/b", "/b/", null), listOf("/user")) { expected, additions ->
            if (snapshots++ == 0) {
                assertEquals(listOf("/a", "/b"), additions)
                listOf("/user-edited", "/a")
            } else {
                assertEquals(listOf("/user-edited", "/a"), expected)
                assertEquals(listOf("/b"), additions)
                null
            }
        }
        assertEquals(listOf(InjectResult.ALREADY_PRESENT, InjectResult.ADDED, InjectResult.ALREADY_PRESENT, InjectResult.SKIPPED), outcomes)
        assertEquals(2, snapshots)
        assertEquals(listOf(InjectResult.ALREADY_PRESENT), mergeNodePaths(listOf("/a"), listOf("/a")) { _, _ -> error("unnecessary EDT merge") })
    }

    fun testDisabledAndEnvironmentOnlyScansDoNotLoadInjectors() = runBlocking {
        val versions = listOf(VfoxSdkVersion("java", "21"), VfoxSdkVersion("maven", "3"))
        val counts = SdkInjectorRegistry.registerAll(versions, { false }) { error("loaded unused integrations") }
        assertEquals(mapOf(InjectResult.SKIPPED to 1), counts)
        assertTrue(SdkInjectorRegistry.registerAll(versions.drop(1), { true }) { error("loaded unused integrations") }.isEmpty())
    }
}
