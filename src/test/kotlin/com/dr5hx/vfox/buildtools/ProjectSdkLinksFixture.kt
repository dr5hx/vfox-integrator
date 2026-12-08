package com.dr5hx.vfox.buildtools

import com.intellij.openapi.util.SystemInfo
import java.io.File
import java.nio.file.Files

internal suspend fun withProjectSdkLinks(root: File, vararg homes: Pair<String, File>, test: suspend (File) -> Unit) {
    val directory = File(root, ".vfox/sdks")
    check(directory.mkdirs())
    val links = mutableListOf<File>()
    try {
        for ((tool, home) in homes) {
            val link = File(directory, tool)
            links.add(link)
            if (SystemInfo.isWindows) {
                val process = ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", link.path, home.path)
                    .redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                check(process.waitFor() == 0) { output }
            } else {
                Files.createSymbolicLink(link.toPath(), home.toPath())
            }
        }
        test(directory)
    } finally {
        links.forEach { Files.deleteIfExists(it.toPath()) }
        directory.delete()
        directory.parentFile.delete()
    }
}
