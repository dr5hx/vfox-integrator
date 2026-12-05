package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxProjectResolver
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk

/** A project selection, including declarations that did not resolve to an installed home. */
internal data class VfoxProjectTool(val version: String, val home: String?)

internal data class VfoxRegisteredProjectSdk(val tool: String, val sdk: Sdk, val home: String)

internal fun Map<String, VfoxProjectTool>.resolvedHomes(): Map<String, String> =
    mapNotNull { (sdk, tool) -> tool.home?.let { sdk to it } }.toMap()

/**
 * Resolves what a *project* declares in vfox into the SDKs the IDE already has registered.
 *
 * This is the shared half of "point the project's IDE settings at what it declares": every
 * integration needs the same two steps — ask [VfoxProjectResolver] which version the project wants,
 * then find the registered SDK for it — and only the final write differs (a project JDK, a Go SDK, a
 * Node interpreter). Keeping the resolution here means the integrations cannot disagree about which
 * version a project asks for.
 *
 * A matching `.vfox/sdks/<sdk>` link preserves the project-local path used by the IDE.
 */
object VfoxProjectSdks {

    /**
     * The home path for [sdk] as the project declares it, or null when it declares none.
     *
     * A version file selects the effective installed release. With no declarations the project's
     * `.vfox/sdks` links supply the selections. In either case prefer a matching link as the home.
     */
    fun declaredHome(basePath: String, sdk: String, installed: List<VfoxSdkVersion>): String? =
        declaredHomes(basePath, installed)[sdk]

    internal fun declaredHomes(basePath: String, installed: List<VfoxSdkVersion>): Map<String, String> =
        declaredTools(basePath, installed).resolvedHomes()

    internal fun declaredTools(basePath: String, installed: List<VfoxSdkVersion>): Map<String, VfoxProjectTool> {
        val resolver = VfoxProjectResolver()
        val links = resolver.projectCandidates(basePath, installed)
        return resolver.projectSelections(basePath, installed, links).distinctBy { it.sdk }.associate { selection ->
            val sdk = selection.sdk
            val version = selection.effectiveVersion
            val home = links.firstOrNull { it.sdk == sdk && it.version == version }?.home
                ?: installed.firstOrNull { it.sdk == sdk && it.version == version }?.home
            sdk to VfoxProjectTool(version, home)
        }
    }

    /** [declaredHome] against the versions the last scan found. */
    fun declaredHome(basePath: String, sdk: String): String? =
        declaredHome(basePath, sdk, VfoxService.getInstance().versions())

    /**
     * The registered project SDK the project asks for, or null when it declares none this product
     * can supply.
     *
     * The `SdkType` is resolved by class name through [SdkTypeInjector], so a product without that
     * SDK kind simply skips it. A kind the project declares but which was never registered (the user
     * turned it off) is skipped too, rather than having an unregistered home written into the project.
     */
    internal fun projectSdkFor(homes: Map<String, String>): VfoxRegisteredProjectSdk? =
        selectProjectSdk(homes) { sdkName, home ->
            val registered = ReadAction.compute<List<Pair<Sdk, String>>, RuntimeException> {
                val type = SdkTypeInjector.resolve(simpleTypeNames(sdkName)) ?: return@compute emptyList()
                ProjectJdkTable.getInstance().getSdksOfType(type).mapNotNull { sdk ->
                    sdk.homePath?.let { sdk to it }
                }
            }
            val canonicalHome = VfoxPathUtil.canonical(home)
            registered.firstOrNull { VfoxPathUtil.canonical(it.second) == canonicalHome }
                ?.let { (sdk, path) -> VfoxRegisteredProjectSdk(sdkName, sdk, path) }
        }

    internal fun <T : Any> selectProjectSdk(
        homes: Map<String, String>,
        findRegistered: (sdk: String, home: String) -> T?,
    ): T? {
        return VfoxProjectIntegration.PROJECT_SDK.tools.firstNotNullOfOrNull { sdk ->
            homes[sdk]?.let { findRegistered(sdk, it) }
        }
    }

    /** The simple class names of the `SdkType`s the catalogue gives [plugin], best first. */
    private fun simpleTypeNames(plugin: String): List<String> =
        VfoxSdkCatalog.sdkTypesFor(plugin).map { it.substringAfterLast('.') }
}
