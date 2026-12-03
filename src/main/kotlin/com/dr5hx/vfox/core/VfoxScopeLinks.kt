package com.dr5hx.vfox.core

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.model.VfoxScope
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

private fun Path.entry(vararg options: java.nio.file.LinkOption): BasicFileAttributes? = try {
    Files.readAttributes(this, BasicFileAttributes::class.java, *options)
} catch (_: NoSuchFileException) {
    null
}

// Preserve the identity of the closest existing ancestor when sdks hasn't been created yet.
private fun sameDirectory(left: Path, right: Path): Boolean {
    val a = left.entry(NOFOLLOW_LINKS)
    val b = right.entry(NOFOLLOW_LINKS)
    if (a != null && b != null) return Files.isSameFile(left, right)
    if (a != null || b != null || left.fileName != right.fileName) return false
    return sameDirectory(left.parent, right.parent)
}

internal fun projectScopeAvailable(directory: File?, userRoot: File): Boolean {
    if (directory == null) return false
    return try {
        val project = directory.toPath().toAbsolutePath()
        val user = userRoot.toPath().toAbsolutePath()
        Files.isDirectory(project) && !sameDirectory(project, user) &&
            !sameDirectory(project.resolve(".vfox/sdks"), user.resolve("sdks"))
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: InvalidPathException) {
        false
    }
}

private fun conflict(path: Path): Nothing = throw IllegalStateException(message("manage.linkConflict", path))

private inline fun <T> inspect(path: Path, action: () -> T): T = try {
    action()
} catch (_: DirectoryIteratorException) {
    conflict(path)
} catch (_: IOException) {
    conflict(path)
} catch (_: SecurityException) {
    conflict(path)
} catch (_: InvalidPathException) {
    conflict(path)
}

private fun checkLink(path: Path) = inspect(path) {
    val attributes = path.entry(NOFOLLOW_LINKS) ?: return@inspect
    if (attributes.isSymbolicLink) return@inspect
    // The Windows provider reports junctions as directory reparse points. Resolve the parent
    // first so a junction higher in the path cannot make an ordinary child look like a link.
    if (attributes.isDirectory && attributes.isOther) {
        val leaf = path.parent.toRealPath().resolve(path.fileName)
        if (leaf.toRealPath() != leaf.toRealPath(NOFOLLOW_LINKS)) return@inspect
    }
    conflict(path)
}

/** scopeDirectory is the project working directory for a project operation. storageRoot is locateSdkRoot(home). */
internal fun checkManagedLinks(
    operation: VfoxOperation, scopeDirectory: File, userRoot: File, storageRoot: File, globalSelection: String?,
) {
    val declaration = when (operation) {
        is VfoxOperation.Select -> operation.expectedDeclaration
        is VfoxOperation.Uninstall -> globalSelection?.takeIf { it == operation.version } ?: return
        is VfoxOperation.RemovePlugin -> globalSelection ?: return
        is VfoxOperation.Install, is VfoxOperation.AddPlugin, is VfoxOperation.UpdatePlugin -> return
    }
    val links = if (operation is VfoxOperation.Select && operation.scope == VfoxScope.PROJECT) {
        scopeDirectory.toPath().resolve(".vfox/sdks")
    } else userRoot.toPath().resolve("sdks")
    checkLink(links.resolve(operation.sdk))

    val sdk = operation.sdk.lowercase()
    val primary = storageRoot.toPath().resolve(sdk)
    val root = if (inspect(primary) { primary.entry() } != null) primary else storageRoot.toPath().resolve("cache").resolve(sdk)
    // Use (including uninstall's automatic replacement) can be redirected by the plugin's
    // PreUse hook. Unuse reads only the package named literally in the scope declaration.
    val mayUse = operation is VfoxOperation.Uninstall || operation is VfoxOperation.Select && operation.activate
    val packages = if (mayUse) {
        if (inspect(root) { root.entry() } == null) return
        inspect(root) {
            Files.newDirectoryStream(root).use { entries ->
                entries.filter { it.fileName.toString().startsWith("v-") && it.entry()?.isDirectory == true }
            }
        }
    } else {
        if (!VfoxManagement.isVersion(declaration)) conflict(root)
        listOf(root.resolve("v-$declaration"))
    }
    for (pkg in packages) {
        if (inspect(pkg) { pkg.entry() } == null) continue
        val version = pkg.fileName.toString().removePrefix("v-")
        if (version.isEmpty()) continue
        // GetRuntimePackage follows runtime directory links and uses HasSuffix then TrimSuffix.
        inspect(pkg) {
            Files.newDirectoryStream(pkg).use { entries ->
                for (child in entries) {
                    val item = child.fileName.toString()
                    if (!item.endsWith(version) || child.entry()?.isDirectory != true) continue
                    val name = item.removeSuffix("-$version")
                    if (name.isEmpty()) continue
                    if (name == "." || name == "..") conflict(child)
                    checkLink(links.resolve(name))
                }
            }
        }
    }
}
