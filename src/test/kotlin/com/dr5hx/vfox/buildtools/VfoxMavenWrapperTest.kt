package com.dr5hx.vfox.buildtools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VfoxMavenWrapperTest {
    private val url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.8/apache-maven-3.9.8-bin.zip"

    @Test
    fun `edits only distribution URL and retains the mirror comments and wrapper checksum`() {
        val original = "\uFEFF# do not touch\r\ndistributionUrl=${url.replace("repo.maven.apache.org", "mirror.example").replace("https:", "https\\:")}\r\n" +
            "wrapperUrl=https://mirror.example/wrapper.jar\r\nwrapperSha256Sum=keep\r\n"
        val edit = VfoxMavenWrapper.plan(original, "3.9.9") as VfoxMavenWrapper.Plan.Edit
        assertEquals("3.9.8", edit.from)
        assertEquals("3.9.9", edit.to)
        assertEquals(original.replace("3.9.8", "3.9.9"), original.replaceRange(edit.range, edit.value))
    }

    @Test
    fun `preserves archive format and adjusts Apache archive major directory`() {
        val original = "distributionUrl=https://archive.apache.org/dist/maven/maven-3/3.9.8/binaries/apache-maven-3.9.8-bin.tar.gz\n"
        val edit = VfoxMavenWrapper.plan(original, "4.0.0-rc-5") as VfoxMavenWrapper.Plan.Edit
        assertEquals("distributionUrl=https://archive.apache.org/dist/maven/maven-4/4.0.0-rc-5/binaries/apache-maven-4.0.0-rc-5-bin.tar.gz\n",
            original.replaceRange(edit.range, edit.value))
    }

    @Test
    fun `does not rewrite version pins checksums or unsupported definitions`() {
        val pinned = "distributionUrl=$url\ndistributionSha256Sum=keep\n"
        val cases = listOf(
            pinned to "SHA-256",
            "${pinned}distributionSha256Sum=\n" to "SHA-256",
            "distributionUrl=$url\ndistribution\\u0055rl=$url\n" to "one single-line",
            "distributionUrl=https://mirror.example/private-maven.zip\n" to "unsupported Maven distribution layout",
            "distributionUrl=${url.replace("https://", "https://user@")}\n" to "unsupported Maven distribution URL",
            "distributionUrl=$url?token=redacted\n" to "unsupported Maven distribution URL",
            "distributionUrl=$url\\\ncontinued\n" to "one single-line",
        )
        for ((definition, reason) in cases) {
            val result = VfoxMavenWrapper.plan(definition, "3.9.9") as VfoxMavenWrapper.Plan.Skip
            assertTrue(result.reason, reason in result.reason)
        }
        assertEquals(VfoxMavenWrapper.Plan.Skip("Maven Wrapper already uses 3.9.8"), VfoxMavenWrapper.plan(pinned, "3.9.8"))
        assertEquals(VfoxMavenWrapper.Plan.Skip("not an exact Maven release version"), VfoxMavenWrapper.plan(pinned, "latest"))
    }
}
