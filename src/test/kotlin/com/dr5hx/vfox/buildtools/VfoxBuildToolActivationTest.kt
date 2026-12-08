package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.core.VfoxLog
import com.dr5hx.vfox.core.VfoxService
import com.dr5hx.vfox.core.VfoxServiceImpl
import com.dr5hx.vfox.inject.VfoxProjectInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.VfoxProjectSync
import com.dr5hx.vfox.inject.commitProjectSetting
import com.dr5hx.vfox.model.VfoxScan
import com.dr5hx.vfox.model.VfoxSdk
import com.dr5hx.vfox.model.VfoxSdkVersion
import com.dr5hx.vfox.settings.VfoxSettings
import com.goide.sdk.GoSdkService
import com.intellij.mock.MockProject
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.idea.maven.project.MavenInSpecificPath
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.jetbrains.idea.maven.project.MavenWrapper
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.io.File
import kotlin.io.path.createTempDirectory

/** Drives the refresh invoked after project activation and checks the actual IDE settings. */
class VfoxBuildToolActivationTest : BasePlatformTestCase() {
    override fun runInDispatchThread() = false

    fun testRefreshAppliesMavenHomeAndCanChangeItAgainInTheSameSession() = scenario {
        declare("maven 3.9.16")
        VfoxProjectSync.refresh(project)
        assertEquals(MavenInSpecificPath(mavenHome.canonicalPath), maven.mavenHomeType)
        declare("maven 3.8.8")
        VfoxProjectSync.refresh(project, "maven")
        assertEquals(MavenInSpecificPath(olderMavenHome.canonicalPath), maven.mavenHomeType)
    }

    fun testProjectActivationKeepsTheMatchingMavenLinkInIdeSettings() = scenario {
        declare("maven 3.9.16")
        withProjectSdkLinks(root, "maven" to mavenHome) { links ->
            val link = File(links, "maven")
            VfoxSettings.getInstance().state.injectMavenHome = false
            val original = maven.mavenHomeType
            assertOutcome(refresh("maven"), "maven@3.9.16", "skipped", "integration disabled")
            assertEquals(original, maven.mavenHomeType)

            VfoxSettings.getInstance().state.injectMavenHome = true
            assertOutcome(refresh("maven"), "maven@3.9.16", "succeeded", "Maven home updated to a project path")
            assertEquals(MavenInSpecificPath(link.path), maven.mavenHomeType)
            assertOutcome(refresh("maven"), "maven@3.9.16", "skipped", "already matches")

            declare("maven 3.8.8")
            assertOutcome(refresh("maven"), "maven@3.8.8", "succeeded", "Maven home updated")
            assertEquals(MavenInSpecificPath(olderMavenHome.canonicalPath), maven.mavenHomeType)
        }
    }

    fun testGradleReplacesTheStoredDistributionPathWithTheProjectLink() = scenario {
        declare("gradle 8.14.1")
        refresh("gradle")
        assertEquals(gradleHome.canonicalFile.toPath(), linked.gradleHomePath)

        withProjectSdkLinks(root, "gradle" to gradleHome) { links ->
            assertOutcome(refresh("gradle"), "gradle@8.14.1", "succeeded", "Gradle distribution updated to a project path")
            assertEquals(File(links, "gradle").toPath(), linked.gradleHomePath)
            assertEquals("existing-jdk", linked.gradleJvm)
            assertOutcome(refresh("gradle"), "gradle@8.14.1", "skipped", "already matches")
        }
    }

    fun testGoReplacesTheStoredSdkPathWithTheProjectLink() = scenario {
        declare("golang 1.25.0")
        VfoxSettings.getInstance().state.applyProjectSdkDefaults = true
        val service = GoSdkService.getInstance(project)
        val previous = service.getSdk(null)
        try {
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(goHome.toPath())
            assertOutcome(refresh("golang"), "golang@1.25.0", "succeeded", "Go SDK updated")
            assertEquals(goHome.toPath(), File(service.getSdk(null).homePath).toPath())
            withProjectSdkLinks(root, "golang" to goHome) { links ->
                val link = File(links, "golang")
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(link.toPath())
                assertOutcome(refresh("golang"), "golang@1.25.0", "succeeded", "Go SDK updated to a project path")
                assertEquals(link.toPath(), File(service.getSdk(null).homePath).toPath())
                assertOutcome(refresh("golang"), "golang@1.25.0", "skipped", "already matches")
            }
        } finally {
            withContext(Dispatchers.EDT) { service.setSdk(previous) }
        }
    }

    fun testGoReportsAnUnrecognizedInstallationWithoutChangingTheProjectSdk() = scenario {
        declare("golang 1.25.0")
        VfoxSettings.getInstance().state.applyProjectSdkDefaults = true
        val service = GoSdkService.getInstance(project)
        val original = service.getSdk(null).homeUrl
        assertTrue(goHome.resolve("src/internal/buildcfg/zbootstrap.go").delete())
        assertOutcome(refresh("golang"), "golang@1.25.0", "failed", "invalid Go installation")
        assertEquals(original, service.getSdk(null).homeUrl)
    }

    fun testActivationUpdatesOnlyTheSelectedBuildToolAndLogsTheActualResult() = scenario {
        declare("maven 3.9", "gradle 8.14")
        val existingMaven = maven.mavenHomeType
        val applied = refresh("gradle")
        assertEquals(existingMaven, maven.mavenHomeType)
        assertEquals(DistributionType.LOCAL, linked.distributionType)
        assertEquals(gradleHome.canonicalFile.toPath(), linked.gradleHomePath)
        assertEquals("existing-jdk", linked.gradleJvm)
        assertOutcome(applied, "gradle@8.14.1", "succeeded", "Gradle distribution updated")
        assertTrue(applied.none { "apply project maven" in it })
        assertOutcome(refresh("gradle"), "gradle@8.14.1", "skipped", "already matches")

        assertOutcome(refresh("maven"), "maven@3.9.16", "succeeded", "Maven home updated")
        assertEquals(MavenInSpecificPath(mavenHome.canonicalPath), maven.mavenHomeType)
        assertOutcome(refresh("maven"), "maven@3.9.16", "skipped", "already matches")
    }

    fun testWrapperModesAndFilesArePreserved() = scenario {
        declare("maven 3.9", "gradle 8.14")
        val originalMaven = maven.mavenHomeType
        withContext(Dispatchers.EDT) { maven.mavenHomeType = MavenWrapper }
        linked.distributionType = DistributionType.WRAPPED
        var lines = refresh()
        assertOutcome(lines, "maven@3.9.16", "skipped", "Maven Wrapper retained")
        assertOutcome(lines, "gradle@8.14.1", "skipped", "Gradle Wrapper retained")
        assertEquals(MavenWrapper, maven.mavenHomeType)
        assertEquals(DistributionType.WRAPPED, linked.distributionType)
        assertNull(linked.gradleHomePath)

        withContext(Dispatchers.EDT) { maven.mavenHomeType = originalMaven }
        linked.distributionType = DistributionType.BUNDLED
        val wrappers = listOf(".mvn/wrapper/maven-wrapper.properties", "gradle/wrapper/gradle-wrapper.properties")
        try {
            wrappers.forEach { install(root, ".", it) }
            lines = refresh()
            assertOutcome(lines, "maven@3.9.16", "skipped", "Maven Wrapper retained")
            assertOutcome(lines, "gradle@8.14.1", "skipped", "Gradle Wrapper retained")
            assertEquals(originalMaven, maven.mavenHomeType)
            assertEquals(DistributionType.BUNDLED, linked.distributionType)
            assertNull(linked.gradleHomePath)
            assertTrue(wrappers.all { File(root, it).readText().isEmpty() })
        } finally {
            for (path in wrappers) {
                val file = File(root, path)
                file.delete()
                file.parentFile.delete()
                file.parentFile.parentFile.delete()
            }
        }
    }

    fun testProjectDeclarationAndValidLocalInstallAreRequired() = scenario {
        val oldMaven = maven.mavenHomeType
        assertTrue("inherited/global activation must not write project settings", refresh().isEmpty())
        declare("maven 99", "gradle 8.14")
        val state = VfoxSettings.getInstance().state
        state.injectGradleJvm = true
        state.injectGradleDistribution = false
        val rejected = refresh()
        assertOutcome(rejected, "maven@99", "skipped", "no installed home")
        assertOutcome(rejected, "gradle@8.14.1", "skipped", "integration disabled")
        assertEquals(oldMaven, maven.mavenHomeType)
        assertEquals(DistributionType.BUNDLED, linked.distributionType)

        state.injectGradleDistribution = true
        declare("maven 3.9", "gradle 8.14")
        assertTrue(File(mavenHome, "bin/m2.conf").delete())
        assertTrue(File(gradleHome, "lib/gradle-core-8.14.1.jar").delete())
        val invalid = refresh()
        assertOutcome(invalid, "maven@3.9.16", "failed", "invalid Maven installation")
        assertOutcome(invalid, "gradle@8.14.1", "failed", "invalid Gradle distribution")
        assertEquals(oldMaven, maven.mavenHomeType)
        assertEquals(DistributionType.BUNDLED, linked.distributionType)
    }

    fun testGradleDoesNotWriteAnUnrelatedLinkedBuild() = scenario {
        declare("gradle 8.14")
        val unrelatedPath = gradleHome.path.replace('\\', '/')
        val unrelated = GradleProjectSettings().apply {
            externalProjectPath = unrelatedPath
            distributionType = DistributionType.BUNDLED
        }
        withContext(Dispatchers.EDT) { gradle.setLinkedProjectsSettings(listOf(unrelated)) }
        assertOutcome(refresh("gradle"), "gradle@8.14.1", "skipped", "no Gradle build linked at the project root")
        assertEquals(DistributionType.BUNDLED, unrelated.distributionType)
        assertNull(unrelated.gradleHomePath)
    }

    fun testSelectingABuildToolWithoutItsIdePluginReportsASkip() = scenario {
        declare("maven 3.9")
        val original = maven.mavenHomeType
        withContext(Dispatchers.EDT) {
            ExtensionTestUtil.maskExtensions(VfoxProjectInitializer.EP_NAME, emptyList(), testRootDisposable)
        }
        for (target in listOf("maven", null)) {
            assertOutcome(refresh(target), "maven@3.9.16", "skipped", "required IDE plugin unavailable (org.jetbrains.idea.maven)")
        }
        assertEquals(original, maven.mavenHomeType)
    }

    fun testAnIncompatibleOrFailingAdapterDoesNotBlockAnotherIntegration() = scenario {
        declare("maven 3.9", "gradle 8.14")
        val original = maven.mavenHomeType
        var failure: Throwable = NoSuchMethodError("changed plugin method")
        val brokenWriter = object : VfoxProjectInitializer {
            override val integration = VfoxProjectIntegration.MAVEN
            override suspend fun apply(project: Project, homes: Map<String, String>): Outcome = throw failure
        }
        withContext(Dispatchers.EDT) {
            ExtensionTestUtil.maskExtensions(VfoxProjectInitializer.EP_NAME,
                listOf(brokenWriter, VfoxGradleDistributionInjector()), testRootDisposable)
        }
        val first = refresh()
        assertOutcome(first, "maven@3.9.16", "failed", "IDE integration incompatible (NoSuchMethodError)")
        assertOutcome(first, "gradle@8.14.1", "succeeded", "Gradle distribution updated")
        failure = IllegalStateException("internal error detail")
        val retry = refresh()
        assertOutcome(retry, "maven@3.9.16", "failed", "could not write settings (IllegalStateException)")
        assertTrue(retry.none { "internal error detail" in it })
        assertOutcome(retry, "gradle@8.14.1", "skipped", "already matches")
        assertEquals(original, maven.mavenHomeType)
    }

    fun testEachProjectUsesItsOwnDeclarationAndWriteTarget() = scenario {
        declare("maven 3.9")
        val otherRoot = createTempDirectory("vfox-another-project").toFile()
        try {
            File(otherRoot, ".tool-versions").writeText("maven 3.8.8\n")
            val other = object : MockProject(null, testRootDisposable) {
                override fun getBasePath(): String = otherRoot.absolutePath
            }
            val writes = mutableMapOf<Project, String>()
            val writer = object : VfoxProjectInitializer {
                override val integration = VfoxProjectIntegration.MAVEN
                override suspend fun apply(project: Project, homes: Map<String, String>): Outcome =
                    commitProjectSetting(project) {
                        writes[project] = homes.getValue("maven")
                        Outcome.succeeded("test project setting updated")
                    }
            }
            withContext(Dispatchers.EDT) {
                ExtensionTestUtil.maskExtensions(VfoxProjectInitializer.EP_NAME, listOf(writer), testRootDisposable)
            }
            assertOutcome(refresh("maven"), "maven@3.9.16", "succeeded", "test project setting updated")
            assertEquals(mapOf<Project, String>(project to mavenHome.path), writes)
            VfoxProjectSync.refresh(other, "maven")
            assertEquals(mapOf(project to mavenHome.path, other to olderMavenHome.path), writes)
        } finally {
            otherRoot.deleteRecursively()
        }
    }

    fun testOptOutBeforeCommitPreventsSettingsWrite() = scenario {
        declare("maven 3.9")
        val writer = object : VfoxProjectInitializer {
            override val integration = VfoxProjectIntegration.MAVEN
            override suspend fun apply(project: Project, homes: Map<String, String>): Outcome {
                VfoxSettings.getInstance().state.injectMavenHome = false
                return commitProjectSetting(project) { error("must not write after opting out") }
            }
        }
        withContext(Dispatchers.EDT) {
            ExtensionTestUtil.maskExtensions(VfoxProjectInitializer.EP_NAME, listOf(writer), testRootDisposable)
        }
        assertOutcome(refresh("maven"), "maven@3.9.16", "skipped", "integration disabled")
    }

    fun testCancelledBuildToolApplicationIsLoggedAndPropagated() = scenario {
        declare("gradle 8.14")
        val cancelledWriter = object : VfoxProjectInitializer {
            override val integration = VfoxProjectIntegration.GRADLE
            override suspend fun apply(project: Project, homes: Map<String, String>): Outcome =
                throw CancellationException("application cancelled before write")
        }
        withContext(Dispatchers.EDT) {
            ExtensionTestUtil.maskExtensions(VfoxProjectInitializer.EP_NAME, listOf(cancelledWriter), testRootDisposable)
        }
        val audit = VfoxActionExecutor.plugin
        val parent = audit.runSuspending("test cancelled activation") {
            val id = checkNotNull(audit.currentId)
            try {
                VfoxProjectSync.refresh(project, "gradle")
                fail("application cancellation must reach the caller")
            } catch (_: CancellationException) {
                // The diagnostic and the parent operation can still be inspected.
            }
            id
        }
        assertOutcome(refreshLog(parent), "gradle@8.14.1", "cancelled", "application cancelled before write")
        assertEquals(DistributionType.BUNDLED, linked.distributionType)
    }

    private suspend fun refresh(sdk: String? = null): List<String> {
        val audit = VfoxActionExecutor.plugin
        val parent = audit.runSuspending(if (sdk == null) "test project refresh" else "test activate $sdk") {
            val parent = checkNotNull(audit.currentId)
            VfoxProjectSync.refresh(project, sdk)
            parent
        }
        return refreshLog(parent)
    }

    private fun refreshLog(parent: String): List<String> = checkNotNull(VfoxLog.logFile()).useLines { lines ->
        lines.filter { " parent=$parent] op: apply project " in it }.toList()
    }

    private fun assertOutcome(lines: List<String>, target: String, status: String, reason: String) {
        val start = lines.single { "op: apply project $target  started" in it }
        val end = lines.single { "op: apply project $target  $status in " in it }
        assertEquals(start.substringAfter("[action=").substringBefore(']'), end.substringAfter("[action=").substringBefore(']'))
        assertTrue(end, reason in end)
    }

    private fun scenario(block: suspend Scenario.() -> Unit) = runBlocking {
        withContext(Dispatchers.IO) {
            val state = VfoxSettings.getInstance().state
            val oldOptions = listOf(state.applyProjectSdkDefaults, state.injectMavenHome,
                state.injectGradleDistribution, state.injectGradleJvm, state.writeLogFile)
            val inventory = VfoxService.getInstance() as VfoxServiceImpl
            val oldScan = inventory.lastScan()
            val storage = createTempDirectory("vfox-build-tool-homes").toFile()
            val root = File(checkNotNull(project.basePath))
            val createdRoot = root.mkdirs()
            val fixture = Scenario(root, storage)
            check(!fixture.declaration.exists())
            val oldMavenHome = fixture.maven.mavenHomeType
            val oldGradleSettings = fixture.gradle.linkedProjectsSettings.toList()
            try {
                state.applyProjectSdkDefaults = false
                state.injectMavenHome = true
                state.injectGradleDistribution = true
                state.injectGradleJvm = false
                state.writeLogFile = true
                inventory.record(VfoxScan(sdks = listOf(
                    VfoxSdk("maven", listOf(
                        VfoxSdkVersion("maven", "3.9.16", home = fixture.mavenHome.path, active = true),
                        VfoxSdkVersion("maven", "3.8.8", home = fixture.olderMavenHome.path),
                    )),
                    VfoxSdk("gradle", listOf(VfoxSdkVersion("gradle", "8.14.1", home = fixture.gradleHome.path, active = true))),
                    VfoxSdk("golang", listOf(VfoxSdkVersion("golang", "1.25.0", home = fixture.goHome.path))),
                )))
                withContext(Dispatchers.EDT) { fixture.gradle.setLinkedProjectsSettings(listOf(fixture.linked)) }
                fixture.block()
            } finally {
                withContext(Dispatchers.EDT) {
                    fixture.maven.mavenHomeType = oldMavenHome
                    fixture.gradle.setLinkedProjectsSettings(oldGradleSettings)
                }
                fixture.declaration.delete()
                if (createdRoot) root.delete()
                storage.deleteRecursively()
                inventory.record(oldScan ?: VfoxScan())
                state.applyProjectSdkDefaults = oldOptions[0]
                state.injectMavenHome = oldOptions[1]
                state.injectGradleDistribution = oldOptions[2]
                state.injectGradleJvm = oldOptions[3]
                state.writeLogFile = oldOptions[4]
            }
        }
    }

    private inner class Scenario(val root: File, storage: File) {
        val declaration = File(root, ".tool-versions")
        val maven = MavenProjectsManager.getInstance(project).generalSettings
        val gradle = GradleSettings.getInstance(project)
        val linked = GradleProjectSettings().apply {
            externalProjectPath = root.path.replace('\\', '/')
            distributionType = DistributionType.BUNDLED
            gradleJvm = "existing-jdk"
        }
        val mavenHome = install(storage, "v-3.9.16/maven-3.9.16", "bin/mvn", "bin/mvn.cmd", "bin/m2.conf")
        val olderMavenHome = install(storage, "maven-3.8.8", "bin/mvn", "bin/mvn.cmd", "bin/m2.conf")
        val gradleHome = install(storage, "v-8.14.1/gradle-8.14.1", "bin/gradle", "bin/gradle.bat", "lib/gradle-core-8.14.1.jar")
        val goHome = install(storage, "v-1.25.0/golang-1.25.0", "bin/go", "bin/go.exe", "src/internal/buildcfg/zbootstrap.go").apply {
            resolve("src/internal/buildcfg/zbootstrap.go").writeText("package buildcfg\nconst version = \"go1.25.0\"\n")
        }

        fun declare(vararg versions: String) = declaration.writeText(versions.joinToString("\n", postfix = "\n"))
    }

    private fun install(root: File, name: String, vararg files: String): File = File(root, name).apply {
        for (relative in files) File(this, relative).apply {
            parentFile.mkdirs()
            writeText("")
        }
    }
}
