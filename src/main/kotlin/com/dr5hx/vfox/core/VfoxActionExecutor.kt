package com.dr5hx.vfox.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Executes a user operation and associates its diagnostic lines with that operation, across dispatchers. */
internal class VfoxActionExecutor(private val emit: (String) -> Unit) {
    data class Outcome(val status: String, val detail: String = "") {
        companion object {
            fun succeeded(detail: String = "") = Outcome("succeeded", detail)
            fun failed(detail: String) = Outcome("failed", detail)
            fun cancelled(detail: String) = Outcome("cancelled", detail)
            fun skipped(detail: String) = Outcome("skipped", detail)
        }
    }

    private val session = UUID.randomUUID().toString().take(12)
    private val sequence = AtomicLong()
    private val active = ThreadLocal<String?>()
    val currentId: String? get() = active.get()

    private fun nextId() = "$session-${sequence.incrementAndGet()}"

    /** Carry the active operation into a UI-owned scope, without taking ownership of its job. */
    fun captureContext(): CoroutineContext = currentId?.let { active.asContextElement(it) } ?: EmptyCoroutineContext

    fun <T> run(
        name: String,
        recordStart: Boolean = true,
        summarize: (T) -> Outcome = { Outcome.succeeded() },
        action: () -> T,
    ): T {
        val parent = currentId
        val id = nextId()
        active.set(id)
        try {
            return execute(id, parent, name, recordStart, summarize, action)
        } finally {
            if (parent == null) active.remove() else active.set(parent)
        }
    }

    suspend fun <T> runSuspending(
        name: String,
        summarize: (T) -> Outcome = { Outcome.succeeded() },
        action: suspend () -> T,
    ): T {
        val parent = currentId
        val id = nextId()
        return execute(id, parent, name, true, summarize) {
            val result = withContext(active.asContextElement(id)) {
                action().also { currentCoroutineContext().ensureActive() }
            }
            currentCoroutineContext().ensureActive()
            result
        }
    }

    private inline fun <T> execute(
        id: String, parent: String?, name: String, recordStart: Boolean, summarize: (T) -> Outcome, action: () -> T,
    ): T {
        val started = System.nanoTime()
        val label = "[action=$id${parent?.let { " parent=$it" }.orEmpty()}] op: ${logText(name)}"
        if (recordStart) record { "$label  started" }
        val value = try {
            action()
        } catch (e: Exception) {
            val reason = e.localizedMessage ?: e.javaClass.simpleName
            val result = when (e) {
                is CancellationException, is InterruptedException, is InterruptedIOException -> Outcome.cancelled(reason)
                else -> Outcome.failed(reason)
            }
            record { completion(label, started, result) }
            throw e
        }
        record { completion(label, started, summarize(value)) }
        return value
    }

    private fun completion(label: String, started: Long, result: Outcome): String {
        val elapsed = (System.nanoTime() - started) / 1_000_000
        val detail = if (result.detail.isBlank()) "" else "  ${logText(result.detail)}"
        return "$label  ${result.status} in ${elapsed}ms$detail"
    }

    // A broken diagnostic sink or formatter must not change the result of the operation.
    private inline fun record(line: () -> String) {
        try {
            emit(line())
        } catch (_: Exception) {
            // The file sink reports its own write failures to the IDE logger.
        }
    }

    companion object {
        val plugin = VfoxActionExecutor(VfoxLog::action)
        fun nameOf(operation: VfoxOperation): String = VfoxLog.describe(operation)
    }
}

private val urlCredentials = Regex("(://)[^\\s/@]+@")
private val secretField = Regex("(?i)([\"']?(?:password|passwd|token|secret|api[_-]?key|authorization)[\"']?(?:\\s*[:=]\\s*|\\s+))(?:Bearer\\s+)?(?:\"[^\"]*\"|'[^']*'|[^\\s,;&]+)")

/** Keep diagnostic summaries on one line and mask common credential forms before truncating. */
internal fun logText(value: String, limit: Int = 300): String = value
    .replace(urlCredentials) { "${it.groupValues[1]}[redacted]@" }
    .replace(secretField) { "${it.groupValues[1]}[redacted]" }
    .replace(Regex("[\\p{Cntrl}]+"), " ")
    .take(limit)
