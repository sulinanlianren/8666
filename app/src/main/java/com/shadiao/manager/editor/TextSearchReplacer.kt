package com.shadiao.manager.editor

data class TextMatch(
    val start: Int,
    val end: Int
)

data class ReplaceResult(
    val updatedText: String,
    val replacedCount: Int
)

class TextSearchReplacer {

    fun findAll(
        text: String,
        query: String,
        ignoreCase: Boolean = true,
        useRegex: Boolean = false
    ): Result<List<TextMatch>> {
        if (query.isEmpty() || text.isEmpty()) {
            return Result.success(emptyList())
        }
        return runCatching {
            if (useRegex) {
                val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                val regex = Regex(query, options)
                regex.findAll(text)
                    .filter { it.range.first <= it.range.last }
                    .map { TextMatch(it.range.first, it.range.last + 1) }
                    .toList()
            } else {
                val matches = mutableListOf<TextMatch>()
                var index = 0
                while (true) {
                    val found = text.indexOf(query, startIndex = index, ignoreCase = ignoreCase)
                    if (found < 0) break
                    matches.add(TextMatch(found, found + query.length))
                    index = found + query.length.coerceAtLeast(1)
                }
                matches
            }
        }
    }

    fun replaceOne(
        text: String,
        match: TextMatch,
        replacement: String
    ): String {
        if (match.start < 0 || match.end > text.length || match.start > match.end) {
            return text
        }
        return buildString(text.length - (match.end - match.start) + replacement.length) {
            append(text, 0, match.start)
            append(replacement)
            append(text, match.end, text.length)
        }
    }

    fun replaceAll(
        text: String,
        query: String,
        replacement: String,
        ignoreCase: Boolean = true,
        useRegex: Boolean = false
    ): Result<ReplaceResult> {
        val matchesResult = findAll(text, query, ignoreCase, useRegex)
        return matchesResult.map { matches ->
            if (matches.isEmpty()) {
                ReplaceResult(text, 0)
            } else if (useRegex) {
                val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                val updated = Regex(query, options).replace(text, replacement)
                ReplaceResult(updated, matches.size)
            } else {
                val sb = StringBuilder(text.length)
                var cursor = 0
                for (m in matches) {
                    sb.append(text, cursor, m.start)
                    sb.append(replacement)
                    cursor = m.end
                }
                sb.append(text, cursor, text.length)
                ReplaceResult(sb.toString(), matches.size)
            }
        }
    }
}

class TextUndoStack(private val maxEntries: Int = 30) {
    private val history = ArrayDeque<String>()

    fun push(snapshot: String) {
        if (history.lastOrNull() == snapshot) return
        if (history.size >= maxEntries) {
            history.removeFirst()
        }
        history.addLast(snapshot)
    }

    fun canUndo(): Boolean = history.isNotEmpty()

    fun pop(): String? = if (history.isEmpty()) null else history.removeLast()

    fun clear() = history.clear()
}

class TextUndoRedoManager(private val maxEntries: Int = 50) {
    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()

    fun recordBeforeChange(snapshot: String) {
        if (undoStack.lastOrNull() == snapshot) return
        if (undoStack.size >= maxEntries) undoStack.removeFirst()
        undoStack.addLast(snapshot)
        redoStack.clear()
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun undo(current: String): String? {
        if (undoStack.isEmpty()) return null
        redoStack.addLast(current)
        return undoStack.removeLast()
    }

    fun redo(current: String): String? {
        if (redoStack.isEmpty()) return null
        undoStack.addLast(current)
        return redoStack.removeLast()
    }
}
