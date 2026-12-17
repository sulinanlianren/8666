package com.shadiao.manager.tools

/**
 * Pure-Kotlin VT-100 / ANSI escape sequence parser for TerminalActivity (#9).
 * Supports SGR foreground/bold/reset codes, \r line overwrite, and \u001B[2J clear screen.
 */
object AnsiTerminalParser {

    data class AnsiSpan(
        val start: Int,
        val end: Int,
        val fgColor: Int,
        val bold: Boolean
    )

    data class ParseResult(
        val text: String,
        val spans: List<AnsiSpan>,
        val clearScreen: Boolean
    )

    private val defaultFg = 0xFFE6EDF3.toInt()

    private val basicColors = intArrayOf(
        0xFF484F58.toInt(), // 0 black
        0xFFFF7B72.toInt(), // 1 red
        0xFF3FB950.toInt(), // 2 green
        0xFFD29922.toInt(), // 3 yellow
        0xFF58A6FF.toInt(), // 4 blue
        0xFFBC8CFF.toInt(), // 5 magenta
        0xFF39C5CF.toInt(), // 6 cyan
        0xFFE6EDF3.toInt()  // 7 white
    )

    private val brightColors = intArrayOf(
        0xFF6E7681.toInt(), // 0 bright black
        0xFFFFA198.toInt(), // 1 bright red
        0xFF56D364.toInt(), // 2 bright green
        0xFFE3B341.toInt(), // 3 bright yellow
        0xFF79C0FF.toInt(), // 4 bright blue
        0xFFD2A8FF.toInt(), // 5 bright magenta
        0xFF56D4DD.toInt(), // 6 bright cyan
        0xFFFFFFFF.toInt()  // 7 bright white
    )

    fun parse(raw: String): ParseResult {
        var clearScreen = false
        val sb = StringBuilder()
        val spans = mutableListOf<AnsiSpan>()

        var curFg = defaultFg
        var curBold = false
        var spanStart = 0

        fun flushSpan() {
            val end = sb.length
            if (end > spanStart && (curFg != defaultFg || curBold)) {
                spans.add(AnsiSpan(spanStart, end, curFg, curBold))
            }
            spanStart = end
        }

        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\u001B' && i + 1 < raw.length && raw[i + 1] == '[') {
                // Parse CSI sequence: ESC [ params cmd
                var j = i + 2
                while (j < raw.length && (raw[j].isDigit() || raw[j] == ';' || raw[j] == '?')) {
                    j++
                }
                if (j < raw.length) {
                    val params = raw.substring(i + 2, j)
                    val cmd = raw[j]
                    when (cmd) {
                        'm' -> {
                            flushSpan()
                            val codes = if (params.isEmpty()) listOf(0) else params.split(';').mapNotNull { it.toIntOrNull() }
                            for (code in codes) {
                                when (code) {
                                    0 -> { curFg = defaultFg; curBold = false }
                                    1 -> curBold = true
                                    22 -> curBold = false
                                    in 30..37 -> curFg = basicColors[code - 30]
                                    39 -> curFg = defaultFg
                                    in 90..97 -> curFg = brightColors[code - 90]
                                }
                            }
                            spanStart = sb.length
                        }
                        'J' -> {
                            if (params == "2" || params == "3") {
                                clearScreen = true
                                sb.setLength(0)
                                spans.clear()
                                spanStart = 0
                            }
                        }
                        'K' -> {
                            // Erase to end of line - no-op in append stream
                        }
                    }
                    i = j + 1
                    continue
                }
            } else if (ch == '\r') {
                if (i + 1 < raw.length && raw[i + 1] == '\n') {
                    sb.append('\n')
                    i += 2
                    continue
                } else {
                    // Overwrite current line
                    val lastNl = sb.lastIndexOf('\n')
                    sb.setLength(if (lastNl < 0) 0 else lastNl + 1)
                    spans.removeAll { it.start >= sb.length }
                    spanStart = sb.length
                    i++
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        flushSpan()
        return ParseResult(text = sb.toString(), spans = spans, clearScreen = clearScreen)
    }
}
