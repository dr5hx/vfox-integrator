package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.core.VfoxServiceImpl
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.inject.VfoxProjectSync
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxSdk
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.deno.DenoSettings
import com.intellij.deno.UseDeno
import com.intellij.javascript.nodejs.interpreter.NodeJsInterpreterManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.intellij.terraform.runtime.TfProjectSettings
import java.io.File
import kotlin.io.path.createTempDirectory

/** Checks the enabled Marketplace plugins' real project settings through the shared refresh. */
class VfoxExecutableActivationTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    fun testActivationUpdatesOnlyTheSelectedToolAndKeepsOtherSettings() = scenario {
        declare("deno 2.6", "terraform 1.11")
        val node = NodeJsInterpreterManager.getInstance(project)
        val oldInterpreter = readAction { node.interpreterRef }
        val otherPaths = otherTerraformPaths()
        val oldTerraform = terraform.toolPath
        val oldDenoMode = deno.getUseDeno()
        val tfFile = File(root, "versions.tf")
        val requirement = "terraform {\n  required_version = \"= 1.11.0\"\n}\n"
        check(!tfFile.exists())
        tfFile.writeText(requirement)
        try {
            val denoLog = refresh("deno")
            assertOutcome(denoLog, "deno@2.6.0", "succeeded", "executable path updated")
            assertTrue(denoLog.none { "apply project terraform@" in it })
            assertEquals(denoExecutable.canonicalPath, deno.getDenoPath())
            assertEquals(oldTerraform, terraform.toolPath)
            assertEquals(oldDenoMode, deno.getUseDeno())
            assertEquals(oldInterpreter, readAction { node.interpreterRef })
            assertOutcome(refresh("deno"), "deno@2.6.0", "skipped", "executable path already matches")

            val terraformLog = refresh("terraform")
            assertOutcome(terraformLog, "terraform@1.11.0", "succeeded", "executable path updated")
            assertTrue(terraformLog.none { "apply project deno@" in it })
            assertEquals(terraformExecutable.canonicalPath, terraform.toolPath)
            assertEquals(otherPaths, otherTerraformPaths())
            assertEquals(requirement, tfFile.readText())
        } finally {
            tfFile.delete()
        }
    }

    fun testExecutableSettingsReplaceStoredPathsWithProjectLinks() = scenario {
        declare("deno 2.6.0", "terraform 1.11.0")
        refresh()
        assertEquals(denoExecutable.canonicalPath, deno.getDenoPath())
        assertEquals(terraformExecutable.canonicalPath, terraform.toolPath)

        withProjectSdkLinks(root, "deno" to denoHome, "terraform" to terraformHome) { links ->
            val results = refresh()
            assertOutcome(results, "deno@2.6.0", "succeeded", "executable path updated to a project path")
            assertOutcome(results, "terraform@1.11.0", "succeeded", "executable path updated to a project path")
            assertEquals(File(links, "deno/${denoExecutable.name}").path, deno.getDenoPath())
            assertEquals(File(links, "terraform/bin/${terraformExecutable.name}").path, terraform.toolPath)
            val repeated = refresh()
            assertOutcome(repeated, "deno@2.6.0", "skipped", "executable path already matches")
            assertOutcome(repeated, "terraform@1.11.0", "skipped", "executable path already matches")
        }

        refresh()
        assertEquals(denoExecutable.canonicalPath, deno.getDenoPath())
        assertEquals(terraformExecutable.canonicalPath, terraform.toolPath)
    }

    fun testDenoDisabledModeAndNonLocalTerraformPathAreNotOverwritten() = scenario {
        declare("deno 2.6", "terraform 1.11")
        val remote = if (SystemInfo.isWindows) "\\\\wsl.localhost\\Ubuntu\\usr\\bin\\terraform" else "ssh://example.test/terraform"
        val beforeDeno = deno.getDenoPath()
        withContext(Dispatchers.EDT) {
            deno.setUseDeno(UseDeno.DISABLE)
            terraform.toolPath = remote
        }
        val lines = refresh()
        assertOutcome(lines, "deno@2.6.0", "skipped", "Deno is disabled in the project")
        assertOutcome(lines, "terraform@1.11.0", "skipped", "non-local or relative executable retained")
        assertEquals(beforeDeno, deno.getDenoPath())
        assertTrue(deno.isDisableDeno())
        assertEquals(remote, terraform.toolPath)
    }

    fun testOptInAndExecutableAreRequired() = scenario {
        declare("deno 2.6", "terraform 1.11")
        val beforeDeno = deno.getDenoPath()
        val beforeTerraform = terraform.toolPath
        val state = VfoxSettings.getInstance().state
        state.injectDenoPath = false
        state.injectTerraformPath = false
        val disabled = refresh()
        assertOutcome(disabled, "deno@2.6.0", "skipped", "integration disabled")
        assertOutcome(disabled, "terraform@1.11.0", "skipped", "integration disabled")

        state.injectDenoPath = true
        state.injectTerraformPath = true
        assertTrue(denoExecutable.delete())
        assertTrue(terraformExecutable.delete())
        val invalid = refresh()
        assertOutcome(invalid, "deno@2.6.0", "failed", "installed version has no local deno")
        assertOutcome(invalid, "terraform@1.11.0", "failed", "installed version has no local terraform")
        assertEquals(beforeDeno, deno.getDenoPath())
        assertEquals(beforeTerraform, terraform.toolPath)
    }

    fun testMissingOptionalAdaptersLogTheCorrectPluginIds() = scenario {
        declare("deno 2.6", "terraform 1.11")
        withContext(Dispatchers.EDT) {
            ExtensionTestUtil.maskExtensions(VfoxProjectInitializer.EP_NAME, emptyList(), testRootDisposable)
        }
        val lines = refresh()
        assertOutcome(lines, "deno@2.6.0", "skipped", "required IDE plugin unavailable (deno)")
        assertOutcome(lines, "terraform@1.11.0", "skipped", "required IDE plugin unavailable (org.intellij.plugins.hcl)")
    }

    private fun otherTerraformPaths(): List<String> = listOf(
        "org.intellij.terraform.opentofu.runtime.OpenTofuProjectSettings",
        "org.intellij.terraform.terragrunt.runtime.TerragruntProjectSettings",
    ).map { name ->
        // These two project settings are internal to the vendor's Kotlin module. Observe them in
        // the IDE fixture, but never make either a dependency of the production adapter.
        val type = Class.forName(name, false, TfProjectSettings::class.java.classLoader)
        type.getMethod("getToolPath").invoke(checkNotNull(project.getService(type))) as String
    }

    private suspend fun refresh(sdk: String? = null): List<String> {
        val audit = VfoxActionExecutor.plugin
        val parent = audit.runSuspending("test executable project settings") {
            val id = checkNotNull(audit.currentId)
            VfoxProjectSync.refresh(project, sdk)
            id
        }
        return checkNotNull(VfoxLog.logFile()).useLines { lines ->
            lines.filter { "parent=$parent] op: apply project " in it }.toList()
        }
    }

    private fun assertOutcome(lines: List<String>, target: String, status: String, detail: String) {
        val start = lines.single { "op: apply project $target  started" in it }
        val end = lines.single { "op: apply project $target  $status in " in it }
        assertEquals(start.substringAfter("[action=").substringBefore(']'), end.substringAfter("[action=").substringBefore(']'))
        assertTrue(end, detail in end)
    }

    private fun scenario(block: suspend Scenario.() -> Unit) = runBlocking {
        withContext(Dispatchers.IO) {
            val state = VfoxSettings.getInstance().state
            val oldOptions = Triple(state.injectDenoPath, state.injectTerraformPath, state.writeLogFile)
            val inventory = VfoxService.getInstance() as VfoxServiceImpl
            val oldScan = inventory.lastScan()
            val storage = createTempDirectory("vfox-executables").toFile()
            val root = File(checkNotNull(project.basePath))
            val createdRoot = root.mkdirs()
            val fixture = Scenario(root, storage)
            check(!fixture.declaration.exists())
            val oldDenoMode = fixture.deno.getUseDeno()
            val oldDenoPath = fixture.deno.getDenoPath()
            val oldTerraformPath = fixture.terraform.toolPath
            try {
                withContext(Dispatchers.EDT) {
                    fixture.deno.setUseDeno(UseDeno.CONFIGURE_AUTOMATICALLY)
                    fixture.deno.setDenoPath("")
                    fixture.terraform.toolPath = ""
                }
                state.injectDenoPath = true
                state.injectTerraformPath = true
                state.writeLogFile = true
                inventory.record(VfoxScan(sdks = listOf(
                    VfoxSdk("deno", listOf(VfoxSdkVersion("deno", "2.6.0", home = fixture.denoHome.path))),
                    VfoxSdk("terraform", listOf(VfoxSdkVersion("terraform", "1.11.0", home = fixture.terraformHome.path))),
                )))
                fixture.block()
            } finally {
                withContext(Dispatchers.EDT) {
                    fixture.deno.setUseDeno(oldDenoMode)
                    fixture.deno.setDenoPath(oldDenoPath)
                    fixture.terraform.toolPath = oldTerraformPath
                }
                fixture.declaration.delete()
                if (createdRoot) root.delete()
                storage.deleteRecursively()
                inventory.record(oldScan ?: VfoxScan())
                state.injectDenoPath = oldOptions.first
                state.injectTerraformPath = oldOptions.second
                state.writeLogFile = oldOptions.third
            }
        }
    }

    private inner class Scenario(val root: File, storage: File) {
        val declaration = File(root, ".tool-versions")
        val deno = DenoSettings.getService(project)
        val terraform = TfProjectSettings.getInstance(project)
        val denoHome = File(storage, "v-2.6.0/deno-2.6.0")
        val terraformHome = File(storage, "v-1.11.0/terraform-1.11.0")
        val denoExecutable = executable(denoHome, "deno")
        val terraformExecutable = executable(File(terraformHome, "bin"), "terraform")

        fun declare(vararg versions: String) = declaration.writeText(versions.joinToString("\n", postfix = "\n"))
    }

    private fun executable(home: File, name: String): File = File(home, if (SystemInfo.isWindows) "$name.exe" else name).apply {
        parentFile.mkdirs()
        writeText("") // Valid layout, intentionally nothing to run.
        if (!SystemInfo.isWindows) check(setExecutable(true))
    }
}
