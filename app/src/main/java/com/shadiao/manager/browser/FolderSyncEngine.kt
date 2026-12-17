package com.shadiao.manager.browser

import java.io.File

/**
 * Folder diff & incremental/mirror sync engine (#17):
 * Compares left and right directories and executes bidirectional,
 * incremental, or mirror synchronization.
 */
object FolderSyncEngine {

    enum class DiffStatus(val label: String) {
        ONLY_LEFT("仅左侧存在"),
        ONLY_RIGHT("仅右侧存在"),
        LEFT_NEWER("左侧较新"),
        RIGHT_NEWER("右侧较新"),
        SIZE_DIFF("大小不同"),
        IDENTICAL("完全一致")
    }

    enum class SyncMode(val label: String) {
        BIDIRECTIONAL("双向增量同步（保留两边最新）"),
        INCREMENTAL_L2R("左 → 右 增量同步（仅补新/更新）"),
        MIRROR_L2R("左 → 右 镜像同步（删除右侧多余）"),
        MIRROR_R2L("右 → 左 镜像同步（删除左侧多余）")
    }

    data class SyncEntry(
        val relativePath: String,
        val leftFile: File?,
        val rightFile: File?,
        val status: DiffStatus
    )

    data class SyncReport(
        val copiedLeftToRight: Int,
        val copiedRightToLeft: Int,
        val deletedCount: Int,
        val skippedCount: Int
    )

    fun scan(leftDir: File, rightDir: File, includeHidden: Boolean = false): List<SyncEntry> {
        require(leftDir.isDirectory && rightDir.isDirectory) { "左右两侧都必须是本地文件夹" }

        fun collectMap(root: File): Map<String, File> {
            val map = linkedMapOf<String, File>()
            root.walkTopDown().forEach { f ->
                if (f == root || f.isDirectory) return@forEach
                val rel = f.relativeTo(root).invariantSeparatorsPath
                if (!includeHidden && rel.split('/').any { it.startsWith(".") }) return@forEach
                map[rel] = f
            }
            return map
        }

        val leftMap = collectMap(leftDir)
        val rightMap = collectMap(rightDir)
        val allPaths = (leftMap.keys + rightMap.keys).sorted()
        val toleranceMs = 2000L

        return allPaths.map { rel ->
            val lf = leftMap[rel]
            val rf = rightMap[rel]
            val status = when {
                lf != null && rf == null -> DiffStatus.ONLY_LEFT
                lf == null && rf != null -> DiffStatus.ONLY_RIGHT
                lf != null && rf != null -> {
                    val dt = lf.lastModified() - rf.lastModified()
                    when {
                        dt > toleranceMs -> DiffStatus.LEFT_NEWER
                        dt < -toleranceMs -> DiffStatus.RIGHT_NEWER
                        lf.length() != rf.length() -> DiffStatus.SIZE_DIFF
                        else -> DiffStatus.IDENTICAL
                    }
                }
                else -> DiffStatus.IDENTICAL
            }
            SyncEntry(rel, lf, rf, status)
        }
    }

    fun sync(entries: List<SyncEntry>, leftDir: File, rightDir: File, mode: SyncMode): SyncReport {
        var l2r = 0
        var r2l = 0
        var deleted = 0
        var skipped = 0

        for (e in entries) {
            when (mode) {
                SyncMode.BIDIRECTIONAL -> {
                    when (e.status) {
                        DiffStatus.ONLY_LEFT, DiffStatus.LEFT_NEWER, DiffStatus.SIZE_DIFF -> {
                            copyPreservingTime(e.leftFile!!, File(rightDir, e.relativePath))
                            l2r++
                        }
                        DiffStatus.ONLY_RIGHT, DiffStatus.RIGHT_NEWER -> {
                            copyPreservingTime(e.rightFile!!, File(leftDir, e.relativePath))
                            r2l++
                        }
                        DiffStatus.IDENTICAL -> skipped++
                    }
                }
                SyncMode.INCREMENTAL_L2R -> {
                    when (e.status) {
                        DiffStatus.ONLY_LEFT, DiffStatus.LEFT_NEWER, DiffStatus.SIZE_DIFF -> {
                            copyPreservingTime(e.leftFile!!, File(rightDir, e.relativePath))
                            l2r++
                        }
                        else -> skipped++
                    }
                }
                SyncMode.MIRROR_L2R -> {
                    when (e.status) {
                        DiffStatus.ONLY_LEFT, DiffStatus.LEFT_NEWER, DiffStatus.RIGHT_NEWER, DiffStatus.SIZE_DIFF -> {
                            copyPreservingTime(e.leftFile!!, File(rightDir, e.relativePath))
                            l2r++
                        }
                        DiffStatus.ONLY_RIGHT -> {
                            if (e.rightFile?.delete() == true) deleted++ else skipped++
                        }
                        DiffStatus.IDENTICAL -> skipped++
                    }
                }
                SyncMode.MIRROR_R2L -> {
                    when (e.status) {
                        DiffStatus.ONLY_RIGHT, DiffStatus.RIGHT_NEWER, DiffStatus.LEFT_NEWER, DiffStatus.SIZE_DIFF -> {
                            copyPreservingTime(e.rightFile!!, File(leftDir, e.relativePath))
                            r2l++
                        }
                        DiffStatus.ONLY_LEFT -> {
                            if (e.leftFile?.delete() == true) deleted++ else skipped++
                        }
                        DiffStatus.IDENTICAL -> skipped++
                    }
                }
            }
        }
        return SyncReport(l2r, r2l, deleted, skipped)
    }

    private fun copyPreservingTime(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        src.inputStream().buffered().use { inp ->
            dst.outputStream().buffered().use { out -> inp.copyTo(out) }
        }
        dst.setLastModified(src.lastModified())
    }
}
