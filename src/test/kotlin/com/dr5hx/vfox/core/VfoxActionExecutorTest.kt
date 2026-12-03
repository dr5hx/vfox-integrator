package com.dr5hx.vfox.core

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

class VfoxActionExecutorTest {
    private val lines = Collections.synchronizedList(mutableListOf<String>())
    private val executor = VfoxActionExecutor(lines::add)

    @Test
    fun `returns the business result and records its summary`() {
        val result = executor.run("register SDKs", summarize = { count: Int -> Outcome.succeeded("added=$count") }) { 2 }
        assertEquals(2, result)
        val id = lines[0].substringBefore(']') + "]"
        assertTrue(lines[0], lines[0].startsWith("[action=") && lines[0].endsWith("op: register SDKs  started"))
        assertTrue(lines[1], lines[1].startsWith("$id op: register SDKs  succeeded in ") && lines[1].endsWith("added=2"))
        assertNull(executor.currentId)
    }

    @Test
    fun `records returned skipped cancelled and failed outcomes`() {
        listOf(Outcome.skipped("busy"), Outcome.cancelled("dialog closed"), Outcome.failed("no executable")).forEach { outcome ->
            executor.run("manual action", summarize = { it }) { outcome }
            assertTrue(lines.last(), "  ${outcome.status} in " in lines.last() && lines.last().endsWith(outcome.detail))
        }
    }

    @Test
    fun `records exceptions without changing the exception or exposing credentials`() {
        val original = IOException("GET https://user:pass-fixture@example.com/path?token=secret-value\nfailed")
        assertSame(original, assertThrows(IOException::class.java) { executor.run("fetch") { throw original } })
        val failure = lines.last()
        assertTrue(failure, "failed in" in failure && "[redacted]@example.com/path?token=[redacted]" in failure)
        assertFalse("secret-value" in failure || "user:pass" in failure || '\n' in failure)
        assertNull(executor.currentId)
    }

    @Test
    fun `correlates nested blocking work across dispatchers and keeps concurrent actions separate`() = runBlocking {
        val roots = (1..2).map { n ->
            async {
                executor.runSuspending("root-$n") {
                    val root = executor.currentId
                    withContext(Dispatchers.IO) {
                        assertEquals(root, executor.currentId)
                        executor.run("child-$n") { assertTrue(executor.currentId != root) }
                        assertEquals(root, executor.currentId)
                    }
                    val dialogContext = executor.captureContext()
                    withContext(Dispatchers.Default + dialogContext) { assertEquals(root, executor.currentId) }
                    root
                }
            }
        }.awaitAll()
        assertEquals(2, roots.toSet().size)
        roots.forEachIndexed { index, root ->
            assertTrue(lines.toString(), lines.any { "parent=$root] op: child-${index + 1}  started" in it })
        }
        assertNull(executor.currentId)
    }

    @Test
    fun `records coroutine cancellation and clears its context`() = runBlocking {
        val cancelled = CancellationException("dialog disposed")
        try {
            executor.runSuspending("install SDK") { withContext(Dispatchers.IO) { throw cancelled } }
        } catch (e: CancellationException) {
            assertEquals(cancelled.message, e.message)
        }
        assertTrue(lines.last(), "cancelled in" in lines.last())
        assertNull(executor.currentId)
    }

    @Test
    fun `does not report success if structured children fail`() = runBlocking {
        val original = IOException("child failed")
        try {
            executor.runSuspending("refresh SDKs") {
                CoroutineScope(currentCoroutineContext()).launch { throw original }
            }
        } catch (e: IOException) {
            assertEquals(original.message, e.message)
        }
        assertEquals(2, lines.size)
        assertTrue(lines.last(), "failed in" in lines.last())
    }

    @Test
    fun `detects cancellation even if the action body returns normally`() = runBlocking {
        try {
            executor.runSuspending("refresh SDKs") { currentCoroutineContext().cancel() }
        } catch (_: CancellationException) {
            // Cancellation is rethrown rather than returning a business result.
        }
        assertEquals(2, lines.size)
        assertTrue(lines.last(), "cancelled in" in lines.last())
    }

    @Test
    fun `can record only completion when a start would affect the operation`() {
        executor.run("open log", recordStart = false) { assertTrue(lines.isEmpty()) }
        assertTrue(lines.single(), "succeeded in" in lines.single())
    }

    @Test
    fun `a failing sink does not affect the business result`() {
        val broken = VfoxActionExecutor { throw IOException("log locked") }
        assertEquals("result", broken.run("operation") { "result" })
    }
}
