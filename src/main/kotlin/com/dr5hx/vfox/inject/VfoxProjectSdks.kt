package com.dr5hx.vfox.inject

import com.dr5hx.vfox.core.VfoxProjectResolver
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk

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
     * The vfox SDK kinds that can occupy the project's single **project SDK** slot, in priority
     * order.
     *
     * A project has one project SDK, so when several are declared they cannot all win. Java takes
     * precedence because the project SDK is the JDK for a JVM project — the build tools and the
     * module compiler read it — and Python and Kotlin follow. A project that declares only one is
     * unaffected by the order.
     */
    private val PROJECT_SDK_PRIORITY = listOf("java", "python", "kotlin")

    /**
     * The home path for [sdk] as the project declares it, or null when it declares none.
     *
     * A version file selects the effective installed release. With no declarations the project's
     * `.vfox/sdks` links supply the selections. In either case prefer a matching link as the home.
     */
    fun declaredHome(basePath: String, sdk: String, installed: List<VfoxSdkVersion>): String? =
        declaredHomes(basePath, installed)[sdk]

    private fun declaredHomes(basePath: String, installed: List<VfoxSdkVersion>): Map<String, String> {
        val resolver = VfoxProjectResolver()
        val links = resolver.projectCandidates(basePath, installed)
        return resolver.projectSelections(basePath, installed, links).distinctBy { it.sdk }.mapNotNull { selection ->
            val sdk = selection.sdk
            val version = selection.effectiveVersion
            val home = links.firstOrNull { it.sdk == sdk && it.version == version }?.home
                ?: installed.firstOrNull { it.sdk == sdk && it.version == version }?.home
            home?.let { sdk to it }
        }.toMap()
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
    fun projectSdkFor(basePath: String): Sdk? =
        selectProjectSdk(basePath, VfoxService.getInstance().versions()) { sdkName, home ->
            val registered = ReadAction.compute<List<Pair<Sdk, String>>, RuntimeException> {
                val type = SdkTypeInjector.resolve(simpleTypeNames(sdkName)) ?: return@compute emptyList()
                ProjectJdkTable.getInstance().getSdksOfType(type).mapNotNull { sdk ->
                    sdk.homePath?.let { sdk to it }
                }
            }
            val canonicalHome = VfoxPathUtil.canonical(home)
            registered.firstOrNull { VfoxPathUtil.canonical(it.second) == canonicalHome }?.first
        }

    internal fun <T : Any> selectProjectSdk(
        basePath: String,
        installed: List<VfoxSdkVersion>,
        findRegistered: (sdk: String, home: String) -> T?,
    ): T? {
        val homes = declaredHomes(basePath, installed)
        return PROJECT_SDK_PRIORITY.firstNotNullOfOrNull { sdk ->
            homes[sdk]?.let { findRegistered(sdk, it) }
        }
    }

    /** The simple class names of the `SdkType`s the catalogue gives [plugin], best first. */
    private fun simpleTypeNames(plugin: String): List<String> =
        VfoxSdkCatalog.sdkTypesFor(plugin).map { it.substringAfterLast('.') }
}
