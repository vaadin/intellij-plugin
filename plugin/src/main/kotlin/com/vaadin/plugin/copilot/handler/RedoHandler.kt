package com.vaadin.plugin.copilot.handler

import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.vaadin.plugin.copilot.service.CopilotUndoManager.Batch

class RedoHandler(project: Project, data: Map<String, Any>) : UndoHandler(project, data) {

    override fun getBatch(vfsFile: VirtualFile): Batch? {
        return getCopilotUndoManager().peekRedoBatch(vfsFile)
    }

    override fun isAvailable(undoManager: UndoManager, editor: FileEditor, batch: Batch): Boolean {
        return undoManager.isRedoAvailable(editor)
    }

    /**
     * Replays exactly the commands the matching undo reverted. Stops early when a command is not replayed, e.g. because
     * the user declined the platform's confirmation dialog.
     */
    override fun runManagerActions(undoManager: UndoManager, editor: FileEditor, batch: Batch): Outcome {
        var commandCount = 0
        while (commandCount < batch.commandCount && isAvailable(undoManager, editor, batch)) {
            val nanoTime = undoManager.getNextRedoNanoTime(editor)
            undoManager.redo(editor)
            // a replayed command moves back to the top of the undo stack, keeping its timestamp
            if (!undoManager.isUndoAvailable(editor) || undoManager.getNextUndoNanoTime(editor) != nanoTime) {
                LOG.info("Redo of ${editor.file} was not performed")
                return Outcome(commandCount, false)
            }
            commandCount++
        }
        return Outcome(commandCount, true)
    }

    override fun actionsPerformed(vfsFile: VirtualFile, commandCount: Int) {
        getCopilotUndoManager().redoPerformed(vfsFile)
        LOG.info("$vfsFile redo performed, $commandCount command(s) replayed")
    }

    override fun actionsStopped(vfsFile: VirtualFile, commandCount: Int) {
        getCopilotUndoManager().redoStopped(vfsFile, commandCount)
        LOG.info("$vfsFile redo stopped, $commandCount command(s) replayed")
    }

    override fun actionsUnavailable(vfsFile: VirtualFile) {
        getCopilotUndoManager().redoUnavailable(vfsFile)
    }
}
