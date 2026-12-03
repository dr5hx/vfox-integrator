package com.dr5hx.vfox.core

import com.dr5hx.vfox.inject.InjectResult
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.thisLogger
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Writes a human-readable record of each vfox scan to its own log file.
 *
 * The IDE's `idea.log` already receives the plugin's lines, but it is large, it rotates, and it
 * mixes every subsystem together. When something is wrong with SDK detection the first question is
 * always "what did the scan actually see?", so the scan result is also written verbatim here:
 * one file, one line per version, with the resolved home and where it came from.
 *
 * The file lives next to the IDE's other logs (`PathManager.getLogDir()`) and is appended to across
 * sessions, so a report of "it stopped finding Java yesterday" is still answerable today.
 *
 * Every write is best-effort: a read-only log directory or a locked file must never break a scan,
 * so failures are swallowed after one debug line.
 */
object VfoxLog {

    private const val FILE_NAME = "vfox-integrator.log"

    /** How much of a command's output one log line carries. The log is read by a person, not parsed. */
    private const val TAIL_LIMIT = 200
    private val TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** The log file's path, or null when the log directory could not be resolved. */
    fun logFile(): File? = try {
        File(PathManager.getLogDir().toFile(), FILE_NAME)
    } catch (e: Exception) {
        thisLogger().debug("vfox: log directory unavailable", e)
        null
    }

    /** The log file's absolute path for display, or a description of why there is none. */
    fun logFilePath(): String = logFile()?.absolutePath ?: "(unavailable)"

    /**
     * Records a completed scan: a one-line header plus one line per discovered version.
     *
     * Called from [VfoxService.rescan] so every scan is recorded from one place, whichever path
     * triggered it.
     */
    fun scan(scan: VfoxScan) {
        if (!enabled) return
        append(scanLines(scan))
    }

    /** Records the outcome of registering a scan's versions. */
    fun registration(counts: Map<InjectResult, Int>) {
        if (!enabled) return
        append(listOf(registrationLine(counts)))
    }

    /** Records a free-form line, e.g. a build-tool integration that applied or was declined. */
    fun note(message: String) {
        if (!enabled) return
        append(listOf(logText(message)))
    }

    internal data class CommandOutput(val exitCode: Int, val stdout: String, val stderr: String)

    internal class CommandAborted(val failure: Exception, val stdout: String, val stderr: String) : Exception(failure)

    /** The process adapter reports its result once; launch, exit and failure are logged here. */
    internal fun runCommand(args: List<String>, directory: String?, run: () -> CommandOutput): CommandOutput {
        val started = System.nanoTime()
        fun elapsedMillis() = (System.nanoTime() - started) / 1_000_000
        if (enabled) append(listOf(commandLine(args, directory)))
        val result = try {
            run()
        } catch (e: CommandAborted) {
            if (enabled) {
                val line = commandFailureLine(args, elapsedMillis(), e.failure.message ?: e.failure.javaClass.simpleName)
                append(listOf(line + outputSummary(args, e.stdout, e.stderr)))
            }
            throw e.failure
        } catch (e: Exception) {
            if (enabled) append(listOf(commandFailureLine(args, elapsedMillis(), e.message ?: e.javaClass.simpleName)))
            throw e
        }
        if (enabled) append(listOf(commandResultLine(args, result.exitCode, elapsedMillis(), result.stdout, result.stderr)))
        return result
    }

    /** Records lifecycle lines, which already carry their own action context. */
    internal fun action(line: String) {
        if (enabled) append(listOf(line), correlate = false)
    }

    /** Records a metadata lookup — a registry fetch, a plugin's own info, the label cache. */
    fun query(source: String, detail: String) {
        if (!enabled) return
        append(listOf(queryLine(source, detail)))
    }

    /**
     * Whether logging is on.
     *
     * Read defensively: the CLI runner and the scanner also run in the plain unit tests, where there
     * is no application and so no settings service. Logging is decoration and must never be the
     * reason a vfox call or a scan fails.
     */
    private val enabled: Boolean
        get() = try {
            VfoxSettings.getInstance().writeLogFile
        } catch (e: Exception) {
            thisLogger().debug("vfox: log setting unavailable", e)
            false
        }

    /** One aligned line per version: SDK, version, active flag, and resolved home. */
    internal fun versionLine(version: VfoxSdkVersion): String = buildString {
        append(version.sdk.padEnd(8))
        append("  ")
        append(version.version.padEnd(22))
        append(if (version.active) "active" else "      ")
        append("  ")
        append(version.home ?: "(no home)")
        if (version.vendor.isNotEmpty()) {
            append("  vendor=")
            append(version.vendor)
        }
        if (version.note.isNotEmpty()) {
            append("  note=")
            append(version.note)
        }
        if (version.variables.isNotEmpty()) {
            append("  vars=")
            append(version.variables.keys.sorted().joinToString(","))
        }
    }

    /**
     * The lines a scan contributes: a header, then one line per discovered version.
     *
     * Separated from the writing so the format can be asserted without a real log directory.
     */
    internal fun scanLines(scan: VfoxScan): List<String> = buildList {
        add(
            "scan: ${scan.sdks.size} SDK(s), ${scan.allVersions().size} version(s), " +
                "home=${scan.home ?: "not found"}, sdkRoot=${scan.sdkRoot ?: "not found"}" +
                (scan.error?.let { ", error=$it" } ?: "")
        )
        for (sdk in scan.sdks) {
            for (version in sdk.versions) {
                add("  " + versionLine(version))
            }
        }
    }

    /** The line recording a registration outcome. */
    internal fun registrationLine(counts: Map<InjectResult, Int>): String {
        val added = counts[InjectResult.ADDED] ?: 0
        val present = counts[InjectResult.ALREADY_PRESENT] ?: 0
        val skipped = counts[InjectResult.SKIPPED] ?: 0
        val failed = counts[InjectResult.FAILED] ?: 0
        return "register: $added added, $present already present, $skipped skipped, $failed failed"
    }

    /** The line recording a command launch, and the directory vfox runs in. */
    internal fun commandLine(args: List<String>, directory: String?): String =
        "cmd: vfox " + logText(args.joinToString(" ")) + (directory?.let { "  in ${logText(it)}" } ?: "")

    /** The line recording a command's exit: status and duration, plus the tail of what it printed. */
    internal fun commandResultLine(
        args: List<String>, exitCode: Int, elapsedMillis: Long, output: String, stderr: String = "",
    ): String = commandLine(args, null) + " -> exit $exitCode in ${elapsedMillis}ms" + outputSummary(args, output, stderr)

    private fun outputSummary(args: List<String>, stdout: String, stderr: String): String {
        // These commands can return arbitrary values with names the redactor cannot recognize.
        if (args.firstOrNull() == "config" || args.firstOrNull() == "env") {
            return "  output omitted (configuration/environment)"
        }
        fun tail(stream: String) = stream.lineSequence().map { cleanVfoxOutput(it).trim() }
            .lastOrNull { it.isNotEmpty() }?.let { logText(it, TAIL_LIMIT) }.orEmpty()
        val stdoutTail = tail(stdout)
        val stderrTail = tail(stderr)
        return (if (stdoutTail.isEmpty()) "" else "  $stdoutTail") +
            (if (stderrTail.isEmpty()) "" else "  stderr=$stderrTail")
    }

    /** The line recording a command that did not exit normally. */
    internal fun commandFailureLine(args: List<String>, elapsedMillis: Long, message: String): String =
        commandLine(args, null) + " -> FAILED in ${elapsedMillis}ms  " + logText(message, TAIL_LIMIT)

    /** A one-line rendering of an operation, so the log names what vfox was asked to do. */
    internal fun describe(operation: VfoxOperation): String = when (operation) {
        is VfoxOperation.Select ->
            "select ${operation.sdk}@${operation.version} scope=${operation.scope.name.lowercase()} " +
                (if (operation.activate) "activate" else "clear declared=${operation.expectedDeclaration}")
        is VfoxOperation.Install -> "install ${operation.sdk}@${operation.version}"
        is VfoxOperation.Uninstall -> "uninstall ${operation.sdk}@${operation.version}"
        is VfoxOperation.AddPlugin -> "add-plugin ${operation.sdk}"
        is VfoxOperation.UpdatePlugin -> "update-plugin ${operation.sdk}"
        is VfoxOperation.RemovePlugin -> "remove-plugin ${operation.sdk}"
    }

    /** The line recording a metadata lookup and its answer. */
    internal fun queryLine(source: String, detail: String): String = "query: ${logText(source)}  ${logText(detail)}"

    /**
     * Appends [lines] to [file], each stamped with the current time, creating the file if needed.
     *
     * The write target is a parameter so the behaviour can be tested against a temp file; the public
     * entry points resolve it from [logFile]. Never throws — a locked or read-only log must not
     * break a scan.
     */
    internal fun writeTo(file: File, lines: List<String>) {
        if (lines.isEmpty()) return
        val stamp = LocalDateTime.now().format(TIMESTAMP)
        val text = buildString {
            for (line in lines) {
                append(stamp).append("  ").append(line).append(System.lineSeparator())
            }
        }
        try {
            synchronized(this) {
                file.parentFile?.mkdirs()
                file.appendText(text, StandardCharsets.UTF_8)
            }
        } catch (e: Exception) {
            thisLogger().debug("vfox: could not write ${file.absolutePath}", e)
        }
    }

    /** Appends [lines] to the log file. Never throws. */
    private fun append(lines: List<String>, correlate: Boolean = true) {
        val file = logFile() ?: return
        val id = if (correlate) VfoxActionExecutor.plugin.currentId else null
        writeTo(file, if (id == null) lines else lines.map { "[action=$id] $it" })
    }
}
