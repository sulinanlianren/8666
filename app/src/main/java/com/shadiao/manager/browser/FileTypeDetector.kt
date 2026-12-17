package com.shadiao.manager.browser

import java.util.Locale

enum class BuiltInFileKind {
    APK,
    ARCHIVE,
    IMAGE,
    VIDEO,
    AUDIO,
    PDF,
    SQLITE,
    FONT,
    MARKDOWN,
    HTML,
    CSV,
    SVG,
    TEXT_CODE,
    DEX,
    ARSC,
    OTHER
}

object FileTypeDetector {

    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "ico", "heic", "heif")
    private val videoExts = setOf("mp4", "mkv", "webm", "3gp", "avi", "mov", "flv", "ts", "m4v", "wmv")
    private val audioExts = setOf("mp3", "aac", "m4a", "flac", "wav", "ogg", "opus", "amr", "mid", "midi", "wma")
    private val archiveExts = setOf("zip", "jar", "aar", "apks", "xapk", "apkm", "war", "ear", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst", "tzst", "001")
    private val sqliteExts = setOf("db", "sqlite", "sqlite3", "db3")
    private val fontExts = setOf("ttf", "otf", "ttc")
    private val markdownExts = setOf("md", "markdown")
    private val htmlExts = setOf("html", "htm", "xhtml")
    private val csvExts = setOf("csv", "tsv")
    private val textCodeExts = setOf(
        "txt", "log", "json", "xml", "kt", "kts", "java", "py", "sh", "bash", "zsh",
        "js", "jsx", "ts", "tsx", "css", "scss", "less", "yaml", "yml", "toml",
        "ini", "cfg", "conf", "prop", "properties", "gradle", "smali", "c", "cpp",
        "cc", "h", "hpp", "cs", "go", "rs", "php", "rb", "lua", "sql", "bat", "cmd",
        "ps1", "mk", "cmake", "pro", "proguard", "gitignore", "env", "rc", "mf", "sf"
    )

    fun extOf(fileName: String): String {
        val base = fileName.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        return if (dot >= 0 && dot < base.length - 1) {
            base.substring(dot + 1).lowercase(Locale.ROOT)
        } else ""
    }

    fun detect(fileName: String): BuiltInFileKind {
        val lower = fileName.lowercase(Locale.ROOT)
        val ext = extOf(lower)
        return when {
            ext == "apk" -> BuiltInFileKind.APK
            ext in archiveExts -> BuiltInFileKind.ARCHIVE
            ext in imageExts -> BuiltInFileKind.IMAGE
            ext in videoExts -> BuiltInFileKind.VIDEO
            ext in audioExts -> BuiltInFileKind.AUDIO
            ext == "pdf" -> BuiltInFileKind.PDF
            ext in sqliteExts -> BuiltInFileKind.SQLITE
            ext in fontExts -> BuiltInFileKind.FONT
            ext in markdownExts -> BuiltInFileKind.MARKDOWN
            ext in htmlExts -> BuiltInFileKind.HTML
            ext == "svg" -> BuiltInFileKind.SVG
            ext in csvExts -> BuiltInFileKind.CSV
            ext in textCodeExts || lower == "readme" || lower == "license" || lower == "makefile" -> BuiltInFileKind.TEXT_CODE
            ext == "dex" -> BuiltInFileKind.DEX
            ext == "arsc" -> BuiltInFileKind.ARSC
            else -> BuiltInFileKind.OTHER
        }
    }

    fun isTextLike(fileName: String): Boolean {
        return when (detect(fileName)) {
            BuiltInFileKind.TEXT_CODE, BuiltInFileKind.MARKDOWN, BuiltInFileKind.HTML, BuiltInFileKind.CSV -> true
            else -> false
        }
    }

    fun isImage(fileName: String): Boolean = detect(fileName) == BuiltInFileKind.IMAGE
    fun isVideo(fileName: String): Boolean = detect(fileName) == BuiltInFileKind.VIDEO
    fun isAudio(fileName: String): Boolean = detect(fileName) == BuiltInFileKind.AUDIO
}
