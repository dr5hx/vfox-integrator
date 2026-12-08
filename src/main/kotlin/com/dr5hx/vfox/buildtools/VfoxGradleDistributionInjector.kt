package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxLocalToolInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.commitProjectSetting
import com.dr5hx.vfox.inject.localAbsolutePath
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import org.jetbrains.plugins.gradle.service.GradleInstallationManager
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.nio.file.Files
import java.nio.file.Path

/** Applies a local Gradle distribution to the linked project root, independently of its JVM. */
internal class VfoxGradleDistributionInjector : VfoxLocalToolInitializer(VfoxProjectIntegration.GRADLE) {
    override suspend fun applyHome(project: Project, root: Path, home: Path): Outcome {
        val settings = GradleSettings.getInstance(project)
        // Do not infer a target from the first linked build; it can be a different project.
        val linked = settings.linkedProjectsSettings.singleOrNull { it.externalProjectPath?.let(::localAbsolutePath) == root }
            ?: return Outcome.skipped("no Gradle build linked at the project root")
        val previousType = linked.distributionType
        val previousHome = linked.gradleHomePath
        if (previousType.usesWrapper() || Files.isRegularFile(root.resolve("gradle/wrapper/gradle-wrapper.properties"))) {
            return Outcome.skipped("Gradle Wrapper retained")
        }
        val launcher = if (SystemInfo.isWindows) "gradle.bat" else "gradle"
        if (!Files.isRegularFile(home.resolve("bin/$launcher")) ||
            !GradleInstallationManager.getInstance().isGradleSdkHome(project, home)) {
            return Outcome.failed("invalid Gradle distribution")
        }
        return commitProjectSetting(project) {
            when {
                settings.linkedProjectsSettings.none { it === linked } -> Outcome.skipped("Gradle build link changed while applying")
                linked.distributionType.usesWrapper() -> Outcome.skipped("Gradle Wrapper retained")
                linked.distributionType == DistributionType.LOCAL && linked.gradleHomePath == home ->
                    Outcome.skipped("Gradle distribution already matches")
                linked.distributionType != previousType || linked.gradleHomePath != previousHome ->
                    Outcome.skipped("Gradle distribution changed while applying")
                else -> {
                    linked.gradleHomePath = home
                    linked.distributionType = DistributionType.LOCAL
                    val detail = if (home.startsWith(root)) "Gradle distribution updated to a project path" else "Gradle distribution updated"
                    Outcome.succeeded(detail)
                }
            }
        }
    }

    private fun DistributionType?.usesWrapper(): Boolean =
        this == DistributionType.DEFAULT_WRAPPED || this == DistributionType.WRAPPED
}
