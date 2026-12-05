package com.dr5hx.vfox.inject

import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.util.SystemInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class VfoxManualCandidatesTest {
    @Test
    fun `all manual profiles are candidates only and never project or SDK registration adapters`() {
        val expected = setOf("dart", "flutter", "php", "ruby", "rust", "dotnet", "elixir", "erlang", "clang", "gcc-arm-none-eabi",
            "mingw64", "cmake", "make", "ninja", "scala", "groovy", "grails", "tinygo", "tomcat")
        assertEquals(expected, VfoxSdkCatalog.entries.filter { it.support == VfoxSupport.MANUAL_CANDIDATE }.map { it.plugin }.toSet())
        assertEquals(expected, VfoxSdkCatalog.entries.filter { VfoxManualCandidates.hasManualProfile(it.plugin) }.map { it.plugin }.toSet())
        assertFalse(VfoxSdkCatalog.registrablePlugins().any { it in expected })
        assertFalse(VfoxProjectIntegration.entries.flatMap { it.tools }.any { it in expected })
        assertFalse(VfoxManualCandidates.isOffered("deno"))
        assertFalse(VfoxManualCandidates.isOffered("java"))
    }

    @Test
    fun `recognizes SDK roots and interpreter paths only for the selected vfox installation`() = withFixture { root ->
        val dart = File(root, "dart").apply { mkdirs() }
        val exec = tool(dart, "bin", "dart")
        File(dart, "lib").mkdir()
        val results = candidates("dart", dart)
        assertEquals("candidate.destination.dart", results.destinationKey)
        assertTrue(VfoxManualPath(VfoxManualPathKind.SDK_HOME, dart.canonicalPath) in results.paths)
        assertTrue(VfoxManualPath(VfoxManualPathKind.EXECUTABLE, exec.canonicalPath, "dart") in results.paths)

        val php = File(root, "php")
        val phpExecutable = tool(php, "", "php")
        val otherVersion = File(root, "other-version")
        val outside = tool(otherVersion, "bin", "php")
        val installed = VfoxSdkVersion("php", "8.4.2", home = otherVersion.path, storageHome = php.path, scope = VfoxScope.PROJECT,
            paths = listOf(outside.parent))
        val phpResults = checkNotNull(VfoxManualCandidates.resolve(installed))
        assertEquals(listOf(phpExecutable.canonicalPath), paths(phpResults, VfoxManualPathKind.EXECUTABLE))
        assertTrue(phpResults.paths.all { File(it.path).toPath().startsWith(php.canonicalFile.toPath()) })
        assertNull(VfoxManualCandidates.resolve(installed.copy(storageHome = null)))
    }

    @Test
    fun `split Rust and compiler layouts offer binaries rather than a claimed IDE toolchain`() = withFixture { root ->
        val rust = File(root, "rust")
        val rustc = tool(rust, "rustc/bin", "rustc")
        val cargo = tool(rust, "cargo/bin", "cargo")
        val rustPaths = candidates("rust", rust).paths
        assertEquals(mapOf("rustc" to rustc.canonicalPath, "cargo" to cargo.canonicalPath),
            rustPaths.filter { it.kind == VfoxManualPathKind.EXECUTABLE }.associate { it.command to it.path })
        assertTrue(rustPaths.none { it.kind == VfoxManualPathKind.SDK_HOME })
        assertEquals(listOf(rustc.parentFile.canonicalPath, cargo.parentFile.canonicalPath),
            rustPaths.filter { it.kind == VfoxManualPathKind.PATH_DIRECTORY }.map { it.path })

        val mingw = File(root, "mingw")
        val compiler = tool(mingw, "mingw64/bin", "g++")
        val result = candidates("mingw64", mingw)
        assertEquals("candidate.destination.clion", result.destinationKey)
        assertEquals(listOf(compiler.canonicalPath), paths(result, VfoxManualPathKind.EXECUTABLE))
    }

    @Test
    fun `Tomcat requires a real server layout and other registry tools get only safe PATH directories`() = withFixture { root ->
        val tomcat = File(root, "tomcat")
        tool(tomcat, "bin", "catalina")
        assertTrue(paths(candidates("tomcat", tomcat), VfoxManualPathKind.SERVER_HOME).isEmpty())
        File(tomcat, "conf/server.xml").apply { parentFile.mkdirs(); writeText("") }
        assertEquals(listOf(tomcat.canonicalPath), paths(candidates("tomcat", tomcat), VfoxManualPathKind.SERVER_HOME))

        val kubectl = File(root, "kubectl")
        val bin = File(kubectl, "bin").apply { mkdirs() }
        val env = candidates("kubectl", kubectl)
        assertEquals("candidate.destination.terminal", env.destinationKey)
        assertEquals(listOf(VfoxManualPath(VfoxManualPathKind.PATH_DIRECTORY, bin.canonicalPath)), env.paths)
        assertNull(VfoxManualCandidates.resolve(VfoxSdkVersion("rust", "missing", home = File(root, "absent").path)))
        assertNull(VfoxManualCandidates.resolve(VfoxSdkVersion("deno", "2.6.0", home = bin.path)))
        assertNotNull(VfoxManualCandidates.resolve(VfoxSdkVersion("unknown-tool", "1", home = bin.path)))
    }

    private fun paths(result: VfoxManualCandidateList, kind: VfoxManualPathKind) = result.paths.filter { it.kind == kind }.map { it.path }
    private fun candidates(sdk: String, home: File) = checkNotNull(VfoxManualCandidates.resolve(VfoxSdkVersion(sdk, "1", home = home.path)))
    private fun tool(home: File, directory: String, command: String) = File(home.resolve(directory), if (SystemInfo.isWindows) "$command.exe" else command).apply {
        parentFile.mkdirs()
        writeText("")
        if (!SystemInfo.isWindows) check(setExecutable(true))
    }

    private fun withFixture(run: (File) -> Unit) {
        val root = createTempDirectory("vfox-manual-candidates").toFile()
        try { run(root) } finally { root.deleteRecursively() }
    }
}
