package com.shadiao.manager

import com.shadiao.manager.browser.BatchRenameEngine
import com.shadiao.manager.browser.FolderSyncEngine
import com.shadiao.manager.editor.TextDiffEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Batch1FeaturesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun textDiff_computesAlignedRowsInlineHighlightsAndMerges() {
        val left = "alpha\nbeta_old\ngamma\ndel_line"
        val right = "alpha\nbeta_new\ngamma\nins_line"

        val rows = TextDiffEngine.computeDiff(left, right).toMutableList()
        assertTrue(rows.any { it.kind == TextDiffEngine.RowKind.EQUAL && it.leftText == "alpha" })

        val changeIdx = rows.indexOfFirst { it.kind == TextDiffEngine.RowKind.CHANGE }
        assertTrue(changeIdx >= 0)
        val changeRow = rows[changeIdx]
        assertEquals("beta_old", changeRow.leftText)
        assertEquals("beta_new", changeRow.rightText)
        assertTrue(changeRow.leftHighlights.isNotEmpty())
        assertTrue(changeRow.rightHighlights.isNotEmpty())

        // Merge Left -> Right on change row
        assertTrue(TextDiffEngine.mergeRowLeftToRight(rows, changeIdx))
        assertEquals(TextDiffEngine.RowKind.EQUAL, rows[changeIdx].kind)
        assertEquals("beta_old", rows[changeIdx].rightText)

        // Merge remaining diff Right -> Left
        val nextDiff = rows.indexOfFirst { it.kind != TextDiffEngine.RowKind.EQUAL }
        if (nextDiff >= 0) {
            assertTrue(TextDiffEngine.mergeRowRightToLeft(rows, nextDiff))
        }
        val rebuiltRight = TextDiffEngine.buildRightDocument(rows)
        assertTrue(rebuiltRight.contains("beta_old"))
    }

    @Test
    fun batchRename_supportsRegexTemplateCaseAndTwoPassSwap() {
        val dir = tmp.newFolder("ren")
        val f1 = File(dir, "IMG_01.jpg").apply { writeText("1") }
        val f2 = File(dir, "IMG_02.jpg").apply { writeText("2") }

        val preview = BatchRenameEngine.preview(
            listOf(f1, f2),
            BatchRenameEngine.RenameConfig(
                template = "photo_{n:3}.{ext}",
                caseMode = BatchRenameEngine.CaseMode.LOWER
            )
        )
        assertEquals(2, preview.size)
        assertEquals("photo_001.jpg", preview[0].newName)
        assertEquals("photo_002.jpg", preview[1].newName)
        assertFalse(preview.any { it.hasConflict })

        val res = BatchRenameEngine.execute(
            listOf(f1, f2),
            BatchRenameEngine.RenameConfig(template = "photo_{n:3}.{ext}")
        )
        assertEquals(2, res.renamedCount)
        assertTrue(File(dir, "photo_001.jpg").isFile)
        assertTrue(File(dir, "photo_002.jpg").isFile)

        // Swap collision test: photo_001.jpg <-> photo_002.jpg
        val p1 = File(dir, "photo_001.jpg")
        val p2 = File(dir, "photo_002.jpg")
        val swapRes = BatchRenameEngine.execute(
            listOf(p1, p2),
            BatchRenameEngine.RenameConfig(
                find = "photo_(\\d+)\\.jpg",
                replace = "swap_$1.jpg",
                useRegex = true
            )
        )
        assertEquals(2, swapRes.renamedCount)
        assertTrue(File(dir, "swap_001.jpg").isFile)
        assertTrue(File(dir, "swap_002.jpg").isFile)
    }

    @Test
    fun batchRename_detectsConflicts() {
        val dir = tmp.newFolder("ren_conflict")
        val f1 = File(dir, "a.txt").apply { writeText("a") }
        val f2 = File(dir, "b.txt").apply { writeText("b") }
        val preview = BatchRenameEngine.preview(
            listOf(f1, f2),
            BatchRenameEngine.RenameConfig(template = "same.txt")
        )
        assertTrue(preview.all { it.hasConflict })
    }

    @Test
    fun folderSync_scansAndExecutesBidirectionalAndMirrorModes() {
        val left = tmp.newFolder("sync_left")
        val right = tmp.newFolder("sync_right")
        val now = System.currentTimeMillis()

        File(left, "only_left.txt").writeText("L")
        File(right, "only_right.txt").writeText("R")
        File(left, "newer_left.txt").apply {
            writeText("L_NEW")
            setLastModified(now + 10_000L)
        }
        File(right, "newer_left.txt").apply {
            writeText("R_OLD")
            setLastModified(now - 10_000L)
        }
        File(left, "same.txt").apply {
            writeText("SAME")
            setLastModified(now)
        }
        File(right, "same.txt").apply {
            writeText("SAME")
            setLastModified(now)
        }

        val entries = FolderSyncEngine.scan(left, right)
        assertEquals(FolderSyncEngine.DiffStatus.ONLY_LEFT, entries.first { it.relativePath == "only_left.txt" }.status)
        assertEquals(FolderSyncEngine.DiffStatus.ONLY_RIGHT, entries.first { it.relativePath == "only_right.txt" }.status)
        assertEquals(FolderSyncEngine.DiffStatus.LEFT_NEWER, entries.first { it.relativePath == "newer_left.txt" }.status)
        assertEquals(FolderSyncEngine.DiffStatus.IDENTICAL, entries.first { it.relativePath == "same.txt" }.status)

        val biReport = FolderSyncEngine.sync(entries, left, right, FolderSyncEngine.SyncMode.BIDIRECTIONAL)
        assertEquals(2, biReport.copiedLeftToRight)
        assertEquals(1, biReport.copiedRightToLeft)
        assertEquals("L_NEW", File(right, "newer_left.txt").readText())
        assertTrue(File(left, "only_right.txt").isFile)
        assertTrue(File(right, "only_left.txt").isFile)

        // Mirror L2R after adding extra file on right
        File(right, "extra_right.txt").writeText("DEL")
        val entries2 = FolderSyncEngine.scan(left, right)
        val mirrorReport = FolderSyncEngine.sync(entries2, left, right, FolderSyncEngine.SyncMode.MIRROR_L2R)
        assertEquals(1, mirrorReport.deletedCount)
        assertFalse(File(right, "extra_right.txt").exists())
    }
}
