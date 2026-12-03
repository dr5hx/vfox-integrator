package com.dr5hx.vfox.core

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.model.VfoxScope
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/** Disk state that vfox can change before an open tool window receives its next scan. */
internal class VfoxInstallation(
    private val locator: VfoxHomeLocator = VfoxHomeLocator(),
    private val runner: VfoxCommandRunner = VfoxCliRunner(null),
) {
    private val userRoot = locator.locateUserHome()
    private val sharedRoot get() = locator.sharedHome()
    private val resolver = VfoxProjectResolver(runner)
    private val pluginCatalog = VfoxPluginCatalog(runner)
    val workingDirectory: File get() = userRoot.takeIf { it.isDirectory } ?: userRoot.parentFile

    fun plugins(): List<String> = try {
        Files.newDirectoryStream(locator.locatePluginRoot(sharedRoot).toPath()).use { children ->
            children.filter { Files.isDirectory(it) }.map { it.fileName.toString() }.sorted()
        }
    } catch (_: NoSuchFileException) {
        emptyList()
    }

    fun pluginInfo(id: String): VfoxPlugin = pluginCatalog.installed(id, workingDirectory)
    fun registryVersion(id: String): String? = pluginCatalog.registryVersion(id, workingDirectory)

    fun versions(sdk: String): Set<String> = locator.installedVersionNames(sharedRoot, sdk) {
        pluginInfo(sdk).name
    }
    fun storedVersions(sdk: String): Set<String> = locator.storedVersionNames(sharedRoot, sdk)

    private fun selected(directory: File, sdk: String): String? =
        resolver.localSelections(directory).firstOrNull { it.sdk == sdk }?.version

    /** Check an unset or cascading removal against the state the user saw before invoking vfox. */
    fun apply(
        operation: VfoxOperation,
        projectDirectory: File?,
        confirmedVersions: Set<String>,
        execute: (VfoxOperation, File) -> Unit,
    ) {
        VfoxManagement.command(operation) // Validate names before using them as path segments.
        val sdk = operation.sdk
        val projectScope = operation is VfoxOperation.Select && operation.scope == VfoxScope.PROJECT
        val directory = if (projectScope) {
            check(projectScopeAvailable(projectDirectory, userRoot)) { message("manage.projectUnavailable") }
            checkNotNull(projectDirectory)
        } else workingDirectory
        val scopeRoot = if (projectScope) directory else userRoot
        val installed = when (operation) {
            is VfoxOperation.Install, is VfoxOperation.Select, is VfoxOperation.Uninstall -> versions(sdk)
            else -> emptySet()
        }
        val valid = when (operation) {
            is VfoxOperation.Select -> if (operation.activate) {
                operation.version in installed
            } else {
                selected(scopeRoot, sdk) == operation.expectedDeclaration &&
                    VfoxProjectResolver.matchInstalled(operation.expectedDeclaration, installed.toList()) == operation.version
            }
            is VfoxOperation.RemovePlugin -> sdk in plugins() && storedVersions(sdk) == confirmedVersions
            is VfoxOperation.Uninstall -> operation.version in installed
            is VfoxOperation.Install -> sdk in plugins() && operation.version !in installed
            is VfoxOperation.AddPlugin -> sdk !in plugins()
            // Only an installed plugin can be refreshed; vfox refuses one it does not know.
            is VfoxOperation.UpdatePlugin -> sdk in plugins()
        }
        check(valid) { message("manage.changed", sdk) }
        checkManagedLinks(operation, scopeRoot, userRoot, locator.locateSdkRoot(sharedRoot), selected(userRoot, sdk))
        execute(operation, directory)
        val applied = when (operation) {
            is VfoxOperation.Select -> selected(scopeRoot, sdk) == (if (operation.activate) operation.version else null)
            is VfoxOperation.RemovePlugin -> sdk !in plugins() && storedVersions(sdk).isEmpty()
            is VfoxOperation.Uninstall -> operation.version !in storedVersions(sdk)
            is VfoxOperation.Install -> versions(sdk).let { operation.version in it || (it - installed).isNotEmpty() }
            is VfoxOperation.AddPlugin -> sdk in plugins()
            // A refresh either moves the plugin to a newer release or reports it already current, and both
            // leave the plugin directory in place. The new version string is not a trustworthy check: it
            // comes from an unauthenticated registry, so a registry lagging behind a hand-copied plugin
            // would report a successful update as unverified.
            is VfoxOperation.UpdatePlugin -> sdk in plugins()
        }
        check(applied) { message("manage.unverified", sdk) }
    }
}
