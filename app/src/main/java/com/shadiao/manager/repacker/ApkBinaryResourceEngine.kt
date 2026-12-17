package com.shadiao.manager.repacker

import com.reandroid.apk.ApkModule
import com.reandroid.apk.ApkModuleXmlDecoder
import com.reandroid.apk.ApkModuleXmlEncoder
import java.io.File

/** Compiled resource/AXML processing via REAndroid ARSCLib (Apache-2.0). */
class ApkBinaryResourceEngine {
    data class ReplaceResult(val changedFiles: Int, val replacementCount: Int, val outputApk: File)

    fun exportTranslationWorkspace(apk: File, outputDir: File): File {
        require(apk.isFile) { "APK 文件不存在" }
        if (outputDir.exists()) outputDir.deleteRecursively()
        outputDir.mkdirs()
        val module = ApkModule.loadApkFile(apk)
        try {
            val decoder = ApkModuleXmlDecoder(module)
            decoder.sanitizeFilePaths()
            decoder.decode(outputDir)
        } finally {
            module.close()
        }
        require(outputDir.walkTopDown().any { it.isFile && it.extension.equals("xml", true) }) {
            "未导出任何 XML；该 APK 可能使用混淆资源名或不受支持的资源格式"
        }
        return outputDir
    }

    fun rebuildTranslationWorkspace(workspace: File, unsignedOutputApk: File): File {
        require(workspace.isDirectory) { "翻译工作目录不存在" }
        require(File(workspace, "AndroidManifest.xml").isFile || File(workspace, "res").isDirectory ||
            File(workspace, "package_1").isDirectory || File(workspace, "archive-info.json").isFile) {
            "请选择 XML 解码导出的工作目录根目录"
        }
        val encoder = ApkModuleXmlEncoder()
        encoder.scanDirectory(workspace)
        val module = encoder.apkModule
        try {
            unsignedOutputApk.parentFile?.mkdirs()
            module.writeApk(unsignedOutputApk)
        } finally {
            module.close()
        }
        require(unsignedOutputApk.isFile && unsignedOutputApk.length() > 0L) { "资源回编译输出失败" }
        return unsignedOutputApk
    }

    /** Performs find/replace directly on binary XML documents in-memory (skips @/? resource references),
     * avoiding full-APK XML re-encoding failures on obfuscated third-party APKs. */
    fun batchReplaceXml(apk: File, unsignedOutputApk: File, search: String, replacement: String, workDir: File): ReplaceResult {
        require(search.isNotEmpty()) { "查找文本不能为空" }
        val module = ApkModule.loadApkFile(apk)
        var changedFiles = 0
        var replacementCount = 0
        try {
            fun patchXmlDoc(doc: com.reandroid.arsc.chunk.xml.ResXmlDocument): Int {
                var hits = 0
                fun walk(el: com.reandroid.arsc.chunk.xml.ResXmlElement) {
                    val attrs = el.getAttributes()
                    while (attrs.hasNext()) {
                        val attr = attrs.next() as com.reandroid.arsc.chunk.xml.ResXmlAttribute
                        if (attr.valueType == com.reandroid.arsc.value.ValueType.STRING) {
                            val raw = attr.valueAsString
                            if (!raw.isNullOrEmpty() && !raw.startsWith("@") && !raw.startsWith("?") && !raw.startsWith("res/") && raw.contains(search)) {
                                hits += occurrences(raw, search)
                                attr.setValueAsString(raw.replace(search, replacement))
                            }
                        }
                    }
                    val children = el.getElements()
                    while (children.hasNext()) {
                        val child = children.next() as? com.reandroid.arsc.chunk.xml.ResXmlElement
                        if (child != null) walk(child)
                    }
                }
                doc.documentElement?.let { walk(it) }
                if (hits > 0) doc.refresh()
                return hits
            }

            module.androidManifest?.let { mf ->
                val h = patchXmlDoc(mf)
                if (h > 0) { changedFiles++; replacementCount += h }
            }
            for (rf in module.listResFiles()) {
                if (rf.filePath.endsWith(".xml", true) && rf.isBinaryXml) {
                    val doc = com.reandroid.arsc.chunk.xml.ResXmlDocument()
                    rf.inputSource.openStream().use { doc.readBytes(it) }
                    val h = patchXmlDoc(doc)
                    if (h > 0) {
                        val baos = java.io.ByteArrayOutputStream()
                        doc.writeBytes(baos)
                        module.zipEntryMap.add(com.reandroid.archive.ByteInputSource(baos.toByteArray(), rf.filePath))
                        changedFiles++
                        replacementCount += h
                    }
                }
            }
            module.tableBlock?.tableStringPool?.let { pool ->
                for (i in 0 until pool.size()) {
                    val entry = pool.get(i) ?: continue
                    val raw = entry.get() ?: continue
                    if (!raw.startsWith("@") && !raw.startsWith("?") && !raw.startsWith("res/") && raw.contains(search)) {
                        val c = occurrences(raw, search)
                        entry.set(raw.replace(search, replacement))
                        replacementCount += c
                    }
                }
                if (replacementCount > 0) module.tableBlock?.refresh()
            }
            require(replacementCount > 0) { "XML/资源中未找到匹配文本" }
            unsignedOutputApk.parentFile?.mkdirs()
            module.writeApk(unsignedOutputApk)
        } finally {
            module.close()
        }
        return ReplaceResult(changedFiles, replacementCount, unsignedOutputApk)
    }

    /** Resource-root path obfuscation; ARSC references are updated by the library. */
    fun changeResourceRoot(apk: File, unsignedOutputApk: File, newRoot: String): Int {
        val cleanRoot = newRoot.trim().trim('/')
        require(cleanRoot.matches(Regex("[A-Za-z0-9_]{1,12}"))) { "资源目录名只允许 1-12 位字母、数字和下划线" }
        val module = ApkModule.loadApkFile(apk)
        try {
            val before = module.listResFiles().map { it.filePath }.toSet()
            module.setResourcesRootDir(cleanRoot)
            unsignedOutputApk.parentFile?.mkdirs()
            module.writeApk(unsignedOutputApk)
            val after = module.listResFiles().map { it.filePath }.toSet()
            return before.count { it !in after }
        } finally {
            module.close()
        }
    }

    /** Removes unused resource spec entries. Density/ABI fallback files are not deleted. */
    fun pruneUnusedResourceSpecs(apk: File, unsignedOutputApk: File): Int {
        val module = ApkModule.loadApkFile(apk)
        try {
            val table = module.getTableBlock() ?: error("APK 不含 resources.arsc")
            val changed = table.removeUnusedSpecs()
            table.refresh()
            unsignedOutputApk.parentFile?.mkdirs()
            module.writeApk(unsignedOutputApk)
            return if (changed) 1 else 0
        } finally {
            module.close()
        }
    }

    /** Changes the package namespace and package-scoped manifest references. */
    fun makeCoexistenceVariant(apk: File, unsignedOutputApk: File, newPackage: String): String {
        require(newPackage.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) { "包名格式不合法" }
        val module = ApkModule.loadApkFile(apk)
        try {
            val manifest = module.getAndroidManifest() ?: error("APK 缺少可编辑的 AndroidManifest.xml")
            val oldPackage = manifest.getPackageName()?.takeIf { it.isNotBlank() }
                ?: error("无法读取原包名")
            require(oldPackage != newPackage) { "新包名与原包名相同" }
            // Resolve relative component names before changing the package namespace,
            // otherwise Android would look for classes under the new package.
            manifest.ensureFullClassNames()
            var changed = 0
            val nodes = manifest.recursiveElements()
            while (nodes.hasNext()) {
                val element = nodes.next()
                val isPermissionDeclaration = element.name in setOf("permission", "permission-group", "permission-tree")
                val attrs = element.attributes
                while (attrs.hasNext()) {
                    val attr = attrs.next()
                    val attrName = attr.name.substringAfter(':')
                    val rewriteAttribute = attrName in setOf(
                        "authorities", "permission", "readPermission", "writePermission", "taskAffinity", "process"
                    ) || (isPermissionDeclaration && attrName == "name")
                    if (!rewriteAttribute) continue
                    val value: String = attr.valueAsString ?: continue
                    val rewritten = value.split(';').joinToString(";") { part ->
                        when {
                            part == oldPackage -> newPackage
                            part.startsWith("$oldPackage.") -> newPackage + part.removePrefix(oldPackage)
                            else -> part
                        }
                    }
                    if (rewritten != value) {
                        attr.setValueAsString(rewritten)
                        changed++
                    }
                }
            }
            module.setPackageName(newPackage)
            unsignedOutputApk.parentFile?.mkdirs()
            module.writeApk(unsignedOutputApk)
            return "原包名：$oldPackage\n新包名：$newPackage\n同步修改的 Manifest 命名空间字段：$changed\n\n已处理 Provider 多 authority（分号分隔）、应用内权限声明及进程/任务亲和性前缀。组件类名已先转换为完整类名。DEX 内硬编码包名和第三方 SDK 自定义校验不会被盲目替换，仍需安装与运行验证。"
        } finally {
            module.close()
        }
    }

    /** Restores a nonstandard resource root and normalizes inferable resource paths/names. */
    fun restoreResourceNames(apk: File, unsignedOutputApk: File): Int {
        val module = ApkModule.loadApkFile(apk)
        try {
            val before = module.listResFiles().map { it.filePath }.toSet()
            module.setResourcesRootDir("res")
            module.validateResourcesDir()
            module.validateResourceNames()
            module.getTableBlock()?.refresh()
            unsignedOutputApk.parentFile?.mkdirs()
            module.writeApk(unsignedOutputApk)
            val after = module.listResFiles().map { it.filePath }.toSet()
            return before.count { it !in after }
        } finally {
            module.close()
        }
    }

    private fun occurrences(value: String, needle: String): Int {
        var count = 0
        var offset = 0
        while (true) {
            val index = value.indexOf(needle, offset)
            if (index < 0) return count
            count++
            offset = index + needle.length
        }
    }
}
