package com.shadiao.manager.parser

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.android.apksig.ApkVerifier
import com.shadiao.manager.settings.AppRuntimeLogger
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

data class ApkInfo(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val fileSizeBytes: Long,
    val permissions: List<String>,
    val activities: List<String>,
    val services: List<String>,
    val receivers: List<String>,
    val providers: List<String>,
    val signatureSha256: String,
    val signatureSchemes: List<String>
)

class ApkParser {

    companion object {
        private val fastCache = ConcurrentHashMap<String, ApkInfo>()

        fun cacheKey(apkFile: File): String =
            "${apkFile.absolutePath}|${apkFile.length()}|${apkFile.lastModified()}"

        fun getCachedFast(apkFile: File): ApkInfo? = fastCache[cacheKey(apkFile)]
    }

    /** 秒开解析：不逐文件校验全包哈希，20ms 内完成基本信息与 v1/v2/v3 签名方案识别 */
    fun parseFast(context: Context, apkFile: File): ApkInfo {
        require(apkFile.exists() && apkFile.isFile) { "APK 文件不存在: ${apkFile.absolutePath}" }
        val key = cacheKey(apkFile)
        fastCache[key]?.let { return it }

        val t0 = System.currentTimeMillis()
        val pm = context.packageManager
        val flags = signingFlag()
        @Suppress("DEPRECATION")
        val pkgInfo: PackageInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw IllegalArgumentException("无法解析 APK（可能已损坏或非标准 APK）: ${apkFile.name}")

        val appInfo = pkgInfo.applicationInfo?.apply {
            sourceDir = apkFile.absolutePath
            publicSourceDir = apkFile.absolutePath
        }

        val appName = appInfo?.let { pm.getApplicationLabel(it)?.toString() }.orEmpty().ifBlank { apkFile.name }
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            appInfo?.minSdkVersion ?: -1
        } else {
            -1
        }
        val targetSdk = appInfo?.targetSdkVersion ?: -1

        val sha256 = extractSha256FromPackageInfo(pkgInfo)
        val schemes = detectSignatureSchemesFast(apkFile)

        val info = ApkInfo(
            appName = appName,
            packageName = pkgInfo.packageName.orEmpty(),
            versionName = pkgInfo.versionName ?: "未知",
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            fileSizeBytes = apkFile.length(),
            permissions = emptyList(),
            activities = emptyList(),
            services = emptyList(),
            receivers = emptyList(),
            providers = emptyList(),
            signatureSha256 = sha256,
            signatureSchemes = schemes
        )
        fastCache[key] = info
        AppRuntimeLogger.i("ApkParser", "parseFast(${apkFile.name}) 耗时 ${System.currentTimeMillis() - t0}ms, pkg=${info.packageName}, schemes=$schemes")
        return info
    }

    fun parse(context: Context, apkFile: File): ApkInfo {
        require(apkFile.exists() && apkFile.isFile) { "APK 文件不存在: ${apkFile.absolutePath}" }
        val t0 = System.currentTimeMillis()

        val pm = context.packageManager
        val flags = basePackageFlags() or signingFlag()
        @Suppress("DEPRECATION")
        val pkgInfo: PackageInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw IllegalArgumentException("无法解析 APK（可能已损坏或非标准 APK）: ${apkFile.name}")

        val appInfo = pkgInfo.applicationInfo?.apply {
            sourceDir = apkFile.absolutePath
            publicSourceDir = apkFile.absolutePath
        }

        val appName = appInfo?.let { pm.getApplicationLabel(it)?.toString() }.orEmpty().ifBlank { apkFile.name }
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }

        val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            appInfo?.minSdkVersion ?: -1
        } else {
            -1
        }
        val targetSdk = appInfo?.targetSdkVersion ?: -1

        val sigResult = verifySignature(apkFile)
        AppRuntimeLogger.i("ApkParser", "parseFull(${apkFile.name}) 耗时 ${System.currentTimeMillis() - t0}ms")

        return ApkInfo(
            appName = appName,
            packageName = pkgInfo.packageName.orEmpty(),
            versionName = pkgInfo.versionName ?: "未知",
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            fileSizeBytes = apkFile.length(),
            permissions = pkgInfo.requestedPermissions?.toList().orEmpty(),
            activities = pkgInfo.activities?.map { it.name }.orEmpty(),
            services = pkgInfo.services?.map { it.name }.orEmpty(),
            receivers = pkgInfo.receivers?.map { it.name }.orEmpty(),
            providers = pkgInfo.providers?.map { it.name }.orEmpty(),
            signatureSha256 = sigResult.first,
            signatureSchemes = sigResult.second
        )
    }

    private fun extractSha256FromPackageInfo(pkgInfo: PackageInfo): String {
        val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = pkgInfo.signingInfo
            val arr = si?.apkContentsSigners ?: si?.signingCertificateHistory
            arr?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.firstOrNull()?.toByteArray()
        }
        return if (sigBytes != null) sha256Hex(sigBytes) else "未签名或无法读取证书"
    }

    private fun detectSignatureSchemesFast(apkFile: File): List<String> {
        val schemes = mutableListOf<String>()
        runCatching {
            ZipFile(apkFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.startsWith("META-INF/") &&
                        (name.endsWith(".RSA", true) || name.endsWith(".DSA", true) || name.endsWith(".EC", true))
                    ) {
                        schemes.add("v1")
                        break
                    }
                }
            }
        }
        runCatching {
            val blockIds = readApkSigBlockIds(apkFile)
            if (0x7109871a in blockIds) schemes.add("v2")
            if (0xf05368c0.toInt() in blockIds || 0x1b93ad61 in blockIds) schemes.add("v3")
        }
        return schemes
    }

    private fun readApkSigBlockIds(apkFile: File): Set<Int> {
        val ids = mutableSetOf<Int>()
        RandomAccessFile(apkFile, "r").use { raf ->
            val len = raf.length()
            if (len < 64) return ids
            val searchSize = minOf(len, 65536L).toInt()
            val tail = ByteArray(searchSize)
            raf.seek(len - searchSize)
            raf.readFully(tail)
            var eocdOffset = -1
            for (i in searchSize - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() &&
                    tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                ) {
                    val commentLen = (tail[i + 20].toInt() and 0xff) or ((tail[i + 21].toInt() and 0xff) shl 8)
                    if (i + 22 + commentLen == searchSize) {
                        eocdOffset = i
                        break
                    }
                }
            }
            if (eocdOffset < 0) return ids
            val cdOffset = ByteBuffer.wrap(tail, eocdOffset + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            if (cdOffset < 32 || cdOffset > len) return ids

            val footer = ByteArray(24)
            raf.seek(cdOffset - 24)
            raf.readFully(footer)
            if (String(footer, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") return ids

            val blockSize = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
            if (blockSize < 24 || blockSize > cdOffset || blockSize > 4 * 1024 * 1024) return ids

            val blockStart = cdOffset - blockSize - 8
            if (blockStart < 0) return ids
            val pairsLen = (blockSize - 24).toInt()
            val pairs = ByteArray(pairsLen)
            raf.seek(blockStart + 8)
            raf.readFully(pairs)
            val buf = ByteBuffer.wrap(pairs).order(ByteOrder.LITTLE_ENDIAN)
            while (buf.remaining() >= 12) {
                val entryLen = buf.long
                if (entryLen < 4 || entryLen > buf.remaining()) break
                val id = buf.int
                ids.add(id)
                val skip = (entryLen - 4).toInt()
                buf.position(buf.position() + skip)
            }
        }
        return ids
    }

    fun verifySignature(apkFile: File): Pair<String, List<String>> {
        return try {
            val result = ApkVerifier.Builder(apkFile).build().verify()
            val schemes = mutableListOf<String>()
            if (result.isVerifiedUsingV1Scheme) schemes.add("v1")
            if (result.isVerifiedUsingV2Scheme) schemes.add("v2")
            if (result.isVerifiedUsingV3Scheme) schemes.add("v3")
            if (result.isVerifiedUsingV4Scheme) schemes.add("v4")

            val cert = result.signerCertificates.firstOrNull()
            val sha256 = if (cert != null) {
                sha256Hex(cert.encoded)
            } else {
                "未签名或无法读取证书"
            }
            sha256 to schemes
        } catch (e: Exception) {
            "校验异常: ${e.message}" to emptyList()
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    private fun basePackageFlags(): Int {
        return PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or
            PackageManager.GET_PERMISSIONS
    }

    private fun signingFlag(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
    }
}
