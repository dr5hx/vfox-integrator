package com.dr5hx.vfox.core

import com.dr5hx.vfox.model.VfoxScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

class VfoxManagementTest {
    @Test
    fun `select and clear address the requested scope`() {
        for ((scope, flag) in listOf(VfoxScope.PROJECT to "--project", VfoxScope.GLOBAL to "--global")) {
            val select = VfoxOperation.Select("java", "21.0.2+14-librca", scope, true)
            assertEquals(listOf("use", flag, "java@21.0.2+14-librca"), VfoxManagement.command(select))
            assertEquals(listOf("unuse", flag, "java"), VfoxManagement.command(select.copy(activate = false)))
        }
    }

    @Test
    fun `installation and plugin commands pass individual arguments`() {
        assertEquals(listOf("add", "dotnet-core"), VfoxManagement.command(VfoxOperation.AddPlugin("dotnet-core")))
        assertEquals(listOf("update", "java"), VfoxManagement.command(VfoxOperation.UpdatePlugin("java")))
        assertEquals(listOf("remove", "--yes", "java"), VfoxManagement.command(VfoxOperation.RemovePlugin("java")))
        assertEquals(listOf("install", "--yes", "java@8.0.342+7"), VfoxManagement.command(VfoxOperation.Install("java", "8.0.342+7")))
        assertEquals(listOf("uninstall", "java@local-jdk"), VfoxManagement.command(VfoxOperation.Uninstall("java", "local-jdk")))
    }

    @Test
    fun `rejects paths lists options and shell expansions in either field`() {
        for (unsafe in listOf("", "../java", "a\\b", "--all", "a,b", "a b", "a@b", "a\nb", "x&y", "%PATH%", "!var!", "x|y", "x;y", "a^b", "a\"b", "$(x)", "x>y")) {
            assertThrows(unsafe, IllegalArgumentException::class.java) { VfoxManagement.command(VfoxOperation.AddPlugin(unsafe)) }
            assertThrows(unsafe, IllegalArgumentException::class.java) { VfoxManagement.command(VfoxOperation.UpdatePlugin(unsafe)) }
            assertThrows(unsafe, IllegalArgumentException::class.java) { VfoxManagement.command(VfoxOperation.Install("java", unsafe)) }
        }
    }

    @Test
    fun `registry rows preserve registry order and ignore the footer`() {
        val output = "AVAILABLE PLUGINS\r\n  \u001b[36mnodejs      \u001b[0m ✓  https://github.com/version-fox/vfox-nodejs\r\n" +
            "  my-plugin   ✗  https://example.com/vfox-my-plugin\r\n  nodejs  ✓  https://example.com/node\r\n" +
            "  Use 'vfox add <plugin>' to install"
        assertEquals(listOf("nodejs", "my-plugin"), VfoxManagement.parsePlugins(output))
    }

    @Test
    fun `search rows keep metadata separate from exact install versions`() {
        val output = """
            Available versions:
             - 21.0.2+14-librca (LTS) (installed)
             - v20.10.0 [npm 10.2.3,corepack 0.22.0]
             - 17-sys[alias: sys]
             - 8.0.342+7(installed)
             - 26.0.0(LTS: name (preview))[npm 11, tool [beta]!] (installed)
             - 17-sys
             - --all
             - ../other
             - x,y
        """.trimIndent()
        assertEquals(listOf(
            VfoxSdkRelease("21.0.2+14-librca", "LTS", installed = true),
            VfoxSdkRelease("v20.10.0", additions = "npm 10.2.3,corepack 0.22.0"),
            VfoxSdkRelease("17-sys", additions = "alias: sys"),
            VfoxSdkRelease("8.0.342+7", installed = true),
            VfoxSdkRelease("26.0.0", "LTS: name (preview)", "npm 11, tool [beta]!", true),
        ), VfoxManagement.parseVersions(output))
        assertTrue(VfoxManagement.parseVersions("No available versions").isEmpty())
    }

    @Test(timeout = 15_000)
    fun `native searches only pass a distribution for nondefault Java providers`() {
        val directory = createTempDirectory("vfox search ").toFile()
        try {
            val windows = VfoxCliRunner.isWindows()
            val executable = File(directory, if (windows) "search.cmd" else "search")
            executable.writeText(if (windows) "@echo off\r\necho  - 1 [%*]\r\n" else "#!/bin/sh\nprintf ' - 1 [%s]\\n' \"\$*\"\n")
            if (!windows) assertTrue(executable.setExecutable(true))
            val management = VfoxManagement(executable)
            assertEquals("search nodejs", management.availableVersions("nodejs", directory).single().additions)
            assertEquals("search java", management.availableVersions("java", directory, JavaDistribution.OPENJDK).single().additions)
            assertEquals("search java oracle", management.availableVersions("java", directory, JavaDistribution.ORACLE).single().additions)
            assertEquals("search work-jdk oracle", management.availableVersions("work-jdk", directory, JavaDistribution.ORACLE).single().additions)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test(timeout = 15_000)
    fun `failed management call closes stdin uses private session and reports both output tails`() {
        val directory = createTempDirectory("vfox fake ").toFile()
        try {
            val windows = VfoxCliRunner.isWindows()
            val executable = File(directory, if (windows) "fake.cmd" else "fake")
            val script = if (windows) {
                "@echo off\r\nset /p ignored=\r\n>session.txt echo %__VFOX_CURTMPPATH%\r\n" +
                    "for /l %%i in (1,1,300) do echo download progress\r\necho cause from stdout\r\n" +
                    "echo cause from stderr 1>&2\r\nexit /b 7\r\n"
            } else {
                "#!/bin/sh\nread ignored\nprintf '%s' \"\$__VFOX_CURTMPPATH\" > session.txt\n" +
                    "i=0; while [ \"\$i\" -lt 300 ]; do echo 'download progress'; i=\$((i+1)); done\n" +
                    "echo 'cause from stdout'; echo 'cause from stderr' >&2; exit 7\n"
            }
            executable.writeText(script)
            if (!windows) assertTrue(executable.setExecutable(true))
            val failure = assertThrows(IOException::class.java) {
                VfoxManagement(executable).apply(VfoxOperation.AddPlugin("java"), directory)
            }
            val message = failure.message.orEmpty()
            assertTrue(message, message.contains("exited with 7"))
            assertTrue(message, message.contains("cause from stdout"))
            assertTrue(message, message.contains("cause from stderr"))
            assertTrue(message.length < 3000)
            val session = File(directory, "session.txt").readText().trim()
            assertTrue(File(session).name.startsWith("vfox-ide-"))
            assertFalse(File(session).exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
