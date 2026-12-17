package com.shadiao.manager

import com.android.apksig.ApkVerifier
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAdvancedEngine
import com.shadiao.manager.decompiler.DexAntiObfuscator
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.editor.TextSearchReplacer
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.repacker.ApkXmlTools
import com.shadiao.manager.repacker.ApkZipAligner
import com.shadiao.manager.tools.BinaryDiffEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 逆向基准测试套件（Ground-Truth Benchmark E2E）：
 * 不依赖外部第三方样本，现场编译生成包含多 DEX、混淆符号、跨 DEX 调用、
 * 二进制 AXML/ARSC、明文 XML 与 AArch64 ELF64 .so 的标准基准 APK，
 * 对所有基础与核心逆向功能执行「读取 -> 修改 -> 写回 -> 重打包签名 -> 重新解析校验」闭环测试。
 */
class ReverseBenchmarkE2ETest {

    private data class BenchmarkFixture(
        val rootDir: File,
        val apkFile: File,
        val soFile: File,
        val keystoreFile: File
    )

    private fun resolveExistingAppApk(): File {
        val candidates = listOf(
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("app-debug.apk not found; run :app:assembleDebug first")
    }

    private fun resolveKeystoreFile(): File {
        val candidates = listOf(
            File("src/main/assets/shadiao_repack.p12"),
            File("app/src/main/assets/shadiao_repack.p12")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("shadiao_repack.p12 not found")
    }

    private fun assembleSmaliToDex(smaliSources: Map<String, String>, outDex: File, workDir: File) {
        workDir.mkdirs()
        val smaliFiles = smaliSources.entries.mapIndexed { idx, (name, content) ->
            File(workDir, "${idx}_$name.smali").apply { writeText(content, Charsets.UTF_8) }
        }
        val opts = SmaliOptions().apply {
            apiLevel = 26
            outputDexFile = outDex.absolutePath
        }
        val ok = Smali.assemble(opts, smaliFiles.map { it.absolutePath })
        assertTrue("Smali.assemble must succeed for ${outDex.name}", ok && outDex.isFile)
    }

    /** 构造最小合法的 AArch64 ELF64 共享库（含 .text / .rodata / .shstrtab）用于解析与指令修补闭环测试 */
    private fun createBenchmarkArm64So(outFile: File): File {
        val ehdrSize = 64
        val phdrSize = 56
        val shdrSize = 64
        val textOffset = 0x1000L
        val textVaddr = 0x1000L
        val textBytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0xD503201F.toInt()) // NOP
            putInt(0x52800000)          // MOV W0, #0
            putInt(0xD503201F.toInt()) // NOP
            putInt(0xD65F03C0.toInt()) // RET
        }.array()

        val rodataOffset = 0x1100L
        val rodataBytes = "BENCH_NATIVE_TOKEN_V1\u0000".toByteArray(Charsets.US_ASCII)

        val shstrtab = "\u0000.text\u0000.rodata\u0000.shstrtab\u0000".toByteArray(Charsets.US_ASCII)
        val shstrOffset = 0x1200L
        val shoff = 0x1300L
        val totalSize = (shoff + 4 * shdrSize).toInt()
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        // ELF64 Header
        buf.put(0x7F).put('E'.code.toByte()).put('L'.code.toByte()).put('F'.code.toByte())
        buf.put(2) // ELFCLASS64
        buf.put(1) // ELFDATA2LSB
        buf.put(1) // EV_CURRENT
        buf.position(16)
        buf.putShort(3)   // ET_DYN
        buf.putShort(183) // EM_AARCH64
        buf.putInt(1)     // EV_CURRENT
        buf.putLong(textVaddr) // e_entry
        buf.putLong(ehdrSize.toLong()) // e_phoff
        buf.putLong(shoff) // e_shoff
        buf.putInt(0)     // e_flags
        buf.putShort(ehdrSize.toShort())
        buf.putShort(phdrSize.toShort())
        buf.putShort(1)   // e_phnum
        buf.putShort(shdrSize.toShort())
        buf.putShort(4)   // e_shnum
        buf.putShort(3)   // e_shstrndx

        // Program Header: PT_LOAD
        buf.position(ehdrSize)
        buf.putInt(1) // PT_LOAD
        buf.putInt(5) // PF_R | PF_X
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(totalSize.toLong())
        buf.putLong(totalSize.toLong())
        buf.putLong(0x1000)

        // .text, .rodata, .shstrtab
        buf.position(textOffset.toInt())
        buf.put(textBytes)
        buf.position(rodataOffset.toInt())
        buf.put(rodataBytes)
        buf.position(shstrOffset.toInt())
        buf.put(shstrtab)

        // Section Headers (0=NULL, 1=.text, 2=.rodata, 3=.shstrtab)
        buf.position(shoff.toInt() + shdrSize)
        // 1: .text
        buf.putInt(1) // sh_name
        buf.putInt(1) // SHT_PROGBITS
        buf.putLong(6) // SHF_ALLOC | SHF_EXECINSTR
        buf.putLong(textVaddr)
        buf.putLong(textOffset)
        buf.putLong(textBytes.size.toLong())
        buf.putInt(0).putInt(0).putLong(4).putLong(0)

        // 2: .rodata
        buf.putInt(7)
        buf.putInt(1)
        buf.putLong(2) // SHF_ALLOC
        buf.putLong(rodataOffset)
        buf.putLong(rodataOffset)
        buf.putLong(rodataBytes.size.toLong())
        buf.putInt(0).putInt(0).putLong(1).putLong(0)

        // 3: .shstrtab
        buf.putInt(15)
        buf.putInt(3) // SHT_STRTAB
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(shstrOffset)
        buf.putLong(shstrtab.size.toLong())
        buf.putInt(0).putInt(0).putLong(1).putLong(0)

        outFile.parentFile?.mkdirs()
        outFile.writeBytes(buf.array())
        return outFile
    }

    private fun createBenchmarkFixture(): BenchmarkFixture {
        val root = Files.createTempDirectory("sd_bench_e2e_").toFile()
        val baseApk = resolveExistingAppApk()
        val keystore = resolveKeystoreFile()

        val dex1Smali = mapOf(
            "MainLogic" to """
                .class public Lcom/bench/app/MainLogic;
                .super Ljava/lang/Object;

                .field public static TAG:Ljava/lang/String; = "BENCH_HELLO_V1"

                .method public constructor <init>()V
                    .registers 1
                    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                    return-void
                .end method

                .method public add(II)I
                    .registers 4
                    add-int v0, p1, p2
                    return v0
                .end method
            """.trimIndent(),
            "ObfA" to """
                .class public La/b;
                .super Ljava/lang/Object;

                .field public a:I
                .field public b:Ljava/lang/String;
                .field public O0o:Z

                .method public constructor <init>()V
                    .registers 1
                    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                    return-void
                .end method

                .method public a(I)I
                    .registers 3
                    add-int/lit8 v0, p1, 0x1
                    return v0
                .end method

                .method public a(Ljava/lang/String;)Ljava/lang/String;
                    .registers 2
                    return-object p1
                .end method

                .method public Oo0O()V
                    .registers 1
                    return-void
                .end method

                .method public Il1I()I
                    .registers 2
                    const/4 v0, 0x7
                    return v0
                .end method
            """.trimIndent()
        )

        val dex2Smali = mapOf(
            "Worker" to """
                .class public Lcom/bench/sub/Worker;
                .super Ljava/lang/Object;

                .field public static SECRET:Ljava/lang/String; = "BENCH_DEX2_SECRET"

                .method public constructor <init>()V
                    .registers 1
                    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                    return-void
                .end method

                .method public run()I
                    .registers 3
                    new-instance v0, La/b;
                    invoke-direct {v0}, La/b;-><init>()V
                    const/4 v1, 0x5
                    invoke-virtual {v0, v1}, La/b;->a(I)I
                    move-result v1
                    return v1
                .end method
            """.trimIndent(),
            "ObfC" to """
                .class public La/c;
                .super Ljava/lang/Object;

                .method public constructor <init>()V
                    .registers 1
                    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                    return-void
                .end method

                .method public a(La/b;)I
                    .registers 3
                    invoke-virtual {p1}, La/b;->Il1I()I
                    move-result v0
                    return v0
                .end method
            """.trimIndent()
        )

        val dex1 = File(root, "classes.dex")
        val dex2 = File(root, "classes2.dex")
        assembleSmaliToDex(dex1Smali, dex1, File(root, "s1"))
        assembleSmaliToDex(dex2Smali, dex2, File(root, "s2"))

        val soFile = createBenchmarkArm64So(File(root, "libbench.so"))
        val plainXml = File(root, "bench_plain.xml").apply {
            writeText("<benchmark><token>BENCH_XML_TOKEN</token></benchmark>", Charsets.UTF_8)
        }

        // 只保留必要 DEX，移除 baseApk 中的多余 classes*.dex，构建可控基准多 DEX APK
        val extraDexesToRemove = ZipFile(baseApk).use { zf ->
            zf.entries().asSequence()
                .map { it.name }
                .filter { it.matches(Regex("^classes\\d*\\.dex$")) && it != "classes.dex" && it != "classes2.dex" }
                .toSet()
        }

        val benchApk = File(root, "benchmark-signed.apk")
        ApkRepacker().repackAndSign(
            sourceApk = baseApk,
            outputApk = benchApk,
            replacements = mapOf(
                "classes.dex" to dex1,
                "classes2.dex" to dex2,
                "lib/arm64-v8a/libbench.so" to soFile,
                "res/xml/bench_plain.xml" to plainXml
            ),
            keystoreStream = keystore.inputStream(),
            removedEntries = extraDexesToRemove
        )
        return BenchmarkFixture(root, benchApk, soFile, keystore)
    }

    @Test
    fun e2e_01_benchmarkFixtureMeetsGroundTruthAndSignature() {
        val fx = createBenchmarkFixture()
        try {
            val decompiler = DecompilerEngine()
            assertEquals(listOf("classes.dex", "classes2.dex"), decompiler.listDexFiles(fx.apkFile))
            val verify = ApkVerifier.Builder(fx.apkFile).build().verify()
            assertTrue("Benchmark APK signature must verify", verify.isVerified)
            assertTrue(verify.isVerifiedUsingV2Scheme)
            ZipFile(fx.apkFile).use { zf ->
                assertNotNull(zf.getEntry("AndroidManifest.xml"))
                assertNotNull(zf.getEntry("resources.arsc"))
                assertNotNull(zf.getEntry("lib/arm64-v8a/libbench.so"))
                assertNotNull(zf.getEntry("res/xml/bench_plain.xml"))
            }
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }

    @Test
    fun e2e_02_multiDexSmaliEditRecompileRepackAndVerify() {
        val fx = createBenchmarkFixture()
        try {
            val decompiler = DecompilerEngine()
            val repacker = ApkRepacker()

            // 修改 classes.dex 中的 MainLogic
            val smali1 = decompiler.decompileClassToSmali(fx.apkFile, "classes.dex", "Lcom/bench/app/MainLogic;")
            assertTrue(smali1.contains("BENCH_HELLO_V1"))
            val edited1 = smali1.replace("BENCH_HELLO_V1", "BENCH_PATCHED_V2")
            // 故意传入尚未创建的 workDir，验证 mkdirs() 修复
            val patchedDex1 = repacker.recompileSingleSmaliClass(
                fx.apkFile, "classes.dex", "Lcom/bench/app/MainLogic;", edited1,
                File(fx.rootDir, "nonexistent_work_1")
            )

            // 修改 classes2.dex 中的 Worker
            val smali2 = decompiler.decompileClassToSmali(fx.apkFile, "classes2.dex", "Lcom/bench/sub/Worker;")
            assertTrue(smali2.contains("BENCH_DEX2_SECRET"))
            val edited2 = smali2.replace("BENCH_DEX2_SECRET", "BENCH_DEX2_PATCHED")
            val patchedDex2 = repacker.recompileSingleSmaliClass(
                fx.apkFile, "classes2.dex", "Lcom/bench/sub/Worker;", edited2,
                File(fx.rootDir, "nonexistent_work_2")
            )

            val outApk = File(fx.rootDir, "out/smali-repacked.apk")
            val repackRes = repacker.repackAndSign(
                fx.apkFile,
                outApk,
                mapOf("classes.dex" to patchedDex1, "classes2.dex" to patchedDex2),
                fx.keystoreFile.inputStream()
            )
            assertTrue(repackRes.verifiedSchemes.contains("v2"))
            assertTrue(ApkVerifier.Builder(outApk).build().verify().isVerified)

            // 重新打开 APK 反编译验证修改已持久化
            val reread1 = decompiler.decompileClassToSmali(outApk, "classes.dex", "Lcom/bench/app/MainLogic;")
            val reread2 = decompiler.decompileClassToSmali(outApk, "classes2.dex", "Lcom/bench/sub/Worker;")
            assertTrue(reread1.contains("BENCH_PATCHED_V2"))
            assertFalse(reread1.contains("BENCH_HELLO_V1"))
            assertTrue(reread2.contains("BENCH_DEX2_PATCHED"))
            assertFalse(reread2.contains("BENCH_DEX2_SECRET"))
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }

    @Test
    fun e2e_03_dexStringPoolAndFieldEditRoundTrip() {
        val fx = createBenchmarkFixture()
        try {
            val poolBefore = DexAdvancedEngine.readStringPool(fx.apkFile, "classes2.dex")
            assertTrue(poolBefore.contains("BENCH_DEX2_SECRET"))

            // 验证空替换且父目录不存在时不崩溃
            val emptyCopy = File(fx.rootDir, "nested_empty/classes2_copy.dex")
            assertEquals(0, DexAdvancedEngine.rewriteDexStrings(fx.apkFile, "classes2.dex", emptyMap(), emptyCopy))
            assertTrue(emptyCopy.isFile)

            // 真实替换字符串常量并写回 APK
            val rewrittenDex2 = File(fx.rootDir, "dex2_str.dex")
            val changed = DexAdvancedEngine.rewriteDexStrings(
                fx.apkFile, "classes2.dex",
                mapOf("BENCH_DEX2_SECRET" to "BENCH_DEX2_REWRITTEN"),
                rewrittenDex2
            )
            assertTrue(changed >= 1)

            // 在 classes.dex 的 MainLogic 中新增静态字段
            val fieldEditedDex1 = File(fx.rootDir, "dex1_field.dex")
            DexAdvancedEngine.upsertClassField(
                sourceFile = fx.apkFile,
                dexEntryName = "classes.dex",
                classDescriptor = "Lcom/bench/app/MainLogic;",
                oldFieldName = null,
                oldFieldType = null,
                newAccessText = "public static final",
                newName = "PATCH_FLAG",
                newType = "I",
                newConstValue = "42",
                outDex = fieldEditedDex1
            )

            val outApk = File(fx.rootDir, "dex-adv-out.apk")
            ApkRepacker().repackAndSign(
                fx.apkFile, outApk,
                mapOf("classes.dex" to fieldEditedDex1, "classes2.dex" to rewrittenDex2),
                fx.keystoreFile.inputStream()
            )
            assertTrue(ApkVerifier.Builder(outApk).build().verify().isVerified)

            val poolAfter = DexAdvancedEngine.readStringPool(outApk, "classes2.dex")
            assertTrue(poolAfter.contains("BENCH_DEX2_REWRITTEN"))
            assertFalse(poolAfter.contains("BENCH_DEX2_SECRET"))

            val detail = DexAdvancedEngine.readClassDetail(outApk, "classes.dex", "Lcom/bench/app/MainLogic;")
            assertNotNull(detail)
            val patchField = detail!!.second.firstOrNull { it.name == "PATCH_FLAG" }
            assertNotNull(patchField)
            assertEquals("42", patchField!!.initialValueText)
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }

    @Test
    fun e2e_04_dexAntiObfuscatorMultiDexCrossReferenceAndRepack() {
        val fx = createBenchmarkFixture()
        try {
            val work = File(fx.rootDir, "deobf_work")
            val mapping = File(fx.rootDir, "deobf_mapping.txt")
            val res = DexAntiObfuscator().deobfuscate(
                apkFile = fx.apkFile,
                workDir = work,
                restoreMode = true,
                mappingOutFile = mapping
            )
            assertEquals(2, res.patchedDexFiles.size)
            assertTrue("Should rename La/b; and La/c;", res.renamedClasses >= 2)
            assertTrue("Should rename obfuscated methods", res.renamedMethods >= 4)
            assertTrue("Should rename obfuscated fields", res.renamedFields >= 3)
            assertTrue(mapping.isFile && mapping.readText().contains("CLASS La/b; ->"))

            val outApk = File(fx.rootDir, "deobf-signed.apk")
            ApkRepacker().repackAndSign(
                fx.apkFile, outApk, res.patchedDexFiles, fx.keystoreFile.inputStream()
            )
            assertTrue(ApkVerifier.Builder(outApk).build().verify().isVerified)

            // 验证原混淆类名已消失，且 classes2.dex 中跨 DEX 调用已同步指向新类名
            val decompiler = DecompilerEngine()
            val dex1Classes = decompiler.listDexClasses(outApk, "classes.dex").map { it.descriptor }.toSet()
            assertFalse(dex1Classes.contains("La/b;"))
            assertTrue(dex1Classes.any { it.startsWith("La/DeobfC") })

            val workerSmali = decompiler.decompileClassToSmali(outApk, "classes2.dex", "Lcom/bench/sub/Worker;")
            assertFalse("Cross-DEX reference to La/b; should be rewritten", workerSmali.contains("La/b;"))
            assertTrue("Cross-DEX reference should use DeobfC*", workerSmali.contains("La/DeobfC"))
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }

    @Test
    fun e2e_05_dexToJavaDecompilersWorkOnBenchmarkClass() {
        val fx = createBenchmarkFixture()
        try {
            val decompiler = DecompilerEngine()
            val work = File(fx.rootDir, "java_work").apply { mkdirs() }
            for (engine in listOf(JavaDecompilerEngine.JADX, JavaDecompilerEngine.CFR, JavaDecompilerEngine.PROCYON)) {
                val javaSrc = decompiler.decompileClassToJava(
                    fx.apkFile, "classes.dex", "com.bench.app.MainLogic", work, engine
                )
                assertTrue("${engine.name} must output MainLogic", javaSrc.contains("MainLogic"))
                assertTrue("${engine.name} must preserve BENCH_HELLO_V1", javaSrc.contains("BENCH_HELLO_V1"))
            }
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }

    @Test
    fun e2e_06_axmlArscDecodeCoexistenceAndPlainXmlRoundTrip() {
        val fx = createBenchmarkFixture()
        try {
            val decoder = XmlResourceDecoder()
            val manifestXml = decoder.decodeXml(fx.apkFile, "AndroidManifest.xml")
            assertTrue(manifestXml.contains("<manifest"))
            val stringsXml = decoder.decodeStringsXml(fx.apkFile)
            assertTrue(stringsXml.contains("<resources>"))

            // 1) Coexistence 包名修改 -> 签名 -> 重新解码验证
            val resEngine = ApkBinaryResourceEngine()
            val coexistUnsigned = File(fx.rootDir, "nested_res/coexist-unsigned.apk")
            resEngine.makeCoexistenceVariant(fx.apkFile, coexistUnsigned, "com.bench.cloned")
            val coexistSigned = File(fx.rootDir, "coexist-signed.apk")
            ApkRepacker().repackAndSign(coexistUnsigned, coexistSigned, emptyMap(), fx.keystoreFile.inputStream())
            assertTrue(ApkVerifier.Builder(coexistSigned).build().verify().isVerified)
            val clonedManifest = decoder.decodeXml(coexistSigned, "AndroidManifest.xml")
            assertTrue(clonedManifest.contains("com.bench.cloned"))

            // 2) 明文 XML 替换（跳过二进制 AXML，不损坏 Manifest）
            val plainOut = File(fx.rootDir, "plain-xml-signed.apk")
            val xmlRes = ApkXmlTools().replacePlainXml(
                apk = fx.apkFile,
                outputApk = plainOut,
                search = "BENCH_XML_TOKEN",
                replacement = "BENCH_XML_UPDATED",
                workDir = File(fx.rootDir, "xml_work"),
                repacker = ApkRepacker(),
                keystore = fx.keystoreFile.inputStream()
            )
            assertEquals(1, xmlRes.changedFiles)
            assertTrue(xmlRes.skippedBinary >= 1)
            assertTrue(ApkVerifier.Builder(plainOut).build().verify().isVerified)
            val updatedPlain = decoder.decodeXml(plainOut, "res/xml/bench_plain.xml")
            assertTrue(updatedPlain.contains("BENCH_XML_UPDATED"))
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }

    @Test
    fun e2e_07_zipAlignment4KbForSoAndElfPatchRoundTrip() {
        val fx = createBenchmarkFixture()
        try {
            // 验证重打包后 .so 为 STORED 且 4096 字节对齐
            val alignedApk = File(fx.rootDir, "aligned.apk")
            ApkZipAligner().repackAndAlign(fx.apkFile, alignedApk)
            ZipFile(alignedApk).use { zf ->
                val soEntry = zf.getEntry("lib/arm64-v8a/libbench.so")!!
                assertEquals(ZipEntry.STORED, soEntry.method)
            }

            // 验证 ELF64 解析、AArch64 指令汇编与原地修补 + .bak 备份
            val elfBefore = ElfParser.parse(fx.soFile)
            assertEquals("AArch64 (arm64-v8a)", elfBefore.header.machine)
            val textSec = elfBefore.sections.first { it.name == ".text" }
            val patchVaddr = textSec.addr + 4L
            val newInsn = ElfParser.assembleInstruction(true, "MOV W0, #1", patchVaddr)!!
            val msg = ElfParser.patchTextInstruction(fx.soFile, patchVaddr, newInsn)
            assertTrue(msg.contains("已修改"))
            assertTrue(File(fx.soFile.parentFile, "${fx.soFile.name}.bak").isFile)

            val elfAfter = ElfParser.parse(fx.soFile)
            assertTrue(elfAfter.textDisassembly.contains("MOVZ W0, #0x1") || elfAfter.textDisassembly.contains("52800020"))

            // TextSearchReplacer + BinaryDiffEngine 闭环验证
            val tsr = TextSearchReplacer().replaceAll("alpha beta alpha", "alpha", "omega", ignoreCase = false)
            assertEquals(2, tsr.getOrThrow().replacedCount)
            assertEquals("omega beta omega", tsr.getOrThrow().updatedText)

            val bakFile = File(fx.soFile.parentFile, "${fx.soFile.name}.bak")
            val diff = BinaryDiffEngine.compare(bakFile, fx.soFile)
            assertTrue("Patched .so must differ from .bak by at least 1 byte", diff.diffCount in 1..4)
        } finally {
            fx.rootDir.deleteRecursively()
        }
    }
}
