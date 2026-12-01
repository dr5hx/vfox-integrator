package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.model.VfoxScope
import com.dr5hx.vfox.model.VfoxSdkVersion
import org.junit.Assert.assertEquals
import org.junit.Test

class VfoxEnvironmentTest {
    private val node = VfoxSdkVersion("nodejs", "22", paths = listOf("node-bin", "shared"),
        variables = mapOf("SHARED" to "node"))
    private val java = VfoxSdkVersion("java", "21", paths = listOf("java-bin", "shared"),
        variables = mapOf("SHARED" to "java", "JAVA_HOME" to "java-home"), active = true)
    private val installed = listOf(
        java, node, node.copy(version = "18", paths = listOf("old-node-bin"), active = true),
        java.copy(sdk = "golang", paths = listOf("other-project-bin"), scope = VfoxScope.PROJECT),
    )

    @Test
    fun `explicit paths and variables win while other active SDKs fill gaps`() {
        val env = VfoxEnvironment.resolve(listOf("nodejs" to "22"), installed, includeActiveWhenEmpty = true)
        assertEquals(listOf("node-bin", "shared", "java-bin"), env.pathEntries)
        assertEquals(mapOf("SHARED" to "node", "JAVA_HOME" to "java-home"), env.variables)
    }

    @Test
    fun `an unresolved declaration still shadows its global SDK`() {
        val env = VfoxEnvironment.resolve(listOf("nodejs" to "99"), installed, includeActiveWhenEmpty = true)
        assertEquals(VfoxEnvironment.Env(java.paths, java.variables), env)
    }

    @Test
    fun `disabling fallback uses only explicit selections`() {
        assertEquals(VfoxEnvironment.Env(node.paths, node.variables),
            VfoxEnvironment.resolve(listOf("nodejs" to "22"), installed, includeActiveWhenEmpty = false))
        assertEquals(VfoxEnvironment.Env.EMPTY,
            VfoxEnvironment.resolve(emptyList(), installed, includeActiveWhenEmpty = false))
    }
}
