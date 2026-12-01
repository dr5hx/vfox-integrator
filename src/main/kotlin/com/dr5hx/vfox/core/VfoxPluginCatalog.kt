package com.dr5hx.vfox.core

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import java.io.File
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal data class VfoxPlugin(val id: String, val version: String? = null, val name: String = id)

internal class VfoxPluginCatalog(private val runner: VfoxCommandRunner) {
    fun installed(id: String, directory: File): VfoxPlugin = optionalMetadata {
        if (!VfoxManagement.isSdkName(id)) return@optionalMetadata null
        val output = runner.run(listOf("info", id, "--json"), directory.path) ?: return@optionalMetadata null
        val info = Json.parseObject(output)
        VfoxPlugin(id, text(info, "version"), text(info, "name") ?: id)
    } ?: VfoxPlugin(id)

    fun registryVersion(id: String, directory: File): String? = optionalMetadata {
        if (!VfoxManagement.isSdkName(id)) return@optionalMetadata null
        // The CLI merges shared and user settings. Only a successfully read, empty address selects the default.
        val output = runner.run(listOf("config", "--list"), directory.path) ?: return@optionalMetadata null
        fun setting(key: String) = output.lineSequence().filter { it.startsWith("$key = ") }
            .singleOrNull()?.substringAfter(" = ")?.trim()
        val address = setting("registry.address") ?: return@optionalMetadata null
        val base = URI.create(address.ifEmpty { "https://version-fox.github.io/vfox-plugins" })
        require(base.scheme in setOf("http", "https") && base.host != null && base.query == null && base.fragment == null)
        val client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NORMAL)
        when (setting("proxy.enable")) {
            "true" -> {
                val proxy = URI.create(setting("proxy.url") ?: return@optionalMetadata null)
                require(proxy.scheme == "http" && proxy.host != null && proxy.userInfo == null)
                client.proxy(ProxySelector.of(InetSocketAddress.createUnresolved(proxy.host, if (proxy.port < 0) 80 else proxy.port)))
            }
            "false" -> Unit // Keep the platform proxy selector.
            else -> return@optionalMetadata null
        }
        val request = HttpRequest.newBuilder(URI.create("${base.toASCIIString().trimEnd('/')}/$id.json"))
            .timeout(timeout).GET().build()
        client.build().use { http ->
            val deadline = System.nanoTime() + timeout.toNanos()
            val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
            try {
                // The request timeout alone may end when headers arrive. Bound the entire response body as well.
                while (!response.isDone) {
                    checkCancellation()
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) return@optionalMetadata null
                    try {
                        response.get(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)
                    } catch (_: TimeoutException) {
                        continue
                    }
                }
                val result = response.get()
                if (result.statusCode() == 200) text(Json.parseObject(result.body()), "version") else null
            } finally {
                response.cancel(true)
            }
        }
    }

    private fun text(info: Map<String, Any?>, key: String) = Json.stringAt(info, key)?.trim()?.takeIf { it.isNotEmpty() }

    private fun checkCancellation() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Interrupted vfox metadata lookup")
        ProgressManager.checkCanceled()
    }

    private inline fun <T> optionalMetadata(read: () -> T?): T? = try {
        checkCancellation()
        read().also { checkCancellation() }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw CancellationException("Interrupted vfox metadata lookup").apply { initCause(e) }
    } catch (e: Exception) {
        if (e is ProcessCanceledException || e is CancellationException) throw e
        checkCancellation()
        null
    }

    private companion object {
        val timeout: Duration = Duration.ofSeconds(5)
    }
}
