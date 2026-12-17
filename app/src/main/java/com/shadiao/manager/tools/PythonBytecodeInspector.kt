package com.shadiao.manager.tools

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Python 字节码 (.pyc) 与 PyInstaller 打包文件静态查看器（对标 pyinstxtractor / pycdc）：
 * - 识别 .pyc 魔数对应的 Python 版本
 * - 识别 PyInstaller 尾部 MEI Cookie 并解析内部打包目录 (TOC)
 */
object PythonBytecodeInspector {

    data class PycInfo(
        val pythonVersion: String,
        val magicHex: String,
        val fileSize: Long
    ) {
        fun formatReport(): String = buildString {
            appendLine("文件类型：Python 编译字节码 (.pyc)")
            appendLine("Python 版本：$pythonVersion")
            appendLine("魔数标识：0x$magicHex")
            appendLine("文件大小：$fileSize 字节")
        }.trimEnd()
    }

    data class PyInstallerInfo(
        val pythonVersion: Int,
        val packageLen: Long,
        val tocEntries: List<String>
    ) {
        fun formatReport(): String = buildString {
            appendLine("检测到 PyInstaller 打包结构")
            appendLine("内置 Python 版本：${pythonVersion / 10}.${pythonVersion % 10}")
            appendLine("归档总长度：$packageLen 字节")
            appendLine()
            appendLine("内含文件目录 (${tocEntries.size} 项)：")
            tocEntries.take(80).forEach { appendLine("  • $it") }
        }.trimEnd()
    }

    private val pycMagics = mapOf(
        3413 to "Python 3.8",
        3425 to "Python 3.9",
        3439 to "Python 3.10",
        3495 to "Python 3.11",
        3531 to "Python 3.12",
        3571 to "Python 3.13"
    )

    private val meiCookie = byteArrayOf(0x4D, 0x45, 0x49, 0x0C, 0x0B, 0x0A, 0x0B, 0x0E)

    fun inspect(file: File): String {
        require(file.isFile && file.length() >= 16L) { "文件不存在或太小" }
        val bytes = if (file.length() <= 16 * 1024 * 1024L) file.readBytes() else {
            // Read head and tail for PyInstaller check
            val len = file.length()
            val tailSize = minOf(len, 1024 * 1024L).toInt()
            val tail = ByteArray(tailSize)
            file.inputStream().use {
                it.skip(len - tailSize)
                it.read(tail)
            }
            return inspectPyInstallerBytes(tail)?.formatReport()
                ?: throw IllegalArgumentException("大文件中未发现 PyInstaller Cookie")
        }

        // Check .pyc header: 2-byte LE magic + \r\n (0x0D 0x0A)
        if (bytes[2] == 0x0D.toByte() && bytes[3] == 0x0A.toByte()) {
            val magicNum = ByteBuffer.wrap(bytes, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val ver = pycMagics[magicNum] ?: "Python (Magic #$magicNum)"
            return PycInfo(ver, magicNum.toString(16), file.length()).formatReport()
        }

        val pyi = inspectPyInstallerBytes(bytes)
        if (pyi != null) return pyi.formatReport()

        throw IllegalArgumentException("未识别为 .pyc 字节码或 PyInstaller 打包文件")
    }

    fun inspectPyInstallerBytes(bytes: ByteArray): PyInstallerInfo? {
        val cookieIdx = lastIndexOf(bytes, meiCookie)
        if (cookieIdx < 0 || cookieIdx + 24 > bytes.size) return null
        val be = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val pkgLen = be.getInt(cookieIdx + 8).toLong() and 0xFFFFFFFFL
        val tocOffset = be.getInt(cookieIdx + 12)
        val tocLen = be.getInt(cookieIdx + 16)
        val pyVer = be.getInt(cookieIdx + 20)

        val entries = mutableListOf<String>()
        val archiveStart = (cookieIdx + 88 - pkgLen).toInt().coerceAtLeast(0)
        var pos = archiveStart + tocOffset
        val end = minOf(bytes.size, pos + tocLen)
        while (pos + 18 <= end) {
            val entrySize = be.getInt(pos)
            if (entrySize <= 18 || pos + entrySize > end) break
            val compLen = be.getInt(pos + 8)
            val uncompLen = be.getInt(pos + 12)
            val nameBytes = bytes.copyOfRange(pos + 18, pos + entrySize)
            val name = nameBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
            if (name.isNotEmpty()) {
                entries.add("$name (压缩: $compLen B / 原始: $uncompLen B)")
            }
            pos += entrySize
        }
        return PyInstallerInfo(pyVer, pkgLen, entries)
    }

    private fun lastIndexOf(haystack: ByteArray, needle: ByteArray): Int {
        for (i in (haystack.size - needle.size) downTo 0) {
            var ok = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    ok = false
                    break
                }
            }
            if (ok) return i
        }
        return -1
    }
}
