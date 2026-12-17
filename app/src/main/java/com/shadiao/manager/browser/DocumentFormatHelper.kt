package com.shadiao.manager.browser

object DocumentFormatHelper {

    fun parseCsvLine(line: String, sep: Char = ','): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == sep && !inQuotes -> {
                    out.add(sb.toString())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString())
        return out
    }

    /**
     * 完整离线 GFM Markdown -> HTML 解析器：
     * 支持表格（含对齐方式）、代码块、行内代码、任务列表、有序/无序列表、引用、分割线、加粗/斜体/删除线、链接与图片。
     */
    fun markdownToSimpleHtml(md: String): String {
        val sb = StringBuilder()
        sb.append(
            """
            <!DOCTYPE html>
            <html><head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
            :root { color-scheme: light dark; }
            body {
                font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Microsoft YaHei", sans-serif;
                padding: 16px; line-height: 1.68; color: #24292f; background: #ffffff;
                word-wrap: break-word; font-size: 15px;
            }
            h1, h2, h3, h4, h5, h6 {
                color: #1f2328; margin: 18px 0 10px; font-weight: 600; line-height: 1.3;
            }
            h1 { font-size: 1.75em; border-bottom: 1px solid #d0d7de; padding-bottom: 6px; }
            h2 { font-size: 1.4em; border-bottom: 1px solid #d8dee4; padding-bottom: 5px; }
            h3 { font-size: 1.18em; }
            p { margin: 8px 0; }
            a { color: #0969da; text-decoration: none; }
            a:hover { text-decoration: underline; }
            code {
                font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                background: #f6f8fa; padding: 2px 6px; border-radius: 4px; font-size: 0.9em; color: #c7254e;
            }
            pre {
                background: #f6f8fa; padding: 12px 14px; border-radius: 6px;
                overflow-x: auto; border: 1px solid #d0d7de; margin: 10px 0;
            }
            pre code { background: transparent; padding: 0; color: #24292f; font-size: 0.88em; }
            blockquote {
                border-left: 4px solid #0969da; margin: 10px 0; padding: 4px 12px;
                color: #57606a; background: #f6f8fa; border-radius: 0 4px 4px 0;
            }
            ul, ol { padding-left: 22px; margin: 8px 0; }
            li { margin: 4px 0; }
            hr { border: 0; border-top: 1px solid #d0d7de; margin: 16px 0; }
            .table-wrap { overflow-x: auto; margin: 12px 0; border-radius: 6px; border: 1px solid #d0d7de; }
            table { border-collapse: collapse; width: 100%; min-width: 320px; font-size: 0.94em; }
            th, td { border: 1px solid #d0d7de; padding: 8px 11px; vertical-align: top; }
            thead th { background: #f6f8fa; font-weight: 600; color: #1f2328; }
            tbody tr:nth-child(even) { background: #f9fbfd; }
            img { max-width: 100%; height: auto; border-radius: 4px; }
            .task-box { margin-right: 6px; accent-color: #0969da; }
            </style>
            </head><body>
            """.trimIndent()
        )

        val lines = md.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        var inCode = false
        var listMode: String? = null // "ul" or "ol"

        fun closeList() {
            if (listMode != null) {
                sb.append("</$listMode>\n")
                listMode = null
            }
        }

        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()

            // Fenced code blocks ```
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                closeList()
                if (!inCode) {
                    inCode = true
                    sb.append("<pre><code>")
                } else {
                    inCode = false
                    sb.append("</code></pre>\n")
                }
                i++
                continue
            }
            if (inCode) {
                sb.append(escapeHtmlBasic(raw)).append('\n')
                i++
                continue
            }

            // GFM Table detection: header row + separator row (e.g. | --- | :---: |)
            if (i + 1 < lines.size && looksLikeTableRow(trimmed) && isTableSeparatorRow(lines[i + 1].trim())) {
                closeList()
                val headers = splitTableCells(trimmed)
                val aligns = parseTableAlignments(lines[i + 1].trim(), headers.size)
                sb.append("<div class=\"table-wrap\"><table><thead><tr>")
                for (c in headers.indices) {
                    val align = aligns.getOrElse(c) { "left" }
                    sb.append("<th style=\"text-align:$align;\">${formatInline(headers[c])}</th>")
                }
                sb.append("</tr></thead><tbody>\n")
                i += 2
                while (i < lines.size) {
                    val rowTrim = lines[i].trim()
                    if (rowTrim.isEmpty() || !rowTrim.contains('|')) break
                    val cells = splitTableCells(rowTrim)
                    sb.append("<tr>")
                    for (c in 0 until maxOf(headers.size, cells.size)) {
                        val align = aligns.getOrElse(c) { "left" }
                        val cellText = cells.getOrElse(c) { "" }
                        sb.append("<td style=\"text-align:$align;\">${formatInline(cellText)}</td>")
                    }
                    sb.append("</tr>\n")
                    i++
                }
                sb.append("</tbody></table></div>\n")
                continue
            }

            // Blank line
            if (trimmed.isEmpty()) {
                closeList()
                i++
                continue
            }

            // Horizontal rule
            if (Regex("""^([-*_])(\s*\1){2,}\s*$""").matches(trimmed)) {
                closeList()
                sb.append("<hr/>\n")
                i++
                continue
            }

            // Headings # .. ######
            val headingMatch = Regex("""^(#{1,6})\s+(.+)$""").find(trimmed)
            if (headingMatch != null) {
                closeList()
                val level = headingMatch.groupValues[1].length
                val text = headingMatch.groupValues[2].trimEnd('#', ' ')
                sb.append("<h$level>${formatInline(text)}</h$level>\n")
                i++
                continue
            }

            // Blockquote
            if (trimmed.startsWith(">")) {
                closeList()
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                    i++
                }
                sb.append("<blockquote>${quoteLines.joinToString("<br/>") { formatInline(it) }}</blockquote>\n")
                continue
            }

            // Unordered / Task list
            val ulMatch = Regex("""^[-*+]\s+(.+)$""").find(trimmed)
            if (ulMatch != null) {
                if (listMode != "ul") {
                    closeList()
                    listMode = "ul"
                    sb.append("<ul>\n")
                }
                val body = ulMatch.groupValues[1]
                val taskDone = Regex("""^\[([xX ])\]\s+(.*)$""").find(body)
                if (taskDone != null) {
                    val checked = if (taskDone.groupValues[1].equals("x", true)) "checked" else ""
                    sb.append("<li><input class=\"task-box\" type=\"checkbox\" disabled $checked/>${formatInline(taskDone.groupValues[2])}</li>\n")
                } else {
                    sb.append("<li>${formatInline(body)}</li>\n")
                }
                i++
                continue
            }

            // Ordered list
            val olMatch = Regex("""^\d+\.\s+(.+)$""").find(trimmed)
            if (olMatch != null) {
                if (listMode != "ol") {
                    closeList()
                    listMode = "ol"
                    sb.append("<ol>\n")
                }
                sb.append("<li>${formatInline(olMatch.groupValues[1])}</li>\n")
                i++
                continue
            }

            // Paragraph
            closeList()
            val paraLines = mutableListOf(trimmed)
            i++
            while (i < lines.size) {
                val nextTrim = lines[i].trim()
                if (nextTrim.isEmpty() || nextTrim.startsWith("#") || nextTrim.startsWith(">") ||
                    nextTrim.startsWith("```") || nextTrim.startsWith("~~~") ||
                    Regex("""^[-*+]\s+""").containsMatchIn(nextTrim) ||
                    Regex("""^\d+\.\s+""").containsMatchIn(nextTrim) ||
                    (i + 1 < lines.size && looksLikeTableRow(nextTrim) && isTableSeparatorRow(lines[i + 1].trim()))
                ) {
                    break
                }
                paraLines.add(nextTrim)
                i++
            }
            sb.append("<p>${paraLines.joinToString("<br/>") { formatInline(it) }}</p>\n")
        }

        closeList()
        if (inCode) sb.append("</code></pre>\n")
        sb.append("</body></html>")
        return sb.toString()
    }

    private fun looksLikeTableRow(trimmed: String): Boolean {
        return trimmed.contains('|') && splitTableCells(trimmed).isNotEmpty()
    }

    private fun isTableSeparatorRow(trimmed: String): Boolean {
        if (!trimmed.contains('|') || !trimmed.contains('-')) return false
        val cells = splitTableCells(trimmed)
        if (cells.isEmpty()) return false
        return cells.all { Regex("""^:?-{2,}:?$""").matches(it.trim()) }
    }

    private fun splitTableCells(row: String): List<String> {
        var s = row.trim()
        if (s.startsWith('|')) s = s.substring(1)
        if (s.endsWith('|') && !s.endsWith("\\|")) s = s.substring(0, s.length - 1)
        return s.split(Regex("""(?<!\\)\|""")).map { it.replace("\\|", "|").trim() }
    }

    private fun parseTableAlignments(sepRow: String, colCount: Int): List<String> {
        val cells = splitTableCells(sepRow)
        return (0 until colCount).map { idx ->
            val cell = cells.getOrElse(idx) { "" }.trim()
            val left = cell.startsWith(':')
            val right = cell.endsWith(':')
            when {
                left && right -> "center"
                right -> "right"
                else -> "left"
            }
        }
    }

    private fun formatInline(raw: String): String {
        val codeSpans = mutableListOf<String>()
        val withPlaceholders = Regex("""`([^`]+)`""").replace(raw) { m ->
            val idx = codeSpans.size
            codeSpans.add("<code>${escapeHtmlBasic(m.groupValues[1])}</code>")
            "\u0000CODE$idx\u0000"
        }

        var s = escapeHtmlBasic(withPlaceholders)
        // Images ![alt](url)
        s = Regex("""!\[([^\]]*)\]\(([^)]+)\)""").replace(s) { m ->
            "<img src=\"${m.groupValues[2]}\" alt=\"${m.groupValues[1]}\"/>"
        }
        // Links [text](url)
        s = Regex("""\[([^\]]+)\]\(([^)]+)\)""").replace(s) { m ->
            "<a href=\"${m.groupValues[2]}\">${m.groupValues[1]}</a>"
        }
        // Bold **text** or __text__
        s = Regex("""\*\*([^*]+)\*\*""").replace(s, "<strong>$1</strong>")
        s = Regex("""__([^_]+)__""").replace(s, "<strong>$1</strong>")
        // Italic *text* or _text_
        s = Regex("""\*([^*]+)\*""").replace(s, "<em>$1</em>")
        // Strikethrough ~~text~~
        s = Regex("""~~([^~]+)~~""").replace(s, "<del>$1</del>")

        for (idx in codeSpans.indices) {
            s = s.replace("\u0000CODE$idx\u0000", codeSpans[idx])
        }
        return s
    }

    private fun escapeHtmlBasic(s: String): String {
        return s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }
}
