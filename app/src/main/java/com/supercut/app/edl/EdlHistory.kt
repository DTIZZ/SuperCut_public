package com.supercut.app.edl

/**
 * Pure immutable undo/redo history for [EdlState].
 */
data class EdlHistory(
    val current: EdlState,
    val undoStack: List<EdlState> = emptyList(),
    val redoStack: List<EdlState> = emptyList()
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun push(nextState: EdlState): EdlHistory {
        if (nextState.normalizedCuts == current.normalizedCuts &&
            nextState.durationUs == current.durationUs
        ) {
            return this
        }
        return EdlHistory(
            current = nextState,
            undoStack = (undoStack + current).takeLast(MAX_HISTORY_DEPTH),
            redoStack = emptyList()
        )
    }

    fun undo(): EdlHistory {
        if (!canUndo) return this
        val previous = undoStack.last()
        return EdlHistory(
            current = previous,
            undoStack = undoStack.dropLast(1),
            redoStack = redoStack + current
        )
    }

    fun redo(): EdlHistory {
        if (!canRedo) return this
        val next = redoStack.last()
        return EdlHistory(
            current = next,
            undoStack = undoStack + current,
            redoStack = redoStack.dropLast(1)
        )
    }

    companion object {
        const val MAX_HISTORY_DEPTH = 100
    }
}
