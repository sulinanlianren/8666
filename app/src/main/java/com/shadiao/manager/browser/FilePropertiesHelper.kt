package com.shadiao.manager.browser

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32

data class PosixInfo(
    val permissionText: String, // e.g. -rwxrwx---(770)
    val ownerText: String,      // e.g. u0_a251
    val groupText: String       // e.g. media_rw
)

data class FileChecksums(
    val md5: String,
    val sha1: String,
    val sha256: String,
    val crc32: String
)

object FilePropertiesHelper {

    fun formatPosixMode(mode: Int, isDir: Boolean, isSymlink: Boolean = false): String {
        val typeChar = when {
            isSymlink -> 'l'
            isDir -> 'd'
            else -> '-'
        }
        val perms = mode and 0x1FF // lower 9 bits (rwxrwxrwx)
        val sb = StringBuilder(16)
        sb.append(typeChar)
        val masks = intArrayOf(0x100, 0x080, 0x040, 0x020, 0x010, 0x008, 0x004, 0x002, 0x001)
        val chars = charArrayOf('r', 'w', 'x', 'r', 'w', 'x', 'r', 'w', 'x')
        for (i in masks.indices) {
            sb.append(if ((perms and masks[i]) != 0) chars[i] else '-')
        }
        val oct = String.format(Locale.US, "%03o", perms)
        sb.append('(').append(oct).append(')')
        return sb.toString()
    }

    fun formatUidOrGid(id: Int): String {
        return when (id) {
            0 -> "root"
            1000 -> "system"
            1015 -> "sdcard_rw"
            1023 -> "media_rw"
            2000 -> "shell"
            9997 -> "everybody"
            in 10000..19999 -> "u0_a${id - 10000}"
            else -> id.toString()
        }
    }

    fun readPosixInfo(file: File): PosixInfo {
        return runCatching {
            val st = Os.lstat(file.absolutePath)
            val isSymlink = OsConstants.S_ISLNK(st.st_mode)
            val isDir = OsConstants.S_ISDIR(st.st_mode)
            val perm = formatPosixMode(st.st_mode, isDir = isDir, isSymlink = isSymlink)
            var owner = formatUidOrGid(st.st_uid)
            var group = formatUidOrGid(st.st_gid)
            // Try stat command if available for exact named groups
            runCatching {
                val proc = ProcessBuilder("stat", "-c", "%U %G", file.absolutePath).start()
                val out = proc.inputStream.bufferedReader().readText().trim()
                if (proc.waitFor() == 0 && out.contains(' ')) {
                    val parts = out.split(' ', limit = 2)
                    if (parts[0].isNotBlank()) owner = parts[0]
                    if (parts[1].isNotBlank()) group = parts[1]
                }
            }
            PosixInfo(permissionText = perm, ownerText = owner, groupText = group)
        }.getOrElse {
            val r = if (file.canRead()) 'r' else '-'
            val w = if (file.canWrite()) 'w' else '-'
            val x = if (file.canExecute()) 'x' else '-'
            val typeChar = if (file.isDirectory) 'd' else '-'
            PosixInfo(
                permissionText = "$typeChar$r$w$x------",
                ownerText = "未知",
                groupText = "未知"
            )
        }
    }

    fun computeChecksums(file: File): FileChecksums {
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md5.update(buf, 0, n)
                sha1.update(buf, 0, n)
                sha256.update(buf, 0, n)
                crc.update(buf, 0, n)
            }
        }
        return FileChecksums(
            md5 = toHex(md5.digest()),
            sha1 = toHex(sha1.digest()),
            sha256 = toHex(sha256.digest()),
            crc32 = String.format(Locale.US, "%08x", crc.value)
        )
    }

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}
