package com.shadiao.manager.remote

import android.util.Base64
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.EnumSet
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object RemoteFileManager {

    data class RemoteEntry(
        val name: String,
        val pathOrHref: String,
        val isDirectory: Boolean,
        val sizeBytes: Long
    )

    fun getLocalWifiIpAddress(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("127.")) return ip
                    }
                }
            }
            "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }

    class LanHttpServer(
        private val rootDir: File,
        private val port: Int = 8080,
        private val onLog: (String) -> Unit = {}
    ) {
        private var serverSocket: ServerSocket? = null
        private val running = AtomicBoolean(false)
        private val pool = Executors.newCachedThreadPool()

        fun isRunning(): Boolean = running.get()
        fun actualPort(): Int = serverSocket?.localPort ?: port

        fun start(): Int {
            if (running.get()) return actualPort()
            val ss = runCatching { ServerSocket(port) }.getOrElse { ServerSocket(0) }
            serverSocket = ss
            running.set(true)
            onLog("HTTP 服务已启动：http://${getLocalWifiIpAddress()}:${ss.localPort}")
            Thread {
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        pool.execute { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running.get()) break
                    }
                }
            }.start()
            return ss.localPort
        }

        fun stop() {
            running.set(false)
            runCatching { serverSocket?.close() }
            serverSocket = null
            onLog("HTTP 服务已停止")
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                val rawIn = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val headerLine = readLine(rawIn) ?: return
                val parts = headerLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val fullPath = parts[1]

                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(rawIn) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase()] =
                            line.substring(idx + 1).trim()
                    }
                }

                val qIdx = fullPath.indexOf('?')
                val pathOnly = if (qIdx >= 0) fullPath.substring(0, qIdx) else fullPath
                val query = if (qIdx >= 0) fullPath.substring(qIdx + 1) else ""
                val queryMap = parseQuery(query)

                when {
                    method == "GET" && pathOnly == "/download" -> {
                        val rel = queryMap["path"] ?: ""
                        val target = resolveSafe(rel)
                        if (target != null && target.isFile) {
                            onLog("下载：${target.name}")
                            val encoded = URLEncoder.encode(target.name, "UTF-8").replace("+", "%20")
                            val respHead = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: application/octet-stream\r\n")
                                append("Content-Disposition: attachment; filename*=UTF-8''$encoded\r\n")
                                append("Content-Length: ${target.length()}\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(respHead.toByteArray())
                            FileInputStream(target).use { fis -> fis.copyTo(out) }
                            out.flush()
                        } else {
                            sendText(out, 404, "文件不存在")
                        }
                    }
                    method == "POST" && pathOnly == "/upload" -> {
                        val relDir = queryMap["dir"] ?: ""
                        val targetDir = resolveSafe(relDir) ?: rootDir
                        val contentType = headers["content-type"] ?: ""
                        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                        val boundaryKey = "boundary="
                        val bIdx = contentType.indexOf(boundaryKey)
                        if (bIdx < 0 || contentLen <= 0 || contentLen > 64 * 1024 * 1024) {
                            sendText(out, 400, "无效的上传请求（单文件限制 64MB）")
                            return
                        }
                        val boundary = "--" + contentType.substring(bIdx + boundaryKey.length).trim().trim('"')
                        val bodyBytes = readExactBytes(rawIn, contentLen)
                        val savedName = saveMultipartFile(bodyBytes, boundary.toByteArray(), targetDir)
                        if (savedName != null) {
                            onLog("上传成功：$savedName")
                            val redirectUrl = if (relDir.isEmpty()) "/" else "/?dir=${URLEncoder.encode(relDir, "UTF-8")}"
                            val resp = "HTTP/1.1 302 Found\r\nLocation: $redirectUrl\r\nConnection: close\r\n\r\n"
                            out.write(resp.toByteArray())
                            out.flush()
                        } else {
                            sendText(out, 400, "解析上传文件失败")
                        }
                    }
                    else -> {
                        val relDir = queryMap["dir"] ?: ""
                        val dir = resolveSafe(relDir)?.takeIf { it.isDirectory } ?: rootDir
                        val html = buildDirectoryHtml(dir, relDir)
                        val bytes = html.toByteArray(Charsets.UTF_8)
                        val respHead = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        out.write(respHead.toByteArray())
                        out.write(bytes)
                        out.flush()
                    }
                }
            }
        }

        private fun resolveSafe(rel: String): File? {
            if (rel.isBlank()) return rootDir
            val clean = rel.trimStart('/')
            val candidate = File(rootDir, clean).canonicalFile
            val rootCanonical = rootDir.canonicalFile
            return if (candidate.path == rootCanonical.path || candidate.path.startsWith(rootCanonical.path + File.separator)) {
                candidate
            } else null
        }

        private fun buildDirectoryHtml(dir: File, relDir: String): String {
            val files = (dir.listFiles()?.toList() ?: emptyList())
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            val encDir = URLEncoder.encode(relDir, "UTF-8")
            return buildString {
                append("<!DOCTYPE html><html lang='zh-CN'><head><meta charset='utf-8'>")
                append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
                append("<title>SD管理器 局域网传文件</title>")
                append("<style>body{font-family:sans-serif;max-width:860px;margin:20px auto;padding:0 14px;background:#f5f7fb;color:#1e293b}")
                append(".card{background:#fff;border-radius:12px;padding:16px;box-shadow:0 2px 8px rgba(0,0,0,.06);margin-bottom:14px}")
                append("a{color:#1d4ed8;text-decoration:none}table{width:100%;border-collapse:collapse}td,th{padding:10px 8px;border-bottom:1px solid #e2e8f0;text-align:left}")
                append(".btn{background:#1d4ed8;color:#fff;border:none;padding:8px 14px;border-radius:8px;cursor:pointer}</style></head><body>")
                append("<div class='card'><h2>SD管理器 · 局域网传文件</h2><p>当前目录：<code>${dir.absolutePath}</code></p>")
                append("<form method='POST' action='/upload?dir=$encDir' enctype='multipart/form-data'>")
                append("<input type='file' name='file' required /> <button class='btn' type='submit'>上传到当前目录</button></form></div>")
                append("<div class='card'><table><tr><th>名称</th><th>大小</th><th>操作</th></tr>")
                if (relDir.isNotEmpty()) {
                    val parentRel = File(relDir).parent ?: ""
                    append("<tr><td colspan='3'><a href='/?dir=${URLEncoder.encode(parentRel, "UTF-8")}'>📁 ..（返回上级）</a></td></tr>")
                }
                for (f in files) {
                    val childRel = if (relDir.isEmpty()) f.name else "$relDir/${f.name}"
                    val encChild = URLEncoder.encode(childRel, "UTF-8")
                    if (f.isDirectory) {
                        append("<tr><td><a href='/?dir=$encChild'>📁 ${escapeHtml(f.name)}</a></td><td>目录</td><td>-</td></tr>")
                    } else {
                        append("<tr><td>📄 ${escapeHtml(f.name)}</td><td>${formatSize(f.length())}</td><td><a href='/download?path=$encChild'>下载</a></td></tr>")
                    }
                }
                append("</table></div></body></html>")
            }
        }

        private fun saveMultipartFile(body: ByteArray, boundaryBytes: ByteArray, targetDir: File): String? {
            val headerEndMarker = "\r\n\r\n".toByteArray()
            val startIdx = indexOfBytes(body, boundaryBytes, 0)
            if (startIdx < 0) return null
            val headerStart = startIdx + boundaryBytes.size + 2
            val headerEnd = indexOfBytes(body, headerEndMarker, headerStart)
            if (headerEnd < 0) return null
            val headersText = String(body, headerStart, headerEnd - headerStart, Charsets.UTF_8)
            val fnMatch = Regex("filename=\"([^\"]+)\"").find(headersText) ?: return null
            val rawName = File(fnMatch.groupValues[1]).name.ifBlank { "upload_${System.currentTimeMillis()}" }
            val contentStart = headerEnd + headerEndMarker.size
            val nextBoundary = indexOfBytes(body, boundaryBytes, contentStart)
            val contentEnd = if (nextBoundary > contentStart + 2) nextBoundary - 2 else body.size
            val outFile = File(targetDir, rawName)
            FileOutputStream(outFile).use { fos -> fos.write(body, contentStart, contentEnd - contentStart) }
            return outFile.name
        }

        private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, from: Int): Int {
            if (needle.isEmpty()) return -1
            outer@ for (i in from..(haystack.size - needle.size)) {
                for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }

        private fun readLine(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) break
                if (b != '\r'.code) buf.write(b)
            }
            return buf.toString("UTF-8")
        }

        private fun readExactBytes(input: InputStream, len: Int): ByteArray {
            val data = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(data, read, len - read)
                if (n <= 0) break
                read += n
            }
            return if (read == len) data else data.copyOf(read)
        }

        private fun parseQuery(query: String): Map<String, String> {
            if (query.isBlank()) return emptyMap()
            return query.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            }.toMap()
        }

        private fun sendText(out: java.io.OutputStream, code: Int, msg: String) {
            val bytes = msg.toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $code Error\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray())
            out.write(bytes)
            out.flush()
        }

        private fun escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        private fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    object WebDavClient {
        private fun openConn(urlStr: String, method: String, user: String, pass: String): HttpURLConnection {
            return (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10000
                readTimeout = 20000
                if (user.isNotEmpty() || pass.isNotEmpty()) {
                    val token = Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
                    setRequestProperty("Authorization", "Basic $token")
                }
            }
        }

        fun propfind(baseUrl: String, user: String, pass: String): List<RemoteEntry> {
            val normalizedUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
            val conn = openConn(normalizedUrl, "PROPFIND", user, pass).apply {
                setRequestProperty("Depth", "1")
                setRequestProperty("Content-Type", "application/xml; charset=utf-8")
                doOutput = true
            }
            conn.outputStream.use { it.write("""<?xml version="1.0" encoding="utf-8" ?><D:propfind xmlns:D="DAV:"><D:allprop/></D:propfind>""".toByteArray()) }
            if (conn.responseCode !in 200..299) throw IllegalStateException("WebDAV HTTP ${conn.responseCode}")
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            val results = mutableListOf<RemoteEntry>()
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser().apply { setInput(StringReader(xml)) }
            var inResp = false; var href = ""; var name = ""; var len = 0L; var isDir = false; var tag = ""
            val reqPath = runCatching { URL(normalizedUrl).path.trimEnd('/') }.getOrDefault("")
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        tag = parser.name.lowercase()
                        if (tag == "response") { inResp = true; href = ""; name = ""; len = 0L; isDir = false }
                        else if (tag == "collection" && inResp) isDir = true
                    }
                    XmlPullParser.TEXT -> if (inResp) when (tag) {
                        "href" -> if (href.isEmpty()) href = parser.text.trim()
                        "displayname" -> if (name.isEmpty()) name = parser.text.trim()
                        "getcontentlength" -> len = parser.text.trim().toLongOrNull() ?: 0L
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name.equals("response", true) && inResp) {
                            inResp = false
                            val dec = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href).trimEnd('/')
                            if (dec != reqPath && dec.isNotEmpty()) {
                                results.add(RemoteEntry(name.ifBlank { dec.substringAfterLast('/') }, href, isDir || href.endsWith("/"), len))
                            }
                        }
                        tag = ""
                    }
                }
                ev = parser.next()
            }
            return results.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        }

        fun download(fullUrl: String, user: String, pass: String, dest: File) {
            val conn = openConn(fullUrl, "GET", user, pass)
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.use { inp -> FileOutputStream(dest).use { out -> inp.copyTo(out) } }
        }

        fun upload(fullUrl: String, user: String, pass: String, src: File) {
            val conn = openConn(fullUrl, "PUT", user, pass).apply { doOutput = true; setFixedLengthStreamingMode(src.length()) }
            FileInputStream(src).use { inp -> conn.outputStream.use { out -> inp.copyTo(out) } }
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        }

        fun mkcol(fullUrl: String, user: String, pass: String) {
            val conn = openConn(fullUrl, "MKCOL", user, pass)
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        }

        fun delete(fullUrl: String, user: String, pass: String) {
            val conn = openConn(fullUrl, "DELETE", user, pass)
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        }
    }

    object FtpClientHelper {
        private inline fun <T> withFtp(host: String, port: Int, user: String, pass: String, block: (FTPClient) -> T): T {
            val ftp = FTPClient()
            ftp.connectTimeout = 10000
            ftp.controlEncoding = "UTF-8"
            ftp.connect(host, port)
            if (!ftp.login(user.ifBlank { "anonymous" }, pass)) throw IllegalStateException("FTP 登录失败")
            ftp.enterLocalPassiveMode()
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            return try { block(ftp) } finally { runCatching { ftp.logout(); ftp.disconnect() } }
        }

        fun list(host: String, port: Int, user: String, pass: String, dir: String): List<RemoteEntry> =
            withFtp(host, port, user, pass) { ftp ->
                val target = dir.ifBlank { "/" }
                ftp.listFiles(target).filter { it.name != "." && it.name != ".." }.map { f ->
                    val full = if (target.endsWith("/")) "$target${f.name}" else "$target/${f.name}"
                    RemoteEntry(f.name, full, f.isDirectory, f.size)
                }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            }

        fun download(host: String, port: Int, user: String, pass: String, remotePath: String, dest: File) =
            withFtp(host, port, user, pass) { ftp ->
                FileOutputStream(dest).use { out ->
                    if (!ftp.retrieveFile(remotePath, out)) throw IllegalStateException("FTP 下载失败")
                }
            }

        fun upload(host: String, port: Int, user: String, pass: String, remotePath: String, src: File) =
            withFtp(host, port, user, pass) { ftp ->
                FileInputStream(src).use { inp ->
                    if (!ftp.storeFile(remotePath, inp)) throw IllegalStateException("FTP 上传失败")
                }
            }

        fun mkdir(host: String, port: Int, user: String, pass: String, remotePath: String) =
            withFtp(host, port, user, pass) { ftp -> ftp.makeDirectory(remotePath) }

        fun delete(host: String, port: Int, user: String, pass: String, remotePath: String, isDir: Boolean) =
            withFtp(host, port, user, pass) { ftp ->
                if (isDir) ftp.removeDirectory(remotePath) else ftp.deleteFile(remotePath)
            }
    }

    object SftpClientHelper {
        private inline fun <T> withSftp(host: String, port: Int, user: String, pass: String, block: (ChannelSftp) -> T): T {
            val jsch = JSch()
            val session = jsch.getSession(user, host, port).apply {
                setPassword(pass)
                setConfig(Properties().apply { put("StrictHostKeyChecking", "no") })
                timeout = 10000
                connect()
            }
            val ch = (session.openChannel("sftp") as ChannelSftp).apply { connect(10000) }
            return try { block(ch) } finally { runCatching { ch.disconnect(); session.disconnect() } }
        }

        fun list(host: String, port: Int, user: String, pass: String, dir: String): List<RemoteEntry> =
            withSftp(host, port, user, pass) { ch ->
                val target = dir.ifBlank { "/" }
                @Suppress("UNCHECKED_CAST")
                val entries = ch.ls(target) as java.util.Vector<ChannelSftp.LsEntry>
                entries.filter { it.filename != "." && it.filename != ".." }.map { e ->
                    val full = if (target.endsWith("/")) "$target${e.filename}" else "$target/${e.filename}"
                    RemoteEntry(e.filename, full, e.attrs.isDir, e.attrs.size)
                }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            }

        fun download(host: String, port: Int, user: String, pass: String, remotePath: String, dest: File) =
            withSftp(host, port, user, pass) { ch -> ch.get(remotePath, dest.absolutePath) }

        fun upload(host: String, port: Int, user: String, pass: String, remotePath: String, src: File) =
            withSftp(host, port, user, pass) { ch -> ch.put(src.absolutePath, remotePath) }

        fun mkdir(host: String, port: Int, user: String, pass: String, remotePath: String) =
            withSftp(host, port, user, pass) { ch -> ch.mkdir(remotePath) }

        fun delete(host: String, port: Int, user: String, pass: String, remotePath: String, isDir: Boolean) =
            withSftp(host, port, user, pass) { ch -> if (isDir) ch.rmdir(remotePath) else ch.rm(remotePath) }
    }

    object SmbClientHelper {
        private inline fun <T> withSmb(host: String, shareName: String, user: String, pass: String, block: (DiskShare) -> T): T {
            val client = SMBClient()
            return client.use { c ->
                c.connect(host).use { conn ->
                    val auth = if (user.isBlank()) AuthenticationContext.anonymous()
                    else AuthenticationContext(user, pass.toCharArray(), null)
                    conn.authenticate(auth).use { session ->
                        (session.connectShare(shareName) as DiskShare).use { share -> block(share) }
                    }
                }
            }
        }

        fun list(host: String, shareName: String, user: String, pass: String, dir: String): List<RemoteEntry> =
            withSmb(host, shareName, user, pass) { share ->
                val cleanDir = dir.trim('/').replace('/', '\\')
                share.list(cleanDir).filter { it.fileName != "." && it.fileName != ".." }.map { info ->
                    val isDir = (info.fileAttributes and 0x10L) != 0L
                    val rel = if (cleanDir.isEmpty()) info.fileName else "$cleanDir\\${info.fileName}"
                    RemoteEntry(info.fileName, rel, isDir, info.endOfFile)
                }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            }

        fun download(host: String, shareName: String, user: String, pass: String, remotePath: String, dest: File) =
            withSmb(host, shareName, user, pass) { share ->
                share.openFile(
                    remotePath,
                    EnumSet.of(AccessMask.GENERIC_READ),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                ).use { rf ->
                    rf.inputStream.use { inp -> FileOutputStream(dest).use { out -> inp.copyTo(out) } }
                }
            }

        fun upload(host: String, shareName: String, user: String, pass: String, remotePath: String, src: File) =
            withSmb(host, shareName, user, pass) { share ->
                share.openFile(
                    remotePath,
                    EnumSet.of(AccessMask.GENERIC_WRITE),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    null
                ).use { rf ->
                    rf.outputStream.use { out -> FileInputStream(src).use { inp -> inp.copyTo(out) } }
                }
            }

        fun mkdir(host: String, shareName: String, user: String, pass: String, remotePath: String) =
            withSmb(host, shareName, user, pass) { share -> share.mkdir(remotePath) }

        fun delete(host: String, shareName: String, user: String, pass: String, remotePath: String, isDir: Boolean) =
            withSmb(host, shareName, user, pass) { share ->
                if (isDir) share.rmdir(remotePath, true) else share.rm(remotePath)
            }
    }
}
