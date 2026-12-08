package com.vaadin.plugin.copilot.handler

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findDocument
import com.vaadin.plugin.copilot.service.CopilotUndoManager.Batch
import io.netty.handler.codec.http.HttpResponseStatus
import java.io.File

open class UndoHandler(project: Project, data: Map<String, Any>) : AbstractHandler(project) {

    companion object {
        /** Safety net against a command that refuses to be reverted, which would loop forever. */
        const val MAX_COMMANDS_PER_BATCH = 100
    }

    /**
     * @param commandCount how many commands were reverted or replayed
     * @param completed false when a command was not, e.g. because the user declined the platform's confirmation dialog,
     *   so the batch is only partly done
     */
    class Outcome(val commandCount: Int, val completed: Boolean)

    private val vfsFiles: ArrayList<VirtualFile> = ArrayList()

    init {
        val paths = data["files"] as Collection<String>
        for (path in paths) {
            val file = File(path)
            if (isFileInsideProject(project, file)) {
                var vfsFile = VfsUtil.findFileByIoFile(file, true)
                if (vfsFile != null) {
                    vfsFiles.add(vfsFile)
                } else {
                    // if we want to undo file removal we need to create empty virtual file to write
                    // content
                    runInEdt {
                        WriteAction.run<Throwable> {
                            val parent = VfsUtil.createDirectories(file.parent)
                            vfsFile = parent.createChildData(this, file.name)
                            vfsFiles.add(vfsFile!!)
                        }
                    }
                }
            } else {
                LOG.warn("File $path is not a part of a project")
            }
        }
    }

    override fun run(): HandlerResponse {
        var performed = false
        for (vfsFile in vfsFiles) {
            val batch = getBatch(vfsFile) ?: continue

            // The work below is only queued on the EDT, so this tells whether there is a batch to
            // undo, not whether the
            // user confirmed the platform's dialog: waiting for that would block the request on a
            // modal dialog.
            performed = true

            runInEdt {
                getEditorWrapper(vfsFile).use { wrapper ->
                    val undoManager = UndoManager.getInstance(project)
                    val editor = wrapper.getFileEditor()
                    if (!isAvailable(undoManager, editor, batch)) {
                        LOG.info("$vfsFile is no longer in the IDE undo history")
                        actionsUnavailable(vfsFile)
                        return@use
                    }
                    // No write action: undo takes its own and may show a dialog,
                    // which is not allowed inside one.
                    val outcome = runManagerActions(undoManager, editor, batch)
                    if (outcome.commandCount > 0) {
                        commitAndFlush(vfsFile.findDocument())
                    }
                    if (outcome.completed) {
                        actionsPerformed(vfsFile, outcome.commandCount)
                    } else {
                        actionsStopped(vfsFile, outcome.commandCount)
                    }
                }
            }
        }

        val data = mapOf("performed" to performed)
        return HandlerResponse(HttpResponseStatus.OK, data)
    }

    open fun getBatch(vfsFile: VirtualFile): Batch? {
        return getCopilotUndoManager().peekUndoBatch(vfsFile)
    }

    /** Whether the IDE still holds the first command to revert for this [batch]. */
    open fun isAvailable(undoManager: UndoManager, editor: FileEditor, batch: Batch): Boolean {
        return undoManager.isUndoAvailable(editor) && undoManager.getNextUndoNanoTime(editor) >= batch.nanoTime
    }

    /**
     * Reverts every command the IDE created at or after the Copilot write this [batch] stands for, and stops at the
     * first command that predates it. The platform timestamps every undoable command, so the follow-up actions
     * triggered by the write are covered no matter how long they took to arrive.
     *
     * Stops early when a command is not reverted, e.g. because the user declined the platform's confirmation dialog.
     */
    open fun runManagerActions(undoManager: UndoManager, editor: FileEditor, batch: Batch): Outcome {
        var commandCount = 0
        while (commandCount < MAX_COMMANDS_PER_BATCH && isAvailable(undoManager, editor, batch)) {
            val nanoTime = undoManager.getNextUndoNanoTime(editor)
            undoManager.undo(editor)
            // a reverted command moves to the top of the redo stack, keeping its timestamp
            if (!undoManager.isRedoAvailable(editor) || undoManager.getNextRedoNanoTime(editor) != nanoTime) {
                LOG.info("Undo of ${editor.file} was not performed")
                return Outcome(commandCount, false)
            }
            commandCount++
        }
        return Outcome(commandCount, true)
    }

    open fun actionsPerformed(vfsFile: VirtualFile, commandCount: Int) {
        getCopilotUndoManager().undoPerformed(vfsFile, commandCount)
        LOG.info("$vfsFile undo performed, $commandCount command(s) reverted")
    }

    /** Called when only [commandCount] commands were reverted; the next undo continues from there. */
    open fun actionsStopped(vfsFile: VirtualFile, commandCount: Int) {
        getCopilotUndoManager().undoStopped(vfsFile, commandCount)
        LOG.info("$vfsFile undo stopped, $commandCount command(s) reverted")
    }

    open fun actionsUnavailable(vfsFile: VirtualFile) {
        getCopilotUndoManager().undoUnavailable(vfsFile)
    }
}
