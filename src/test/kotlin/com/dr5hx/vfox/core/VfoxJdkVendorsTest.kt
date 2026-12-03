package com.dr5hx.vfox.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.io.path.createTempDirectory

/**
 * Which JDK a release is, read from how vfox's java plugin names it.
 *
 * The java plugin offers the same Java version from twenty-odd distributions, so `21.0.2+13` alone
 * does not say which build is installed. It does name the distribution in the release name — a
 * short name it appends (`-tem`, `-librca`), nothing for the Foojay `open` distribution, and `-fx`
 * after the distribution for a JavaFX build — and that is what these cases pin.
 */
class VfoxJdkVendorsTest {

    @Test
    fun `names the distribution the java plugin appends`() {
        assertEquals("Oracle", jdkVendor("21.0.2+13-oracle"))
        assertEquals("Temurin", jdkVendor("21.0.2+13-tem"))
        assertEquals("Zulu", jdkVendor("21.0.2+13-zulu"))
        assertEquals("Liberica", jdkVendor("21.0.2+13-librca"))
        assertEquals("Liberica NIK", jdkVendor("21.3.6+9-nik"))
        assertEquals("GraalVM", jdkVendor("21.0.7-graal"))
        assertEquals("GraalVM CE", jdkVendor("21.0.2-graalce"))
        assertEquals("JetBrains", jdkVendor("21.0.2+13-jb"))
        assertEquals("Microsoft", jdkVendor("21.0.2+13-ms"))
        assertEquals("Corretto", jdkVendor("21.0.2+13-amzn"))
        assertEquals("Dragonwell", jdkVendor("21.0.2+13-albba"))
        assertEquals("SapMachine", jdkVendor("21.0.2+13-sapmchn"))
        assertEquals("Semeru", jdkVendor("21.0.2+13-sem"))
        assertEquals("Semeru Certified", jdkVendor("21.0.2+13-semcrt"))
        assertEquals("Mandrel", jdkVendor("23.1.12.0-mandrel"))
    }

    @Test
    fun `a release with no suffix is the open build`() {
        assertEquals("OpenJDK", jdkVendor("21.0.2+13"))
        assertEquals("OpenJDK", jdkVendor("21+35"))
        assertEquals("OpenJDK", jdkVendor("25.0.4.1"))
    }

    @Test
    fun `a JavaFX build is read past its suffix`() {
        assertEquals("Liberica", jdkVendor("25.0.4+9-librca-fx"))
        assertEquals("Zulu", jdkVendor("21.0.2+13-zulu-fx"))
        assertEquals("OpenJDK", jdkVendor("21.0.2+13-fx"))
    }

    @Test
    fun `a longer short name is not read as a shorter one`() {
        assertEquals("GraalVM CE", jdkVendor("21.0.2-graalce"))
        assertEquals("Semeru Certified", jdkVendor("21.0.2+13-semcrt"))
        assertEquals("Liberica NIK", jdkVendor("21.0.2+13-nik"))
        assertEquals("AdoptOpenJDK J9", jdkVendor("11.0.10+9-adptj9"))
        assertEquals("AdoptOpenJDK", jdkVendor("11.0.10+9-adpt"))
    }

    @Test
    fun `an unknown suffix names no vendor`() {
        assertEquals("", jdkVendor("21.0.2+13-nosuchdistribution"))
    }

    @Test
    fun `an installed JDK's own release file answers when the name cannot`() {
        val home = createTempDirectory("jdk").toFile()
        home.resolve("release").writeText(
            """
            IMPLEMENTOR="Eclipse Adoptium"
            IMPLEMENTOR_VERSION="Temurin-21.0.2+13"
            JAVA_VERSION="21.0.2"
            """.trimIndent(),
        )
        assertEquals("Temurin", vendorFromRelease(home))
    }

    @Test
    fun `a GraalVM build is told by its own field, whichever vendor built it`() {
        val home = createTempDirectory("jdk").toFile()
        // Oracle's own GraalVM records Oracle Corporation, so the implementor alone cannot say.
        home.resolve("release").writeText(
            """
            IMPLEMENTOR="Oracle Corporation"
            GRAALVM_VERSION="23.1.7"
            JAVA_VERSION="21.0.7"
            """.trimIndent(),
        )
        assertEquals("GraalVM", vendorFromRelease(home))
    }

    @Test
    fun `a release file that names no implementor answers nothing`() {
        val home = createTempDirectory("jdk").toFile()
        home.resolve("release").writeText("""JAVA_VERSION="1.8.0_342"""")
        assertNull(vendorFromRelease(home))
        home.resolve("release").writeText("""IMPLEMENTOR="N/A"""")
        assertNull(vendorFromRelease(home))
    }

    @Test
    fun `a JDK with no release file answers nothing`() {
        val home = createTempDirectory("jdk").toFile()
        assertNull(vendorFromRelease(home))
    }
}
