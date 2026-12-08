package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.VfoxLocalToolInitializer
import com.dr5hx.vfox.inject.VfoxProjectIntegration
import com.dr5hx.vfox.inject.updateLocalExecutable
import com.intellij.openapi.project.Project
import org.intellij.terraform.runtime.TfProjectSettings
import java.nio.file.Path

/** Only the Terraform CLI path in this project changes; no configuration files or commands. */
internal class VfoxTerraformPathInjector : VfoxLocalToolInitializer(VfoxProjectIntegration.TERRAFORM) {
    override suspend fun applyHome(project: Project, root: Path, home: Path): Outcome {
        val settings = TfProjectSettings.getInstance(project)
        return updateLocalExecutable(project, root, home, { settings.toolPath }, { settings.toolPath = it })
    }
}
