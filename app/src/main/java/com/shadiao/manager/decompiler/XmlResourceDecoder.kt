package com.shadiao.manager.decompiler

import brut.androlib.Config
import brut.androlib.apk.ApkInfo
import brut.androlib.res.data.ResTable
import brut.androlib.res.data.value.ResStringValue
import brut.androlib.res.decoder.AXmlResourceParser
import brut.directory.ExtFile
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.value.ValueType
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

enum class AxmlSearchMode(val label: String) {
    CODE("代码 (XML 全文)"),
    STRING("字符串属性值"),
    RES_ID("资源 ID (0x7f... / @...)"),
    COLOR("颜色 (#RRGGBB / #AARRGGBB)"),
    INTEGER("整数常量")
}

data class AxmlSearchHit(
    val entryPath: String,
    val lineNumber: Int,
    val preview: String
)

class XmlResourceDecoder {

    fun decodeXml(apkFile: File, entryPath: String): String {
        val rawBytes = ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry(entryPath)
                ?: throw IllegalArgumentException("找不到 XML 文件: $entryPath")
            zip.getInputStream(entry).use { it.readBytes() }
        }

        // Plain text XML (not binary AXML)
        val trimmed = rawBytes.take(64).toByteArray().toString(Charsets.UTF_8).trimStart()
        if (trimmed.startsWith("<")) {
            return rawBytes.toString(Charsets.UTF_8)
        }

        // 优先使用 Apktool AXmlResourceParser（带 ResTable 资源名与 flag 常量解析）
        val apktoolResult = runCatching {
            val resTable = buildResTableSafely(apkFile)
            val parser = AXmlResourceParser(resTable)
            try {
                parser.open(ByteArrayInputStream(rawBytes))
                renderXml(parser)
            } finally {
                runCatching { parser.close() }
            }
        }
        if (apktoolResult.isSuccess) {
            return apktoolResult.getOrThrow()
        }

        // 兜底使用 ARSCLib ResXmlDocument（无文件大小限制且容错更强）
        return decodeXmlWithArscLib(apkFile, rawBytes)
    }

    private fun decodeXmlWithArscLib(apkFile: File, rawBytes: ByteArray): String {
        val doc = ResXmlDocument()
        doc.readBytes(ByteArrayInputStream(rawBytes))
        val idToName = buildResourceIdMap(apkFile)
        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        fun writeElem(el: com.reandroid.arsc.chunk.xml.ResXmlElement, indent: Int) {
            sb.append("  ".repeat(indent)).append("<").append(el.name)
            val attrs = el.getAttributes()
            while (attrs.hasNext()) {
                val attr = attrs.next() as com.reandroid.arsc.chunk.xml.ResXmlAttribute
                val rawName = attr.getName(true) ?: attr.name ?: "attr"
                val v = when (attr.valueType) {
                    ValueType.STRING -> attr.valueAsString ?: ""
                    ValueType.REFERENCE -> idToName[attr.data] ?: "@0x%08x".format(attr.data)
                    ValueType.COLOR_ARGB8, ValueType.COLOR_RGB8,
                    ValueType.COLOR_ARGB4, ValueType.COLOR_RGB4 -> "#%08X".format(attr.data)
                    ValueType.BOOLEAN -> (attr.data != 0).toString()
                    ValueType.DEC -> attr.data.toString()
                    ValueType.HEX -> "0x%08X".format(attr.data)
                    else -> runCatching { attr.valueAsString }.getOrNull() ?: "0x%08x".format(attr.data)
                }
                sb.append("\n").append("  ".repeat(indent + 1))
                sb.append(rawName).append("=\"").append(escapeXml(v)).append("\"")
            }
            val children = el.getElements()
            if (!children.hasNext()) {
                sb.append(" />\n")
            } else {
                sb.append(">\n")
                while (children.hasNext()) {
                    val child = children.next() as? com.reandroid.arsc.chunk.xml.ResXmlElement
                    if (child != null) writeElem(child, indent + 1)
                }
                sb.append("  ".repeat(indent)).append("</").append(el.name).append(">\n")
            }
        }
        val root = doc.documentElement
        if (root != null) {
            writeElem(root, 0)
        }
        return sb.toString()
    }

    private fun buildResourceIdMap(apkFile: File): Map<Int, String> {
        val map = HashMap<Int, String>()
        runCatching {
            val module = ApkModule.loadApkFile(apkFile)
            try {
                val table = module.tableBlock ?: return@runCatching
                for (pkg in table.listPackages()) {
                    val iter = pkg.getResources()
                    while (iter.hasNext()) {
                        val resEntry = iter.next()
                        map[resEntry.resourceId] = "@${resEntry.type}/${resEntry.name}"
                    }
                }
            } finally {
                module.close()
            }
        }
        return map
    }

    fun searchXmlInApk(apkFile: File, query: String, mode: AxmlSearchMode): List<AxmlSearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val hits = mutableListOf<AxmlSearchHit>()
        val entries = mutableListOf<String>()
        ZipFile(apkFile).use { zip ->
            val e = zip.entries()
            while (e.hasMoreElements()) {
                val ze = e.nextElement()
                if (!ze.isDirectory && ze.name.endsWith(".xml", ignoreCase = true) &&
                    (ze.name == "AndroidManifest.xml" || ze.name.startsWith("res/"))
                ) {
                    entries.add(ze.name)
                }
            }
        }
        val normalizedIdQuery = q.removePrefix("0x").removePrefix("0X").lowercase()

        for (entryPath in entries) {
            val decoded = runCatching { decodeXml(apkFile, entryPath) }.getOrNull() ?: continue
            val lines = decoded.lines()
            lines.forEachIndexed { idx, line ->
                val matched = when (mode) {
                    AxmlSearchMode.CODE -> line.contains(q, ignoreCase = true)
                    AxmlSearchMode.STRING -> line.contains("=\"") && line.contains(q, ignoreCase = true)
                    AxmlSearchMode.RES_ID -> line.contains(q, ignoreCase = true) ||
                        (normalizedIdQuery.length >= 4 && line.lowercase().contains(normalizedIdQuery))
                    AxmlSearchMode.COLOR -> line.contains("#") && line.contains(q.removePrefix("#"), ignoreCase = true)
                    AxmlSearchMode.INTEGER -> Regex("""="${Regex.escape(q)}"""").containsMatchIn(line)
                }
                if (matched) {
                    hits.add(AxmlSearchHit(entryPath, idx + 1, line.trim()))
                    if (hits.size >= 300) return hits
                }
            }
        }
        return hits
    }

    fun decodeStringsXml(apkFile: File): String {
        val resTable = buildResTableSafely(apkFile)
        val mainPkg = resTable.listMainPackages().firstOrNull()
            ?: return "<!-- 未找到主资源包或 resources.arsc 已加密/精简 -->"

        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        sb.appendLine("<resources>")
        var count = 0
        for (resSpec in mainPkg.listResSpecs()) {
            if (resSpec.type.name == "string") {
                val defaultRes = runCatching { resSpec.getDefaultResource() }.getOrNull()
                val value = defaultRes?.value
                val text = when (value) {
                    is ResStringValue -> value.encodeAsResXmlValue()
                    else -> value?.toString() ?: ""
                }
                sb.appendLine("    <string name=\"${escapeXml(resSpec.name)}\">${escapeXml(text)}</string>")
                count++
            }
        }
        sb.appendLine("</resources>")
        if (count == 0) {
            sb.appendLine("<!-- 未解析到 string 资源（共扫描 ${mainPkg.listResSpecs().size} 个资源项） -->")
        }
        return sb.toString()
    }

    private fun buildResTableSafely(apkFile: File): ResTable {
        val config = Config()
        val apkInfo = ApkInfo(ExtFile(apkFile))
        val resTable = ResTable(apkInfo, config)
        runCatching { resTable.loadMainPkg(apkFile) }
        return resTable
    }

    private fun renderXml(parser: AXmlResourceParser): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        var indent = 0
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    sb.append("  ".repeat(indent))
                    sb.append("<").append(parser.name)

                    if (indent == 0) {
                        val nsCount = parser.getNamespaceCount(parser.depth)
                        val prevCount = if (parser.depth > 1) parser.getNamespaceCount(parser.depth - 1) else 0
                        for (i in prevCount until nsCount) {
                            val prefix = parser.getNamespacePrefix(i)
                            val uri = parser.getNamespaceUri(i)
                            if (!prefix.isNullOrEmpty() && !uri.isNullOrEmpty()) {
                                sb.append(" xmlns:").append(prefix).append("=\"").append(escapeXml(uri)).append("\"")
                            }
                        }
                    }

                    for (i in 0 until parser.attributeCount) {
                        val attrNs = parser.getAttributePrefix(i)
                        val attrName = parser.getAttributeName(i)
                        val attrVal = parser.getAttributeValue(i) ?: ""
                        sb.append("\n").append("  ".repeat(indent + 1))
                        if (!attrNs.isNullOrEmpty()) {
                            sb.append(attrNs).append(":")
                        }
                        sb.append(attrName).append("=\"").append(escapeXml(attrVal)).append("\"")
                    }
                    sb.append(">\n")
                    indent++
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim()
                    if (!text.isNullOrEmpty()) {
                        sb.append("  ".repeat(indent)).append(escapeXml(text)).append("\n")
                    }
                }
                XmlPullParser.END_TAG -> {
                    indent = (indent - 1).coerceAtLeast(0)
                    sb.append("  ".repeat(indent)).append("</").append(parser.name).append(">\n")
                }
            }
            eventType = parser.next()
        }
        return sb.toString()
    }

    private fun escapeXml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }
}
