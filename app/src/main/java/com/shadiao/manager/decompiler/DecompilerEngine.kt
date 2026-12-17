package com.shadiao.manager.decompiler

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.strobel.decompiler.DecompilerSettings
import com.strobel.decompiler.PlainTextOutput
import jadx.api.JadxArgs
import jadx.api.JadxDecompiler
import org.benf.cfr.reader.api.CfrDriver
import org.benf.cfr.reader.api.OutputSinkFactory
import org.jetbrains.java.decompiler.api.Decompiler as VineflowerDecompiler
import org.jetbrains.java.decompiler.main.extern.IResultSaver
import com.shadiao.manager.tools.SdNativeEngine
import java.io.File
import java.io.StringWriter
import java.util.jar.Manifest
import java.util.zip.ZipFile

enum class JavaDecompilerEngine(val label: String) {
    SDNATIVE("SDNative (自研 C++ 首选)"),
    JADX("JADX (备用1)"),
    CFR("CFR (备用2)"),
    VINEFLOWER("Vineflower (备用3)"),
    PROCYON("Procyon (备用4)")
}

data class DexClassItem(
    val descriptor: String,
    val fullName: String
)

class DecompilerEngine {

    fun verifyEnginesLoaded(): String {
        val baksmaliOpts = BaksmaliOptions()
        val jadxArgs = JadxArgs().apply {
            isDeobfuscationOn = true
            threadsCount = 2
        }
        return "baksmali(api=${baksmaliOpts.apiLevel}) + jadx(threads=${jadxArgs.threadsCount}) + CFR + Vineflower + Procyon + SDNative(${SdNativeEngine.ENGINE_VERSION})"
    }

    fun listDexFiles(apkFile: File): List<String> {
        val dexRegex = Regex("^classes\\d*\\.dex$")
        SdNativeEngine.listZipEntries(apkFile.absolutePath)?.let { entries ->
            return entries.asSequence()
                .map { it.path }
                .filter { it.matches(dexRegex) }
                .sortedWith(compareBy<String> { it.length }.thenBy { it })
                .toList()
        }
        ZipFile(apkFile).use { zip ->
            return zip.entries().asSequence()
                .map { it.name }
                .filter { it.matches(dexRegex) }
                .sortedWith(compareBy<String> { it.length }.thenBy { it })
                .toList()
        }
    }

    fun listDexClasses(apkFile: File, dexEntryName: String, filter: String = ""): List<DexClassItem> {
        val query = filter.trim().lowercase()
        if (dexEntryName.isBlank()) {
            SdNativeEngine.readDexClasses(apkFile.absolutePath)?.let { descs ->
                return descs.asSequence()
                    .map { desc -> DexClassItem(descriptor = desc, fullName = descriptorToJavaName(desc)) }
                    .filter { query.isEmpty() || it.fullName.lowercase().contains(query) }
                    .sortedBy { it.fullName }
                    .toList()
            }
        }
        val dexFile = if (dexEntryName.isBlank()) {
            DexFileFactory.loadDexFile(apkFile, Opcodes.getDefault())
        } else {
            DexFileFactory.loadDexEntry(
                apkFile,
                dexEntryName,
                true,
                Opcodes.getDefault()
            ).dexFile
        }

        return dexFile.classes
            .asSequence()
            .map { cls ->
                val full = descriptorToJavaName(cls.type)
                DexClassItem(descriptor = cls.type, fullName = full)
            }
            .filter { query.isEmpty() || it.fullName.lowercase().contains(query) }
            .sortedBy { it.fullName }
            .toList()
    }

    fun decompileClassToSmali(apkFile: File, dexEntryName: String, classDescriptor: String): String {
        val dexFile = if (dexEntryName.isBlank() || apkFile.extension.equals("dex", ignoreCase = true)) {
            DexFileFactory.loadDexFile(apkFile, Opcodes.getDefault())
        } else {
            DexFileFactory.loadDexEntry(
                apkFile,
                dexEntryName,
                true,
                Opcodes.getDefault()
            ).dexFile
        }

        val targetClass = dexFile.classes.firstOrNull { it.type == classDescriptor }
            ?: throw IllegalArgumentException("在 $dexEntryName 中找不到类: $classDescriptor")

        val options = BaksmaliOptions()
        val sw = StringWriter()
        val writer = BaksmaliWriter(sw)
        ClassDefinition(options, targetClass).writeTo(writer)
        writer.flush()
        return sw.toString()
    }

    fun decompileClassToJava(
        apkFile: File,
        dexEntryName: String,
        classFullName: String,
        workDir: File,
        engine: JavaDecompilerEngine = JavaDecompilerEngine.SDNATIVE
    ): String {
        val normalizedName = if (classFullName.startsWith("L") && classFullName.endsWith(";")) {
            descriptorToJavaName(classFullName)
        } else {
            classFullName
        }
        if (engine == JavaDecompilerEngine.SDNATIVE) {
            return try {
                val res = decompileWithSdNative(apkFile, dexEntryName, normalizedName, workDir)
                if (res.isBlank()) throw IllegalStateException("SDNative 输出为空")
                val reason = detectComplexOrObfuscatedReason(res, normalizedName)
                if (reason != null) {
                    return try {
                        "// [智能引擎判断：$reason，已自动由 SDNative 切换为 JADX 精修]\n\n" +
                            decompileWithJadx(apkFile, dexEntryName, normalizedName, workDir)
                    } catch (_: Throwable) {
                        "// [智能提示：$reason，JADX 备用切换未成功，保留 SDNative 极速结果]\n\n$res"
                    }
                }
                res
            } catch (e: Throwable) {
                try {
                    "// [SDNative 主引擎未能完整解析(${e.message ?: "异常"})，已自动切换备用引擎 JADX]\n\n" +
                        decompileWithJadx(apkFile, dexEntryName, normalizedName, workDir)
                } catch (_: Throwable) {
                    val internalPath = normalizedName.replace('.', '/') + ".class"
                    val cachedJar = ensureDexJarCached(apkFile, dexEntryName, workDir)
                    "// [SDNative 与 JADX 均异常，已自动切换备用引擎 CFR]\n\n" +
                        decompileJarClassToJava(cachedJar, internalPath, workDir, JavaDecompilerEngine.CFR)
                }
            }
        }
        if (engine == JavaDecompilerEngine.JADX) {
            return decompileWithJadx(apkFile, dexEntryName, normalizedName, workDir)
        }
        val internalPath = normalizedName.replace('.', '/') + ".class"
        val miniDex = File(workDir, "mini_cls_${System.currentTimeMillis()}.dex")
        val miniJar = File(workDir, "mini_cls_${System.currentTimeMillis()}.jar")
        try {
            if (extractMiniDexForClass(apkFile, dexEntryName, normalizedName, miniDex)) {
                DexJarConverter.dexToJar(miniDex, miniJar)
                return decompileJarClassToJava(miniJar, internalPath, workDir, engine)
            }
        } finally {
            miniDex.delete()
            miniJar.delete()
        }
        val cachedJar = ensureDexJarCached(apkFile, dexEntryName, workDir)
        return decompileJarClassToJava(cachedJar, internalPath, workDir, engine)
    }

    fun decompileClassFileToJava(
        classFile: File,
        workDir: File,
        engine: JavaDecompilerEngine = JavaDecompilerEngine.CFR
    ): String {
        require(classFile.isFile) { "Class 文件不存在: ${classFile.absolutePath}" }
        val actualEngine = if (engine == JavaDecompilerEngine.JADX || engine == JavaDecompilerEngine.SDNATIVE) JavaDecompilerEngine.CFR else engine
        return when (actualEngine) {
            JavaDecompilerEngine.CFR, JavaDecompilerEngine.JADX, JavaDecompilerEngine.SDNATIVE -> decompileSingleClassWithCfr(classFile)
            JavaDecompilerEngine.VINEFLOWER -> try {
                decompileDirWithVineflower(classFile.parentFile ?: workDir, classFile.nameWithoutExtension)
            } catch (_: Throwable) {
                "// [Vineflower 在当前安卓环境不支持，已自动切换为 CFR 反编译]\n" + decompileSingleClassWithCfr(classFile)
            }
            JavaDecompilerEngine.PROCYON -> try {
                decompileSingleClassWithProcyon(classFile)
            } catch (_: Throwable) {
                "// [Procyon 在当前安卓环境不支持，已自动切换为 CFR 反编译]\n" + decompileSingleClassWithCfr(classFile)
            }
        }
    }

    fun decompileJarClassToJava(
        jarFile: File,
        entryPath: String,
        workDir: File,
        engine: JavaDecompilerEngine = JavaDecompilerEngine.CFR
    ): String {
        val actualEngine = if (engine == JavaDecompilerEngine.JADX || engine == JavaDecompilerEngine.SDNATIVE) JavaDecompilerEngine.CFR else engine
        val tempDir = File(workDir, "cls_decomp_${System.currentTimeMillis()}").apply { mkdirs() }
        return try {
            val basePrefix = entryPath.removeSuffix(".class")
            var mainClassFile: File? = null
            ZipFile(jarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.endsWith(".class") &&
                        (e.name == entryPath || e.name.startsWith("$basePrefix$"))
                    ) {
                        val out = File(tempDir, e.name)
                        out.parentFile?.mkdirs()
                        zip.getInputStream(e).use { inp -> out.outputStream().use { o -> inp.copyTo(o) } }
                        if (e.name == entryPath) mainClassFile = out
                    }
                }
            }
            val target = mainClassFile ?: throw IllegalArgumentException("JAR 中找不到类: $entryPath")
            when (actualEngine) {
                JavaDecompilerEngine.CFR, JavaDecompilerEngine.JADX, JavaDecompilerEngine.SDNATIVE -> decompileSingleClassWithCfr(target)
                JavaDecompilerEngine.VINEFLOWER -> try {
                    decompileDirWithVineflower(tempDir, basePrefix)
                } catch (_: Throwable) {
                    "// [Vineflower 在当前安卓环境不支持，已自动切换为 CFR 反编译]\n" + decompileSingleClassWithCfr(target)
                }
                JavaDecompilerEngine.PROCYON -> try {
                    decompileSingleClassWithProcyon(target)
                } catch (_: Throwable) {
                    "// [Procyon 在当前安卓环境不支持，已自动切换为 CFR 反编译]\n" + decompileSingleClassWithCfr(target)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    internal fun detectComplexOrObfuscatedReason(sdOutput: String, classFullName: String): String? {
        val rawOpCount = Regex("""//\s*op:\s*0x""").findAll(sdOutput).take(5).count()
        if (rawOpCount >= 4) return "检测到复杂字节码指令($rawOpCount+ 处未展开)"
        val shortName = classFullName.substringAfterLast('.')
        val looksObfuscated = shortName.length <= 2 && sdOutput.lines().size > 60
        if (looksObfuscated) return "检测到短类名混淆且代码体较大"
        return null
    }

    private fun decompileWithSdNative(
        apkFile: File,
        dexEntryName: String,
        classFullName: String,
        workDir: File
    ): String {
        val classDesc = "L" + classFullName.replace('.', '/') + ";"
        if (dexEntryName.isBlank() || apkFile.extension.equals("dex", ignoreCase = true)) {
            return SdNativeEngine.decompileDexClassToJava(apkFile.absolutePath, classDesc)
                ?: throw IllegalStateException("SDNative 引擎未能解析类: $classDesc")
        }
        workDir.mkdirs()
        val tempDex = File.createTempFile("sdnative_", ".dex", workDir)
        return try {
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry(dexEntryName)
                    ?: throw IllegalArgumentException("APK 中找不到 DEX: $dexEntryName")
                zip.getInputStream(entry).use { inp ->
                    tempDex.outputStream().use { out -> inp.copyTo(out) }
                }
            }
            SdNativeEngine.decompileDexClassToJava(tempDex.absolutePath, classDesc)
                ?: throw IllegalStateException("SDNative 引擎未能解析类: $classDesc")
        } finally {
            tempDex.delete()
        }
    }

    private fun extractMiniDexForClass(
        apkFile: File,
        dexEntryName: String,
        classFullName: String,
        outMiniDex: File
    ): Boolean {
        val dexFile = if (dexEntryName.isBlank() || apkFile.extension.equals("dex", ignoreCase = true)) {
            DexFileFactory.loadDexFile(apkFile, Opcodes.getDefault())
        } else {
            DexFileFactory.loadDexEntry(apkFile, dexEntryName, true, Opcodes.getDefault()).dexFile
        }
        val slashName = classFullName.replace('.', '/')
        val targetDesc = "L$slashName;"
        val innerPrefix = "L$slashName$"
        val matched = dexFile.classes.filter { it.type == targetDesc || it.type.startsWith(innerPrefix) }
        if (matched.isEmpty()) return false
        outMiniDex.parentFile?.mkdirs()
        val pool = DexPool(dexFile.opcodes)
        matched.forEach { pool.internClass(it) }
        pool.writeTo(FileDataStore(outMiniDex))
        return outMiniDex.isFile && outMiniDex.length() >= 112L
    }

    private fun ensureDexJarCached(apkFile: File, dexEntryName: String, workDir: File): File {
        val cacheDir = File(workDir, "dex2jar_cache").apply { mkdirs() }
        val entryKey = if (dexEntryName.isBlank()) "standalone" else dexEntryName.replace('/', '_')
        val key = "${apkFile.name}_${apkFile.lastModified()}_$entryKey.jar"
        val cachedJar = File(cacheDir, key)
        if (!cachedJar.isFile || cachedJar.length() == 0L) {
            if (dexEntryName.isBlank() || apkFile.extension.equals("dex", ignoreCase = true)) {
                DexJarConverter.dexToJar(apkFile, cachedJar)
            } else {
                DexJarConverter.apkDexToJar(apkFile, dexEntryName, cachedJar, workDir)
            }
        }
        return cachedJar
    }

    private fun decompileWithJadx(
        apkFile: File,
        dexEntryName: String,
        classFullName: String,
        workDir: File
    ): String {
        val miniDex = File(workDir, "jadx_mini_${System.currentTimeMillis()}.dex")
        val miniOk = runCatching { extractMiniDexForClass(apkFile, dexEntryName, classFullName, miniDex) }.getOrDefault(false)
        if (miniOk) {
            try {
                val miniArgs = JadxArgs().apply {
                    setInputFile(miniDex)
                    isDeobfuscationOn = true
                    isShowInconsistentCode = true
                    threadsCount = 2
                }
                JadxDecompiler(miniArgs).use { jadx ->
                    jadx.load()
                    val jc = jadx.searchJavaClassByOrigFullName(classFullName)
                        ?: jadx.searchJavaClassOrItsParentByOrigFullName(classFullName)
                    if (jc != null) return jc.code
                }
            } finally {
                miniDex.delete()
            }
        } else {
            miniDex.delete()
        }

        val isStandaloneDex = dexEntryName.isBlank() || apkFile.extension.equals("dex", ignoreCase = true)
        val tempDex = if (isStandaloneDex) null else File(workDir, "jadx_single_${System.currentTimeMillis()}.dex")
        val targetDex = tempDex ?: apkFile
        return try {
            if (tempDex != null) {
                ZipFile(apkFile).use { zip ->
                    val entry = zip.getEntry(dexEntryName)
                        ?: throw IllegalArgumentException("找不到 DEX 文件: $dexEntryName")
                    zip.getInputStream(entry).use { input ->
                        tempDex.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }

            val args = JadxArgs().apply {
                setInputFile(targetDex)
                isDeobfuscationOn = true
                isShowInconsistentCode = true
                threadsCount = 2
            }

            JadxDecompiler(args).use { jadx ->
                jadx.load()
                val javaClass = jadx.searchJavaClassByOrigFullName(classFullName)
                    ?: jadx.searchJavaClassOrItsParentByOrigFullName(classFullName)
                    ?: throw IllegalArgumentException("jadx 未找到类: $classFullName")
                javaClass.code
            }
        } finally {
            tempDex?.delete()
        }
    }

    private fun decompileSingleClassWithCfr(classFile: File): String {
        val sb = StringBuilder()
        val sink = object : OutputSinkFactory {
            override fun getSupportedSinks(
                sinkType: OutputSinkFactory.SinkType,
                collection: MutableCollection<OutputSinkFactory.SinkClass>
            ): List<OutputSinkFactory.SinkClass> {
                return listOf(OutputSinkFactory.SinkClass.STRING, OutputSinkFactory.SinkClass.DECOMPILED)
            }

            override fun <T> getSink(
                sinkType: OutputSinkFactory.SinkType,
                sinkClass: OutputSinkFactory.SinkClass
            ): OutputSinkFactory.Sink<T> {
                return OutputSinkFactory.Sink { item ->
                    if (sinkType == OutputSinkFactory.SinkType.JAVA) {
                        if (item is org.benf.cfr.reader.api.SinkReturns.Decompiled) {
                            sb.append(item.java)
                        } else if (item != null) {
                            sb.append(item.toString())
                        }
                    }
                }
            }
        }
        val driver = CfrDriver.Builder().withOutputSink(sink).build()
        driver.analyse(listOf(classFile.absolutePath))
        return sb.toString().ifBlank { "// CFR 未输出反编译代码" }
    }

    private fun decompileDirWithVineflower(classDir: File, targetPrefix: String): String {
        val outputs = LinkedHashMap<String, String>()
        val saver = object : IResultSaver {
            override fun saveFolder(path: String?) {}
            override fun copyFile(source: String?, path: String?, entryName: String?) {}
            override fun saveClassFile(
                path: String?,
                qualifiedName: String?,
                entryName: String?,
                content: String?,
                mapping: IntArray?
            ) {
                if (content != null) {
                    outputs[qualifiedName ?: entryName.orEmpty()] = content
                }
            }

            override fun createArchive(path: String?, archiveName: String?, manifest: Manifest?) {}
            override fun saveDirEntry(path: String?, archiveName: String?, entryName: String?) {}
            override fun copyEntry(source: String?, path: String?, archiveName: String?, entry: String?) {}
            override fun saveClassEntry(
                path: String?,
                archiveName: String?,
                qualifiedName: String?,
                entryName: String?,
                content: String?
            ) {
                if (content != null) {
                    outputs[qualifiedName ?: entryName.orEmpty()] = content
                }
            }

            override fun closeArchive(path: String?, archiveName: String?) {}
        }

        VineflowerDecompiler.builder()
            .inputs(classDir)
            .output(saver)
            .build()
            .decompile()

        return outputs[targetPrefix]
            ?: outputs.entries.firstOrNull { it.key.endsWith(targetPrefix.substringAfterLast('/')) }?.value
            ?: outputs.values.firstOrNull()
            ?: "// Vineflower 未输出反编译代码"
    }

    private fun decompileSingleClassWithProcyon(classFile: File): String {
        val out = PlainTextOutput()
        val settings = DecompilerSettings.javaDefaults()
        com.strobel.decompiler.Decompiler.decompile(classFile.absolutePath, out, settings)
        return out.toString().ifBlank { "// Procyon 未输出反编译代码" }
    }

    fun descriptorToJavaName(descriptor: String): String {
        if (descriptor.startsWith("L") && descriptor.endsWith(";")) {
            return descriptor.substring(1, descriptor.length - 1).replace('/', '.')
        }
        return descriptor
    }
}
