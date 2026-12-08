package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxLocalToolInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.updateLocalExecutable
import com.intellij.deno.DenoSettings
import com.intellij.openapi.project.Project
import java.nio.file.Path

/** Writes the path used by the Deno plugin without enabling Deno or switching the JS runtime. */
internal class VfoxDenoPathInjector : VfoxLocalToolInitializer(VfoxProjectIntegration.DENO) {
    override suspend fun applyHome(project: Project, root: Path, home: Path): Outcome {
        val settings = DenoSettings.getService(project)
        return updateLocalExecutable(project, root, home, settings::getDenoPath, settings::setDenoPath) {
            "Deno is disabled in the project".takeIf { settings.isDisableDeno() }
        }
    }
}
