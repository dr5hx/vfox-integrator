package com.dr5hx.vfox.core

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.diagnostic.thisLogger
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

private val terminalEscape = Regex("""\x1B(?:\[[0-?]*[ -/]*[@-~]|\][^\x07\x1B]*(?:\x07|\x1B\\))""")

internal fun cleanVfoxOutput(text: String): String = terminalEscape.replace(text, "")

/**
 * [VfoxCommandRunner] backed by the real `vfox` executable.
 *
 * The executable is resolved once from `PATH` / well-known locations and cached. Every invocation
 * is time-boxed: a hung vfox must never stall a background scan.
 */
class VfoxCliRunner(
    private val executable: File? = locateExecutable(),
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) : VfoxCommandRunner {

    /** Whether a vfox executable was found at all; used to degrade to pure disk scanning. */
    val available: Boolean get() = executable != null

    /** The resolved executable path, for diagnostics in the tool window. */
    val executablePath: String? get() = executable?.absolutePath

    override fun run(args: List<String>, workingDirectory: String?): String? {
        if (!available) return null
        return try {
            execute(args, workingDirectory)
        } catch (e: InterruptedException) {
            throw e // runInterruptible cancels a scan, rather than publishing a partial fallback.
        } catch (e: Exception) {
            thisLogger().debug("Failed to run vfox ${args.joinToString(" ")}", e)
            null
        }
    }

    internal fun execute(
        args: List<String>,
        workingDirectory: String?,
        environment: Map<String, String> = emptyMap(),
        captureOutput: Boolean = true,
    ): String {
        val result = VfoxLog.runCommand(args, workingDirectory) {
            runProcess(args, workingDirectory, environment, captureOutput)
        }
        if (result.exitCode != 0) {
            val details = listOf(result.stdout, result.stderr).map { cleanVfoxOutput(it.takeLast(ERROR_LIMIT)).trim() }
                .filter { it.isNotEmpty() }.joinToString("\n")
            throw IOException("vfox ${args.joinToString(" ")} exited with ${result.exitCode}\n$details".trimEnd())
        }
        return result.stdout
    }

    private fun runProcess(
        args: List<String>, workingDirectory: String?, environment: Map<String, String>, captureOutput: Boolean,
    ): VfoxLog.CommandOutput {
        val commandLine = GeneralCommandLine(checkNotNull(executable).absolutePath)
            .withParameters(args)
            .withCharset(Charsets.UTF_8)
            .withEnvironment(environment)
        if (workingDirectory != null) commandLine.withWorkDirectory(workingDirectory)
        val process = commandLine.createProcess()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val command = "vfox ${args.joinToString(" ")}"
        try {
            process.outputStream.close()
            val stdout = StreamPump(process.inputStream, bounded = !captureOutput)
            val stderr = StreamPump(process.errorStream, bounded = true)
            try {
                if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) throw TimeoutException()
                val out = stdout.result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
                val err = stderr.result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
                return VfoxLog.CommandOutput(process.exitValue(), out, err)
            } catch (e: InterruptedException) {
                terminate(process)
                Thread.currentThread().interrupt()
                throw VfoxLog.CommandAborted(e, stdout.tail(), stderr.tail())
            } catch (e: TimeoutException) {
                terminate(process)
                val failure = IOException("$command timed out after ${timeoutMillis}ms", e)
                throw VfoxLog.CommandAborted(failure, stdout.tail(), stderr.tail())
            }
        } finally {
            if (process.isAlive) terminate(process)
        }
    }

    private fun terminate(process: Process) {
        val descendants = process.descendants().use { it.toList() }
        process.destroyForcibly()
        descendants.asReversed().forEach { it.destroyForcibly() }
    }

    private class StreamPump(stream: InputStream, bounded: Boolean) {
        private val text = StringBuilder()
        val result = FutureTask {
            stream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    synchronized(text) {
                        text.append(buffer, 0, count)
                        if (bounded && text.length > ERROR_LIMIT) text.delete(0, text.length - ERROR_LIMIT)
                    }
                }
                synchronized(text) { text.toString() }
            }
        }

        init {
            thread(isDaemon = true, name = "vfox output", block = result::run)
        }

        fun tail(): String = synchronized(text) { text.substring((text.length - ERROR_LIMIT).coerceAtLeast(0)) }
    }

    companion object {
        private const val ERROR_LIMIT = 2048
        private const val DEFAULT_TIMEOUT_MILLIS = 20_000L

        /** Finds the `vfox` executable: an explicit path wins, then `PATH`, then common locations. */
        fun locateExecutable(configuredPath: String? = null): File? {
            configuredPath?.takeIf { it.isNotBlank() }?.let { path ->
                val file = File(path)
                if (file.isFile) return file
            }

            val names = if (isWindows()) listOf("vfox.exe", "vfox.cmd", "vfox.bat") else listOf("vfox")
            val path = System.getenv("PATH").orEmpty()
            for (dir in path.split(File.pathSeparatorChar)) {
                if (dir.isBlank()) continue
                for (name in names) {
                    val candidate = File(dir, name)
                    if (candidate.isFile) return candidate
                }
            }
            return wellKnownLocations().firstOrNull { it.isFile }
        }

        /**
         * Conventional install locations, tried only after `PATH`.
         *
         * These cover the layouts the installer and package managers use, so a vfox that is installed
         * but not on the IDE's `PATH` (the usual case when the IDE is launched from a desktop
         * shortcut) is still found. Scoop's root comes from `$SCOOP` when set, otherwise its two
         * defaults, since a user can pick a non-standard root and the plugin cannot see that choice.
         */
        private fun wellKnownLocations(): List<File> {
            val home = File(System.getProperty("user.home"))
            return buildList {
                add(File(home, ".vfox/bin/vfox"))
                if (isWindows()) {
                    add(File(home, ".vfox/bin/vfox.exe"))
                    val scoopRoots = listOfNotNull(System.getenv("SCOOP"))
                        .map { File(it) } +
                        listOf(File(home, "scoop"), File(System.getenv("USERPROFILE") ?: home.path, "scoop"))
                    for (root in scoopRoots) add(File(root, "shims/vfox.exe"))
                }
            }
        }

        fun isWindows(): Boolean =
            System.getProperty("os.name").lowercase().contains("win")
    }
}
