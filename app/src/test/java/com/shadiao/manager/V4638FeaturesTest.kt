package com.shadiao.manager

import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAdvancedEngine
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.tools.CloudDecompileExporter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class V4638FeaturesTest {

    companion object {
        private lateinit var apkFile: File
        private lateinit var standaloneDex: File
        private val decompiler = DecompilerEngine()

        @JvmStatic
        @BeforeClass
        fun setup() {
            val candidates = listOf(
                File("build/outputs/apk/debug/app-debug.apk"),
                File("app/build/outputs/apk/debug/app-debug.apk")
            )
            apkFile = candidates.firstOrNull { it.isFile }
                ?: error("请先执行 assembleDebug 生成 app-debug.apk")
            standaloneDex = File.createTempFile("v4638_standalone_", ".dex")
            standaloneDex.deleteOnExit()
            DexAdvancedEngine.copyDexToFile(apkFile, "classes.dex", standaloneDex)
        }
    }

    @Test
    fun t01_copyDexToFileMatchesLoadDexBytes() {
        val expected = DexAdvancedEngine.loadDexBytes(apkFile, "classes.dex")
        val actual = standaloneDex.readBytes()
        assertArrayEquals(expected, actual)

        val copied2 = File.createTempFile("v4638_copy2_", ".dex")
        copied2.deleteOnExit()
        DexAdvancedEngine.copyDexToFile(standaloneDex, null, copied2)
        assertArrayEquals(expected, copied2.readBytes())
    }

    @Test
    fun t02_standaloneDexSmaliAndJavaDecompileWork() {
        val classes = decompiler.listDexClasses(standaloneDex, "", "")
        assertTrue("应能列出独立 DEX 中的类", classes.isNotEmpty())
        val target = classes.firstOrNull { !it.fullName.contains('$') } ?: classes.first()

        val smali = decompiler.decompileClassToSmali(standaloneDex, "", target.descriptor)
        assertTrue("Smali 应包含 .class", smali.contains(".class"))

        val workDir = File(System.getProperty("java.io.tmpdir"), "v4638_decomp_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val javaJadx = decompiler.decompileClassToJava(
                standaloneDex,
                "",
                target.fullName,
                workDir,
                JavaDecompilerEngine.JADX
            )
            assertTrue("JADX 反编译独立 DEX 应包含 class 关键字", javaJadx.contains("class "))

            val javaCfr = decompiler.decompileClassToJava(
                standaloneDex,
                "",
                target.fullName,
                workDir,
                JavaDecompilerEngine.CFR
            )
            assertTrue("CFR 反编译独立 DEX 应包含 class 关键字", javaCfr.contains("class "))

            val javaVf = decompiler.decompileClassToJava(
                standaloneDex,
                "",
                target.fullName,
                workDir,
                JavaDecompilerEngine.VINEFLOWER
            )
            assertTrue("Vineflower 反编译独立 DEX 应包含 class 关键字", javaVf.contains("class "))

            val javaPro = decompiler.decompileClassToJava(
                standaloneDex,
                "",
                target.fullName,
                workDir,
                JavaDecompilerEngine.PROCYON
            )
            assertTrue("Procyon 反编译独立 DEX 应包含 class 关键字", javaPro.contains("class "))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun t03_standaloneDexToJarWorks() {
        val outJar = File.createTempFile("v4638_out_", ".jar")
        val workDir = File(System.getProperty("java.io.tmpdir"), "v4638_jar_${System.currentTimeMillis()}").apply { mkdirs() }
        outJar.deleteOnExit()
        try {
            val res = DexJarConverter.apkDexToJar(standaloneDex, "", outJar, workDir)
            assertTrue("应生成非空 JAR", res.outputFile.isFile && res.outputFile.length() > 0L)
            assertTrue("JAR 应包含至少 1 个 class", res.entryCount > 0)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun t04_cloudWorkflowContainsV4631ToV4638Enhancements() {
        val outDir = File(System.getProperty("java.io.tmpdir"), "v4638_cloud_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val zip = CloudDecompileExporter.exportBuiltinTemplateZip(outDir)
            ZipFile(zip).use { zf ->
                val yml = zf.getInputStream(zf.getEntry(".github/workflows/decompile-apk.yml"))
                    .bufferedReader().readText()
                assertTrue("应包含 zip -FF 修复", yml.contains("zip -FF"))
                assertTrue("应包含 JADX 反混淆参数", yml.contains("--deobf-min 2"))
                assertTrue("应包含 Base64 编码的 str_decode.py", yml.contains("base64 -d > /tmp/str_decode.py"))
                assertTrue("应生成字符串解密汇总.txt", yml.contains("字符串解密汇总.txt"))
            }
        } finally {
            outDir.deleteRecursively()
        }
    }
}
