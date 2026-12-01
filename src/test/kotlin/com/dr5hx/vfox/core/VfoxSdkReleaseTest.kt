package com.dr5hx.vfox.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VfoxSdkReleaseTest {
    @Test
    fun `manual numeric builds stay with the selected provider`() {
        assertEquals("21.0.2+13", JavaDistribution.OPENJDK.manualVersion(" 21.0.2+13-open "))
        assertEquals("latest", JavaDistribution.OPENJDK.manualVersion("latest"))
        assertEquals("21.0.2+13-tem", JavaDistribution.TEMURIN.manualVersion("temurin-21.0.2+13"))
        assertEquals("21-graalce", JavaDistribution.GRAALVM_COMMUNITY.manualVersion("21-graalvm_community"))
        assertEquals("8u422", JavaDistribution.OPENJDK.manualVersion("8u422"))
        for (provider in JavaDistribution.entries) {
            val expected = if (provider == JavaDistribution.OPENJDK) "21.0.2+13" else "21.0.2+13-${provider.argument}"
            assertEquals(expected, provider.manualVersion("21.0.2+13"))
            assertEquals(expected, provider.manualVersion(expected))
        }
        assertNull(JavaDistribution.OPENJDK.manualVersion("21-oracle"))
        for (invalid in listOf("21-tem", "21-open", "21-unknown", "21-oracle-tem", "21 (LTS)", "../21", "")) {
            assertNull(invalid, JavaDistribution.ORACLE.manualVersion(invalid))
        }
    }

    @Test
    fun `LTS follows the source note including named releases`() {
        assertTrue(VfoxSdkRelease("20.10.0", "lts: Iron").isLts)
        assertTrue(VfoxSdkRelease("20.10.0", "Active LTS").isLts)
        assertFalse(VfoxSdkRelease("21", "non-LTS").isLts)
        assertFalse(VfoxSdkRelease("21", "Not LTS").isLts)
        assertFalse(VfoxSdkRelease("21", additions = "LTS").isLts)
        assertFalse(VfoxSdkRelease("21", "results").isLts)
    }
}
