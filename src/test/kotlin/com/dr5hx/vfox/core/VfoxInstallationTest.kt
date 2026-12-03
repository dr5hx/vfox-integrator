package com.dr5hx.vfox.core

import com.dr5hx.vfox.model.VfoxScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VfoxInstallationTest {
    @get:Rule val temp = TemporaryFolder()
    private val userRoot get() = File(temp.root, ".version-fox")
    private val shared get() = File(temp.root, "shared")
    private val project get() = File(temp.root, "project")

    private fun installation(runner: VfoxCommandRunner = VfoxCommandRunner { _, _ -> null }): VfoxInstallation {
        userRoot.mkdirs()
        project.mkdirs()
        File(shared, "plugin/demo").mkdirs()
        File(shared, "cache/demo/v-1.0/demo-1.0/bin").mkdirs()
        return VfoxInstallation(VfoxHomeLocator({ if (it == "VFOX_HOME") shared.path else null }, temp.root.path), runner)
    }

    private fun select(scope: VfoxScope, activate: Boolean) = VfoxOperation.Select("demo", "1.0", scope, activate)
    private fun declare(directory: File, version: String?) = File(directory, ".vfox.toml").writeText(
        if (version == null) "[tools]\n" else "[tools]\ndemo = \"$version\"\n"
    )

    @Test fun `each scope can be set and cleared without changing the other`() {
        val installation = installation()
        fun change(scope: VfoxScope, activate: Boolean) {
            installation.apply(select(scope, activate), project, emptySet()) { _, directory ->
                assertEquals(if (scope == VfoxScope.GLOBAL) userRoot else project, directory)
                declare(directory, if (activate) "1.0" else null)
            }
        }
        change(VfoxScope.GLOBAL, true)
        change(VfoxScope.PROJECT, true)
        change(VfoxScope.PROJECT, false)
        assertTrue(File(userRoot, ".vfox.toml").readText().contains("1.0"))
        change(VfoxScope.GLOBAL, false)
        assertFalse(File(userRoot, ".vfox.toml").readText().contains("demo"))
    }

    @Test fun `a stale name-only unset and an expanded plugin removal never start a command`() {
        val installation = installation()
        declare(project, "2.0")
        val changed = listOf(select(VfoxScope.PROJECT, false), VfoxOperation.RemovePlugin("demo"))
        for (op in changed) {
            assertThrows(IllegalStateException::class.java) {
                installation.apply(op, project, emptySet()) { _, _ -> throw AssertionError("stale mutation ran") }
            }
        }
    }

    @Test fun `clearing a local version prefix checks the literal declaration before unsetting`() {
        val installation = installation()
        val clear = select(VfoxScope.PROJECT, false).copy(expectedDeclaration = "1")
        declare(project, "1")
        installation.apply(clear, project, emptySet()) { _, directory -> declare(directory, null) }
        declare(project, "1.0")
        assertThrows(IllegalStateException::class.java) {
            installation.apply(clear, project, emptySet()) { _, _ -> throw AssertionError("new declaration was cleared") }
        }
    }

    @Test fun `an unchanged prefix that now selects a different release cannot be cleared from an old row`() {
        val installation = installation()
        declare(project, "1")
        declare(userRoot, "1")
        File(shared, "cache/demo/v-1.2/demo-1.2/bin").mkdirs()
        for (scope in VfoxScope.entries) {
            val clear = select(scope, false).copy(expectedDeclaration = "1")
            assertThrows(IllegalStateException::class.java) {
                installation.apply(clear, project, emptySet()) { _, _ -> throw AssertionError("newly selected release was cleared") }
            }
            installation.apply(clear.copy(version = "1.2"), project, emptySet()) { _, directory -> declare(directory, null) }
        }
    }

    @Test fun `unchanged state after a successful command is reported`() {
        val installation = installation()
        assertThrows(IllegalStateException::class.java) {
            installation.apply(select(VfoxScope.PROJECT, true), project, emptySet()) { _, _ -> }
        }
        assertThrows(IllegalStateException::class.java) {
            installation.apply(VfoxOperation.Uninstall("demo", "1.0"), project, emptySet()) { _, _ -> }
        }
    }

    @Test fun `rejects project scope over global home or an ordinary existing SDK link directory`() {
        val installation = installation()
        val operation = select(VfoxScope.PROJECT, true)
        File(project, ".vfox/sdks/demo").mkdirs()
        for (directory in listOf(userRoot, project, null)) {
            assertThrows(IllegalStateException::class.java) {
                installation.apply(operation, directory, emptySet()) { _, _ -> throw AssertionError("unsafe mutation ran") }
            }
        }
    }

    @Test fun `native plugin metadata identifies old alias installs without treating additions or interrupted downloads as complete`() {
        val queries = mutableListOf<List<String>>()
        val installation = installation(VfoxCommandRunner { args, _ ->
            queries += args
            """{"name":"original"}"""
        })
        val aliases = File(shared, "cache/alias").apply { mkdirs() }
        aliases.resolve("v-1.0/original-1.0").mkdirs()
        aliases.resolve("v-2.0/extra-2.0").mkdirs()
        aliases.resolve("v-3.0/original-3.0").mkdirs()
        aliases.resolve(".v-3.0.installing").createNewFile()
        assertEquals(setOf("1.0"), installation.versions("demo"))
        assertTrue(queries.isEmpty())
        assertEquals(setOf("1.0"), installation.versions("alias"))
        assertEquals(listOf(listOf("info", "alias", "--json")), queries)
        assertEquals(setOf("1.0", "2.0", "3.0"), installation.storedVersions("alias"))
    }

    @Test fun `a plugin refresh runs in the user root keeps installed versions and rejects an unknown plugin`() {
        val installation = installation()
        installation.apply(VfoxOperation.UpdatePlugin("demo"), project, emptySet()) { _, directory ->
            assertEquals(userRoot, directory)
        }
        // Refreshing re-reads the plugin definition; it must not disturb the versions it already manages.
        assertEquals(setOf("1.0"), installation.versions("demo"))
        assertThrows(IllegalStateException::class.java) {
            installation.apply(VfoxOperation.UpdatePlugin("absent"), project, emptySet()) { _, _ ->
                throw AssertionError("a refresh ran for a plugin that is not installed")
            }
        }
    }

    @Test fun `software and plugins can be managed even when no versions are installed`() {
        val installation = installation()
        File(shared, "plugin/empty").mkdirs()
        assertEquals(listOf("demo", "empty"), installation.plugins())
        val newPlugin = File(shared, "plugin/new")
        val newVersion = File(shared, "cache/new/v-1.2+3")
        installation.apply(VfoxOperation.AddPlugin("new"), project, emptySet()) { _, _ -> newPlugin.mkdir() }
        installation.apply(VfoxOperation.Install("new", "1.2+3"), project, emptySet()) { _, _ -> File(newVersion, "new-1.2+3/bin").mkdirs() }
        installation.apply(VfoxOperation.Uninstall("new", "1.2+3"), project, emptySet()) { _, _ -> newVersion.deleteRecursively() }
        installation.apply(VfoxOperation.RemovePlugin("new"), project, emptySet()) { _, _ -> newPlugin.delete() }
        assertEquals(listOf("demo", "empty"), installation.plugins())
    }
}
