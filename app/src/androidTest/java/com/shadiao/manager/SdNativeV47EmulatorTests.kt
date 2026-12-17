package com.shadiao.manager

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.settings.UserGuideActivity
import com.shadiao.manager.tools.SdNativeEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SdNativeV47EmulatorTests {

    private fun ctx() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun test01_sdNativeLoadedAndVersion47() {
        assertTrue("SdNativeEngine must load libsdnative.so", SdNativeEngine.isAvailable())
        assertEquals("4.7", SdNativeEngine.ENGINE_VERSION)
        val info = SdNativeEngine.engineInfo()
        assertTrue("Unexpected engine info: $info", info.contains("SDNative v4.7"))
    }

    @Test
    fun test02_sdNativeFileCopySearchDiffAndDirOps() {
        val work = File(ctx().cacheDir, "sdnative_emutest_fs").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val src = File(work, "a.bin")
            val dst = File(work, "b.bin")
            val payload = "SDNative-ZeroCopy-Test-1234567890".toByteArray()
            src.writeBytes(payload)

            assertTrue(SdNativeEngine.copyFile(src.absolutePath, dst.absolutePath))
            assertTrue(dst.exists())
            assertEquals(payload.size.toLong(), dst.length())

            val hits = SdNativeEngine.mmapSearch(dst.absolutePath, "ZeroCopy".toByteArray(), 8)
            assertNotNull(hits)
            assertTrue(hits!!.isNotEmpty())
            assertEquals(9L, hits[0])

            val modified = payload.copyOf()
            modified[0] = 'X'.code.toByte()
            dst.writeBytes(modified)
            val diff = SdNativeEngine.binaryDiff(src.absolutePath, dst.absolutePath, 10)
            assertNotNull(diff)
            assertEquals(1L, diff!!.diffCount)

            val entries = SdNativeEngine.fastListDir(work.absolutePath)
            assertNotNull(entries)
            assertTrue(entries!!.any { it.name == "a.bin" } && entries.any { it.name == "b.bin" })

            val stats = SdNativeEngine.countDirStats(work.absolutePath)
            assertNotNull(stats)
            assertTrue(stats!![1] >= 2L)

            assertTrue(SdNativeEngine.deleteRecursive(work))
            assertTrue(!work.exists())
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun test03_sdNativeLarge16MbZeroCopyAndMmapStress() {
        val work = File(ctx().cacheDir, "sdnative_emutest_16mb").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val bigSrc = File(work, "big16.bin")
            val bigDst = File(work, "big16_copy.bin")
            val chunk = ByteArray(1024 * 1024) { 0x41 }
            bigSrc.outputStream().use { out ->
                repeat(15) { out.write(chunk) }
                val marker = "SDNATIVE_16MB_NEEDLE".toByteArray()
                out.write(marker)
                out.write(chunk, 0, chunk.size - marker.size)
            }

            val t0 = System.currentTimeMillis()
            assertTrue(SdNativeEngine.copyFile(bigSrc.absolutePath, bigDst.absolutePath))
            val hits = SdNativeEngine.mmapSearch(bigDst.absolutePath, "SDNATIVE_16MB_NEEDLE".toByteArray(), 4)
            val diff = SdNativeEngine.binaryDiff(bigSrc.absolutePath, bigDst.absolutePath, 4)
            val elapsed = System.currentTimeMillis() - t0

            assertNotNull(hits)
            assertEquals(1, hits!!.size)
            assertEquals(15L * 1024L * 1024L, hits[0])
            assertNotNull(diff)
            assertEquals(0L, diff!!.diffCount)
            assertTrue("16MB ops took too long: ${elapsed}ms", elapsed < 5000L)
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun test04_sdNativeZipListAndFastRepack() {
        val work = File(ctx().cacheDir, "sdnative_emutest_zip").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val srcZip = File(work, "in.zip")
            val dstZip = File(work, "out.zip")
            val repFile = File(work, "rep.txt").apply { writeText("UPDATED_BY_SDNATIVE") }

            ZipOutputStream(srcZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("hello.txt"))
                zos.write("OLD_HELLO".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("keep.txt"))
                zos.write("KEEP_ME".toByteArray())
                zos.closeEntry()
            }

            val listed = SdNativeEngine.listZipEntries(srcZip.absolutePath)
            assertNotNull(listed)
            assertTrue(listed!!.any { it.path == "hello.txt" } && listed.any { it.path == "keep.txt" })

            val repacked = SdNativeEngine.repackZipFast(
                srcZip.absolutePath,
                dstZip.absolutePath,
                mapOf("hello.txt" to repFile),
                emptySet(),
                stripApkV1Sig = false
            )
            assertTrue("repackZipFast failed", repacked)
            assertTrue(dstZip.exists() && dstZip.length() > 0L)

            ZipFile(dstZip).use { zf ->
                val hello = zf.getInputStream(zf.getEntry("hello.txt")).bufferedReader().readText()
                val keep = zf.getInputStream(zf.getEntry("keep.txt")).bufferedReader().readText()
                assertEquals("UPDATED_BY_SDNATIVE", hello)
                assertEquals("KEEP_ME", keep)
            }
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun test05_sdNativeCorruptedZipHandledGracefully() {
        val badZip = File(ctx().cacheDir, "corrupted_test.zip")
        val outZip = File(ctx().cacheDir, "corrupted_out.zip")
        try {
            badZip.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02, 0x03))
            val entries = SdNativeEngine.listZipEntries(badZip.absolutePath)
            assertNull("Corrupted ZIP should return null", entries)
            val repacked = SdNativeEngine.repackZipFast(badZip.absolutePath, outZip.absolutePath, emptyMap(), emptySet())
            assertFalse("Corrupted ZIP repack should return false", repacked)
        } finally {
            badZip.delete()
            outZip.delete()
        }
    }

    @Test
    fun test06_sdNativeDexDecompileFirstAndComplexAutoUpgrade() {
        val apkFile = File(ctx().applicationInfo.sourceDir)
        assertTrue("Installed APK must exist", apkFile.isFile)

        val work = File(ctx().cacheDir, "sdnative_emutest_dex").apply { mkdirs() }
        try {
            val engine = DecompilerEngine()
            val dexList = engine.listDexFiles(apkFile)
            assertTrue("APK must contain classes.dex", dexList.contains("classes.dex"))

            val simpleCode = engine.decompileClassToJava(
                apkFile = apkFile,
                dexEntryName = "classes.dex",
                classFullName = "com.shadiao.manager.SplashActivity",
                workDir = work,
                engine = JavaDecompilerEngine.SDNATIVE
            )
            assertTrue("Simple class Java output is empty", simpleCode.isNotBlank())
            assertTrue("Output should contain SplashActivity", simpleCode.contains("SplashActivity"))

            val complexCode = engine.decompileClassToJava(
                apkFile = apkFile,
                dexEntryName = "classes.dex",
                classFullName = "com.shadiao.manager.decompiler.DecompilerEngine",
                workDir = work,
                engine = JavaDecompilerEngine.SDNATIVE
            )
            assertTrue("Complex class Java output is empty", complexCode.isNotBlank())
            assertTrue("Output should contain DecompilerEngine", complexCode.contains("DecompilerEngine"))
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun test07_sdNativeSoArm64FullInstructionSetRoundTrip() {
        val arm64Insns = listOf(
            "NOP",
            "RET",
            "BRK #0",
            "HLT #1",
            "MOV X0, #0x1234",
            "MOVZ X1, #0x10, LSL #16",
            "MOVN W2, #0",
            "MOVK X3, #0xABCD, LSL #32",
            "MOV X4, X5",
            "ADD X0, X1, #16",
            "SUB W0, W1, W2",
            "CMP X0, #0",
            "B 0x1040",
            "BL 0x1080",
            "B.EQ 0x1020",
            "B.NE 0x1020",
            "B.LT 0x1020",
            "B.GT 0x1020",
            "CBZ W0, 0x1020",
            "CBNZ X1, 0x1020",
            "BR X8",
            "BLR X9",
            "LDR X0, [SP, #16]",
            "STR W1, [X2, #8]"
        )
        val buf = ByteBuffer.allocate(arm64Insns.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        arm64Insns.forEachIndexed { idx, asm ->
            val vaddr = 0x1000L + idx * 4L
            val code = SdNativeEngine.assembleInstruction(true, asm, vaddr)
            assertNotNull("Failed to assemble AArch64: $asm", code)
            buf.putInt(code!!)
        }
        val raw = buf.array()
        val disasm = SdNativeEngine.disassembleText(raw, 0, raw.size, 0x1000L, 183, 100)
        assertNotNull(disasm)
        assertTrue(disasm!!.contains("RET"))
        assertTrue(disasm.contains("BRK"))
        assertTrue(disasm.contains("BLR"))
    }

    @Test
    fun test08_sdNativeSoArm32FullInstructionSetRoundTrip() {
        val arm32Insns = listOf(
            "NOP",
            "RET",
            "BX LR",
            "BKPT #0",
            "MOV R0, #0xFF00",
            "MVN R1, #0",
            "MOV R2, R3",
            "ADD R0, R1, #8",
            "SUB R0, R1, R2",
            "CMP R0, #0",
            "B 0x1040",
            "BL 0x1080",
            "BEQ 0x1020",
            "BNE 0x1020",
            "LDR R0, [R1, #4]",
            "STR R2, [R3, #8]"
        )
        val buf = ByteBuffer.allocate(arm32Insns.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        arm32Insns.forEachIndexed { idx, asm ->
            val vaddr = 0x1000L + idx * 4L
            val code = SdNativeEngine.assembleInstruction(false, asm, vaddr)
            assertNotNull("Failed to assemble ARM32: $asm", code)
            buf.putInt(code!!)
        }
        val raw = buf.array()
        val disasm = SdNativeEngine.disassembleText(raw, 0, raw.size, 0x1000L, 40, 100)
        assertNotNull(disasm)
        assertTrue(disasm!!.contains("BX LR") || disasm.contains("RET"))
        assertTrue(disasm.contains("MOV"))
    }

    @Test
    fun test09_sdNativeMountsAndMultipleChmodModes() {
        val mounts = RootShellHelper.getKeyMounts()
        assertTrue("Mounts should not be empty", mounts.isNotEmpty())
        assertTrue("Mounts should include / or /data", mounts.any { it.mountPoint == "/" || it.mountPoint == "/data" })

        val testFile = File(ctx().cacheDir, "sdnative_perm_test.sh")
        testFile.writeText("#!/system/bin/sh\necho ok\n")
        try {
            for (mode in listOf("0755", "0644", "0600")) {
                val (ok, _) = RootShellHelper.applyFilePermissions(testFile.absolutePath, mode, null, null, false)
                assertTrue("applyFilePermissions($mode) failed", ok)
                val stat = SdNativeEngine.statPermissions(testFile.absolutePath)
                assertNotNull(stat)
                assertEquals(mode, stat!!.modeOctal)
            }
        } finally {
            testFile.delete()
        }
    }

    @Test
    fun test10_splashFastLaunchAndUserGuideActivity() {
        val t0 = System.currentTimeMillis()
        ActivityScenario.launch<SplashActivity>(Intent(ctx(), SplashActivity::class.java)).use {
            Thread.sleep(350L)
        }
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("Splash launch took too long: ${elapsed}ms", elapsed < 12000L)

        ActivityScenario.launch<UserGuideActivity>(Intent(ctx(), UserGuideActivity::class.java)).use { scenario ->
            scenario.onActivity { act ->
                assertFalse(act.isFinishing)
            }
        }
    }
}
