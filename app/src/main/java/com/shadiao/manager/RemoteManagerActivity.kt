package com.shadiao.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.remote.RemoteFileManager
import com.shadiao.manager.settings.ThemeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL

class RemoteManagerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_LOCAL_DIR = "extra_local_dir"
    }

    private enum class Proto { HTTP, WEBDAV, FTP, SFTP, SMB }

    private var lanServer: RemoteFileManager.LanHttpServer? = null
    private lateinit var localDir: File
    private var activeProto = Proto.HTTP
    private var currentPath: String = ""
    private val remoteEntries = mutableListOf<RemoteFileManager.RemoteEntry>()
    private lateinit var remoteAdapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = ThemeHelper.isDarkMode(this)
        localDir = File(intent.getStringExtra(EXTRA_LOCAL_DIR) ?: filesDir.absolutePath)
        if (!localDir.exists()) localDir = filesDir

        val prefs = getSharedPreferences("remote_prefs", Context.MODE_PRIVATE)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(if (dark) "#12151B" else "#F4F6FA"))
            setPadding(pad, pad, pad, pad)
        }

        val titleTv = TextView(this).apply {
            text = "远程文件管理（HTTP / WebDAV / FTP / SFTP / SMB）"
            textSize = 17f
            setTextColor(Color.parseColor(if (dark) "#E6E9EF" else "#1E293B"))
        }
        val localTv = TextView(this).apply {
            text = "本地目录：${localDir.absolutePath}"
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, (2 * d).toInt(), 0, (8 * d).toInt())
        }
        root.addView(titleTv)
        root.addView(localTv)

        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnHttp = Button(this).apply { text = "HTTP"; textSize = 11.5f }
        val btnDav = Button(this).apply { text = "WebDAV"; textSize = 11.5f }
        val btnFtp = Button(this).apply { text = "FTP"; textSize = 11.5f }
        val btnSftp = Button(this).apply { text = "SFTP"; textSize = 11.5f }
        val btnSmb = Button(this).apply { text = "SMB"; textSize = 11.5f }
        listOf(btnHttp, btnDav, btnFtp, btnSftp, btnSmb).forEach {
            tabRow.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabRow)

        val httpPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        val tvHttpUrl = TextView(this).apply {
            text = "服务未启动"
            textSize = 15f
            setTextColor(Color.parseColor("#1D4ED8"))
            setPadding(0, (6 * d).toInt(), 0, (8 * d).toInt())
        }
        val httpBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnToggleHttp = Button(this).apply { text = "启动局域网服务" }
        val btnCopyUrl = Button(this).apply { text = "复制网址" }
        httpBtnRow.addView(btnToggleHttp, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        httpBtnRow.addView(btnCopyUrl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val tvHttpLog = TextView(this).apply {
            text = "提示：手机与电脑连在同一 Wi-Fi 后点击启动，电脑浏览器打开地址即可互传文件。"
            textSize = 12.5f
            setTextColor(Color.parseColor(if (dark) "#9AA4B2" else "#475569"))
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        httpPanel.addView(tvHttpUrl)
        httpPanel.addView(httpBtnRow)
        httpPanel.addView(tvHttpLog)

        val clientPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        val etHostOrUrl = EditText(this).apply {
            setTextColor(Color.parseColor(if (dark) "#E6E9EF" else "#1E293B"))
        }
        val rowPortShare = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val etPortOrShare = EditText(this).apply {
            setTextColor(Color.parseColor(if (dark) "#E6E9EF" else "#1E293B"))
        }
        val etRemoteDir = EditText(this).apply {
            hint = "远程路径（如 /）"
            setTextColor(Color.parseColor(if (dark) "#E6E9EF" else "#1E293B"))
        }
        rowPortShare.addView(etPortOrShare, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rowPortShare.addView(etRemoteDir, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f))

        val rowCred = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val etUser = EditText(this).apply {
            hint = "用户名"
            setTextColor(Color.parseColor(if (dark) "#E6E9EF" else "#1E293B"))
        }
        val etPass = EditText(this).apply {
            hint = "密码"
            setTextColor(Color.parseColor(if (dark) "#E6E9EF" else "#1E293B"))
        }
        rowCred.addView(etUser, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rowCred.addView(etPass, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnConnect = Button(this).apply { text = "连接" }
        val btnUp = Button(this).apply { text = "上级" }
        val btnUpload = Button(this).apply { text = "上传" }
        val btnMkdir = Button(this).apply { text = "新建" }
        listOf(btnConnect, btnUp, btnUpload, btnMkdir).forEach {
            actionRow.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        val listView = ListView(this)
        remoteAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        listView.adapter = remoteAdapter

        clientPanel.addView(etHostOrUrl)
        clientPanel.addView(rowPortShare)
        clientPanel.addView(rowCred)
        clientPanel.addView(actionRow)
        clientPanel.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(httpPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(clientPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        fun switchProto(p: Proto) {
            activeProto = p
            remoteEntries.clear()
            remoteAdapter.clear()
            remoteAdapter.notifyDataSetChanged()
            if (p == Proto.HTTP) {
                httpPanel.visibility = View.VISIBLE
                clientPanel.visibility = View.GONE
            } else {
                httpPanel.visibility = View.GONE
                clientPanel.visibility = View.VISIBLE
                val k = p.name.lowercase()
                when (p) {
                    Proto.WEBDAV -> {
                        etHostOrUrl.hint = "WebDAV 地址（如 https://dav.example.com/dav/）"
                        etPortOrShare.visibility = View.GONE
                        etRemoteDir.visibility = View.GONE
                    }
                    Proto.FTP -> {
                        etHostOrUrl.hint = "FTP 主机 IP / 域名"
                        etPortOrShare.visibility = View.VISIBLE
                        etPortOrShare.hint = "端口 (21)"
                        etRemoteDir.visibility = View.VISIBLE
                    }
                    Proto.SFTP -> {
                        etHostOrUrl.hint = "SFTP 主机 IP / 域名"
                        etPortOrShare.visibility = View.VISIBLE
                        etPortOrShare.hint = "端口 (22)"
                        etRemoteDir.visibility = View.VISIBLE
                    }
                    Proto.SMB -> {
                        etHostOrUrl.hint = "SMB 主机 IP（如 192.168.1.10）"
                        etPortOrShare.visibility = View.VISIBLE
                        etPortOrShare.hint = "共享名 (如 Public)"
                        etRemoteDir.visibility = View.VISIBLE
                    }
                    else -> {}
                }
                etHostOrUrl.setText(prefs.getString("${k}_host", ""))
                etPortOrShare.setText(prefs.getString("${k}_port", when (p) {
                    Proto.FTP -> "21"; Proto.SFTP -> "22"; else -> ""
                }))
                etRemoteDir.setText(prefs.getString("${k}_dir", if (p == Proto.SMB) "" else "/"))
                etUser.setText(prefs.getString("${k}_user", ""))
                etPass.setText(prefs.getString("${k}_pass", ""))
            }
        }

        btnHttp.setOnClickListener { switchProto(Proto.HTTP) }
        btnDav.setOnClickListener { switchProto(Proto.WEBDAV) }
        btnFtp.setOnClickListener { switchProto(Proto.FTP) }
        btnSftp.setOnClickListener { switchProto(Proto.SFTP) }
        btnSmb.setOnClickListener { switchProto(Proto.SMB) }

        btnToggleHttp.setOnClickListener {
            val srv = lanServer
            if (srv != null && srv.isRunning()) {
                srv.stop(); lanServer = null
                tvHttpUrl.text = "服务已停止"; btnToggleHttp.text = "启动局域网服务"
            } else {
                val newSrv = RemoteFileManager.LanHttpServer(localDir, 8080) { msg ->
                    runOnUiThread { tvHttpLog.text = "$msg\n${tvHttpLog.text}".take(1200) }
                }
                val port = newSrv.start()
                lanServer = newSrv
                tvHttpUrl.text = "http://${RemoteFileManager.getLocalWifiIpAddress()}:$port"
                btnToggleHttp.text = "停止局域网服务"
            }
        }

        btnCopyUrl.setOnClickListener {
            val txt = tvHttpUrl.text.toString()
            if (!txt.startsWith("http")) return@setOnClickListener
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("http_url", txt))
            Toast.makeText(this, "已复制：$txt", Toast.LENGTH_SHORT).show()
        }

        fun refreshRemote(overridePath: String? = null) {
            val host = etHostOrUrl.text.toString().trim()
            val portOrShare = etPortOrShare.text.toString().trim()
            val dir = overridePath ?: etRemoteDir.text.toString().trim()
            val user = etUser.text.toString()
            val pass = etPass.text.toString()
            if (host.isEmpty()) {
                Toast.makeText(this, "请输入地址或主机", Toast.LENGTH_SHORT).show()
                return
            }
            val k = activeProto.name.lowercase()
            prefs.edit().putString("${k}_host", host).putString("${k}_port", portOrShare)
                .putString("${k}_dir", dir).putString("${k}_user", user).putString("${k}_pass", pass).apply()

            currentPath = if (activeProto == Proto.WEBDAV) {
                if (host.endsWith("/")) host else "$host/"
            } else dir

            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        when (activeProto) {
                            Proto.WEBDAV -> RemoteFileManager.WebDavClient.propfind(currentPath, user, pass)
                            Proto.FTP -> RemoteFileManager.FtpClientHelper.list(host, portOrShare.toIntOrNull() ?: 21, user, pass, currentPath)
                            Proto.SFTP -> RemoteFileManager.SftpClientHelper.list(host, portOrShare.toIntOrNull() ?: 22, user, pass, currentPath)
                            Proto.SMB -> RemoteFileManager.SmbClientHelper.list(host, portOrShare, user, pass, currentPath)
                            else -> emptyList()
                        }
                    }
                }
                res.onSuccess { list ->
                    remoteEntries.clear()
                    remoteEntries.addAll(list)
                    remoteAdapter.clear()
                    remoteAdapter.addAll(list.map { if (it.isDirectory) "📁 ${it.name}" else "📄 ${it.name} (${it.sizeBytes} B)" })
                    remoteAdapter.notifyDataSetChanged()
                }.onFailure { err ->
                    Toast.makeText(this@RemoteManagerActivity, "连接失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        btnConnect.setOnClickListener { refreshRemote() }
        btnUp.setOnClickListener {
            if (activeProto == Proto.WEBDAV) {
                val p = currentPath.trimEnd('/').substringBeforeLast('/') + "/"
                if (p.startsWith("http")) { etHostOrUrl.setText(p); refreshRemote(p) }
            } else {
                val sep = if (activeProto == Proto.SMB) "\\" else "/"
                val parent = currentPath.trimEnd('/', '\\').substringBeforeLast(sep, "")
                val next = if (activeProto == Proto.SMB) parent else parent.ifEmpty { "/" }
                etRemoteDir.setText(next)
                refreshRemote(next)
            }
        }

        btnMkdir.setOnClickListener {
            val input = EditText(this).apply { hint = "新建文件夹名称" }
            AlertDialog.Builder(this)
                .setTitle("新建远程目录")
                .setView(input)
                .setPositiveButton("创建") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isEmpty()) return@setPositiveButton
                    val host = etHostOrUrl.text.toString().trim()
                    val ps = etPortOrShare.text.toString().trim()
                    val u = etUser.text.toString(); val p = etPass.text.toString()
                    lifecycleScope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                when (activeProto) {
                                    Proto.WEBDAV -> RemoteFileManager.WebDavClient.mkcol("$currentPath$name/", u, p)
                                    Proto.FTP -> RemoteFileManager.FtpClientHelper.mkdir(host, ps.toIntOrNull() ?: 21, u, p, "${currentPath.trimEnd('/')}/$name")
                                    Proto.SFTP -> RemoteFileManager.SftpClientHelper.mkdir(host, ps.toIntOrNull() ?: 22, u, p, "${currentPath.trimEnd('/')}/$name")
                                    Proto.SMB -> RemoteFileManager.SmbClientHelper.mkdir(host, ps, u, p, if (currentPath.isBlank()) name else "$currentPath\\$name")
                                    else -> {}
                                }
                            }
                        }
                        res.onSuccess { refreshRemote(currentPath) }
                            .onFailure { Toast.makeText(this@RemoteManagerActivity, it.message, Toast.LENGTH_SHORT).show() }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        btnUpload.setOnClickListener {
            val files = (localDir.listFiles()?.filter { it.isFile } ?: emptyList()).sortedBy { it.name.lowercase() }
            if (files.isEmpty()) { Toast.makeText(this, "当前本地目录没有文件", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            AlertDialog.Builder(this)
                .setTitle("选择本地文件上传")
                .setItems(files.map { it.name }.toTypedArray()) { _, which ->
                    val f = files[which]
                    val host = etHostOrUrl.text.toString().trim()
                    val ps = etPortOrShare.text.toString().trim()
                    val u = etUser.text.toString(); val p = etPass.text.toString()
                    lifecycleScope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                when (activeProto) {
                                    Proto.WEBDAV -> RemoteFileManager.WebDavClient.upload("$currentPath${f.name}", u, p, f)
                                    Proto.FTP -> RemoteFileManager.FtpClientHelper.upload(host, ps.toIntOrNull() ?: 21, u, p, "${currentPath.trimEnd('/')}/${f.name}", f)
                                    Proto.SFTP -> RemoteFileManager.SftpClientHelper.upload(host, ps.toIntOrNull() ?: 22, u, p, "${currentPath.trimEnd('/')}/${f.name}", f)
                                    Proto.SMB -> RemoteFileManager.SmbClientHelper.upload(host, ps, u, p, if (currentPath.isBlank()) f.name else "$currentPath\\${f.name}", f)
                                    else -> {}
                                }
                            }
                        }
                        res.onSuccess {
                            Toast.makeText(this@RemoteManagerActivity, "上传成功：${f.name}", Toast.LENGTH_SHORT).show()
                            refreshRemote(currentPath)
                        }.onFailure { Toast.makeText(this@RemoteManagerActivity, it.message, Toast.LENGTH_LONG).show() }
                    }
                }.show()
        }

        listView.setOnItemClickListener { _, _, pos, _ ->
            val entry = remoteEntries.getOrNull(pos) ?: return@setOnItemClickListener
            val host = etHostOrUrl.text.toString().trim()
            val ps = etPortOrShare.text.toString().trim()
            val u = etUser.text.toString(); val p = etPass.text.toString()
            if (entry.isDirectory) {
                if (activeProto == Proto.WEBDAV) {
                    val full = URL(URL(currentPath), entry.pathOrHref).toString()
                    etHostOrUrl.setText(full); refreshRemote(full)
                } else {
                    etRemoteDir.setText(entry.pathOrHref); refreshRemote(entry.pathOrHref)
                }
            } else {
                val dest = File(localDir, entry.name)
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            when (activeProto) {
                                Proto.WEBDAV -> RemoteFileManager.WebDavClient.download(URL(URL(currentPath), entry.pathOrHref).toString(), u, p, dest)
                                Proto.FTP -> RemoteFileManager.FtpClientHelper.download(host, ps.toIntOrNull() ?: 21, u, p, entry.pathOrHref, dest)
                                Proto.SFTP -> RemoteFileManager.SftpClientHelper.download(host, ps.toIntOrNull() ?: 22, u, p, entry.pathOrHref, dest)
                                Proto.SMB -> RemoteFileManager.SmbClientHelper.download(host, ps, u, p, entry.pathOrHref, dest)
                                else -> {}
                            }
                        }
                    }
                    res.onSuccess { Toast.makeText(this@RemoteManagerActivity, "已下载：${dest.name}", Toast.LENGTH_SHORT).show() }
                        .onFailure { Toast.makeText(this@RemoteManagerActivity, it.message, Toast.LENGTH_LONG).show() }
                }
            }
        }

        listView.setOnItemLongClickListener { _, _, pos, _ ->
            val entry = remoteEntries.getOrNull(pos) ?: return@setOnItemLongClickListener true
            val host = etHostOrUrl.text.toString().trim()
            val ps = etPortOrShare.text.toString().trim()
            val u = etUser.text.toString(); val p = etPass.text.toString()
            AlertDialog.Builder(this)
                .setTitle("删除远程项目？")
                .setMessage(entry.name)
                .setPositiveButton("删除") { _, _ ->
                    lifecycleScope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                when (activeProto) {
                                    Proto.WEBDAV -> RemoteFileManager.WebDavClient.delete(URL(URL(currentPath), entry.pathOrHref).toString(), u, p)
                                    Proto.FTP -> RemoteFileManager.FtpClientHelper.delete(host, ps.toIntOrNull() ?: 21, u, p, entry.pathOrHref, entry.isDirectory)
                                    Proto.SFTP -> RemoteFileManager.SftpClientHelper.delete(host, ps.toIntOrNull() ?: 22, u, p, entry.pathOrHref, entry.isDirectory)
                                    Proto.SMB -> RemoteFileManager.SmbClientHelper.delete(host, ps, u, p, entry.pathOrHref, entry.isDirectory)
                                    else -> {}
                                }
                            }
                        }
                        res.onSuccess { refreshRemote(currentPath) }
                            .onFailure { Toast.makeText(this@RemoteManagerActivity, it.message, Toast.LENGTH_SHORT).show() }
                    }
                }.setNegativeButton("取消", null).show()
            true
        }
    }

    override fun onDestroy() {
        lanServer?.stop()
        super.onDestroy()
    }
}
