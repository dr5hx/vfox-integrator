package com.dr5hx.vfox.inject

import com.dr5hx.vfox.model.VfoxSdkVersion
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.projectRoots.Sdk
import kotlinx.coroutines.NonCancellable
import com.intellij.openapi.projectRoots.ProjectJdkTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.intellij.openapi.projectRoots.SdkType

/**
 * Registers vfox versions as IDE SDKs for any SDK kind the IDE models with a real `SdkType`.
 *
 * One injector serves every catalogued SDK instead of one class per ecosystem, because the only
 * thing that differs between them is which `SdkType` to use — and that is data ([VfoxCatalogEntry]).
 * The type is resolved by **class name at run time**, never through a compile-time reference, which
 * is what lets this live in the base plugin rather than a per-product config file: a product whose
 * bundled plugins do not contain the class simply does not list it, and the SDK is skipped with no
 * `NoClassDefFoundError` and no optional-dependency bookkeeping.
 *
 * This covers Java, Kotlin and Python. Go and Node deliberately do *not* go through here: the IDE
 * models them in their own lists rather than in the SDK table, so they have dedicated injectors.
 */
class SdkTypeInjector(
    override val sdkName: String,
    private val typeSimpleNames: List<String>,
) : SdkInjector {

    /**
     * Whether this product has one of the `SdkType`s this injector needs.
     *
     * False in a product that does not bundle the SDK kind (no Kotlin plugin in GoLand, say). Such
     * an injector can never do anything, so it is dropped when the injector list is assembled rather
     * than being invoked only to return `SKIPPED`.
     */
    val isAvailable: Boolean get() = resolve(typeSimpleNames) != null

    override suspend fun register(version: VfoxSdkVersion): InjectResult {
        val type = resolve(typeSimpleNames) ?: return InjectResult.SKIPPED
        val home = SdkTableHelper.resolveHome(version) ?: return InjectResult.SKIPPED
        var pending: Sdk? = null
        try {
            return registerHome(home, registeredHomes = {
                ProjectJdkTable.getInstance().getSdksOfType(type).mapNotNull { it.homePath }
            }) {
                // Existing candidates never run an interpreter/JDK probe or set up roots again.
                if (!type.isValidSdkHome(home)) return@registerHome null
                val versionString = type.getVersionString(home)
                val sdk = withContext(Dispatchers.EDT) {
                    SdkTableHelper.createSdk(type, version.displayName, home, versionString).also { pending = it }
                }
                // JavaSdkImpl discovers roots on the calling thread and marshals its own model write.
                // Other products' SdkTypes don't promise that; preserve the platform's generic add-SDK flow.
                if (type.javaClass.name == "com.intellij.openapi.projectRoots.impl.JavaSdkImpl") type.setupSdkPaths(sdk)
                else withContext(Dispatchers.EDT) { type.setupSdkPaths(sdk) }
                val add: () -> Unit = {
                    ProjectJdkTable.getInstance().addJdk(sdk)
                    pending = null // Ownership transferred to the SDK table.
                }
                add
            }
        } finally {
            // Cancellation, failed setup, or a concurrent registration can leave a prepared SDK unowned.
            (pending as? Disposable)?.let { orphan ->
                withContext(NonCancellable + Dispatchers.EDT) { Disposer.dispose(orphan) }
            }
        }
    }

    companion object {
        /**
         * Resolves the first of [simpleNames] present as a registered `SdkType`.
         *
         * Lookup goes through [SdkType.getAllTypeList] — the IDE's own registry — rather than
         * `Class.forName`, because a class that is on the classpath but not registered as an SDK
         * type is not usable. Names are compared on the simple name, so a type registered under a
         * subclass is still found however it was loaded. The registry is read once and cached: a scan
         * resolves the type for every version, and the registered set does not change while the IDE
         * runs.
         */
        fun resolve(simpleNames: List<String>): SdkType? {
            if (simpleNames.isEmpty()) return null
            val byName = registeredTypesByName()
            return simpleNames.firstNotNullOfOrNull { byName[it] }
        }

        // Invalidate the index when a product plugin contributes or removes an SDK type.
        private fun registeredTypesByName(): Map<String, SdkType> =
            SdkType.EP_NAME.computeIfAbsent(SdkTypeInjector::class.java) {
                SdkType.getAllTypeList().associateBy { it.javaClass.simpleName }
            }

        /** The injector for [plugin], or null when the catalogue gives it no `SdkType`. */
        fun forPlugin(plugin: String): SdkTypeInjector? {
            val simpleNames = VfoxSdkCatalog.sdkTypesFor(plugin).map { it.substringAfterLast('.') }
            return if (simpleNames.isEmpty()) null else SdkTypeInjector(plugin, simpleNames)
        }

        /** One injector per catalogued plugin that maps onto a real `SdkType`, in catalogue order. */
        fun forCatalog(): List<SdkTypeInjector> =
            VfoxSdkCatalog.registrablePlugins().mapNotNull { forPlugin(it) }
    }
}

/**
 * Assembles the injectors this product can run.
 *
 * The per-product config files contribute the integrations that *must* be absent where their
 * bundled plugin is missing (Go, Node), because those classes reference bundled-plugin APIs
 * directly. The `SdkType`-backed kinds are different: they resolve their type by name and so are
 * safe to build everywhere, and are added to whatever the config files contributed.
 */
object SdkInjectors {

    /**
     * Every injector this product can actually run, in catalogue order.
     *
     * A `SdkType`-backed injector whose type this product lacks is left out, so callers never see a
     * kind that would only ever be skipped. Where a kind has both a dedicated injector (contributed
     * by a per-product config file) and a generic one, the dedicated injector wins: it knows the
     * IDE model that kind actually uses.
     *
     * @param contributed injectors from the merged per-product config files (Go, Node, ...).
     */
    fun all(contributed: List<SdkInjector> = SdkInjector.all()): List<SdkInjector> {
        val dedicated = contributed.associateBy { it.sdkName }
        val generic = SdkTypeInjector.forCatalog()
            .filter { it.isAvailable && it.sdkName !in dedicated }
            .associateBy { it.sdkName }
        return VfoxSdkCatalog.entries.mapNotNull { dedicated[it.plugin] ?: generic[it.plugin] }
    }

    /** Don't enumerate platform SDK types or load optional Go/Node code for env-only scans. */
    internal fun forKinds(names: Set<String>): List<SdkInjector> {
        val contributed = SdkInjector.all().associateBy { it.sdkName }
        return names.mapNotNull { name -> contributed[name] ?: SdkTypeInjector.forPlugin(name) }
    }

    /**
     * The vfox plugins this product can register as an IDE SDK, in catalogue order.
     *
     * Read by the settings page to offer a toggle only for kinds that would do something here, so a
     * WebStorm user is not shown "Register vfox JDKs" when WebStorm has no Java SDK model.
     */
    fun registrablePlugins(): List<String> = all().map { it.sdkName }
}
