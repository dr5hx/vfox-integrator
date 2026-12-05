package com.dr5hx.vfox.inject

import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.util.SystemInfo
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal enum class VfoxManualPathKind(val messageKey: String) {
    INSTALLATION("candidate.installation"),
    EXECUTABLE("candidate.executable"),
    SDK_HOME("candidate.sdkHome"),
    SERVER_HOME("candidate.serverHome"),
    PATH_DIRECTORY("candidate.pathDirectory"),
}

internal data class VfoxManualPath(val kind: VfoxManualPathKind, val path: String, val command: String? = null)
internal data class VfoxManualCandidateList(val destinationKey: String, val paths: List<VfoxManualPath>)

/** Read-only candidates in one vfox installation, not SDK registration or a project initializer. */
internal object VfoxManualCandidates {
    private data class Profile(
        val destination: String,
        val commands: List<String>,
        val extraDirectories: List<String> = emptyList(),
        val homeKind: VfoxManualPathKind? = null,
        val marker: String? = null,
    )

    private fun profile(destination: String, vararg commands: String) = Profile(destination, commands.toList())
    private fun sdk(destination: String, command: String, marker: String) =
        Profile(destination, listOf(command), homeKind = VfoxManualPathKind.SDK_HOME, marker = marker)

    private val profiles = mapOf(
        "dart" to sdk("dart", "dart", "lib"),
        "flutter" to sdk("flutter", "flutter", "packages/flutter"),
        "php" to profile("php", "php"),
        "ruby" to profile("ruby", "ruby", "jruby"),
        "rust" to Profile("rust", listOf("rustc", "cargo"), listOf("rustc/bin", "cargo/bin")),
        "dotnet" to profile("dotnet", "dotnet"),
        "elixir" to Profile("elixir", listOf("elixir", "mix"), homeKind = VfoxManualPathKind.SDK_HOME, marker = "lib"),
        "erlang" to sdk("erlang", "erl", "lib"),
        "clang" to profile("clion", "clang", "clang++", "clang-cl"),
        "gcc-arm-none-eabi" to profile("clion", "arm-none-eabi-gcc", "arm-none-eabi-g++", "arm-none-eabi-gdb"),
        "mingw64" to Profile("clion", listOf("gcc", "g++", "mingw32-make"), listOf("mingw64/bin", "mingw32/bin")),
        "cmake" to Profile("clion", listOf("cmake"), listOf("CMake.app/Contents/bin")),
        "make" to profile("clion", "make", "mingw32-make"),
        "ninja" to profile("clion", "ninja"),
        "scala" to profile("buildManaged", "scala", "scalac"),
        "groovy" to profile("buildManaged", "groovy", "groovyc"),
        "grails" to profile("buildManaged", "grails"),
        "tinygo" to profile("tinygo", "tinygo"),
        "tomcat" to Profile("tomcat", listOf("catalina"), homeKind = VfoxManualPathKind.SERVER_HOME, marker = "conf/server.xml"),
    )

    fun hasManualProfile(sdk: String): Boolean = sdk in profiles

    /** Env-only tools have directory candidates, not a claimed IDE configuration field. */
    fun isOffered(sdk: String): Boolean = hasManualProfile(sdk) || VfoxSdkCatalog.supportFor(sdk) == VfoxSupport.ENV_ONLY

    /** Call off the EDT. Only existing paths inside the selected installation are returned. */
    fun resolve(version: VfoxSdkVersion): VfoxManualCandidateList? {
        if (!isOffered(version.sdk)) return null
        // The version's project junction can change targets; use its stable store location instead.
        val location = if (version.scope == VfoxScope.PROJECT) version.storageHome else version.home
        val home = location?.let(::realLocalPath)?.takeIf(Files::isDirectory) ?: return null
        val profile = profiles[version.sdk]
        val reported = version.paths.mapNotNull { raw -> realLocalPath(raw) }
            .filter { it.startsWith(home) && Files.isDirectory(it) }.distinct()
        val standard = listOf("bin", "") + profile?.extraDirectories.orEmpty()
        val directories = (reported + standard.mapNotNull { within(home, home.resolve(it))?.takeIf(Files::isDirectory) }).distinct()

        val binaries = profile?.commands.orEmpty().mapNotNull { command ->
            executable(home, directories, command)?.let { command to it }
        }
        val paths = buildList {
            if (profile != null) {
                if (profile.homeKind != null && profile.marker != null) {
                    val roots = listOf(home) + binaries.mapNotNull { (_, path) ->
                        path.parent.takeIf { it.fileName?.toString() == "bin" }?.parent
                    }
                    if (binaries.isNotEmpty()) roots.distinct().firstOrNull { root ->
                        val marker = within(home, root.resolve(profile.marker)) ?: return@firstOrNull false
                        if (profile.homeKind == VfoxManualPathKind.SERVER_HOME) Files.isRegularFile(marker)
                        else Files.isDirectory(marker)
                    }?.let { add(VfoxManualPath(profile.homeKind, it.toString())) }
                }
                binaries.forEach { (command, path) -> add(VfoxManualPath(VfoxManualPathKind.EXECUTABLE, path.toString(), command)) }
                add(VfoxManualPath(VfoxManualPathKind.INSTALLATION, home.toString()))
            }
            val pathEntries = reported.ifEmpty { binaries.map { it.second.parent }.distinct().ifEmpty { directories.take(1) } }
            pathEntries.forEach { add(VfoxManualPath(VfoxManualPathKind.PATH_DIRECTORY, it.toString())) }
        }
        return VfoxManualCandidateList("candidate.destination.${profile?.destination ?: "terminal"}", paths.distinct())
    }

    private fun executable(home: Path, dirs: List<Path>, command: String): Path? {
        val names = if (SystemInfo.isWindows) listOf("$command.exe", "$command.bat", "$command.cmd")
            else listOf(command, "$command.sh")
        return dirs.firstNotNullOfOrNull { dir ->
            names.firstNotNullOfOrNull { name ->
                val file = dir.resolve(name)
                // Preserve launcher aliases (e.g. clang++ -> clang uses a different argv[0]).
                file.takeIf { Files.isRegularFile(it) && Files.isExecutable(it) && within(home, it) != null }
            }
        }
    }

    private fun within(home: Path, candidate: Path): Path? =
        realLocalPath(candidate.toString())?.takeIf { it.startsWith(home) }

    private fun realLocalPath(raw: String): Path? = try {
        localAbsolutePath(raw)?.toRealPath()?.toString()?.let(::localAbsolutePath)
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
