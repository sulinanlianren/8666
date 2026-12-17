package com.shadiao.manager.editor

import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan

data class HighlightSpan(
    val start: Int,
    val end: Int,
    val color: Int
)

object SyntaxHighlighter {

    private const val MAX_HIGHLIGHT_CHARS = 200_000

    private const val COLOR_KEYWORD = 0xFFCC7832.toInt()
    private const val COLOR_DIRECTIVE = 0xFFBBB529.toInt()
    private const val COLOR_STRING = 0xFF6A8759.toInt()
    private const val COLOR_COMMENT = 0xFF808080.toInt()
    private const val COLOR_TYPE = 0xFF6897BB.toInt()
    private const val COLOR_REGISTER = 0xFF9876AA.toInt()
    private const val COLOR_TAG = 0xFFE8BF6A.toInt()
    private const val COLOR_ATTR = 0xFFBABABA.toInt()

    private val SMALI_DIRECTIVES = Regex("""\.(class|super|source|implements|field|end field|method|end method|locals|registers|prologue|line|param|annotation|end annotation|subannotation|end subannotation|enum|array-data|end array-data|packed-switch|sparse-switch)\b""")
    private val SMALI_OPCODES = Regex("""\b(invoke-virtual|invoke-super|invoke-direct|invoke-static|invoke-interface|return-void|return-object|return|const-string|const/4|const/16|const|move-result-object|move-result|move-object|move|iget-object|iput-object|sget-object|sput-object|new-instance|check-cast|if-eqz|if-nez|if-eq|if-ne|goto)\b""")
    private val SMALI_REGISTERS = Regex("""\b[vp]\d+\b""")
    private val SMALI_TYPES = Regex("""L[a-zA-Z0-9_/$]+;""")
    private val SMALI_COMMENTS = Regex("""#.*""")

    private val JAVA_KEYWORDS = Regex("""\b(package|import|public|private|protected|class|interface|enum|extends|implements|static|final|abstract|void|boolean|byte|short|int|long|float|double|char|if|else|for|while|do|switch|case|default|break|continue|return|try|catch|finally|throw|throws|new|this|super|null|true|false|override|fun|val|var)\b""")
    private val JAVA_ANNOTATIONS = Regex("""@[A-Za-z_][A-Za-z0-9_]*""")
    private val JAVA_COMMENTS = Regex("""//.*|/\*[\s\S]*?\*/""")

    private val XML_COMMENTS = Regex("""<!--[\s\S]*?-->""")
    private val XML_TAGS = Regex("""</?[A-Za-z0-9_.:-]+|/?>""")
    private val XML_ATTRS = Regex("""\b[A-Za-z0-9_.:-]+(?=\s*=)""")

    private val DOUBLE_QUOTED_STRINGS = Regex(""""([^"\\]|\\.)*"""")

    fun detectLanguage(fileNameOrExt: String): SyntaxLanguage {
        val lower = fileNameOrExt.lowercase()
        return when {
            lower.endsWith(".smali") -> SyntaxLanguage.SMALI
            lower.endsWith(".java") || lower.endsWith(".kt") -> SyntaxLanguage.JAVA
            lower.endsWith(".xml") -> SyntaxLanguage.XML
            else -> SyntaxLanguage.PLAIN
        }
    }

    fun tokenize(text: String, language: SyntaxLanguage): List<HighlightSpan> {
        if (text.isEmpty() || text.length > MAX_HIGHLIGHT_CHARS || language == SyntaxLanguage.PLAIN) {
            return emptyList()
        }
        val spans = mutableListOf<HighlightSpan>()
        when (language) {
            SyntaxLanguage.SMALI -> {
                addMatches(spans, SMALI_DIRECTIVES, text, COLOR_DIRECTIVE)
                addMatches(spans, SMALI_OPCODES, text, COLOR_KEYWORD)
                addMatches(spans, SMALI_REGISTERS, text, COLOR_REGISTER)
                addMatches(spans, SMALI_TYPES, text, COLOR_TYPE)
                addMatches(spans, DOUBLE_QUOTED_STRINGS, text, COLOR_STRING)
                addMatches(spans, SMALI_COMMENTS, text, COLOR_COMMENT)
            }
            SyntaxLanguage.JAVA -> {
                addMatches(spans, JAVA_KEYWORDS, text, COLOR_KEYWORD)
                addMatches(spans, JAVA_ANNOTATIONS, text, COLOR_DIRECTIVE)
                addMatches(spans, DOUBLE_QUOTED_STRINGS, text, COLOR_STRING)
                addMatches(spans, JAVA_COMMENTS, text, COLOR_COMMENT)
            }
            SyntaxLanguage.XML -> {
                addMatches(spans, XML_TAGS, text, COLOR_TAG)
                addMatches(spans, XML_ATTRS, text, COLOR_ATTR)
                addMatches(spans, DOUBLE_QUOTED_STRINGS, text, COLOR_STRING)
                addMatches(spans, XML_COMMENTS, text, COLOR_COMMENT)
            }
            SyntaxLanguage.PLAIN -> Unit
        }
        return spans
    }

    fun applyHighlight(builder: SpannableStringBuilder, language: SyntaxLanguage) {
        val oldSpans = builder.getSpans(0, builder.length, ForegroundColorSpan::class.java)
        for (span in oldSpans) {
            builder.removeSpan(span)
        }
        for (item in tokenize(builder.toString(), language)) {
            if (item.start >= 0 && item.end <= builder.length && item.start < item.end) {
                builder.setSpan(
                    ForegroundColorSpan(item.color),
                    item.start,
                    item.end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }

    private fun addMatches(
        out: MutableList<HighlightSpan>,
        regex: Regex,
        text: String,
        color: Int
    ) {
        regex.findAll(text).forEach { match ->
            out.add(HighlightSpan(match.range.first, match.range.last + 1, color))
        }
    }
}
