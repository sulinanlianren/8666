package com.shadiao.manager.tools

import jadx.api.JadxArgs
import jadx.api.JadxDecompiler
import jadx.api.ResourceType
import jadx.api.impl.NoOpCodeCache
import jadx.api.security.IJadxSecurity
import jadx.api.security.SanitizeType
import jadx.api.usage.impl.EmptyUsageInfoCache
import jadx.core.xmlgen.ResContainer
import jadx.zip.IZipEntry
import org.w3c.dom.Document
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 分包流式导出 APK 反编译工程（仅输出单个 .zip 压缩包）：
 * - 资源与每个 classes*.dex 分批独立反编译并立即释放，内存始终保持在安全范围内，不卡死不闪退；
 * - sources/：Java/Kotlin 反编译后的 .java 源码
 * - resources/：明文 AndroidManifest.xml、layout、values 与全部图片图标
 * - signature/：原始 META-INF 签名文件 + 签名证书指纹报告
 * - assets/ & native_libs/：H5/JS/Flutter/RN/Unity/Lua/Python 等多语言文件与 .so 原生库清单
 */
object ApkSourceExporter {

    private val THIRD_PARTY_PREFIXES = listOf(
        "androidx.",
        "android.support.",
        "kotlin.",
        "kotlinx.",
        "com.google.",
        "okhttp3.",
        "okio.",
        "org.apache.",
        "org.jetbrains.",
        "org.intellij.",
        "com.squareup.",
        "retrofit2.",
        "io.reactivex.",
        "com.bumptech.glide.",
        "com.tencent.",
        "com.alipay.",
        "com.bytedance.",
        "com.umeng."
    )

    private const val MAX_SINGLE_ASSET_BYTES = 15L * 1024L * 1024L

    class ExportController {
        @Volatile var isPaused: Boolean = false
            private set
        @Volatile var isCancelled: Boolean = false
            private set
        private val pauseLock = Object()

        fun pause() {
            isPaused = true
        }

        fun resume() {
            isPaused = false
            synchronized(pauseLock) { pauseLock.notifyAll() }
        }

        fun cancel() {
            isCancelled = true
            resume()
        }

        fun awaitIfPaused() {
            while (isPaused && !isCancelled) {
                synchronized(pauseLock) {
                    if (isPaused && !isCancelled) {
                        runCatching { pauseLock.wait(250L) }
                    }
                }
            }
            if (isCancelled) {
                throw java.util.concurrent.CancellationException("已取消导出")
            }
        }
    }

    data class ExportResult(
        val outputDir: File,
        val zipFile: File?,
        val exportedJavaCount: Int,
        val skippedLibCount: Int,
        val failedClassCount: Int,
        val hasManifest: Boolean,
        val hasSignatureFiles: Boolean = false,
        val exportedAssetCount: Int = 0,
        val nativeLibCount: Int = 0,
        val detectedLanguages: List<String> = emptyList()
    )

    fun isThirdPartyPackage(fullName: String): Boolean {
        return THIRD_PARTY_PREFIXES.any { fullName.startsWith(it) }
    }

    /**
     * 仅导出单个 .zip 压缩包（临时工作目录在应用私有缓存中，打包后自动清理，不留多余文件夹）。
     */
    fun exportZip(
        apkFile: File,
        outputZip: File,
        skipThirdPartyLibs: Boolean = false,
        includeResources: Boolean = true,
        stagingParentDir: File? = null,
        controller: ExportController? = null,
        onDetailLog: ((String, Boolean) -> Unit)? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): ExportResult {
        require(apkFile.isFile) { "APK 文件不存在：${apkFile.name}" }
        (outputZip.parentFile ?: apkFile.parentFile)?.mkdirs()
        val tmpRoot = stagingParentDir ?: File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        tmpRoot.mkdirs()
        tmpRoot.listFiles()?.filter { it.isDirectory && it.name.startsWith("sd_export_tmp_") }
            ?.forEach { runCatching { it.deleteRecursively() } }
        val stagingDir = File(tmpRoot, "sd_export_tmp_${System.currentTimeMillis()}")
        val zipRootName = outputZip.nameWithoutExtension.ifBlank { "${apkFile.nameWithoutExtension}_反编译源码" }
        try {
            val raw = exportInternal(
                apkFile = apkFile,
                stagingDir = stagingDir,
                skipThirdPartyLibs = skipThirdPartyLibs,
                includeResources = includeResources,
                controller = controller,
                onDetailLog = onDetailLog,
                onProgress = onProgress
            )
            controller?.awaitIfPaused()
            onDetailLog?.invoke("第 4 步：正在把全部文件打包成单个 .zip 压缩包...", false)
            onProgress(95, "正在打包为单个 .zip 压缩包...")
            zipDirectory(stagingDir, outputZip, zipRootName)
            onProgress(100, "导出完成！")
            return raw.copy(outputDir = outputZip, zipFile = outputZip)
        } finally {
            runCatching { stagingDir.deleteRecursively() }
        }
    }

    /**
     * 兼容旧接口（单元测试等调用）：保留文件夹与可选 ZIP。
     */
    fun export(
        apkFile: File,
        outputDir: File,
        skipThirdPartyLibs: Boolean = true,
        includeResources: Boolean = true,
        alsoZip: Boolean = true,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): ExportResult {
        val raw = exportInternal(
            apkFile = apkFile,
            stagingDir = outputDir,
            skipThirdPartyLibs = skipThirdPartyLibs,
            includeResources = includeResources,
            controller = null,
            onDetailLog = null,
            onProgress = onProgress
        )
        var zipOut: File? = null
        if (alsoZip) {
            onProgress(96, "正在打包为 ZIP 压缩包...")
            val targetZip = File(outputDir.parentFile, "${outputDir.name}.zip")
            zipDirectory(outputDir, targetZip, outputDir.name)
            zipOut = targetZip
        }
        onProgress(100, "导出完成！")
        return raw.copy(zipFile = zipOut)
    }

    private fun buildAndroidSafeSecurity(): IJadxSecurity = object : IJadxSecurity {
        override fun isValidEntry(entry: IZipEntry): Boolean = isValidEntryName(entry.name)
        override fun isValidEntryName(entryName: String): Boolean = !entryName.contains("..")
        override fun useLimitedDataStream(): Boolean = false
        override fun getMaxEntriesCount(): Int = 100_000
        override fun isInSubDirectory(baseDir: File, file: File): Boolean {
            return runCatching {
                val base = baseDir.canonicalPath
                val target = file.canonicalPath
                target == base || target.startsWith(base + File.separator)
            }.getOrDefault(false)
        }
        override fun verifyAppPackage(appPackage: String): String = appPackage
        override fun sanitizeString(str: String, type: SanitizeType): String = str
        override fun parseXml(inputStream: InputStream): Document {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
            return dbf.newDocumentBuilder().parse(inputStream)
        }
    }

    private fun newJadxArgs(inputFile: File, outDir: File, skipResources: Boolean): JadxArgs {
        return JadxArgs().apply {
            setInputFile(inputFile)
            setOutDir(outDir)
            security = buildAndroidSafeSecurity()
            isSkipResources = skipResources
            isDeobfuscationOn = false
            isShowInconsistentCode = true
            threadsCount = 4
            codeCache = NoOpCodeCache.INSTANCE
            usageInfoCache = EmptyUsageInfoCache()
        }
    }

    private fun exportInternal(
        apkFile: File,
        stagingDir: File,
        skipThirdPartyLibs: Boolean,
        includeResources: Boolean,
        controller: ExportController? = null,
        onDetailLog: ((String, Boolean) -> Unit)? = null,
        onProgress: (Int, String) -> Unit
    ): ExportResult {
        require(apkFile.isFile) { "APK 文件不存在：${apkFile.name}" }
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        val workTmp = File(stagingDir.parentFile ?: stagingDir, ".sd_work_${System.currentTimeMillis()}").apply {
            mkdirs()
        }

        var exportedCount = 0
        var skippedCount = 0
        var failedCount = 0

        try {
            // 第 1 步：独立提取资源（仅把 Manifest/res/resources.arsc 放入轻量临时包，不加载 DEX，用完即释放）
            onDetailLog?.invoke("开始解析安装包：${apkFile.name}", false)
            if (includeResources) {
                onDetailLog?.invoke("第 1 步：正在拆出页面布局、文字和图标资源...", false)
                onProgress(8, "正在解码 AndroidManifest.xml、layout 与图标资源...")
                val resOnlyApk = File(workTmp, "res_only.apk")
                extractResourceOnlyZip(apkFile, resOnlyApk)
                if (resOnlyApk.isFile && resOnlyApk.length() > 0) {
                    runCatching {
                        JadxDecompiler(newJadxArgs(resOnlyApk, stagingDir, skipResources = false)).use { jadx ->
                            jadx.load()
                            saveResourcesSafe(jadx, File(stagingDir, "resources"))
                        }
                    }
                    resOnlyApk.delete()
                }
                onDetailLog?.invoke("第 1 步完成：页面与资源已导出", false)
            }

            // 第 2 步：逐个拆解 classes*.dex（每次只加载 1 个 DEX，写完立即关闭释放全部内存）
            val dexNames = ZipFile(apkFile).use { zf ->
                zf.entries().asSequence()
                    .map { it.name }
                    .filter { !it.contains("/") && it.startsWith("classes") && it.endsWith(".dex") }
                    .sorted()
                    .toList()
            }

            val sourcesRoot = File(stagingDir, "sources").apply { mkdirs() }
            val dexTotal = dexNames.size.coerceAtLeast(1)

            onDetailLog?.invoke("第 2 步：共发现 $dexTotal 个代码包 (${dexNames.joinToString(", ")})", false)
            dexNames.forEachIndexed { dexIdx, dexEntryName ->
                controller?.awaitIfPaused()
                val basePct = 18 + (dexIdx * 68 / dexTotal)
                val endPct = 18 + ((dexIdx + 1) * 68 / dexTotal)
                onDetailLog?.invoke("正在载入 $dexEntryName (${dexIdx + 1}/$dexTotal)...", false)
                onProgress(basePct, "正在分批反编译 $dexEntryName (${dexIdx + 1}/$dexTotal)...")

                val singleDexFile = File(workTmp, dexEntryName)
                ZipFile(apkFile).use { zf ->
                    val entry = zf.getEntry(dexEntryName)
                    if (entry != null) {
                        zf.getInputStream(entry).use { inp ->
                            singleDexFile.outputStream().use { out -> inp.copyTo(out) }
                        }
                    }
                }

                if (singleDexFile.isFile && singleDexFile.length() > 0) {
                    runCatching {
                        JadxDecompiler(newJadxArgs(singleDexFile, stagingDir, skipResources = true)).use { jadx ->
                            jadx.load()
                            val classes = jadx.classes
                            val total = classes.size.coerceAtLeast(1)
                            val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                            val pool = Executors.newFixedThreadPool(workerCount)
                            val doneCounter = AtomicInteger(0)
                            val expCounter = AtomicInteger(0)
                            val skipCounter = AtomicInteger(0)
                            val failCounter = AtomicInteger(0)

                            classes.forEach { cls ->
                                val fullName = cls.fullName
                                if (skipThirdPartyLibs && isThirdPartyPackage(fullName)) {
                                    skipCounter.incrementAndGet()
                                    doneCounter.incrementAndGet()
                                    return@forEach
                                }
                                pool.execute {
                                    if (controller?.isCancelled == true) return@execute
                                    runCatching { controller?.awaitIfPaused() }.onFailure { return@execute }
                                    val ok = try {
                                        val code = cls.code
                                        val relPath = fullName.replace('.', '/') + ".java"
                                        val outFile = File(sourcesRoot, relPath)
                                        outFile.parentFile?.mkdirs()
                                        outFile.writeText(code, Charsets.UTF_8)
                                        true
                                    } catch (err: Throwable) {
                                        onDetailLog?.invoke("⚠️ 跳过异常文件 $fullName（${err.javaClass.simpleName}）", true)
                                        false
                                    } finally {
                                        runCatching { cls.unload() }
                                    }
                                    if (ok) expCounter.incrementAndGet() else failCounter.incrementAndGet()
                                    val finished = doneCounter.incrementAndGet()
                                    if (finished % 15 == 0 || finished == total) {
                                        val pct = basePct + (finished * (endPct - basePct) / total)
                                        onProgress(pct.coerceIn(18, 86), "正在 4 线程反编译 $dexEntryName ($finished/$total) · 当前：$fullName")
                                    }
                                }
                            }
                            pool.shutdown()
                            while (!pool.awaitTermination(300, TimeUnit.MILLISECONDS)) {
                                if (controller?.isCancelled == true) {
                                    pool.shutdownNow()
                                    throw java.util.concurrent.CancellationException("已取消导出")
                                }
                            }
                            exportedCount += expCounter.get()
                            skippedCount += skipCounter.get()
                            failedCount += failCounter.get()
                            onDetailLog?.invoke("完成 $dexEntryName：成功 ${expCounter.get()} 个，跳过 ${skipCounter.get()} 个，失败 ${failCounter.get()} 个", false)
                        }
                    }.onFailure { err ->
                        onDetailLog?.invoke("❌ 代码包 $dexEntryName 处理失败：${err::class.java.simpleName}: ${err.message}", true)
                        if (err is java.util.concurrent.CancellationException || err is OutOfMemoryError) {
                            throw err
                        }
                    }
                    singleDexFile.delete()
                }
            }
        } finally {
            runCatching { workTmp.deleteRecursively() }
        }

        onDetailLog?.invoke("第 3 步：正在提取签名文件、图片和多语言清单...", false)
        onProgress(88, "正在提取签名文件、图片资源与多语言清单...")
        val sigMeta = extractSignatureAndMultiLanguage(apkFile, stagingDir, includeResources)

        val manifestExists = File(stagingDir, "resources/AndroidManifest.xml").isFile ||
            File(stagingDir, "AndroidManifest.xml").isFile

        val readme = buildString {
            appendLine("# ${apkFile.nameWithoutExtension} · 反编译工程导出")
            appendLine()
            appendLine("- **源安装包**：`${apkFile.name}`")
            appendLine("- **检测到的语言 / 框架**：${sigMeta.languages.joinToString("、").ifBlank { "Java / Kotlin" }}")
            appendLine("- **导出 Java 源码数**：$exportedCount 个（Java 与 Kotlin 字节码在 DEX 中均统一反编译为 `.java`）")
            if (skippedCount > 0) {
                appendLine("- **已跳过第三方库类**：$skippedCount 个（精简模式：仅跳过通用第三方基础库，软件自身核心代码、资源与签名均已完整保留）")
            } else {
                appendLine("- **已跳过第三方库类**：0 个（全量导出）")
            }
            if (failedCount > 0) appendLine("- **反编译失败类**：$failedCount 个")
            appendLine("- **明文清单**：${if (manifestExists) "已导出 (`resources/AndroidManifest.xml`)" else "未包含"}")
            appendLine("- **签名文件**：${if (sigMeta.hasSignature) "已导出 (`signature/META-INF/` 与 `signature/签名证书信息.txt`)" else "未检测到 v1 META-INF 签名（可能仅含 v2/v3 签名块或未签名）"}")
            appendLine("- **非 Java 资源 / 脚本**：已导出 ${sigMeta.exportedAssetCount} 个 `assets/` 文件，检测到 ${sigMeta.nativeLibCount} 个 `.so` 原生库（清单见 `native_libs/原生库与多语言清单.txt`）")
            appendLine()
            appendLine("## 目录说明")
            appendLine("- `sources/`：所有已反编译的 `.java` 源码，可直接用文本编辑器或 AI 阅读")
            appendLine("- `resources/`：已解码的明文 `AndroidManifest.xml`、`res/` XML 布局与全部图标图片")
            appendLine("- `signature/`：安装包原始 `META-INF` 签名文件及证书指纹报告")
            appendLine("- `assets/`：HTML/JS/CSS（H5/UniApp/React Native）、Flutter 资源、Lua/Python 脚本等非 DEX 文件")
            appendLine("- `native_libs/`：C/C++ `.so` 原生库与跨平台语言/框架检测清单")
        }
        onProgress(92, "正在生成 AI 分析索引...")
        File(stagingDir, "README_AI分析索引.md").writeText(readme, Charsets.UTF_8)

        return ExportResult(
            outputDir = stagingDir,
            zipFile = null,
            exportedJavaCount = exportedCount,
            skippedLibCount = skippedCount,
            failedClassCount = failedCount,
            hasManifest = manifestExists,
            hasSignatureFiles = sigMeta.hasSignature,
            exportedAssetCount = sigMeta.exportedAssetCount,
            nativeLibCount = sigMeta.nativeLibCount,
            detectedLanguages = sigMeta.languages
        )
    }

    /**
     * 仅提取 AndroidManifest.xml、resources.arsc 与 res/ 中的 XML 文件到轻量临时包，
     * 避免 JADX 在解码资源时把所有 DEX 一起载入内存。
     */
    private fun extractResourceOnlyZip(apkFile: File, destZip: File) {
        val buf = ByteArray(32768)
        ZipFile(apkFile).use { zf ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(destZip), 65536)).use { zos ->
                zos.setLevel(Deflater.BEST_SPEED)
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (name.contains("..")) continue
                    val lower = name.lowercase(Locale.ROOT)
                    val needed = lower == "androidmanifest.xml" ||
                        lower == "resources.arsc" ||
                        (lower.startsWith("res/") && lower.endsWith(".xml"))
                    if (!needed) continue
                    zos.putNextEntry(ZipEntry(name))
                    zf.getInputStream(entry).use { inp ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            zos.write(buf, 0, n)
                        }
                    }
                    zos.closeEntry()
                }
            }
        }
    }

    /**
     * 逐个安全保存 JADX 解码后的资源（AndroidManifest.xml、values 与 layout 等 XML）。
     * 单个资源失败时不会中断其余资源。
     */
    private fun saveResourcesSafe(jadx: JadxDecompiler, resourcesDir: File) {
        resourcesDir.mkdirs()
        jadx.resources.forEach { resFile ->
            val orig = resFile.originalName
            if (resFile.type == ResourceType.LIB ||
                orig.startsWith("assets/", ignoreCase = true) ||
                orig.startsWith("META-INF/", ignoreCase = true)
            ) return@forEach
            runCatching {
                val container = resFile.loadContent() ?: return@runCatching
                saveResContainer(resourcesDir, container)
            }
        }
    }

    private fun saveResContainer(resourcesDir: File, rc: ResContainer) {
        if (rc.subFiles.isNotEmpty()) {
            rc.subFiles.forEach { sub ->
                runCatching { saveResContainer(resourcesDir, sub) }
            }
            return
        }
        val rel = rc.fileName?.trimStart('/') ?: return
        if (rel.isBlank() || rel.contains("..")) return
        val outFile = File(resourcesDir, rel)
        outFile.parentFile?.mkdirs()
        when (rc.dataType) {
            ResContainer.DataType.TEXT, ResContainer.DataType.RES_TABLE -> {
                val text = rc.text?.codeStr ?: return
                outFile.writeText(text, Charsets.UTF_8)
            }
            ResContainer.DataType.DECODED_DATA -> {
                val bytes = rc.decodedData ?: return
                outFile.writeBytes(bytes)
            }
            ResContainer.DataType.RES_LINK -> {
                rc.resLink?.zipEntry?.inputStream?.use { inp ->
                    outFile.outputStream().use { out -> inp.copyTo(out) }
                }
            }
            else -> {
                rc.text?.codeStr?.let { outFile.writeText(it, Charsets.UTF_8) }
                    ?: rc.decodedData?.let { outFile.writeBytes(it) }
            }
        }
    }

    private data class SigAndLangSummary(
        val hasSignature: Boolean,
        val exportedAssetCount: Int,
        val nativeLibCount: Int,
        val languages: List<String>
    )

    private fun extractSignatureAndMultiLanguage(
        apkFile: File,
        stagingDir: File,
        includeResources: Boolean
    ): SigAndLangSummary {
        val sigDir = File(stagingDir, "signature").apply { mkdirs() }
        val metaInfDir = File(sigDir, "META-INF").apply { mkdirs() }
        val assetsDir = File(stagingDir, "assets").apply { mkdirs() }
        val nativeDir = File(stagingDir, "native_libs").apply { mkdirs() }

        val sigFiles = mutableListOf<String>()
        val certReports = mutableListOf<String>()
        val nativeLibs = mutableListOf<String>()
        val skippedLargeAssets = mutableListOf<String>()
        var exportedAssets = 0

        val languages = linkedSetOf<String>()
        var hasDex = false
        var hasKotlin = false
        var hasFlutter = false
        var hasReactNative = false
        var hasUnity = false
        var hasWebH5 = false
        var hasPython = false
        var hasLua = false

        ZipFile(apkFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name
                if (name.contains("..")) continue
                val lower = name.lowercase(Locale.ROOT)

                when {
                    lower.startsWith("classes") && lower.endsWith(".dex") -> hasDex = true
                    lower.startsWith("kotlin/") || lower.contains("kotlin-tooling-metadata") -> hasKotlin = true
                    lower.startsWith("meta-inf/") -> {
                        val rel = name.removePrefix("META-INF/").removePrefix("meta-inf/")
                        val isSig = rel.equals("MANIFEST.MF", ignoreCase = true) ||
                            lower.endsWith(".sf") ||
                            lower.endsWith(".rsa") ||
                            lower.endsWith(".dsa") ||
                            lower.endsWith(".ec") ||
                            lower.endsWith(".sig")
                        if (isSig && rel.isNotBlank()) {
                            val outFile = File(metaInfDir, rel)
                            outFile.parentFile?.mkdirs()
                            zf.getInputStream(entry).use { inp ->
                                outFile.outputStream().use { out -> inp.copyTo(out) }
                            }
                            sigFiles.add(name)

                            if (lower.endsWith(".rsa") || lower.endsWith(".dsa") || lower.endsWith(".ec")) {
                                parseCertificatesReport(outFile, name)?.let { certReports.add(it) }
                            }
                        }
                    }
                    lower.startsWith("lib/") && lower.endsWith(".so") -> {
                        nativeLibs.add("$name (${formatBytes(entry.size)})")
                        if (lower.contains("libflutter.so") || lower.contains("libapp.so")) hasFlutter = true
                        if (lower.contains("libil2cpp.so") || lower.contains("libunity.so")) hasUnity = true
                        if (lower.contains("libreactnativejni.so") || lower.contains("libhermes.so")) hasReactNative = true
                        if (lower.contains("libpython")) hasPython = true
                        if (lower.contains("liblua")) hasLua = true
                    }
                    lower.startsWith("assets/") -> {
                        if (lower.contains("flutter_assets/")) hasFlutter = true
                        if (lower.endsWith("index.android.bundle")) hasReactNative = true
                        if (lower.contains("bin/data/") || lower.endsWith("global-metadata.dat")) hasUnity = true
                        if (lower.endsWith(".html") || lower.endsWith(".js") || lower.endsWith(".css") ||
                            lower.contains("assets/apps/") || lower.contains("assets/www/")
                        ) hasWebH5 = true
                        if (lower.endsWith(".py") || lower.endsWith(".pyc")) hasPython = true
                        if (lower.endsWith(".lua")) hasLua = true

                        if (entry.size in 0..MAX_SINGLE_ASSET_BYTES) {
                            val rel = name.removePrefix("assets/").removePrefix("ASSETS/")
                            if (rel.isNotBlank()) {
                                val outFile = File(assetsDir, rel)
                                outFile.parentFile?.mkdirs()
                                runCatching {
                                    zf.getInputStream(entry).use { inp ->
                                        outFile.outputStream().use { out -> inp.copyTo(out) }
                                    }
                                    exportedAssets++
                                }
                            }
                        } else {
                            skippedLargeAssets.add("$name (${formatBytes(entry.size)})")
                        }
                    }
                    includeResources && lower.startsWith("res/") -> {
                        val isBinaryRes = lower.endsWith(".png") || lower.endsWith(".webp") ||
                            lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                            lower.endsWith(".gif") || lower.endsWith(".ttf") ||
                            lower.endsWith(".otf") || lower.endsWith(".raw")
                        if (isBinaryRes && entry.size in 0..MAX_SINGLE_ASSET_BYTES) {
                            val resRoot = File(stagingDir, "resources")
                            val outFile = File(resRoot, name)
                            if (!outFile.exists()) {
                                outFile.parentFile?.mkdirs()
                                runCatching {
                                    zf.getInputStream(entry).use { inp ->
                                        outFile.outputStream().use { out -> inp.copyTo(out) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (hasDex) {
            if (hasKotlin) languages.add("Kotlin / Java (DEX)") else languages.add("Java (DEX)")
        }
        if (nativeLibs.isNotEmpty()) languages.add("C / C++ 原生层 (.so)")
        if (hasFlutter) languages.add("Flutter (Dart)")
        if (hasReactNative) languages.add("React Native (JavaScript)")
        if (hasUnity) languages.add("Unity (C# / IL2CPP)")
        if (hasWebH5) languages.add("H5 / UniApp / WebView (HTML/JS/CSS)")
        if (hasPython) languages.add("Python")
        if (hasLua) languages.add("Lua")

        val sigReport = buildString {
            appendLine("# APK 签名文件与证书信息")
            appendLine()
            appendLine("## 1. META-INF 签名文件")
            if (sigFiles.isEmpty()) {
                appendLine("- 未发现 v1 META-INF 签名文件（该 APK 可能仅使用 v2/v3 APK Signing Block 签名，或尚未签名）。")
            } else {
                sigFiles.forEach { appendLine("- `$it`（已原样导出至 `signature/META-INF/`）") }
            }
            appendLine()
            appendLine("## 2. 证书指纹详情")
            if (certReports.isEmpty()) {
                appendLine("- 无可解析的 v1 X.509 证书块。")
            } else {
                certReports.forEach { appendLine(it) }
            }
        }
        File(sigDir, "签名证书信息.txt").writeText(sigReport, Charsets.UTF_8)

        val nativeReport = buildString {
            appendLine("# 多语言与原生库 (.so) 分析清单")
            appendLine()
            appendLine("## 检测到的语言与跨平台框架")
            if (languages.isEmpty()) {
                appendLine("- 未检测到明确语言特征")
            } else {
                languages.forEach { appendLine("- $it") }
            }
            appendLine()
            appendLine("说明：")
            appendLine("• Java 与 Kotlin 在打包成 APK 后都会编译进 classes.dex，统一反编译为 sources/ 下的 .java 文件。")
            appendLine("• H5/UniApp/React Native/Flutter 资源/Lua/Python 等非 DEX 文件已尽量导出至 assets/ 目录。")
            appendLine("• C/C++ 原生代码及 Flutter libapp.so / Unity libil2cpp.so 编译为二进制 .so 库，列出如下：")
            appendLine()
            appendLine("## 原生库列表 (${nativeLibs.size} 个)")
            if (nativeLibs.isEmpty()) {
                appendLine("- 无 .so 原生库")
            } else {
                nativeLibs.forEach { appendLine("- $it") }
            }
            if (skippedLargeAssets.isNotEmpty()) {
                appendLine()
                appendLine("## 跳过的超大资源 (> 15 MB)")
                skippedLargeAssets.forEach { appendLine("- $it") }
            }
        }
        File(nativeDir, "原生库与多语言清单.txt").writeText(nativeReport, Charsets.UTF_8)

        return SigAndLangSummary(
            hasSignature = sigFiles.isNotEmpty(),
            exportedAssetCount = exportedAssets,
            nativeLibCount = nativeLibs.size,
            languages = languages.toList()
        )
    }

    private fun parseCertificatesReport(certFile: File, entryName: String): String? {
        return runCatching {
            val cf = CertificateFactory.getInstance("X.509")
            val certs = certFile.inputStream().use { cf.generateCertificates(it) }
            if (certs.isEmpty()) return null
            buildString {
                appendLine("### 来源：`$entryName`")
                certs.forEachIndexed { idx, c ->
                    val x509 = c as? X509Certificate
                    val encoded = c.encoded
                    appendLine("- 证书 #${idx + 1}：")
                    if (x509 != null) {
                        appendLine("  - 所有者 (Subject)：${x509.subjectX500Principal.name}")
                        appendLine("  - 签发者 (Issuer)：${x509.issuerX500Principal.name}")
                        appendLine("  - 序列号 (Serial)：${x509.serialNumber.toString(16).uppercase(Locale.ROOT)}")
                        appendLine("  - 有效期：${x509.notBefore} ~ ${x509.notAfter}")
                    }
                    appendLine("  - MD5：${digestHex(encoded, "MD5")}")
                    appendLine("  - SHA-1：${digestHex(encoded, "SHA-1")}")
                    appendLine("  - SHA-256：${digestHex(encoded, "SHA-256")}")
                }
            }
        }.getOrNull()
    }

    private fun digestHex(bytes: ByteArray, alg: String): String {
        val md = MessageDigest.getInstance(alg).digest(bytes)
        return md.joinToString(":") { "%02X".format(it) }
    }

    private fun formatBytes(size: Long): String {
        if (size < 0) return "未知大小"
        if (size < 1024) return "${size} B"
        val kb = size / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.2f MB", mb)
    }

    private fun zipDirectory(sourceDir: File, destZip: File, rootEntryName: String) {
        if (destZip.exists()) destZip.delete()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(destZip), 65536)).use { zos ->
            zos.setLevel(Deflater.BEST_SPEED)
            val basePath = sourceDir.toPath()
            val buf = ByteArray(32768)
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val rel = basePath.relativize(file.toPath()).toString().replace('\\', '/')
                zos.putNextEntry(ZipEntry("$rootEntryName/$rel"))
                file.inputStream().use { inp ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        zos.write(buf, 0, n)
                    }
                }
                zos.closeEntry()
            }
        }
    }
}
