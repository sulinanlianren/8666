package com.shadiao.manager.editor

import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import java.io.File
import java.util.zip.ZipFile

/**
 * Smali navigation & outline engine (#18):
 * - Class outline (.class, .field, .method)
 * - Reference extraction (methods, fields, classes, local labels)
 * - Same-file definition jump, cross-class APK DEX lookup, and find-usages
 */
object SmaliNavigator {

    enum class SymbolKind(val label: String) {
        CLASS("类"),
        FIELD("字段"),
        METHOD("方法")
    }

    data class SmaliSymbol(
        val kind: SymbolKind,
        val name: String,
        val detail: String,
        val lineNumber: Int // 1-based
    )

    enum class ReferenceKind {
        METHOD, FIELD, CLASS, LABEL
    }

    data class SmaliReference(
        val kind: ReferenceKind,
        val classDescriptor: String,
        val memberName: String = "",
        val signature: String = "",
        val rawText: String
    )

    data class SmaliUsage(
        val lineNumber: Int, // 1-based
        val linePreview: String
    )

    private val methodRefRegex = Regex("(L[^;\\s]+;)->([\\w$<>-]+)(\\([^)]*\\)[^\\s,}]*)")
    private val fieldRefRegex = Regex("(L[^;\\s]+;)->([\\w$-]+):([^\\s,}=]+)")
    private val classRefRegex = Regex("(L[a-zA-Z0-9_$/-]+;)")
    private val labelRefRegex = Regex("(:(?:cond|goto|pswitch|sswitch|try_start|try_end|catch|catchall)_[0-9a-zA-Z_]+)")

    fun parseOutline(smaliText: String): List<SmaliSymbol> {
        val out = mutableListOf<SmaliSymbol>()
        smaliText.lineSequence().forEachIndexed { idx, rawLine ->
            val line = rawLine.trim()
            val lineNo = idx + 1
            when {
                line.startsWith(".class ") -> {
                    val cls = line.substringAfterLast(' ').trim()
                    out.add(SmaliSymbol(SymbolKind.CLASS, cls, line, lineNo))
                }
                line.startsWith(".field ") -> {
                    val decl = line.removePrefix(".field ").substringBefore('=').trim()
                    val namePart = decl.substringAfterLast(' ').trim()
                    out.add(SmaliSymbol(SymbolKind.FIELD, namePart, decl, lineNo))
                }
                line.startsWith(".method ") -> {
                    val decl = line.removePrefix(".method ").trim()
                    val sig = decl.substringAfterLast(' ').trim()
                    out.add(SmaliSymbol(SymbolKind.METHOD, sig, decl, lineNo))
                }
            }
        }
        return out
    }

    fun extractReferenceAtLine(lineText: String): SmaliReference? {
        val trimmed = lineText.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null

        methodRefRegex.find(trimmed)?.let { m ->
            return SmaliReference(
                kind = ReferenceKind.METHOD,
                classDescriptor = m.groupValues[1],
                memberName = m.groupValues[2],
                signature = m.groupValues[3],
                rawText = m.value
            )
        }
        fieldRefRegex.find(trimmed)?.let { m ->
            return SmaliReference(
                kind = ReferenceKind.FIELD,
                classDescriptor = m.groupValues[1],
                memberName = m.groupValues[2],
                signature = m.groupValues[3],
                rawText = m.value
            )
        }
        labelRefRegex.find(trimmed)?.let { m ->
            if (trimmed != m.value) {
                return SmaliReference(
                    kind = ReferenceKind.LABEL,
                    classDescriptor = "",
                    memberName = m.value,
                    rawText = m.value
                )
            }
        }
        classRefRegex.find(trimmed)?.let { m ->
            return SmaliReference(
                kind = ReferenceKind.CLASS,
                classDescriptor = m.groupValues[1],
                rawText = m.value
            )
        }
        return null
    }

    fun currentClassDescriptor(smaliText: String): String? {
        smaliText.lineSequence().take(15).forEach { raw ->
            val line = raw.trim()
            if (line.startsWith(".class ")) {
                return line.substringAfterLast(' ').trim()
            }
        }
        return null
    }

    fun findLocalDefinitionLine(smaliText: String, ref: SmaliReference): Int? {
        val lines = smaliText.lines()
        return when (ref.kind) {
            ReferenceKind.LABEL -> {
                val target = ref.memberName
                lines.indexOfFirst { it.trim() == target }.takeIf { it >= 0 }?.plus(1)
            }
            ReferenceKind.METHOD -> {
                val target = "${ref.memberName}${ref.signature}"
                lines.indexOfFirst {
                    val t = it.trim()
                    t.startsWith(".method ") && (t.endsWith(" $target") || t.contains(" ${ref.memberName}("))
                }.takeIf { it >= 0 }?.plus(1)
            }
            ReferenceKind.FIELD -> {
                val target = "${ref.memberName}:${ref.signature}"
                lines.indexOfFirst {
                    val t = it.trim()
                    t.startsWith(".field ") && (t.contains(" $target") || t.contains(" ${ref.memberName}:"))
                }.takeIf { it >= 0 }?.plus(1)
            }
            ReferenceKind.CLASS -> {
                lines.indexOfFirst { it.trim().startsWith(".class ") }.takeIf { it >= 0 }?.plus(1)
            }
        }
    }

    fun findUsagesInText(smaliText: String, query: String): List<SmaliUsage> {
        if (query.isBlank()) return emptyList()
        val out = mutableListOf<SmaliUsage>()
        smaliText.lineSequence().forEachIndexed { idx, line ->
            if (line.contains(query)) {
                out.add(SmaliUsage(lineNumber = idx + 1, linePreview = line.trim()))
            }
        }
        return out
    }

    fun resolveClassInApk(apkFile: File, classDescriptor: String): Pair<String, String>? {
        if (!apkFile.isFile) return null
        val dexEntries = ZipFile(apkFile).use { zip ->
            zip.entries().asSequence()
                .map { it.name }
                .filter { it.matches(Regex("^classes\\d*\\.dex$")) }
                .sortedWith(compareBy<String> { it.length }.thenBy { it })
                .toList()
        }
        for (dexName in dexEntries) {
            val dex = DexFileFactory.loadDexEntry(apkFile, dexName, true, Opcodes.getDefault()).dexFile
            if (dex.classes.any { it.type == classDescriptor }) {
                val fullName = classDescriptor.removePrefix("L").removeSuffix(";").replace('/', '.')
                return dexName to fullName
            }
        }
        return null
    }
}
