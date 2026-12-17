package com.shadiao.manager.editor

enum class SyntaxLanguage {
    SMALI, JAVA, XML, PLAIN
}

data class EditorConfig(
    val showLineNumbers: Boolean = true,
    val language: SyntaxLanguage = SyntaxLanguage.PLAIN
)
