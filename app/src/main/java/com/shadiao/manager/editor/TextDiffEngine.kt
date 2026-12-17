package com.shadiao.manager.editor

import com.github.difflib.DiffUtils
import com.github.difflib.patch.DeltaType
import java.io.File

/**
 * Text Diff engine (#14) with line-level alignment, inline character-level diff ranges,
 * and one-click left<->right chunk merging.
 */
object TextDiffEngine {

    enum class RowKind { EQUAL, INSERT, DELETE, CHANGE }

    data class CharSpan(val start: Int, val end: Int)

    data class AlignedDiffRow(
        val leftLineNo: Int?,
        val rightLineNo: Int?,
        val leftText: String,
        val rightText: String,
        val kind: RowKind,
        val leftHighlights: List<CharSpan> = emptyList(),
        val rightHighlights: List<CharSpan> = emptyList()
    )

    fun computeDiff(leftText: String, rightText: String): List<AlignedDiffRow> {
        val leftLines = if (leftText.isEmpty()) emptyList() else leftText.lines()
        val rightLines = if (rightText.isEmpty()) emptyList() else rightText.lines()
        val patch = DiffUtils.diff(leftLines, rightLines)

        val rows = mutableListOf<AlignedDiffRow>()
        var li = 0
        var ri = 0

        for (delta in patch.deltas) {
            val srcPos = delta.source.position
            val tgtPos = delta.target.position

            while (li < srcPos && ri < tgtPos) {
                rows.add(
                    AlignedDiffRow(
                        leftLineNo = li + 1,
                        rightLineNo = ri + 1,
                        leftText = leftLines[li],
                        rightText = rightLines[ri],
                        kind = RowKind.EQUAL
                    )
                )
                li++
                ri++
            }

            val srcLines = delta.source.lines
            val tgtLines = delta.target.lines
            when (delta.type) {
                DeltaType.INSERT -> {
                    for (t in tgtLines) {
                        rows.add(
                            AlignedDiffRow(
                                leftLineNo = null,
                                rightLineNo = ri + 1,
                                leftText = "",
                                rightText = t,
                                kind = RowKind.INSERT,
                                rightHighlights = if (t.isNotEmpty()) listOf(CharSpan(0, t.length)) else emptyList()
                            )
                        )
                        ri++
                    }
                }
                DeltaType.DELETE -> {
                    for (s in srcLines) {
                        rows.add(
                            AlignedDiffRow(
                                leftLineNo = li + 1,
                                rightLineNo = null,
                                leftText = s,
                                rightText = "",
                                kind = RowKind.DELETE,
                                leftHighlights = if (s.isNotEmpty()) listOf(CharSpan(0, s.length)) else emptyList()
                            )
                        )
                        li++
                    }
                }
                DeltaType.CHANGE, DeltaType.EQUAL -> {
                    val maxLen = maxOf(srcLines.size, tgtLines.size)
                    for (k in 0 until maxLen) {
                        val s = srcLines.getOrNull(k)
                        val t = tgtLines.getOrNull(k)
                        when {
                            s != null && t != null -> {
                                val (lh, rh) = inlineCharHighlights(s, t)
                                rows.add(
                                    AlignedDiffRow(
                                        leftLineNo = li + 1,
                                        rightLineNo = ri + 1,
                                        leftText = s,
                                        rightText = t,
                                        kind = RowKind.CHANGE,
                                        leftHighlights = lh,
                                        rightHighlights = rh
                                    )
                                )
                                li++
                                ri++
                            }
                            s != null -> {
                                rows.add(
                                    AlignedDiffRow(
                                        leftLineNo = li + 1,
                                        rightLineNo = null,
                                        leftText = s,
                                        rightText = "",
                                        kind = RowKind.DELETE,
                                        leftHighlights = if (s.isNotEmpty()) listOf(CharSpan(0, s.length)) else emptyList()
                                    )
                                )
                                li++
                            }
                            t != null -> {
                                rows.add(
                                    AlignedDiffRow(
                                        leftLineNo = null,
                                        rightLineNo = ri + 1,
                                        leftText = "",
                                        rightText = t,
                                        kind = RowKind.INSERT,
                                        rightHighlights = if (t.isNotEmpty()) listOf(CharSpan(0, t.length)) else emptyList()
                                    )
                                )
                                ri++
                            }
                        }
                    }
                }
            }
        }

        while (li < leftLines.size && ri < rightLines.size) {
            rows.add(
                AlignedDiffRow(
                    leftLineNo = li + 1,
                    rightLineNo = ri + 1,
                    leftText = leftLines[li],
                    rightText = rightLines[ri],
                    kind = RowKind.EQUAL
                )
            )
            li++
            ri++
        }
        return rows
    }

    internal fun inlineCharHighlights(left: String, right: String): Pair<List<CharSpan>, List<CharSpan>> {
        val leftChars = left.toList()
        val rightChars = right.toList()
        val patch = DiffUtils.diff(leftChars, rightChars)
        val lh = mutableListOf<CharSpan>()
        val rh = mutableListOf<CharSpan>()
        for (d in patch.deltas) {
            if (d.source.lines.isNotEmpty()) {
                lh.add(CharSpan(d.source.position, d.source.position + d.source.lines.size))
            }
            if (d.target.lines.isNotEmpty()) {
                rh.add(CharSpan(d.target.position, d.target.position + d.target.lines.size))
            }
        }
        return lh to rh
    }

    /** Copies left row content into right row (merges Left -> Right). */
    fun mergeRowLeftToRight(rows: MutableList<AlignedDiffRow>, index: Int): Boolean {
        val r = rows.getOrNull(index) ?: return false
        if (r.kind == RowKind.EQUAL) return false
        rows[index] = r.copy(
            rightText = r.leftText,
            rightLineNo = r.leftLineNo ?: r.rightLineNo,
            kind = RowKind.EQUAL,
            leftHighlights = emptyList(),
            rightHighlights = emptyList()
        )
        return true
    }

    /** Copies right row content into left row (merges Right -> Left). */
    fun mergeRowRightToLeft(rows: MutableList<AlignedDiffRow>, index: Int): Boolean {
        val r = rows.getOrNull(index) ?: return false
        if (r.kind == RowKind.EQUAL) return false
        rows[index] = r.copy(
            leftText = r.rightText,
            leftLineNo = r.rightLineNo ?: r.leftLineNo,
            kind = RowKind.EQUAL,
            leftHighlights = emptyList(),
            rightHighlights = emptyList()
        )
        return true
    }

    fun buildLeftDocument(rows: List<AlignedDiffRow>): String {
        return rows.filter { it.leftLineNo != null || it.kind == RowKind.EQUAL }
            .joinToString("\n") { it.leftText }
    }

    fun buildRightDocument(rows: List<AlignedDiffRow>): String {
        return rows.filter { it.rightLineNo != null || it.kind == RowKind.EQUAL }
            .joinToString("\n") { it.rightText }
    }

    fun saveSide(file: File, content: String) {
        file.writeText(content, Charsets.UTF_8)
    }
}
