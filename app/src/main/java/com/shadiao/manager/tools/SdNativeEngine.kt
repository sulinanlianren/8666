package com.shadiao.manager.tools

import java.io.File

/**
 * SD管理器自研 C++ 原生核心引擎桥接：SDNative v4.7 (libsdnative.so)
 * 提供高速 readdir/lstat 目录扫描、高速递归删除、目录统计、mmap 零拷贝搜索、
 * sendfile 零拷贝文件复制、AArch64/ARM32 原生反汇编、mmap 大文件二进制对比、
 * mmap 零拷贝 ZIP/APK 中央目录解析、局部免重压快速改包，
 * 以及 DEX 与 ARSC 常量池/类索引纯 C++ 极速解析。
 */
object SdNativeEngine {

    const val ENGINE_NAME = "SDNative"
    const val ENGINE_VERSION = "4.7"

    data class NativeEntry(
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModifiedMs: Long
    )

    data class NativeByteDiff(
        val offset: Long,
        val leftByte: Int?,
        val rightByte: Int?
    )

    data class NativeDiffResult(
        val leftSize: Long,
        val rightSize: Long,
        val diffCount: Long,
        val sampleDiffs: List<NativeByteDiff>
    )

    data class NativeMountInfo(
        val mountPoint: String,
        val fsType: String,
        val isReadWrite: Boolean,
        val device: String
    )

    data class NativePermInfo(
        val modeOctal: String,
        val uid: Int,
        val gid: Int,
        val selinuxContext: String
    )

    data class NativeZipEntry(
        val path: String,
        val isDirectory: Boolean,
        val uncompressedSize: Long,
        val compressedSize: Long,
        val method: Int,
        val crc32: Long
    )

    @Volatile
    private var loaded: Boolean = false

    init {
        loaded = runCatching {
            System.loadLibrary("sdnative")
            true
        }.getOrDefault(false)
    }

    fun isAvailable(): Boolean = loaded

    fun engineInfo(): String =
        if (loaded) runCatching { nativeGetEngineInfo() }.getOrDefault("SDNative v4.7 (libsdnative.so)")
        else "Kotlin fallback (libsdnative unavailable)"

    fun fastListDir(dirPath: String): List<NativeEntry>? {
        if (!loaded) return null
        return runCatching {
            val raw = nativeListDirFast(dirPath) ?: return@runCatching null
            raw.mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 4) null
                else NativeEntry(
                    name = parts[0],
                    isDirectory = parts[1] == "1",
                    sizeBytes = parts[2].toLongOrNull() ?: 0L,
                    lastModifiedMs = parts[3].toLongOrNull() ?: 0L
                )
            }
        }.getOrNull()
    }

    fun deleteRecursive(file: File): Boolean {
        if (loaded && runCatching { nativeDeleteRecursive(file.absolutePath) }.getOrDefault(false)) {
            return true
        }
        return file.deleteRecursively()
    }

    fun countDirStats(dirPath: String): LongArray? {
        if (!loaded) return null
        return runCatching { nativeCountDirStats(dirPath) }.getOrNull()
    }

    fun mmapSearch(filePath: String, pattern: ByteArray, maxHits: Int = 64): LongArray? {
        if (!loaded || pattern.isEmpty()) return null
        return runCatching { nativeMmapSearch(filePath, pattern, maxHits) }.getOrNull()
    }

    fun copyFile(srcPath: String, dstPath: String): Boolean {
        if (!loaded) return false
        return runCatching { nativeCopyFile(srcPath, dstPath) }.getOrDefault(false)
    }

    fun disassembleText(
        bytes: ByteArray,
        offset: Int,
        len: Int,
        baseAddr: Long,
        eMachine: Int,
        maxLines: Int = 50000
    ): String? {
        if (!loaded || offset < 0 || len <= 0 || offset + len > bytes.size) return null
        return runCatching {
            nativeDisassembleText(bytes, offset, len, baseAddr, eMachine, maxLines)
        }.getOrNull()
    }

    fun binaryDiff(leftPath: String, rightPath: String, maxSamples: Int = 80): NativeDiffResult? {
        if (!loaded) return null
        return runCatching {
            val arr = nativeBinaryDiff(leftPath, rightPath, maxSamples)
            if (arr.size < 4) return@runCatching null
            val leftSize = arr[0]
            val rightSize = arr[1]
            val diffCount = arr[2]
            val sampleCount = arr[3].toInt().coerceAtLeast(0)
            if (leftSize < 0L || rightSize < 0L || diffCount < 0L) return@runCatching null
            val samples = ArrayList<NativeByteDiff>(sampleCount)
            var idx = 4
            var i = 0
            while (i < sampleCount && idx + 2 < arr.size) {
                val off = arr[idx]
                val lb = arr[idx + 1].toInt().let { if (it < 0) null else it }
                val rb = arr[idx + 2].toInt().let { if (it < 0) null else it }
                samples.add(NativeByteDiff(off, lb, rb))
                idx += 3
                i++
            }
            NativeDiffResult(leftSize, rightSize, diffCount, samples)
        }.getOrNull()
    }

    fun listZipEntries(zipPath: String): List<NativeZipEntry>? {
        if (!loaded) return null
        return runCatching {
            val raw = nativeListZipEntries(zipPath) ?: return@runCatching null
            raw.mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 6) null
                else NativeZipEntry(
                    path = parts[0],
                    isDirectory = parts[1] == "1",
                    uncompressedSize = parts[2].toLongOrNull() ?: 0L,
                    compressedSize = parts[3].toLongOrNull() ?: 0L,
                    method = parts[4].toIntOrNull() ?: 0,
                    crc32 = parts[5].toLongOrNull() ?: 0L
                )
            }
        }.getOrNull()
    }

    fun repackZipFast(
        srcZipPath: String,
        dstZipPath: String,
        replacements: Map<String, File>,
        removedEntries: Set<String>,
        stripApkV1Sig: Boolean = true
    ): Boolean {
        if (!loaded) return false
        val repNames = replacements.keys.toTypedArray()
        val repPaths = repNames.map { replacements.getValue(it).absolutePath }.toTypedArray()
        val remNames = removedEntries.toTypedArray()
        return runCatching {
            nativeRepackZipFast(srcZipPath, dstZipPath, repNames, repPaths, remNames, stripApkV1Sig)
        }.getOrDefault(false)
    }

    fun readDexStrings(dexPath: String): List<String>? {
        if (!loaded) return null
        return runCatching { nativeReadDexStrings(dexPath)?.toList() }.getOrNull()
    }

    fun readDexClasses(dexPath: String): List<String>? {
        if (!loaded) return null
        return runCatching { nativeReadDexClasses(dexPath)?.toList() }.getOrNull()
    }

    fun assembleInstruction(isArm64: Boolean, asmText: String, vaddr: Long): Int? {
        if (!loaded || asmText.isBlank()) return null
        val encoded = runCatching { nativeAssembleInstruction(isArm64, asmText, vaddr) }.getOrDefault(-1L)
        return if (encoded == -1L) null else encoded.toInt()
    }

    fun decompileDexClassToJava(dexPath: String, classDescriptor: String): String? {
        if (!loaded || dexPath.isBlank() || classDescriptor.isBlank()) return null
        return runCatching { nativeDecompileDexClassToJava(dexPath, classDescriptor) }.getOrNull()
    }

    fun readMounts(): List<NativeMountInfo>? {
        if (!loaded) return null
        return runCatching {
            val raw = nativeReadMounts() ?: return@runCatching null
            raw.mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 4) null
                else NativeMountInfo(
                    mountPoint = parts[0],
                    fsType = parts[1],
                    isReadWrite = parts[2] == "rw",
                    device = parts[3]
                )
            }
        }.getOrNull()
    }

    fun statPermissions(path: String): NativePermInfo? {
        if (!loaded || path.isBlank()) return null
        return runCatching {
            val raw = nativeStatPermissions(path) ?: return@runCatching null
            val parts = raw.split('\t')
            if (parts.size < 3) null
            else NativePermInfo(
                modeOctal = parts[0],
                uid = parts[1].toIntOrNull() ?: 0,
                gid = parts[2].toIntOrNull() ?: 0,
                selinuxContext = parts.getOrNull(3).orEmpty()
            )
        }.getOrNull()
    }

    fun chmodNative(path: String, modeInt: Int): Boolean {
        if (!loaded || path.isBlank()) return false
        return runCatching { nativeChmod(path, modeInt) }.getOrDefault(false)
    }

    fun parseArscStrings(arscBytes: ByteArray): List<String>? {
        if (!loaded || arscBytes.size < 40) return null
        return runCatching { nativeParseArscStrings(arscBytes)?.toList() }.getOrNull()
    }

    private external fun nativeGetEngineInfo(): String
    private external fun nativeDeleteRecursive(path: String): Boolean
    private external fun nativeCountDirStats(path: String): LongArray
    private external fun nativeListDirFast(path: String): Array<String>?
    private external fun nativeMmapSearch(path: String, pattern: ByteArray, maxHits: Int): LongArray
    private external fun nativeCopyFile(src: String, dst: String): Boolean
    private external fun nativeDisassembleText(
        bytes: ByteArray,
        offset: Int,
        len: Int,
        baseAddr: Long,
        eMachine: Int,
        maxLines: Int
    ): String
    private external fun nativeBinaryDiff(leftPath: String, rightPath: String, maxSamples: Int): LongArray
    private external fun nativeListZipEntries(zipPath: String): Array<String>?
    private external fun nativeRepackZipFast(
        srcZip: String,
        dstZip: String,
        replaceNames: Array<String>,
        replacePaths: Array<String>,
        removeNames: Array<String>,
        stripApkV1Sig: Boolean
    ): Boolean
    private external fun nativeReadDexStrings(dexPath: String): Array<String>?
    private external fun nativeReadDexClasses(dexPath: String): Array<String>?
    private external fun nativeParseArscStrings(arscBytes: ByteArray): Array<String>?
    private external fun nativeDecompileDexClassToJava(dexPath: String, classDesc: String): String?
    private external fun nativeAssembleInstruction(isArm64: Boolean, asmText: String, vaddr: Long): Long
    private external fun nativeReadMounts(): Array<String>?
    private external fun nativeStatPermissions(path: String): String?
    private external fun nativeChmod(path: String, modeInt: Int): Boolean
}
