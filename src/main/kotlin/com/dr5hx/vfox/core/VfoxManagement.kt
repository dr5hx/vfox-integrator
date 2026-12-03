package com.dr5hx.vfox.core

import com.dr5hx.vfox.model.VfoxScope
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

internal sealed interface VfoxOperation {
    val sdk: String

    data class Select @JvmOverloads constructor(
        override val sdk: String, val version: String, val scope: VfoxScope, val activate: Boolean,
        /** A local project file can name a prefix, such as `21`, for this installed release. */
        val expectedDeclaration: String = version,
    ) : VfoxOperation
    data class Install(override val sdk: String, val version: String) : VfoxOperation
    data class Uninstall(override val sdk: String, val version: String) : VfoxOperation
    data class AddPlugin(override val sdk: String) : VfoxOperation

    /** Re-fetches an installed plugin's own definition. The SDK versions it manages are left in place. */
    data class UpdatePlugin(override val sdk: String) : VfoxOperation
    data class RemovePlugin(override val sdk: String) : VfoxOperation
}

internal class VfoxManagement(executable: File) {
    private val runner = VfoxCliRunner(executable, TimeUnit.HOURS.toMillis(1))

    fun apply(operation: VfoxOperation, directory: File) {
        execute(command(operation), directory, captureOutput = false)
    }

    fun availablePlugins(directory: File): List<String> =
        parsePlugins(execute(listOf("available"), directory, captureOutput = true))

    fun availableVersions(sdk: String, directory: File, distribution: JavaDistribution? = null): List<VfoxSdkRelease> {
        val args = buildList {
            add("search")
            add(checkedSdk(sdk))
            if (distribution != null && distribution != JavaDistribution.OPENJDK) add(distribution.argument)
        }
        return parseVersions(execute(args, directory, captureOutput = true))
    }

    private fun execute(args: List<String>, directory: File, captureOutput: Boolean): String {
        // Without a hook marker vfox can silently promote --project to --global on Windows.
        val session = Files.createTempDirectory("vfox-ide-")
        try {
            val environment = mapOf(
                "__VFOX_CURTMPPATH" to session.toAbsolutePath().toString(),
                "__VFOX_SHELL" to if (VfoxCliRunner.isWindows()) "pwsh" else "bash",
                "__VFOX_PID" to "",
            )
            return runner.execute(args, directory.path, environment, captureOutput)
        } finally {
            // Session entries include SDK junctions on Windows. Unlink each entry without descending.
            session.toFile().listFiles()?.forEach { it.delete() }
            session.toFile().delete()
        }
    }

    companion object {
        private val sdkName = Regex("[A-Za-z0-9][A-Za-z0-9_.-]*")
        private val versionName = Regex("[A-Za-z0-9][A-Za-z0-9_.+-]*")
        private val pluginRow = Regex("""\s*(\S+)\s+[✓✗]\s+https?://\S+\s*""")
        private val versionRow = Regex("""\s*-\s+([^\s(\[]+)(?:\s*\((.*?)\))?(?:\s*\[(.*)])?\s*""")

        private fun valid(value: String, pattern: Regex) =
            pattern.matches(value) && ".." !in value && !value.endsWith('.')

        fun isSdkName(value: String): Boolean = valid(value, sdkName)
        fun isVersion(value: String): Boolean = valid(value, versionName)

        private fun checkedSdk(sdk: String): String {
            require(isSdkName(sdk)) { "Invalid vfox plugin name" }
            return sdk
        }

        internal fun command(operation: VfoxOperation): List<String> {
            val sdk = checkedSdk(operation.sdk)
            fun spec(version: String): String {
                require(isVersion(version)) { "Invalid vfox version" }
                return "$sdk@$version"
            }
            return when (operation) {
                is VfoxOperation.Select -> {
                    val target = spec(operation.version)
                    val flag = when (operation.scope) {
                        VfoxScope.GLOBAL -> "--global"
                        VfoxScope.PROJECT -> "--project"
                    }
                    if (operation.activate) listOf("use", flag, target) else listOf("unuse", flag, sdk)
                }
                is VfoxOperation.Install -> listOf("install", "--yes", spec(operation.version))
                is VfoxOperation.Uninstall -> listOf("uninstall", spec(operation.version))
                is VfoxOperation.AddPlugin -> listOf("add", sdk)
                // `vfox update --help` advertises only --all, but a positional name is what it acts on:
                // `vfox update java` re-fetches that plugin, and a bare `vfox update` is an argument error.
                is VfoxOperation.UpdatePlugin -> listOf("update", sdk)
                is VfoxOperation.RemovePlugin -> listOf("remove", "--yes", sdk)
            }
        }

        internal fun parsePlugins(output: String): List<String> = cleanVfoxOutput(output).lineSequence()
            .mapNotNull { pluginRow.matchEntire(it)?.groupValues?.get(1) }
            .filter(::isSdkName).distinct().toList()

        internal fun parseVersions(output: String): List<VfoxSdkRelease> = cleanVfoxOutput(output).lineSequence()
            .mapNotNull { line ->
                val row = line.trimEnd()
                val installed = row.endsWith("(installed)")
                val match = versionRow.matchEntire(row.removeSuffix("(installed)")) ?: return@mapNotNull null
                val (version, note, additions) = match.destructured
                if (isVersion(version)) VfoxSdkRelease(version, note, additions, installed) else null
            }
            .distinctBy { it.version }.toList()
    }
}
