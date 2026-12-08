package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxLocalToolInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.commitProjectSetting
import com.intellij.openapi.project.Project
import org.jetbrains.idea.maven.project.MavenInSpecificPath
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.jetbrains.idea.maven.project.MavenWrapper
import org.jetbrains.idea.maven.utils.MavenUtil
import java.nio.file.Files
import java.nio.file.Path

/** Applies the declared Maven installation after the inventory is ready, without changing Wrapper projects. */
internal class VfoxMavenHomeInjector : VfoxLocalToolInitializer(VfoxProjectIntegration.MAVEN) {
    override suspend fun applyHome(project: Project, root: Path, home: Path): Outcome {
        val manager = MavenProjectsManager.getInstance(project)
        val previous = manager.generalSettings.mavenHomeType
        if (previous == MavenWrapper || hasWrapper(root) || manager.rootProjects.any { hasWrapper(it.directoryPath) }) {
            return Outcome.skipped("Maven Wrapper retained")
        }
        if (!MavenUtil.isValidMavenHome(home)) return Outcome.failed("invalid Maven installation")
        val target = MavenInSpecificPath(home.toString())
        val updated = if (home.startsWith(root)) "Maven home updated to a project path" else "Maven home updated"
        return commitProjectSetting(project) {
            val settings = manager.generalSettings
            when (settings.mavenHomeType) {
                target -> Outcome.skipped("Maven home already matches")
                MavenWrapper -> Outcome.skipped("Maven Wrapper retained")
                previous -> {
                    settings.mavenHomeType = target
                    Outcome.succeeded(updated)
                }
                else -> Outcome.skipped("Maven home changed while applying")
            }
        }
    }

    private fun hasWrapper(root: Path): Boolean =
        Files.isRegularFile(root.resolve(VfoxMavenWrapper.PROPERTIES_PATH))
}
