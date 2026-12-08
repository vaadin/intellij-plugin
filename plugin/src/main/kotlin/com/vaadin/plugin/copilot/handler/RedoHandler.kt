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
    override fun runManagerActions(undoManager: UndoManager, editor: FileEditor, batch: Batch): Int {
        var commandCount = 0
        while (commandCount < batch.commandCount && isAvailable(undoManager, editor, batch)) {
            val nextNanoTime = undoManager.getNextRedoNanoTime(editor)
            undoManager.redo(editor)
            if (undoManager.isRedoAvailable(editor) && undoManager.getNextRedoNanoTime(editor) == nextNanoTime) {
                LOG.info("Redo of ${editor.file} was not performed")
                break
            }
            commandCount++
        }
        return commandCount
    }

    override fun actionsPerformed(vfsFile: VirtualFile, commandCount: Int) {
        getCopilotUndoManager().redoPerformed(vfsFile)
        LOG.info("$vfsFile redo performed, $commandCount command(s) replayed")
    }

    override fun actionsUnavailable(vfsFile: VirtualFile) {
        getCopilotUndoManager().redoUnavailable(vfsFile)
    }
}
