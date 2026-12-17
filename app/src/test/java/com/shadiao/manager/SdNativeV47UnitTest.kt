package com.shadiao.manager

import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SdNativeV47UnitTest {

    @Test
    fun decompilerEngine_hasSdNativeFirstAndAllFourBackups() {
        val values = JavaDecompilerEngine.entries
        assertEquals(5, values.size)
        assertEquals(JavaDecompilerEngine.SDNATIVE, values[0])
        assertTrue(values.contains(JavaDecompilerEngine.JADX))
        assertTrue(values.contains(JavaDecompilerEngine.CFR))
        assertTrue(values.contains(JavaDecompilerEngine.VINEFLOWER))
        assertTrue(values.contains(JavaDecompilerEngine.PROCYON))
    }

    @Test
    fun smartSwitch_keepsCleanClassOnSdNative() {
        val engine = DecompilerEngine()
        val cleanCode = """
            package com.example;
            public class CleanHelper {
                public int add(int a, int b) {
                    return a + b;
                }
            }
        """.trimIndent()
        assertNull(engine.detectComplexOrObfuscatedReason(cleanCode, "com.example.CleanHelper"))
    }

    @Test
    fun smartSwitch_triggersUpgradeOnComplexOpcodes() {
        val engine = DecompilerEngine()
        val complexCode = """
            public void heavyMethod() {
                // op: 0x2b
                // op: 0x2c
                // op: 0x2d
                // op: 0x2e
                // op: 0x2f
            }
        """.trimIndent()
        val reason = engine.detectComplexOrObfuscatedReason(complexCode, "com.example.Heavy")
        assertNotNull(reason)
        assertTrue(reason!!.contains("复杂字节码"))
    }

    @Test
    fun smartSwitch_triggersUpgradeOnShortObfuscatedClassName() {
        val engine = DecompilerEngine()
        val largeBody = (1..70).joinToString("\n") { "    int f$it = $it;" }
        val reason = engine.detectComplexOrObfuscatedReason(largeBody, "a.b.c")
        assertNotNull(reason)
        assertTrue(reason!!.contains("短类名混淆"))
    }

    @Test
    fun elfAssembler_encodesCoreArm64Instructions() {
        assertEquals(0xD503201F.toInt(), ElfParser.assembleInstruction(true, "NOP", 0x1000L))
        assertEquals(0xD65F03C0.toInt(), ElfParser.assembleInstruction(true, "RET", 0x1000L))
        assertEquals(0x52800020, ElfParser.assembleInstruction(true, "MOV W0, #1", 0x1000L))
        assertEquals(0xD2800020.toInt(), ElfParser.assembleInstruction(true, "MOVZ X0, #1", 0x1000L))
        assertNotNull(ElfParser.assembleInstruction(true, "B 0x1020", 0x1000L))
        assertNotNull(ElfParser.assembleInstruction(true, "BL 0x1020", 0x1000L))
        assertNotNull(ElfParser.assembleInstruction(true, ".word 0xD503201F", 0x1000L))
    }

    @Test
    fun elfAssembler_encodesCoreArm32Instructions() {
        assertEquals(0xE320F000.toInt(), ElfParser.assembleInstruction(false, "NOP", 0x1000L))
        assertEquals(0xE12FFF1E.toInt(), ElfParser.assembleInstruction(false, "BX LR", 0x1000L))
        assertEquals(0xE12FFF1E.toInt(), ElfParser.assembleInstruction(false, "RET", 0x1000L))
        assertEquals(0xE3A00001.toInt(), ElfParser.assembleInstruction(false, "MOV R0, #1", 0x1000L))
        assertNotNull(ElfParser.assembleInstruction(false, "B 0x1020", 0x1000L))
        assertNotNull(ElfParser.assembleInstruction(false, "BL 0x1020", 0x1000L))
    }

    @Test
    fun elfAssembler_rejectsInvalidInstructionsGracefully() {
        assertNull(ElfParser.assembleInstruction(true, "", 0x1000L))
        assertNull(ElfParser.assembleInstruction(true, "INVALID_OP X0, X1", 0x1000L))
        assertNull(ElfParser.assembleInstruction(true, "B 0x1001", 0x1000L))
        assertNull(ElfParser.assembleInstruction(false, "MOV R99, #1", 0x1000L))
    }

    @Test
    fun rootPermission_rejectsInvalidOctalMode() {
        val (ok, msg) = RootShellHelper.applyFilePermissions("/tmp/nonexistent_sd_perm_test", "invalid", null, null, false)
        assertFalse(ok)
        assertTrue(msg.isNotBlank())
    }

    @Test
    fun dexAntiObfuscator_fieldAndMethodRenamePreservesTimSortContract() {
        val f1 = com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference("La/b;", "deobfF0001", "I")
        val f2 = com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference("La/b;", "deobfF0002", "Ljava/lang/String;")
        val f3 = com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference("La/b;", "deobfF0003", "Z")
        val sorted = listOf(f3, f1, f2).sorted()
        assertEquals(listOf(f1, f2, f3), sorted)
        assertTrue(f1 < f2 && f2 < f3 && f1 < f3)
    }

    @Test
    fun dexAntiObfuscator_realMultiDexEndToEndRewritesAllDexFilesWithoutCrash() {
        val apk = listOf(
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        ).firstOrNull { it.isFile } ?: File("app/build/outputs/apk/debug/app-debug.apk")
        assertTrue("app-debug.apk must exist for real multi-DEX deobf test", apk.isFile)

        val work = java.nio.file.Files.createTempDirectory("deobf_e2e_").toFile()
        try {
            val mapOut = File(work, "mapping.txt")
            val res = com.shadiao.manager.decompiler.DexAntiObfuscator().deobfuscate(
                apkFile = apk,
                workDir = File(work, "out_dex"),
                restoreMode = true,
                mappingOutFile = mapOut
            )
            assertTrue("Should produce patched dex files", res.patchedDexFiles.isNotEmpty())
            assertTrue("Should rename at least 1 obfuscated symbol", (res.renamedClasses + res.renamedMethods + res.renamedFields) > 0)
            res.patchedDexFiles.values.forEach { f ->
                assertTrue("Patched dex must exist and be non-empty: ${f.name}", f.isFile && f.length() > 0L)
            }
        } finally {
            work.deleteRecursively()
        }
    }
}
