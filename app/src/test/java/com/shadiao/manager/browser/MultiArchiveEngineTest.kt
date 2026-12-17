package com.shadiao.manager.browser

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MultiArchiveEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun createSampleTree(): File {
        val dir = tmp.newFolder("sample_src")
        File(dir, "hello.txt").writeText("Hello 7z/XZ/BZ2/Zstd!\n第二行中文内容", Charsets.UTF_8)
        val sub = File(dir, "sub").apply { mkdirs() }
        val rnd = ByteArray(16384); java.util.Random(42L).nextBytes(rnd); File(sub, "data.bin").writeBytes(rnd)
        return dir
    }

    @Test
    fun testAllArchiveFormatsRoundTrip() {
        val srcDir = createSampleTree()
        val outDir = tmp.newFolder("archives")

        for (fmt in ArchiveFormat.entries) {
            val archive = File(outDir, "pack_${fmt.name.lowercase()}.${fmt.ext}")
            val produced = MultiArchiveEngine.compress(listOf(srcDir), archive, fmt)
            assertEquals("Expected single archive for $fmt", 1, produced.size)
            assertTrue("Archive missing for $fmt", archive.exists() && archive.length() > 0)

            val entries = MultiArchiveEngine.listEntries(archive)
            assertTrue("Entries empty for $fmt", entries.any { it.path.endsWith("hello.txt") })
            assertTrue("Sub entry missing for $fmt", entries.any { it.path.endsWith("sub/data.bin") })

            val dirListing = MultiArchiveEngine.listDirectory(archive, "sample_src")
            assertTrue("listDirectory missing hello.txt for $fmt", dirListing.any { it.name == "hello.txt" })
            assertTrue("listDirectory missing sub dir for $fmt", dirListing.any { it.name == "sub" && it.isDirectory })

            val readBack = MultiArchiveEngine.readEntryBytes(archive, "sample_src/hello.txt").toString(Charsets.UTF_8)
            assertEquals("Hello 7z/XZ/BZ2/Zstd!\n第二行中文内容", readBack)

            val extractDest = File(outDir, "extract_${fmt.name.lowercase()}")
            val extractedCount = MultiArchiveEngine.extractAll(archive, extractDest)
            assertEquals(2, extractedCount)
            assertArrayEquals(
                File(srcDir, "sub/data.bin").readBytes(),
                File(extractDest, "sample_src/sub/data.bin").readBytes()
            )
            println("PASS format=${fmt.ext}, size=${archive.length()}")
        }
    }

    @Test
    fun testSplitVolumeCompressAndMergeExtract() {
        val srcDir = createSampleTree()
        val outDir = tmp.newFolder("split_out")
        val targetArchive = File(outDir, "bundle.7z")
        val parts = MultiArchiveEngine.compress(listOf(srcDir), targetArchive, ArchiveFormat.SEVEN_Z, splitSizeBytes = 1024L)
        assertTrue("Expected multiple split parts, got ${parts.size}", parts.size >= 2)
        assertTrue(parts.first().name.endsWith(".001"))

        val extractDir = tmp.newFolder("split_extract")
        val count = MultiArchiveEngine.extractAll(parts.first(), extractDir)
        assertEquals(2, count)
        val restored = File(extractDir, "bundle/sample_src/hello.txt")
        assertTrue(restored.exists())
        assertEquals("Hello 7z/XZ/BZ2/Zstd!\n第二行中文内容", restored.readText(Charsets.UTF_8))
    }
}
