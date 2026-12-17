package com.shadiao.manager.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * 离线代码一键美化排版工具（支持 JS / CSS / HTML / XML / JSON）
 */
object CodeBeautifier {

    fun beautify(content: String, fileName: String = ""): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return content
        return when {
            ext == "json" || (ext.isEmpty() && (trimmed.startsWith("{") || trimmed.startsWith("["))) -> {
                beautifyJson(trimmed) ?: beautifyBraceLanguage(content)
            }
            ext == "html" || ext == "htm" || ext == "xml" || ext == "svg" ||
                (ext.isEmpty() && trimmed.startsWith("<")) -> beautifyMarkup(content)
            else -> beautifyBraceLanguage(content)
        }
    }

    private fun beautifyJson(raw: String): String? {
        return runCatching {
            if (raw.startsWith("{")) JSONObject(raw).toString(2)
            else JSONArray(raw).toString(2)
        }.getOrNull()
    }

    fun beautifyBraceLanguage(raw: String): String {
        val out = StringBuilder()
        var indent = 0
        var inSingle = false
        var inDouble = false
        var inTemplate = false
        var escape = false
        var lineStart = true

        fun appendIndent() {
            repeat(indent.coerceAtLeast(0)) { out.append("  ") }
            lineStart = false
        }

        fun newLine() {
            while (out.isNotEmpty() && out.last() == ' ') out.deleteCharAt(out.length - 1)
            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
            lineStart = true
        }

        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (escape) {
                if (lineStart) appendIndent()
                out.append(c)
                escape = false
                i++
                continue
            }
            if ((inSingle || inDouble || inTemplate) && c == '\\') {
                if (lineStart) appendIndent()
                out.append(c)
                escape = true
                i++
                continue
            }
            if (!inDouble && !inTemplate && c == '\'') {
                if (lineStart) appendIndent()
                inSingle = !inSingle
                out.append(c); i++; continue
            }
            if (!inSingle && !inTemplate && c == '"') {
                if (lineStart) appendIndent()
                inDouble = !inDouble
                out.append(c); i++; continue
            }
            if (!inSingle && !inDouble && c == '`') {
                if (lineStart) appendIndent()
                inTemplate = !inTemplate
                out.append(c); i++; continue
            }
            if (inSingle || inDouble || inTemplate) {
                if (lineStart && c != '\n') appendIndent()
                out.append(c)
                if (c == '\n') lineStart = true
                i++
                continue
            }

            when (c) {
                '{' -> {
                    if (!lineStart && out.isNotEmpty() && out.last() != ' ') out.append(' ')
                    if (lineStart) appendIndent()
                    out.append('{')
                    indent++
                    newLine()
                }
                '}' -> {
                    indent = (indent - 1).coerceAtLeast(0)
                    newLine()
                    appendIndent()
                    out.append('}')
                    if (i + 1 < raw.length && raw[i + 1] !in listOf(';', ',', ')', '\n', '\r')) {
                        newLine()
                    }
                }
                ';' -> {
                    if (lineStart) appendIndent()
                    out.append(';')
                    newLine()
                }
                '\r', '\n' -> {
                    if (!lineStart) newLine()
                }
                ' ', '\t' -> {
                    if (!lineStart && out.isNotEmpty() && out.last() != ' ') out.append(' ')
                }
                else -> {
                    if (lineStart) appendIndent()
                    out.append(c)
                }
            }
            i++
        }
        return out.toString().trimEnd() + "\n"
    }

    fun beautifyMarkup(raw: String): String {
        val tokens = Regex("""(<[^>]+>|[^<]+)""").findAll(raw).map { it.value.trim() }.filter { it.isNotEmpty() }
        val out = StringBuilder()
        var indent = 0
        for (tok in tokens) {
            if (tok.startsWith("</")) {
                indent = (indent - 1).coerceAtLeast(0)
                repeat(indent) { out.append("  ") }
                out.append(tok).append('\n')
            } else if (tok.startsWith("<") && !tok.startsWith("<!") && !tok.startsWith("<?") && !tok.endsWith("/>")) {
                repeat(indent) { out.append("  ") }
                out.append(tok).append('\n')
                if (!tok.startsWith("<meta") && !tok.startsWith("<link") && !tok.startsWith("<img") &&
                    !tok.startsWith("<br") && !tok.startsWith("<hr") && !tok.startsWith("<input")
                ) {
                    indent++
                }
            } else {
                repeat(indent) { out.append("  ") }
                out.append(tok).append('\n')
            }
        }
        return out.toString().trimEnd() + "\n"
    }
}
