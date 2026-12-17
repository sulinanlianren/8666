package com.shadiao.manager

import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.EntryType
import com.shadiao.manager.browser.RecycleBinManager
import com.shadiao.manager.settings.SortBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DualPaneQaTest {

    private fun locateDebugApk(): File? {
        val candidates = listOf(
            File("app/build/outputs/apk/debug/app-debug.apk"),
            File("build/outputs/apk/debug/app-debug.apk")
        )
        return candidates.firstOrNull { it.exists() }
    }

    @Test
    fun `listLocalDirectory sorts folders first and includes parent link`() {
        val root = Files.createTempDirectory("dualpane_test").toFile()
        try {
            File(root, "z_file.txt").writeText("hello")
            File(root, "demo.apk").writeText("apk")
            File(root, "b_dir").mkdirs()
            File(root, "a_dir").mkdirs()

            val fs = DualPaneFsManager()
            val listing = fs.listLocalDirectory(root)

            assertEquals(2, listing.folderCount)
            assertEquals(2, listing.fileCount)
            assertEquals("..", listing.items[0].name)
            assertTrue(listing.items[0].isParentLink)
            assertEquals("a_dir", listing.items[1].name)
            assertEquals("b_dir", listing.items[2].name)
            assertEquals("demo.apk", listing.items[3].name)
            assertTrue(listing.items[3].isApkFile)
            assertEquals("z_file.txt", listing.items[4].name)
            assertFalse(listing.items[4].isApkFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `listLocalDirectory respects showHidden filterQuery and sortBy`() {
        val root = Files.createTempDirectory("dualpane_opts").toFile()
        try {
            File(root, ".secret").writeText("hidden")
            File(root, "alpha.txt").writeText("1234567890")
            File(root, "beta.txt").writeText("12")

            val fs = DualPaneFsManager()

            val noHidden = fs.listLocalDirectory(root, showHidden = false)
            assertFalse(noHidden.items.any { it.name == ".secret" })
            assertEquals(2, noHidden.fileCount)

            val filtered = fs.listLocalDirectory(root, showHidden = true, filterQuery = "alp")
            assertEquals(1, filtered.fileCount)
            assertEquals("alpha.txt", filtered.items[1].name)

            val bySizeDesc = fs.listLocalDirectory(
                root,
                showHidden = false,
                sortBy = SortBy.SIZE,
                ascending = false
            )
            assertEquals("alpha.txt", bySizeDesc.items[1].name)
            assertEquals("beta.txt", bySizeDesc.items[2].name)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `searchFiles supports wildcards and subdirectory recursion`() {
        val root = Files.createTempDirectory("dualpane_search").toFile()
        try {
            File(root, "top.apk").writeText("a")
            val sub = File(root, "sub").apply { mkdirs() }
            File(sub, "nested_app.apk").writeText("b")
            File(sub, "note.txt").writeText("c")

            val fs = DualPaneFsManager()

            val shallow = fs.searchFiles(root, "*.apk", includeSubdirs = false)
            assertEquals(1, shallow.size)
            assertEquals("top.apk", shallow[0].name)

            val deep = fs.searchFiles(root, "*.apk", includeSubdirs = true)
            assertEquals(2, deep.size)
            assertTrue(deep.any { it.name == "nested_app.apk" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `copyFileToDir copies atomically to target directory`() {
        val tmp = Files.createTempDirectory("dualpane_copy").toFile()
        try {
            val srcDir = File(tmp, "src").apply { mkdirs() }
            val dstDir = File(tmp, "dst").apply { mkdirs() }
            val src = File(srcDir, "payload.txt").apply { writeText("shadiao-v3.2") }

            val fs = DualPaneFsManager()
            val copied = fs.copyFileToDir(src, dstDir)

            assertTrue(copied.exists())
            assertEquals(dstDir.absolutePath, copied.parentFile?.absolutePath)
            assertEquals("shadiao-v3.2", copied.readText())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `formatSize and formatTimestamp produce compact MT-style strings`() {
        val fs = DualPaneFsManager()
        assertEquals("512B", fs.formatSize(512))
        assertEquals("2.0K", fs.formatSize(2048))
        assertEquals("1.50M", fs.formatSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("", fs.formatTimestamp(0L))
        assertTrue(fs.formatTimestamp(1_700_000_000_000L).matches(Regex("\\d{2}-\\d{2}-\\d{2} \\d{2}:\\d{2}")))
    }

    @Test
    fun `listInsideApk lists root entries and res subdirectory`() {
        val apk = locateDebugApk() ?: return
        val fs = DualPaneFsManager()

        val rootListing = fs.listInsideApk(apk, "")
        assertTrue(rootListing.items.isNotEmpty())
        assertEquals("..", rootListing.items[0].name)
        assertTrue(rootListing.items.any { it.name == "AndroidManifest.xml" && it.apkEntryType == EntryType.XML })
        assertTrue(rootListing.items.any { it.name == "classes.dex" && it.apkEntryType == EntryType.DEX })
        assertTrue(rootListing.items.any { it.name == "res" && it.isDirectory })

        val resListing = fs.listInsideApk(apk, "res")
        assertTrue(resListing.items.isNotEmpty())
        assertEquals("..", resListing.items[0].name)
        assertEquals("", resListing.items[0].path)
    }

    @Test
    fun `recycle bin moves restores and permanently deletes files`() {
        val root = Files.createTempDirectory("recycle_test").toFile()
        try {
            val filesDir = File(root, "app_files").apply { mkdirs() }
            val workDir = File(root, "work").apply { mkdirs() }
            val target = File(workDir, "sample.txt").apply { writeText("keep-me") }

            val mgr = RecycleBinManager(filesDir)
            val entry = mgr.moveToRecycleBin(target)
            assertFalse(target.exists())
            assertEquals(1, mgr.listEntries().size)

            val restored = mgr.restore(entry)
            assertTrue(restored.exists())
            assertEquals("keep-me", restored.readText())
            assertEquals(0, mgr.listEntries().size)

            val entry2 = mgr.moveToRecycleBin(restored)
            assertEquals(1, mgr.listEntries().size)
            mgr.deletePermanently(entry2)
            assertEquals(0, mgr.listEntries().size)
        } finally {
            root.deleteRecursively()
        }
    }

}
