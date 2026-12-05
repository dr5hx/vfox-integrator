package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.settings.VfoxSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Project settings we support, independent of the installed vfox tool and IDE plugin inventories. */
internal enum class VfoxProjectIntegration(
    val tools: List<String>,
    val idePluginId: String? = null,
    private val enabled: (VfoxSettings) -> Boolean = VfoxSettings::applyProjectSdkDefaults,
    private val refreshWithOtherTools: Boolean = true,
) {
    // The platform has one Project SDK slot. The list is the priority order for that slot.
    PROJECT_SDK(listOf("java", "python", "kotlin")),
    NODE(listOf("nodejs"), "JavaScript"),
    GO(listOf("golang"), "org.jetbrains.plugins.go"),
    MAVEN(listOf("maven"), "org.jetbrains.idea.maven", VfoxSettings::injectMavenHome, refreshWithOtherTools = false),
    GRADLE(listOf("gradle"), "com.intellij.gradle", VfoxSettings::injectGradleDistribution, refreshWithOtherTools = false),
    DENO(listOf("deno"), "deno", VfoxSettings::injectDenoPath, refreshWithOtherTools = false),
    TERRAFORM(listOf("terraform"), "org.intellij.plugins.hcl", VfoxSettings::injectTerraformPath, refreshWithOtherTools = false);

    fun isEnabled(settings: VfoxSettings): Boolean = enabled(settings)

    fun acceptsActivation(sdk: String?): Boolean = sdk == null || refreshWithOtherTools || sdk in tools
}

/**
 * Applies one project integration after the inventory and any SDK registration are ready.
 * Adapters that reference another plugin are registered only through its optional config file.
 */
internal interface VfoxProjectInitializer {
    val integration: VfoxProjectIntegration

    /** Called off the EDT with the matching installed homes for this integration. */
    suspend fun apply(project: Project, homes: Map<String, String>): Outcome

    companion object {
        @JvmField
        val EP_NAME: ExtensionPointName<VfoxProjectInitializer> =
            ExtensionPointName.create("com.dr5hx.vfox.projectInitializer")
    }
}

/** Recheck project lifetime and opt-in on the EDT, immediately before a prepared write. */
internal suspend fun VfoxProjectInitializer.commitProjectSetting(
    project: Project,
    writeAction: Boolean = false,
    update: () -> Outcome,
): Outcome = withContext(Dispatchers.EDT) {
    fun commit(): Outcome = when {
        project.isDisposed -> Outcome.skipped("project closed")
        !integration.isEnabled(VfoxSettings.getInstance()) -> Outcome.skipped("integration disabled")
        else -> update()
    }

    if (writeAction) WriteAction.compute<Outcome, RuntimeException> { commit() } else commit()
}
