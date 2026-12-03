package com.dr5hx.vfox.core

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VfoxPluginCatalogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `installed preserves the command alias and reads the plugin's own metadata`() {
        val catalog = VfoxPluginCatalog { args, cwd ->
            assertEquals(listOf("info", "alias", "--json"), args)
            assertEquals(temp.root.path, cwd)
            """{"name":"original","version":"2026.1-custom","homepage":"https://example.org"}"""
        }
        assertEquals(VfoxPlugin("alias", "2026.1-custom", "original"), catalog.installed("alias", temp.root))
    }

    @Test fun `missing or unreadable info leaves the installed entry usable`() {
        for (output in listOf(null, "plain text", "[]", "{}", """{"name":null,"version":" "}""")) {
            assertEquals(VfoxPlugin("custom"), VfoxPluginCatalog { _, _ -> output }.installed("custom", temp.root))
        }
        val catalog = VfoxPluginCatalog { _, _ -> """{"name":"original"}""" }
        assertEquals(VfoxPlugin("alias", name = "original"), catalog.installed("alias", temp.root))
    }

    @Test fun `registry requests only the selected manifest and follows its redirect`() {
        val paths = mutableListOf<String>()
        withServer { server, origin ->
            server.createContext("/") { exchange ->
                exchange.use {
                    paths += it.requestURI.path
                    assertEquals("GET", it.requestMethod)
                    when (it.requestURI.path) {
                        "/custom/plugins/demo.json" -> {
                            it.responseHeaders.add("Location", "/manifests/demo.json")
                            it.sendResponseHeaders(302, -1)
                        }
                        "/manifests/demo.json" -> {
                            val body = """{"version":"1.2.3","downloadUrl":"unused"}""".toByteArray()
                            it.sendResponseHeaders(200, body.size.toLong())
                            it.responseBody.write(body)
                        }
                        else -> it.sendResponseHeaders(404, -1)
                    }
                }
            }
            val catalog = VfoxPluginCatalog { args, cwd ->
                assertEquals(listOf("config", "--list"), args)
                assertEquals(temp.root.path, cwd)
                "registry.address = $origin/custom/plugins/\nproxy.enable = false\n"
            }
            assertEquals("1.2.3", catalog.registryVersion("demo", temp.root))
            assertNull(catalog.registryVersion("unknown", temp.root))
            assertEquals(listOf("/custom/plugins/demo.json", "/manifests/demo.json", "/custom/plugins/unknown.json"), paths)
        }
    }

    @Test fun `an enabled HTTP proxy receives the configured registry URL`() {
        withServer { proxy, origin ->
            val targets = mutableListOf<String>()
            proxy.createContext("/") { exchange ->
                exchange.use {
                    targets += it.requestURI.toString()
                    it.sendResponseHeaders(404, -1)
                }
            }
            // A custom HTTP origin lets the loopback proxy observe the complete target without TLS.
            val custom = VfoxPluginCatalog { _, _ -> "registry.address = http://example.invalid/p\nproxy.enable = true\nproxy.url = $origin" }
            assertNull(custom.registryVersion("demo", temp.root))
            assertEquals(listOf("http://example.invalid/p/demo.json"), targets)
        }
    }

    @Test(timeout = 15_000) fun `a manifest body that stalls after headers reaches the total deadline`() {
        val releaseBody = CountDownLatch(1)
        withServer { server, origin ->
            server.createContext("/demo.json") { exchange ->
                exchange.use {
                    it.sendResponseHeaders(200, 0)
                    it.responseBody.write('{'.code)
                    it.responseBody.flush()
                    releaseBody.await(20, TimeUnit.SECONDS)
                }
            }
            try {
                val catalog = VfoxPluginCatalog { _, _ -> "registry.address = $origin\nproxy.enable = false" }
                assertNull(catalog.registryVersion("demo", temp.root))
            } finally {
                releaseBody.countDown()
            }
        }
    }

    @Test fun `failed or incomplete config cannot select the public fallback`() {
        for (output in listOf(null, "", "proxy.enable = false", "registry.address = file:///plugins\nproxy.enable = false")) {
            assertNull(VfoxPluginCatalog { _, _ -> output }.registryVersion("demo", temp.root))
        }
        val catalog = VfoxPluginCatalog { _, _ -> throw AssertionError("unexpected command") }
        assertNull(catalog.registryVersion("../other", temp.root))
    }

    @Test fun `cancellation propagates from either command`() {
        val catalog = VfoxPluginCatalog { _, _ -> throw CancellationException() }
        assertThrows(CancellationException::class.java) { catalog.installed("demo", temp.root) }
        assertThrows(CancellationException::class.java) { catalog.registryVersion("demo", temp.root) }
    }

    @Test fun `an update is offered only when both versions are known and the registry is genuinely newer`() {
        assertTrue(VfoxPluginCatalog.updateAvailable("0.6.6", "0.6.7"))
        assertFalse(VfoxPluginCatalog.updateAvailable("0.6.6", "0.6.6"))
        assertFalse(VfoxPluginCatalog.updateAvailable("0.6.7", "0.6.6"))
        // An unknown local version or a plugin the registry does not carry must never read as "update waiting".
        assertFalse(VfoxPluginCatalog.updateAvailable(null, "0.6.7"))
        assertFalse(VfoxPluginCatalog.updateAvailable("0.6.6", null))
        // Versions compare segment-wise, so a two-digit segment is newer rather than alphabetically earlier.
        assertTrue(VfoxPluginCatalog.updateAvailable("0.9.0", "0.10.0"))
    }

    private fun withServer(test: (HttpServer, String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try {
            test(server, "http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }
}
