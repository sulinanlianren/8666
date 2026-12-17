package com.shadiao.manager

import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.editor.SmaliNavigator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Batch2FeaturesTest {

    @Test
    fun testSmaliNavigatorOutlineJumpAndUsages() {
        val smali = """
            .class public Lcom/example/Demo;
            .super Ljava/lang/Object;

            .field private count:I

            .method public hello(I)V
                .locals 1
                if-eqz p1, :cond_0
                invoke-direct {p0}, Lcom/example/Demo;->helper()V
                :cond_0
                iput p1, p0, Lcom/example/Demo;->count:I
                return-void
            .end method

            .method private helper()V
                .locals 0
                return-void
            .end method
        """.trimIndent()

        val outline = SmaliNavigator.parseOutline(smali)
        assertEquals(4, outline.size)
        assertEquals(SmaliNavigator.SymbolKind.CLASS, outline[0].kind)
        assertEquals(SmaliNavigator.SymbolKind.FIELD, outline[1].kind)
        assertEquals(SmaliNavigator.SymbolKind.METHOD, outline[2].kind)
        assertEquals("helper()V", outline[3].name)

        assertEquals("Lcom/example/Demo;", SmaliNavigator.currentClassDescriptor(smali))

        val labelLine = smali.lines().first { it.contains("if-eqz") }
        val labelRef = SmaliNavigator.extractReferenceAtLine(labelLine)
        assertNotNull(labelRef)
        assertEquals(SmaliNavigator.ReferenceKind.LABEL, labelRef!!.kind)
        assertEquals(10, SmaliNavigator.findLocalDefinitionLine(smali, labelRef))

        val methodCallLine = smali.lines().first { it.contains("invoke-direct") }
        val methodRef = SmaliNavigator.extractReferenceAtLine(methodCallLine)
        assertNotNull(methodRef)
        assertEquals(SmaliNavigator.ReferenceKind.METHOD, methodRef!!.kind)
        assertEquals(15, SmaliNavigator.findLocalDefinitionLine(smali, methodRef))

        val usages = SmaliNavigator.findUsagesInText(smali, "count:I")
        assertEquals(2, usages.size)
    }

    @Test
    fun testElfParserBasicElf64AArch64() {
        // Build a minimal valid ELF64 little-endian AArch64 binary with 2 sections: NULL and .text
        val shstrtab = "\u0000.text\u0000.shstrtab\u0000".toByteArray(Charsets.US_ASCII)
        val textBytes = byteArrayOf(
            0x20, 0x00, 0x80.toByte(), 0xD2.toByte(), // mov x0, #1
            0xC0.toByte(), 0x03, 0x5F, 0xD6.toByte()  // ret
        )
        val ehdrSize = 64
        val textOffset = ehdrSize
        val shstrOffset = textOffset + textBytes.size
        val shdrOffset = shstrOffset + shstrtab.size
        val shdrSize = 64
        val totalSize = shdrOffset + shdrSize * 3

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // e_ident
        buf.put(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0))
        buf.put(ByteArray(8))
        buf.putShort(3) // ET_DYN
        buf.putShort(183) // EM_AARCH64
        buf.putInt(1)
        buf.putLong(0) // e_entry
        buf.putLong(0) // e_phoff
        buf.putLong(shdrOffset.toLong()) // e_shoff
        buf.putInt(0)
        buf.putShort(ehdrSize.toShort())
        buf.putShort(56)
        buf.putShort(0)
        buf.putShort(shdrSize.toShort())
        buf.putShort(3) // e_shnum
        buf.putShort(2) // e_shstrndx

        buf.position(textOffset)
        buf.put(textBytes)
        buf.position(shstrOffset)
        buf.put(shstrtab)

        // Section 0: NULL
        buf.position(shdrOffset)
        buf.put(ByteArray(shdrSize))
        // Section 1: .text
        buf.putInt(1) // sh_name = ".text"
        buf.putInt(1) // SHT_PROGBITS
        buf.putLong(6) // SHF_ALLOC | SHF_EXECINSTR
        buf.putLong(0x1000)
        buf.putLong(textOffset.toLong())
        buf.putLong(textBytes.size.toLong())
        buf.putInt(0); buf.putInt(0); buf.putLong(4); buf.putLong(0)
        // Section 2: .shstrtab
        buf.putInt(7) // sh_name = ".shstrtab"
        buf.putInt(3) // SHT_STRTAB
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(shstrOffset.toLong())
        buf.putLong(shstrtab.size.toLong())
        buf.putInt(0); buf.putInt(0); buf.putLong(1); buf.putLong(0)

        val info = ElfParser.parseBytes("test.so", buf.array())
        assertTrue(info.header.is64Bit)
        assertTrue(info.header.machine.contains("AArch64"))
        assertEquals(3, info.sections.size)
        assertTrue(info.textDisassembly.contains("RET"))
    }

    @Test
    fun testDexJarRoundTripAndAllFourDecompilerEngines() {
        val workDir = Files.createTempDirectory("batch2_test").toFile()
        try {
            val srcDir = File(workDir, "src/com/example").apply { mkdirs() }
            val javaFile = File(srcDir, "HelloBatch2.java")
            javaFile.writeText(
                """
                package com.example;
                public class HelloBatch2 {
                    public int addNumbers(int a, int b) {
                        return a + b + 42;
                    }
                }
                """.trimIndent()
            )

            val classesDir = File(workDir, "classes").apply { mkdirs() }
            val javacProc = ProcessBuilder("javac", "-d", classesDir.absolutePath, javaFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val rc = javacProc.waitFor()
            assertEquals(0, rc)

            val classFile = File(classesDir, "com/example/HelloBatch2.class")
            assertTrue(classFile.isFile)

            // Package into JAR
            val inputJar = File(workDir, "input.jar")
            ZipOutputStream(inputJar.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("com/example/HelloBatch2.class"))
                classFile.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }

            // Test JAR -> DEX (#5)
            val outDex = File(workDir, "classes.dex")
            val toDexRes = DexJarConverter.jarOrClassToDex(inputJar, outDex)
            assertTrue(outDex.isFile && outDex.length() > 0)
            assertEquals(1, toDexRes.entryCount)

            // Test DEX -> JAR (#5)
            val roundTripJar = File(workDir, "roundtrip.jar")
            val toJarRes = DexJarConverter.dexToJar(outDex, roundTripJar)
            assertTrue(roundTripJar.isFile && roundTripJar.length() > 0)
            assertEquals(1, toJarRes.entryCount)

            // Wrap DEX in a mock APK to test all 4 engines (#4)
            val mockApk = File(workDir, "mock.apk")
            ZipOutputStream(mockApk.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                outDex.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }

            val engine = DecompilerEngine()
            for (eng in JavaDecompilerEngine.values()) {
                val code = engine.decompileClassToJava(
                    apkFile = mockApk,
                    dexEntryName = "classes.dex",
                    classFullName = "com.example.HelloBatch2",
                    workDir = workDir,
                    engine = eng
                )
                assertTrue("Engine ${eng.label} output missing class name", code.contains("HelloBatch2"))
                assertTrue("Engine ${eng.label} output missing constant 42", code.contains("42"))
            }

            // Also test direct .class file decompilation
            val cfrCode = engine.decompileClassFileToJava(classFile, workDir, JavaDecompilerEngine.CFR)
            assertTrue(cfrCode.contains("HelloBatch2"))
        } finally {
            workDir.deleteRecursively()
        }
    }
}
