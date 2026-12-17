package com.shadiao.manager.browser

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Regex & template batch rename engine (#16):
 * Supports regex/plain find-replace, {name}, {ext}, {n}, {n:width}, {date},
 * case transforms, conflict detection, and safe two-pass rename.
 */
object BatchRenameEngine {

    enum class CaseMode(val label: String) {
        KEEP("保持原样"),
        LOWER("全部小写"),
        UPPER("全部大写"),
        TITLE("首字母大写")
    }

    data class RenameConfig(
        val find: String = "",
        val replace: String = "",
        val useRegex: Boolean = false,
        val caseSensitive: Boolean = false,
        val template: String = "", // empty means keep base name after find/replace
        val caseMode: CaseMode = CaseMode.KEEP,
        val startIndex: Int = 1,
        val step: Int = 1
    )

    data class RenamePreview(
        val source: File,
        val oldName: String,
        val newName: String,
        val hasConflict: Boolean = false
    )

    data class RenameResult(
        val renamedCount: Int,
        val skippedCount: Int,
        val errors: List<String>
    )

    fun preview(files: List<File>, config: RenameConfig): List<RenamePreview> {
        val dateFmt = SimpleDateFormat("yyyyMMdd", Locale.ROOT)
        val compiledRegex = if (config.find.isNotEmpty() && config.useRegex) {
            val opts = if (config.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            runCatching { Regex(config.find, opts) }.getOrNull()
        } else {
            null
        }
        val rawNames = mutableListOf<String>()

        files.forEachIndexed { idx, file ->
            val oldName = file.name
            val dotIdx = if (file.isDirectory) -1 else oldName.lastIndexOf('.')
            val baseName = if (dotIdx > 0) oldName.substring(0, dotIdx) else oldName
            val extWithDot = if (dotIdx > 0) oldName.substring(dotIdx) else ""
            val extNoDot = extWithDot.removePrefix(".")

            val counterVal = config.startIndex + idx * config.step
            var newName = if (config.template.isNotBlank()) {
                applyTemplate(config.template, baseName, extNoDot, counterVal, dateFmt.format(Date(file.lastModified())))
            } else {
                oldName
            }

            if (config.find.isNotEmpty()) {
                newName = if (config.useRegex) {
                    compiledRegex?.replace(newName, config.replace) ?: newName
                } else {
                    newName.replace(config.find, config.replace, ignoreCase = !config.caseSensitive)
                }
            }

            newName = applyCase(newName, config.caseMode, isDir = file.isDirectory)
            rawNames.add(newName)
        }

        val counts = rawNames.groupingBy { it }.eachCount()
        return files.mapIndexed { idx, file ->
            val targetName = rawNames[idx]
            val targetFile = File(file.parentFile, targetName)
            val dupInBatch = (counts[targetName] ?: 0) > 1
            val existsOutsideBatch = targetName != file.name &&
                targetFile.exists() &&
                files.none { it.absolutePath == targetFile.absolutePath }
            RenamePreview(
                source = file,
                oldName = file.name,
                newName = targetName,
                hasConflict = targetName.isBlank() || targetName.contains('/') || dupInBatch || existsOutsideBatch
            )
        }
    }

    fun execute(files: List<File>, config: RenameConfig): RenameResult {
        val previews = preview(files, config)
        val conflicts = previews.filter { it.hasConflict }
        require(conflicts.isEmpty()) {
            "存在重名或非法文件名冲突：${conflicts.take(3).joinToString { it.newName }}"
        }

        val toRename = previews.filter { it.oldName != it.newName }
        if (toRename.isEmpty()) return RenameResult(0, previews.size, emptyList())

        // Two-pass rename to avoid collisions when swapping names in the same folder
        val tempPairs = mutableListOf<Pair<File, File>>()
        val errors = mutableListOf<String>()
        val stamp = System.currentTimeMillis()
        toRename.forEachIndexed { idx, item ->
            val tmpFile = File(item.source.parentFile, ".shadiao_ren_${stamp}_$idx")
            if (item.source.renameTo(tmpFile)) {
                tempPairs.add(tmpFile to File(item.source.parentFile, item.newName))
            } else {
                errors.add("无法重命名 ${item.oldName}")
            }
        }

        var renamed = 0
        for ((tmpFile, finalFile) in tempPairs) {
            if (tmpFile.renameTo(finalFile)) {
                renamed++
            } else {
                errors.add("无法写入目标名 ${finalFile.name}")
            }
        }
        return RenameResult(renamed, previews.size - toRename.size, errors)
    }

    private fun applyTemplate(
        template: String,
        baseName: String,
        extNoDot: String,
        counter: Int,
        dateStr: String
    ): String {
        var out = template
            .replace("{name}", baseName)
            .replace("{ext}", extNoDot)
            .replace("{date}", dateStr)
            .replace("{n}", counter.toString())

        val padRegex = Regex("\\{n:(\\d+)\\}")
        out = padRegex.replace(out) { m ->
            val width = m.groupValues[1].toIntOrNull()?.coerceIn(1, 10) ?: 1
            counter.toString().padStart(width, '0')
        }
        return out
    }

    private fun applyCase(name: String, mode: CaseMode, isDir: Boolean): String {
        if (mode == CaseMode.KEEP) return name
        val dot = if (isDir) -1 else name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        val transformedStem = when (mode) {
            CaseMode.KEEP -> stem
            CaseMode.LOWER -> stem.lowercase(Locale.getDefault())
            CaseMode.UPPER -> stem.uppercase(Locale.getDefault())
            CaseMode.TITLE -> stem.split(Regex("\\s+")).joinToString(" ") { w ->
                w.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
            }
        }
        return transformedStem + ext
    }
}
