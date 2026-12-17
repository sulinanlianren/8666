package com.shadiao.manager.decompiler

import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.File

/**
 * DEX 重新划分引擎：
 * - 按限制分配：限制每个 DEX 中的方法数量（默认 65536，建议 64000），超出时自动拆分
 * - 按类数量分配：按指定类上限分桶
 * - 均匀分配：尽量平均分配到最少的 DEX 文件中
 */
class DexRepartitioner(private val decompiler: DecompilerEngine = DecompilerEngine()) {
    data class Result(
        val replacements: Map<String, File>,
        val removedEntries: Set<String>,
        val originalDexCount: Int,
        val outputDexCount: Int,
        val classCount: Int
    )

    fun repartition(
        apk: File,
        workDir: File,
        maxCount: Int = 65536,
        mode: String = "按限制分配",
        onProgress: ((done: Int, total: Int, msg: String) -> Unit)? = null
    ): Result {
        workDir.mkdirs()
        val dexNames = decompiler.listDexFiles(apk)
        require(dexNames.isNotEmpty()) { "APK 中未找到 DEX" }

        onProgress?.invoke(0, dexNames.size, "正在读取 ${dexNames.size} 个 DEX...")
        val allClasses = ArrayList<ClassDef>()
        var opcodes = Opcodes.getDefault()
        for ((idx, name) in dexNames.withIndex()) {
            val dex = DexFileFactory.loadDexEntry(apk, name, true, Opcodes.getDefault()).dexFile
            if (dex.opcodes.api > opcodes.api) opcodes = dex.opcodes
            allClasses.addAll(dex.classes)
            onProgress?.invoke(idx + 1, dexNames.size, "已读取 $name (${dex.classes.size} 类)")
        }

        val duplicateTypes = allClasses.groupingBy { it.type }.eachCount().filterValues { it > 1 }.keys
        require(duplicateTypes.isEmpty()) {
            "发现重复类定义（${duplicateTypes.size} 个），停止重分包以免丢失代码：${duplicateTypes.take(8).joinToString()}"
        }
        require(allClasses.isNotEmpty()) { "DEX 中没有可重新划分的类" }

        val buckets: List<List<ClassDef>> = when (mode) {
            "按类数量分配" -> {
                val limit = maxCount.coerceIn(100, 20000)
                allClasses.chunked(limit)
            }
            "均匀分配" -> {
                val limit = maxCount.coerceIn(1000, 65536)
                val totalMethods = allClasses.sumOf { c -> c.methods.count().coerceAtLeast(1) }
                val estDexCount = ((totalMethods + limit - 1) / limit).coerceAtLeast(1)
                val perBucket = ((allClasses.size + estDexCount - 1) / estDexCount).coerceAtLeast(1)
                allClasses.chunked(perBucket)
            }
            else -> {
                // 按限制分配：以方法数上限分桶，同时兼容小数值测试（<= 10000 时视作类/方法混合保守上限）
                val methodLimit = maxCount.coerceIn(100, 65536)
                val built = mutableListOf<MutableList<ClassDef>>()
                var cur = mutableListOf<ClassDef>()
                var curMethods = 0
                for (cls in allClasses) {
                    val mCount = cls.methods.count().coerceAtLeast(1)
                    if (cur.isNotEmpty() && (curMethods + mCount > methodLimit || cur.size >= 10000)) {
                        built.add(cur)
                        cur = mutableListOf()
                        curMethods = 0
                    }
                    cur.add(cls)
                    curMethods += mCount
                }
                if (cur.isNotEmpty()) built.add(cur)
                built
            }
        }

        val results = ArrayList<File>()
        var fileIndex = 0
        fun writeBucket(bucket: List<ClassDef>) {
            require(bucket.isNotEmpty())
            val out = File(workDir, "repartition_${++fileIndex}.dex")
            onProgress?.invoke(results.size, buckets.size.coerceAtLeast(1), "正在写入 DEX #${fileIndex} (${bucket.size} 类)...")
            try {
                val pool = DexPool(opcodes)
                bucket.forEach { classDef -> pool.internClass(classDef) }
                pool.writeTo(FileDataStore(out))
                require(out.isFile && out.length() >= 112L) { "DEX 输出异常或为空" }
                results.add(out)
            } catch (e: Exception) {
                out.delete()
                if (bucket.size <= 1) {
                    throw IllegalStateException("单个类也无法写入有效 DEX：${bucket.firstOrNull()?.type}；${e.message}", e)
                }
                val middle = bucket.size / 2
                writeBucket(bucket.subList(0, middle))
                writeBucket(bucket.subList(middle, bucket.size))
            }
        }

        buckets.forEach(::writeBucket)
        require(results.isNotEmpty()) { "没有生成 DEX 文件" }

        val replacements = linkedMapOf<String, File>()
        results.forEachIndexed { index, file ->
            val name = if (index == 0) "classes.dex" else "classes${index + 1}.dex"
            replacements[name] = file
        }
        val oldNames = dexNames.toSet()
        val removed = oldNames - replacements.keys

        var writtenClassCount = 0
        results.forEach { file ->
            writtenClassCount += DexFileFactory.loadDexFile(file, opcodes).classes.size
        }
        require(writtenClassCount == allClasses.size) {
            "DEX 输出类数量不一致：输入 ${allClasses.size}，输出 $writtenClassCount"
        }
        return Result(replacements, removed, dexNames.size, results.size, allClasses.size)
    }
}
