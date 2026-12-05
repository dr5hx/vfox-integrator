package com.dr5hx.vfox.buildtools

import com.dr5hx.vfox.VfoxBundle.message
import com.dr5hx.vfox.core.VfoxActionExecutor.Outcome
import com.dr5hx.vfox.inject.localAbsolutePath
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.ManagingFS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** A confirmed version change for the project-root Wrapper. Uses the IDE document/undo model. */
internal object VfoxMavenWrapperUpdate {
    suspend fun update(project: Project, version: String, confirm: suspend (String, String) -> Boolean): Outcome {
        if (project.isDisposed) return Outcome.skipped("project closed")
        val file = findWrapper(project) ?: return Outcome.skipped("no local project-root Maven Wrapper file")
        val manager = FileDocumentManager.getInstance()
        val document = readAction { manager.getDocument(file) } ?: return Outcome.failed("could not read Maven Wrapper properties")
        val (text, documentStamp, fileStamp) = readAction {
            if (manager.isDocumentUnsaved(document)) return@readAction null
            Triple(document.text, document.modificationStamp, file.modificationStamp)
        } ?: return Outcome.skipped("save the Maven Wrapper file before changing its version")
        val edit = when (val plan = withContext(Dispatchers.IO) { VfoxMavenWrapper.plan(text, version) }) {
            is VfoxMavenWrapper.Plan.Skip -> return Outcome.skipped(plan.reason)
            is VfoxMavenWrapper.Plan.Edit -> plan
        }
        val approved = withContext(Dispatchers.EDT) {
            if (project.isDisposed) null else confirm(edit.from, edit.to)
        } ?: return Outcome.skipped("project closed")
        if (!approved) return Outcome.cancelled("confirmation declined")
        if (findWrapper(project) != file) return Outcome.skipped("Maven Wrapper file changed after confirmation")
        return withContext(Dispatchers.EDT) {
            if (project.isDisposed) return@withContext Outcome.skipped("project closed")
            val result = WriteCommandAction.writeCommandAction(project).withName(message("mavenWrapper.title"))
                .compute<Outcome, RuntimeException> {
                    when {
                        !file.isValid || file.modificationStamp != fileStamp ||
                            document.modificationStamp != documentStamp || manager.isDocumentUnsaved(document) ->
                            Outcome.skipped("Maven Wrapper file changed after confirmation")
                        !file.isWritable -> Outcome.failed("Maven Wrapper file is read-only")
                        else -> {
                            document.replaceString(edit.range.first, edit.range.last + 1, edit.value)
                            Outcome.succeeded("Maven Wrapper ${edit.from} -> ${edit.to}")
                        }
                    }
                }
            if (result.status != "succeeded") return@withContext result
            manager.saveDocumentAsIs(document)
            if (manager.isDocumentUnsaved(document)) return@withContext Outcome.failed("could not save Maven Wrapper properties")
            withContext(NonCancellable + Dispatchers.IO) {
                // Newer IDEs can queue file writes after a document save. Don't report success
                // until the distribution pin is on disk and visible to an external mvnw/CI run.
                ManagingFS.getInstance().flushPendingUpdates(file)
            }
            result
        }
    }

    private suspend fun findWrapper(project: Project): VirtualFile? = withContext(Dispatchers.IO) {
        val root = project.basePath?.let(::localAbsolutePath) ?: return@withContext null
        val path = root.resolve(VfoxMavenWrapper.PROPERTIES_PATH)
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return@withContext null
        // Reject linked wrapper files or directories; never rewrite a different project's Wrapper.
        val actual = path.toRealPath()
        if (localAbsolutePath(actual.toString()) == null || actual != root.toRealPath().resolve(VfoxMavenWrapper.PROPERTIES_PATH)) {
            return@withContext null
        }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(actual)?.also { it.refresh(false, false) }
    }
}
