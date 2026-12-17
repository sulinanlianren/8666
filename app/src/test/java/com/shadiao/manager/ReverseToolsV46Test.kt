package com.shadiao.manager

import com.shadiao.manager.tools.BinaryDiffEngine
import com.shadiao.manager.tools.CrossBinaryInspector
import com.shadiao.manager.tools.ObfuscatedStringExtractor
import com.shadiao.manager.tools.PackerAndCompilerDetector
import com.shadiao.manager.tools.PythonBytecodeInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class ReverseToolsV46Test {

    @Test
    fun testPrivateAppPathDetection() {
        assertTrue(com.shadiao.manager.repacker.BatchPackageInstaller.isPrivateAppPath("/data/user/0/com.shadiao.manager/cache/a.apk"))
        assertTrue(!com.shadiao.manager.repacker.BatchPackageInstaller.isPrivateAppPath("/storage/emulated/0/Download/a.apk"))
    }

    @Test
    fun testCrossBinaryInspector_PE() {
        val buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0x4D) // M
        buf.put(1, 0x5A) // Z
        buf.putInt(0x3C, 0x80)
        buf.put(0x80, 0x50) // P
        buf.put(0x81, 0x45) // E
        buf.putShort(0x84, 0x8664.toShort()) // x86_64
        buf.putShort(0x86, 1) // 1 section
        buf.putShort(0x94, 0x70) // opt header size
        val secStart = 0x80 + 24 + 0x70
        ".text".encodeToByteArray().copyInto(buf.array(), secStart)
        buf.putInt(secStart + 8, 4096)

        val res = CrossBinaryInspector.inspectBytes(buf.array())
        assertEquals("Windows PE", res.format)
        assertTrue(res.arch.contains("x86_64"))
        assertTrue(res.sections.any { it.contains(".text") })
    }

    @Test
    fun testCrossBinaryInspector_WASM() {
        // \0asm + version 1 + Type section (id=1, len=2, bytes=0,0)
        val wasm = byteArrayOf(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00, 0x01, 0x02, 0x00, 0x00)
        val res = CrossBinaryInspector.inspectBytes(wasm)
        assertTrue(res.format.contains("WebAssembly"))
        assertTrue(res.sections.any { it.contains("Type") })
    }

    @Test
    fun testCrossBinaryInspector_MachO() {
        val buf = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 0xFEEDFACF.toInt())
        buf.putInt(4, 0x0100000C) // ARM64
        buf.putInt(12, 2) // MH_EXECUTE
        buf.putInt(16, 12) // ncmds
        val res = CrossBinaryInspector.inspectBytes(buf.array())
        assertTrue(res.format.contains("Mach-O"))
        assertTrue(res.arch.contains("ARM64"))
    }

    @Test
    fun testObfuscatedStringExtractor_Base64AndUrls() {
        val secretUrl = "https://example.org/hidden_api_v2"
        val b64 = Base64.getEncoder().encodeToString(secretUrl.encodeToByteArray())
        val payload = "hello world $b64 end 192.168.1.99".encodeToByteArray()
        val report = ObfuscatedStringExtractor.extractFromBytes(payload)
        assertTrue(report.decodedBase64.any { it.second == secretUrl })
        assertTrue(report.urls.contains(secretUrl))
        assertTrue(report.ips.contains("192.168.1.99"))
    }

    @Test
    fun testPackerAndCompilerDetector_EntropyAndSignatures() {
        val upxSample = ("UPX!..." + "DexClassLoader" + "libjiagu").encodeToByteArray()
        val res = PackerAndCompilerDetector.analyzeBytes(upxSample)
        assertTrue(res.packersAndCompilers.any { it.contains("UPX") })
        assertTrue(res.packersAndCompilers.any { it.contains("360") })
        assertTrue(res.capabilities.any { it.contains("DexClassLoader") })

        val highEntropy = ByteArray(4096) { i -> ((i * 73 + 19) and 0xFF).toByte() }
        val ent = PackerAndCompilerDetector.computeEntropy(highEntropy)
        assertTrue("Expected high entropy >= 7.5, got $ent", ent >= 7.5)
    }

    @Test
    fun testPythonBytecodeInspector_Pyc() {
        val tmp = File.createTempFile("test_py_", ".pyc")
        tmp.deleteOnExit()
        val buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, 3531) // Python 3.12
        buf.put(2, 0x0D)
        buf.put(3, 0x0A)
        tmp.writeBytes(buf.array())

        val report = PythonBytecodeInspector.inspect(tmp)
        assertTrue(report.contains("Python 3.12"))
    }

    @Test
    fun testBinaryDiffEngine() {
        val a = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val b = byteArrayOf(0x01, 0xFF.toByte(), 0x03, 0x04)
        val diff = BinaryDiffEngine.compareBytes(a, b)
        assertEquals(1L, diff.diffCount)
        assertEquals(75.0, diff.similarityPercent, 0.01)
        assertEquals(1L, diff.sampleDiffs.first().offset)
    }

    @Test
    fun crashExitReasonMarkdownFormatsNativeCrash() {
        val label = com.shadiao.manager.settings.CrashLogManager.exitReasonLabel(
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
        )
        assertTrue(label.contains("SIGSEGV") || label.contains("REASON_CRASH_NATIVE"))
        val md = com.shadiao.manager.settings.CrashLogManager.buildExitReasonMarkdown(
            reasonLabel = label,
            status = 11,
            importance = 100,
            pssKb = 65536L,
            rssKb = 98304L,
            description = "Native crash SIGSEGV",
            traceSnippet = "backtrace: #00 pc 00001234 libfoo.so",
            versionName = "4.6.1",
            versionCode = 39L,
            timestampStr = "2026-12-15 03:00:00"
        )
        assertTrue(md.contains("v4.6.1"))
        assertTrue(md.contains("libfoo.so"))
    }

    private fun resolveTestApk(): File {
        val candidates = listOf(
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk"),
            File("../app/build/outputs/apk/debug/app-debug.apk")
        )
        return candidates.firstOrNull { it.isFile && it.length() > 100_000 }
            ?: error("Built app-debug.apk not found in candidates: ${candidates.map { it.path }}")
    }

    @Test
    fun exportDecompiledProjectFromAppDebugApk() {
        val apk = resolveTestApk()
        org.junit.Assert.assertTrue("app-debug.apk must exist", apk.isFile)
        val outDir = File(System.getProperty("java.io.tmpdir"), "test_export_app_${System.currentTimeMillis()}")
        try {
            val res = com.shadiao.manager.tools.ApkSourceExporter.export(
                apkFile = apk,
                outputDir = outDir,
                skipThirdPartyLibs = true,
                includeResources = true,
                alsoZip = true
            )
            assertTrue("应该导出至少 1 个 Java 文件", res.exportedJavaCount > 0)
            assertTrue("应该生成 README_AI分析索引.md", File(outDir, "README_AI分析索引.md").isFile)
            assertTrue("应该生成 ZIP 包", res.zipFile?.isFile == true)
        } finally {
            outDir.deleteRecursively()
            File(outDir.parentFile, "${outDir.name}.zip").delete()
        }
    }

    @Test
    fun backgroundTaskCenterTracksProgress() {
        val t = com.shadiao.manager.tools.BackgroundTaskCenter.startTask("测试任务")
        com.shadiao.manager.tools.BackgroundTaskCenter.updateProgress(t.id, 55, "处理中")
        assertEquals(55, t.percent)
        assertTrue(t.isRunning)
        com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(t.id, true, "完成")
        assertEquals(100, t.percent)
        assertTrue(!t.isRunning)
        com.shadiao.manager.tools.BackgroundTaskCenter.clearFinished()
    }

    @Test
    fun exportZipOnlyLeavesNoFolderAndIncludesSignatureAndLanguages() {
        val apk = resolveTestApk()
        org.junit.Assert.assertTrue("app-debug.apk must exist", apk.isFile)
        val tmpParent = File(System.getProperty("java.io.tmpdir"), "test_zip_only_${System.currentTimeMillis()}")
        tmpParent.mkdirs()
        val outZip = File(tmpParent, "sample_decompiled.zip")
        try {
            val res = com.shadiao.manager.tools.ApkSourceExporter.exportZip(
                apkFile = apk,
                outputZip = outZip,
                skipThirdPartyLibs = true,
                includeResources = true
            )
            assertTrue("应生成单个 ZIP 文件", outZip.isFile)
            assertEquals("父目录下应只有 1 个 ZIP 文件，不留多余文件夹", 1, tmpParent.listFiles()?.size ?: 0)
            assertTrue("应检测到至少一种语言", res.detectedLanguages.isNotEmpty())
            java.util.zip.ZipFile(outZip).use { zf ->
                val namesList = zf.entries().asSequence().map { it.name }.toList()
                assertTrue("ZIP 中应包含 layout 布局文件", namesList.any { "/resources/res/layout/" in it })
                assertTrue("ZIP 中应包含 values 字符串资源", namesList.any { "/resources/res/values/" in it })
                assertTrue("ZIP 中应包含 drawable 图标资源", namesList.any { "/resources/res/drawable" in it })
                assertTrue("ZIP 中应包含 mipmap 应用图标", namesList.any { "/resources/res/mipmap" in it })
                val names = zf.entries().asSequence().map { it.name }.toList()
                assertTrue("ZIP 中应包含 签名证书信息.txt", names.any { it.endsWith("signature/签名证书信息.txt") })
                assertTrue("ZIP 中应包含 原生库与多语言清单.txt", names.any { it.endsWith("native_libs/原生库与多语言清单.txt") })
            }
        } finally {
            tmpParent.deleteRecursively()
        }
    }
}
