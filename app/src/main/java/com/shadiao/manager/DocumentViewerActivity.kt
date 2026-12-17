package com.shadiao.manager

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.Html
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.content.ContentValues
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import java.io.ByteArrayInputStream
import android.webkit.WebResourceResponse
import android.webkit.WebResourceRequest
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.DocumentFormatHelper
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.settings.AppRuntimeLogger
import com.shadiao.manager.settings.ThemeHelper
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class DocumentViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_DOC_MODE = "doc_mode" // pdf | sqlite | font | markdown | html | csv
        const val EXTRA_DISPLAY_TITLE = "display_title"
        const val EXTRA_CAN_EDIT_SOURCE = "can_edit_source"

        const val MODE_PDF = "pdf"
        const val MODE_SQLITE = "sqlite"
        const val MODE_FONT = "font"
        const val MODE_MARKDOWN = "markdown"
        const val MODE_HTML = "html"
        const val MODE_CSV = "csv"
        const val MODE_SVG = "svg"
    }

    private lateinit var targetFile: File
    private lateinit var titleTv: TextView
    private lateinit var subtitleTv: TextView
    private lateinit var rootFrame: android.widget.FrameLayout
    private lateinit var topBarView: LinearLayout
    private lateinit var bodyContainer: LinearLayout
    private var isFullscreenMode = false
    private var exitFullscreenBadge: TextView? = null
    private var htmlToolbarView: LinearLayout? = null

    // PDF resources
    private var pdfPfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfPageIndex = 0
    private var pdfBitmap: Bitmap? = null

    // SQLite resources
    private class UnifiedSqliteDb(
        private val plainDb: SQLiteDatabase? = null,
        private val cipherDb: net.zetetic.database.sqlcipher.SQLiteDatabase? = null
    ) {
        fun rawQuery(sql: String): android.database.Cursor =
            plainDb?.rawQuery(sql, null) ?: cipherDb!!.rawQuery(sql, null as Array<String>?)
        fun execSQL(sql: String) {
            if (plainDb != null) plainDb.execSQL(sql) else cipherDb!!.execSQL(sql)
        }
        fun beginTransaction() {
            if (plainDb != null) plainDb.beginTransaction() else cipherDb!!.beginTransaction()
        }
        fun setTransactionSuccessful() {
            if (plainDb != null) plainDb.setTransactionSuccessful() else cipherDb!!.setTransactionSuccessful()
        }
        fun endTransaction() {
            if (plainDb != null) plainDb.endTransaction() else cipherDb!!.endTransaction()
        }
        fun insertOrThrow(table: String, cv: ContentValues) {
            if (plainDb != null) plainDb.insertOrThrow(table, null, cv)
            else cipherDb!!.insert(table, android.database.sqlite.SQLiteDatabase.CONFLICT_ABORT, cv)
        }
        fun update(table: String, cv: ContentValues, whereClause: String, whereArgs: Array<String>) {
            if (plainDb != null) plainDb.update(table, cv, whereClause, whereArgs)
            else cipherDb!!.update(table, android.database.sqlite.SQLiteDatabase.CONFLICT_ABORT, cv, whereClause, whereArgs)
        }
        fun delete(table: String, whereClause: String, whereArgs: Array<String>) {
            if (plainDb != null) plainDb.delete(table, whereClause, whereArgs)
            else cipherDb!!.delete(table, whereClause, whereArgs)
        }
        fun close() {
            plainDb?.close()
            cipherDb?.close()
        }
    }

    private var sqliteDb: UnifiedSqliteDb? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
        targetFile = File(path)
        if (!targetFile.exists() || !targetFile.isFile) {
            Toast.makeText(this, "文件不存在或无法读取", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val mode = intent.getStringExtra(EXTRA_DOC_MODE) ?: when (FileTypeDetector.detect(targetFile.name)) {
            BuiltInFileKind.PDF -> MODE_PDF
            BuiltInFileKind.SQLITE -> MODE_SQLITE
            BuiltInFileKind.FONT -> MODE_FONT
            BuiltInFileKind.MARKDOWN -> MODE_MARKDOWN
            BuiltInFileKind.HTML -> MODE_HTML
            BuiltInFileKind.CSV -> MODE_CSV
            BuiltInFileKind.SVG -> MODE_SVG
            else -> if (targetFile.name.endsWith(".svg", true)) MODE_SVG else MODE_HTML
        }

        buildLayout(mode)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreenMode) {
                    setDocumentFullscreen(false)
                    Toast.makeText(this@DocumentViewerActivity, "已退出全屏", Toast.LENGTH_SHORT).show()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        when (mode) {
            MODE_PDF -> initPdfViewer()
            MODE_SQLITE -> initSqliteViewer()
            MODE_FONT -> initFontPreviewer()
            MODE_MARKDOWN -> initMarkdownViewer()
            MODE_HTML -> initHtmlViewer()
            MODE_CSV -> initCsvViewer()
            MODE_SVG -> initSvgViewer()
        }
    }

    private fun buildLayout(mode: String) {
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(if (ThemeHelper.isDarkMode(this@DocumentViewerActivity)) "#121418" else "#FFFFFF"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#2B3440"))
            setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
        }

        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            setOnClickListener { finish() }
        }
        topBar.addView(btnBack)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleTv = TextView(this).apply {
            text = intent.getStringExtra(EXTRA_DISPLAY_TITLE)?.takeIf { it.isNotBlank() } ?: targetFile.name
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        subtitleTv = TextView(this).apply {
            text = "${mode.uppercase(Locale.ROOT)} · ${formatBytes(targetFile.length())}"
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
            maxLines = 1
        }
        titleCol.addView(titleTv)
        titleCol.addView(subtitleTv)
        topBar.addView(titleCol)

        val canEditSource = intent.getBooleanExtra(EXTRA_CAN_EDIT_SOURCE, true)
        if (canEditSource && (mode == MODE_MARKDOWN || mode == MODE_HTML || mode == MODE_CSV)) {
            val btnEdit = TextView(this).apply {
                text = "源码"
                textSize = 13f
                setTextColor(Color.parseColor("#80CBC4"))
                setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
                setOnClickListener {
                    val textContent = runCatching { targetFile.readText() }.getOrElse { "" }
                    startActivity(
                        Intent(this@DocumentViewerActivity, CodeEditorActivity::class.java).apply {
                            putExtra(CodeEditorActivity.EXTRA_TITLE, targetFile.name)
                            putExtra(CodeEditorActivity.EXTRA_CONTENT, textContent)
                            putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, targetFile.absolutePath)
                        }
                    )
                }
            }
            topBar.addView(btnEdit)
        }

        val btnSys = TextView(this).apply {
            text = "系统打开"
            textSize = 13f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            setOnClickListener { MtDialogs.openWithSystem(this@DocumentViewerActivity, targetFile) }
        }
        topBar.addView(btnSys)
        root.addView(topBar)

        bodyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        topBarView = topBar
        root.addView(bodyContainer)
        rootFrame = android.widget.FrameLayout(this).apply {
            addView(root, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        setContentView(rootFrame)
    }

    private fun setDocumentFullscreen(enable: Boolean) {
        isFullscreenMode = enable
        topBarView.visibility = if (enable) View.GONE else View.VISIBLE
        htmlToolbarView?.visibility = if (enable) View.GONE else View.VISIBLE
        val controller = androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
        if (enable) {
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            Toast.makeText(this, "已进入全屏，手势返回可退出全屏", Toast.LENGTH_SHORT).show()
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun initPdfViewer() {
        val d = resources.displayMetrics.density
        runCatching {
            val pfd = ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            pdfPfd = pfd
            pdfRenderer = renderer
            val pageCount = renderer.pageCount
            if (pageCount <= 0) {
                Toast.makeText(this, "PDF 页面数为 0", Toast.LENGTH_SHORT).show()
                return
            }

            val scroll = ScrollView(this).apply {
                setBackgroundColor(Color.parseColor("#424242"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }
            val pageIv = ImageView(this).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            }
            scroll.addView(pageIv)
            bodyContainer.addView(scroll)

            val navBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#F5F5F5"))
                setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            }
            val pageLabel = TextView(this).apply {
                textSize = 14f
                setTextColor(Color.parseColor("#212121"))
                setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            }

            fun renderPage(idx: Int) {
                pdfPageIndex = idx.coerceIn(0, pageCount - 1)
                subtitleTv.text = "PDF · 第 ${pdfPageIndex + 1}/$pageCount 页 · ${formatBytes(targetFile.length())}"
                pageLabel.text = "${pdfPageIndex + 1} / $pageCount"
                val page = renderer.openPage(pdfPageIndex)
                val targetW = (resources.displayMetrics.widthPixels * 1.5f).toInt().coerceAtLeast(1080)
                val targetH = (targetW * page.height.toFloat() / page.width.toFloat()).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                pdfBitmap?.recycle()
                pdfBitmap = bmp
                pageIv.setImageBitmap(bmp)
                scroll.scrollTo(0, 0)
            }

            val btnPrev = Button(this).apply {
                text = "上一页"
                setOnClickListener {
                    if (pdfPageIndex > 0) renderPage(pdfPageIndex - 1)
                }
            }
            val btnNext = Button(this).apply {
                text = "下一页"
                setOnClickListener {
                    if (pdfPageIndex < pageCount - 1) renderPage(pdfPageIndex + 1)
                }
            }
            pageLabel.setOnClickListener {
                val input = EditText(this).apply {
                    hint = "输入页码 (1-$pageCount)"
                    inputType = android.text.InputType.TYPE_CLASS_NUMBER
                }
                AlertDialog.Builder(this)
                    .setTitle("跳转到页码")
                    .setView(input)
                    .setPositiveButton("跳转") { _, _ ->
                        val p = input.text.toString().toIntOrNull()
                        if (p != null) renderPage(p - 1)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }

            navBar.addView(btnPrev)
            navBar.addView(pageLabel)
            navBar.addView(btnNext)
            bodyContainer.addView(navBar)

            renderPage(0)
        }.onFailure { err ->
            AppRuntimeLogger.e("DocumentViewer", "PDF 打开失败: ${targetFile.name}", err)
            showFallbackError("PDF 解析失败：${err.message}")
        }
    }

    private fun showEncryptedSqliteDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (4 * d).toInt())
        }
        val input = EditText(this).apply {
            hint = "输入 SQLCipher / WCDB 密码（文本或64位Hex）"
            isSingleLine = true
        }
        val cbWcdb = android.widget.CheckBox(this).apply {
            text = "WCDB / SQLCipher 3.x 兼容模式"
        }
        box.addView(input)
        box.addView(cbWcdb)

        AlertDialog.Builder(this)
            .setTitle("解密 SQLCipher / WCDB 数据库")
            .setMessage("检测到加密数据库头，请输入密码尝试直接解密浏览与编辑：")
            .setView(box)
            .setPositiveButton("解密打开") { _, _ ->
                val rawKey = input.text?.toString().orEmpty().trim()
                if (rawKey.isEmpty()) {
                    Toast.makeText(this, "请输入密码", Toast.LENGTH_SHORT).show()
                    showEncryptedSqliteDialog()
                    return@setPositiveButton
                }
                openEncryptedWithSqlCipher(rawKey, cbWcdb.isChecked)
            }
            .setNeutralButton("Hex 视图") { _, _ ->
                startActivity(Intent(this, HexEditorActivity::class.java).apply {
                    putExtra(HexEditorActivity.EXTRA_FILE_PATH, targetFile.absolutePath)
                })
                finish()
            }
            .setNegativeButton("关闭") { _, _ -> finish() }
            .show()
    }

    private fun openEncryptedWithSqlCipher(rawKey: String, compat3: Boolean) {
        runCatching {
            System.loadLibrary("sqlcipher")
            val hook = object : net.zetetic.database.sqlcipher.SQLiteDatabaseHook {
                override fun preKey(connection: net.zetetic.database.sqlcipher.SQLiteConnection) {
                }
                override fun postKey(connection: net.zetetic.database.sqlcipher.SQLiteConnection) {
                    if (compat3) {
                        connection.execute("PRAGMA cipher_compatibility = 3;", null, null)
                    }
                }
            }
            val keyToUse = if (Regex("^[0-9a-fA-F]{64}$").matches(rawKey)) {
                "x'$rawKey'"
            } else {
                rawKey
            }
            val cdb = try {
                net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    targetFile.absolutePath,
                    keyToUse,
                    null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                    hook
                )
            } catch (_: Exception) {
                net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    targetFile.absolutePath,
                    keyToUse,
                    null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY,
                    hook
                )
            }
            cdb.rawQuery("SELECT count(*) FROM sqlite_master", null as Array<String>?).use { c ->
                if (!c.moveToFirst()) throw IllegalStateException("密钥验证失败")
            }
            val unified = UnifiedSqliteDb(cipherDb = cdb)
            bodyContainer.removeAllViews()
            renderSqliteDatabase(unified, isReadOnly = false, badge = if (compat3) "SQLCipher3/WCDB" else "SQLCipher")
        }.onFailure { err ->
            Toast.makeText(this, "解密失败（密码或兼容模式不匹配）：${err.message}", Toast.LENGTH_LONG).show()
            showEncryptedSqliteDialog()
        }
    }

    private fun initSqliteViewer() {
        runCatching {
            val headerBytes = ByteArray(16)
            targetFile.inputStream().use { it.read(headerBytes) }
            val headerStr = String(headerBytes, Charsets.US_ASCII)
            val looksStandardSqlite = headerStr.startsWith("SQLite format 3")

            var isReadOnly = false
            val rawDb = try {
                SQLiteDatabase.openDatabase(targetFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            } catch (_: Exception) {
                if (!looksStandardSqlite) {
                    showEncryptedSqliteDialog()
                    return
                }
                isReadOnly = true
                SQLiteDatabase.openDatabase(targetFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            }
            renderSqliteDatabase(UnifiedSqliteDb(plainDb = rawDb), isReadOnly = isReadOnly, badge = "SQLite")
        }.onFailure { err ->
            AppRuntimeLogger.e("DocumentViewer", "SQLite 打开失败: ${targetFile.name}", err)
            showFallbackError("SQLite 打开失败：${err.message}")
        }
    }

    private fun renderSqliteDatabase(db: UnifiedSqliteDb, isReadOnly: Boolean, badge: String) {
        val d = resources.displayMetrics.density
        runCatching {
            sqliteDb?.close()
            sqliteDb = db

            val tables = mutableListOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type IN ('table','view') ORDER BY name").use { c ->
                while (c.moveToNext()) {
                    tables.add(c.getString(0))
                }
            }

            if (tables.isEmpty()) {
                showFallbackError("该 SQLite 数据库不包含任何表")
                return
            }

            subtitleTv.text = "$badge · ${tables.size} 张表 · ${formatBytes(targetFile.length())}"

            val topSqlRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#F5F5F5"))
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
            }

            val tableBtn = Button(this).apply {
                text = "表: ${tables.first()}"
                textSize = 12.5f
            }
            val sqlInput = EditText(this).apply {
                hint = "输入 SQL（支持 SELECT / UPDATE / DELETE / INSERT）"
                textSize = 12.5f
                setSingleLine(true)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (6 * d).toInt()
                    marginEnd = (6 * d).toInt()
                }
            }
            val runBtn = Button(this).apply {
                text = "执行"
                textSize = 12.5f
            }
            val batchBtn = Button(this).apply {
                text = "批量SQL"
                textSize = 12f
            }
            topSqlRow.addView(tableBtn)
            topSqlRow.addView(sqlInput)
            topSqlRow.addView(runBtn)
            topSqlRow.addView(batchBtn)
            bodyContainer.addView(topSqlRow)

            val hScroll = HorizontalScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }
            val vScroll = ScrollView(this)
            val tableLayout = TableLayout(this).apply {
                setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            }
            vScroll.addView(tableLayout)
            hScroll.addView(vScroll)
            bodyContainer.addView(hScroll)

            var activeTable = tables.first()
            var reloadCurrent: (() -> Unit)? = null
            batchBtn.setOnClickListener {
                val scriptBox = EditText(this).apply {
                    hint = "输入多条 SQL 语句（分号 ; 分隔，事务原子执行）"
                    minLines = 5
                }
                AlertDialog.Builder(this)
                    .setTitle("批量执行 SQL 脚本")
                    .setView(scriptBox)
                    .setPositiveButton("事务执行") { _, _ ->
                        val stmts = scriptBox.text.toString().split(";").map { it.trim() }.filter { it.isNotEmpty() }
                        if (stmts.isEmpty()) return@setPositiveButton
                        runCatching {
                            db.beginTransaction()
                            try {
                                stmts.forEach { db.execSQL(it) }
                                db.setTransactionSuccessful()
                            } finally {
                                db.endTransaction()
                            }
                            Toast.makeText(this, "已事务执行 ${stmts.size} 条 SQL", Toast.LENGTH_SHORT).show()
                            reloadCurrent?.invoke()
                        }.onFailure { err ->
                            Toast.makeText(this, "SQL 执行失败（已回滚）：${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }

            fun openRowEditor(table: String, rowid: Long?, colNames: Array<String>, rowValues: List<String?>) {
                if (isReadOnly) {
                    Toast.makeText(this, "当前数据库只读，无法修改", Toast.LENGTH_SHORT).show()
                    return
                }
                val scroll = ScrollView(this)
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                }
                val inputs = mutableListOf<Pair<String, EditText>>()
                colNames.forEachIndexed { i, col ->
                    if (col == "_rowid_") return@forEachIndexed
                    box.addView(TextView(this).apply {
                        text = col
                        textSize = 12f
                        setTextColor(Color.parseColor("#64748B"))
                    })
                    val et = EditText(this).apply {
                        setText(rowValues.getOrNull(i).orEmpty())
                        textSize = 13f
                    }
                    inputs.add(col to et)
                    box.addView(et)
                }
                scroll.addView(box)
                val b = AlertDialog.Builder(this)
                    .setTitle(if (rowid == null) "新增记录 - $table" else "编辑记录 #$rowid - $table")
                    .setView(scroll)
                    .setPositiveButton("保存") { _, _ ->
                        val cv = ContentValues()
                        inputs.forEach { (col, et) -> cv.put(col, et.text?.toString() ?: "") }
                        runCatching {
                            if (rowid == null) {
                                db.insertOrThrow(table, cv)
                            } else {
                                db.update(table, cv, "rowid=?", arrayOf(rowid.toString()))
                            }
                        }.onSuccess {
                            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                            reloadCurrent?.invoke()
                        }.onFailure {
                            Toast.makeText(this, "保存失败：${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                if (rowid != null) {
                    b.setNeutralButton("删除") { _, _ ->
                        runCatching { db.delete(table, "rowid=?", arrayOf(rowid.toString())) }
                            .onSuccess {
                                Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
                                reloadCurrent?.invoke()
                            }
                            .onFailure { Toast.makeText(this, "删除失败：${it.message}", Toast.LENGTH_LONG).show() }
                    }
                }
                b.setNegativeButton("取消", null).show()
            }

            val addBtn = Button(this).apply {
                text = "+新增"
                textSize = 12f
                setOnClickListener {
                    runCatching {
                        db.rawQuery("PRAGMA table_info(\"$activeTable\")").use { c ->
                            val cols = mutableListOf<String>()
                            while (c.moveToNext()) cols.add(c.getString(1))
                            openRowEditor(activeTable, null, cols.toTypedArray(), emptyList())
                        }
                    }
                }
            }
            topSqlRow.addView(addBtn)

            fun runQuery(sql: String) {
                tableLayout.removeAllViews()
                val trimmed = sql.trim()
                val lower = trimmed.lowercase(Locale.ROOT)
                if (!lower.startsWith("select") && !lower.startsWith("pragma") && !lower.startsWith("explain")) {
                    runCatching { db.execSQL(trimmed) }
                        .onSuccess {
                            Toast.makeText(this, "SQL 执行成功", Toast.LENGTH_SHORT).show()
                            reloadCurrent?.invoke()
                        }
                        .onFailure { err ->
                            Toast.makeText(this, "SQL 错误：${err.message}", Toast.LENGTH_LONG).show()
                        }
                    return
                }
                runCatching {
                    db.rawQuery(trimmed).use { cursor ->
                        val colNames = cursor.columnNames
                        val rowidIdx = colNames.indexOf("_rowid_")
                        val headerRow = TableRow(this)
                        colNames.forEach { col ->
                            if (col != "_rowid_") headerRow.addView(makeCell(col, isHeader = true))
                        }
                        tableLayout.addView(headerRow)

                        var count = 0
                        while (cursor.moveToNext() && count < 300) {
                            val row = TableRow(this)
                            val rowVals = ArrayList<String?>(colNames.size)
                            val rid = if (rowidIdx >= 0 && !cursor.isNull(rowidIdx)) cursor.getLong(rowidIdx) else null
                            for (i in colNames.indices) {
                                val valStr = when (cursor.getType(i)) {
                                    android.database.Cursor.FIELD_TYPE_NULL -> "NULL"
                                    android.database.Cursor.FIELD_TYPE_BLOB -> "<BLOB ${cursor.getBlob(i).size}B>"
                                    else -> cursor.getString(i).orEmpty()
                                }
                                rowVals.add(if (cursor.getType(i) == android.database.Cursor.FIELD_TYPE_NULL) "" else cursor.getString(i))
                                if (colNames[i] != "_rowid_") row.addView(makeCell(valStr, isHeader = false))
                            }
                            if (rid != null) {
                                row.setOnClickListener { openRowEditor(activeTable, rid, colNames, rowVals) }
                            }
                            tableLayout.addView(row)
                            count++
                        }
                    }
                }.onFailure { err ->
                    Toast.makeText(this, "SQL 错误: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
            reloadCurrent = { runQuery("SELECT rowid AS _rowid_, * FROM \"$activeTable\" LIMIT 200") }

            tableBtn.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("选择数据表")
                    .setItems(tables.toTypedArray()) { _, which ->
                        val t = tables[which]
                        activeTable = t
                        tableBtn.text = "表: $t"
                        val q = "SELECT rowid AS _rowid_, * FROM \"$t\" LIMIT 200"
                        sqlInput.setText(q)
                        runQuery(q)
                    }
                    .show()
            }
            runBtn.setOnClickListener {
                val q = sqlInput.text.toString().trim()
                if (q.isNotEmpty()) runQuery(q)
            }

            val firstQuery = "SELECT rowid AS _rowid_, * FROM \"${tables.first()}\" LIMIT 200"
            sqlInput.setText(firstQuery)
            runQuery(firstQuery)
        }.onFailure { err ->
            AppRuntimeLogger.e("DocumentViewer", "SQLite 打开失败: ${targetFile.name}", err)
            showFallbackError("SQLite 打开失败：${err.message}")
        }
    }

    private fun initFontPreviewer() {
        val d = resources.displayMetrics.density
        runCatching {
            val tf = Typeface.createFromFile(targetFile)
            val scroll = ScrollView(this)
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((18 * d).toInt(), (18 * d).toInt(), (18 * d).toInt(), (18 * d).toInt())
            }

            val samples = listOf(
                14f to "14sp · 常用正文：SD管理器免费开源逆向工具 ABCDEFG abcdefg 0123456789",
                20f to "20sp · 标题示例：天行健，君子以自强不息。The quick brown fox jumps.",
                28f to "28sp · 大字预览：中文排版 1234567890 !@#\$%^&*()",
                40f to "40sp · 字体展示 Aa Bb Cc 中文"
            )
            samples.forEach { (sz, textStr) ->
                col.addView(TextView(this).apply {
                    text = textStr
                    textSize = sz
                    typeface = tf
                    setTextColor(Color.parseColor("#212121"))
                    setPadding(0, (10 * d).toInt(), 0, (14 * d).toInt())
                })
                col.addView(View(this).apply {
                    setBackgroundColor(Color.parseColor("#E0E0E0"))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                })
            }
            scroll.addView(col)
            bodyContainer.addView(scroll)
        }.onFailure { err ->
            AppRuntimeLogger.e("DocumentViewer", "字体预览失败: ${targetFile.name}", err)
            showFallbackError("字体文件解析失败：${err.message}")
        }
    }

    private fun initMarkdownViewer() {
        val d = resources.displayMetrics.density
        var zoomPercent = 100
        lateinit var webView: WebView

        val mdBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#F5F5F5"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
        }
        val tvZoom = TextView(this).apply {
            text = "100%"
            textSize = 13f
            setTextColor(Color.parseColor("#333333"))
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
        }
        fun applyZoom(next: Int) {
            zoomPercent = next.coerceIn(50, 250)
            tvZoom.text = "$zoomPercent%"
            webView.settings.textZoom = zoomPercent
        }
        mdBar.addView(TextView(this).apply {
            text = "－"
            textSize = 16f
            setTextColor(Color.parseColor("#333333"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            setOnClickListener { applyZoom(zoomPercent - 15) }
        })
        mdBar.addView(tvZoom)
        mdBar.addView(TextView(this).apply {
            text = "＋"
            textSize = 16f
            setTextColor(Color.parseColor("#333333"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            setOnClickListener { applyZoom(zoomPercent + 15) }
        })
        mdBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val btnMdMenu = TextView(this).apply {
            text = "更多 ⋮"
            textSize = 13.5f
            setTextColor(Color.parseColor("#1976D2"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        }
        mdBar.addView(btnMdMenu)
        htmlToolbarView = mdBar
        bodyContainer.addView(mdBar)

        webView = WebView(this).apply {
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
        }
        bodyContainer.addView(
            webView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        fun reloadMarkdown() {
            lifecycleScope.launch {
                val mdText = withContext(Dispatchers.IO) { runCatching { targetFile.readText() }.getOrElse { "" } }
                val html = DocumentFormatHelper.markdownToSimpleHtml(mdText)
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        }
        reloadMarkdown()

        btnMdMenu.setOnClickListener { anchor ->
            val popup = android.widget.PopupMenu(this, anchor)
            listOf("刷新", "搜索", "全屏", "编辑", "设置", "退出").forEach { popup.menu.add(it) }
            popup.setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "刷新" -> reloadMarkdown()
                    "搜索" -> {
                        val et = EditText(this).apply { hint = "输入搜索关键字" }
                        AlertDialog.Builder(this).setTitle("搜索 Markdown").setView(et)
                            .setPositiveButton("搜索") { _, _ ->
                                val q = et.text.toString()
                                if (q.isNotEmpty()) webView.findAllAsync(q)
                            }
                            .setNegativeButton("清除") { _, _ -> webView.clearMatches() }
                            .show()
                    }
                    "全屏" -> setDocumentFullscreen(!isFullscreenMode)
                    "编辑" -> {
                        val textContent = runCatching { targetFile.readText() }.getOrElse { "" }
                        startActivity(Intent(this, CodeEditorActivity::class.java).apply {
                            putExtra(CodeEditorActivity.EXTRA_TITLE, targetFile.name)
                            putExtra(CodeEditorActivity.EXTRA_CONTENT, textContent)
                            putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, targetFile.absolutePath)
                        })
                        finish()
                    }
                    "设置" -> showMarkdownOpenSettingDialog()
                    "退出" -> finish()
                }
                true
            }
            popup.show()
        }
    }

    private fun showMarkdownOpenSettingDialog() {
        val settings = com.shadiao.manager.settings.AppSettings(this)
        val options = arrayOf("每次询问", "直接编辑", "直接预览")
        val codes = arrayOf("ask", "edit", "preview")
        val currentIdx = codes.indexOf(settings.markdownOpenMode).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("点击 Markdown 文件时")
            .setSingleChoiceItems(options, currentIdx) { dlg, which ->
                settings.markdownOpenMode = codes[which]
                Toast.makeText(this, "已设为：${options[which]}", Toast.LENGTH_SHORT).show()
                dlg.dismiss()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun initHtmlViewer() {
        val d = resources.displayMetrics.density
        val consoleLogs = StringBuilder()
        var debugVisible = false
        var debugConsoleTv: TextView? = null
        lateinit var debugPanel: LinearLayout
        lateinit var webView: WebView

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
        }
        val btnReload = Button(this).apply {
            text = "刷新"
            textSize = 11.5f
            setOnClickListener { webView.reload() }
        }
        val btnDebug = Button(this).apply {
            text = "网页调试"
            textSize = 11.5f
            setOnClickListener {
                debugVisible = !debugVisible
                debugPanel.visibility = if (debugVisible) View.VISIBLE else View.GONE
            }
        }
        val btnFullscreen = Button(this).apply {
            text = "全屏"
            textSize = 11.5f
            setOnClickListener { setDocumentFullscreen(!isFullscreenMode) }
        }
        val btnHtmlSource = Button(this).apply {
            text = "源码"
            textSize = 11.5f
            setOnClickListener {
                val textContent = runCatching { targetFile.readText() }.getOrElse { "" }
                startActivity(Intent(this@DocumentViewerActivity, CodeEditorActivity::class.java).apply {
                    putExtra(CodeEditorActivity.EXTRA_TITLE, targetFile.name)
                    putExtra(CodeEditorActivity.EXTRA_CONTENT, textContent)
                    putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, targetFile.absolutePath)
                })
            }
        }
        toolbar.addView(btnReload)
        toolbar.addView(btnDebug)
        toolbar.addView(btnFullscreen)
        toolbar.addView(btnHtmlSource)
        htmlToolbarView = toolbar
        bodyContainer.addView(toolbar)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.allowFileAccess = true
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            setLayerType(View.LAYER_TYPE_HARDWARE, null)

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                    if (cm != null) {
                        consoleLogs.append("[${cm.messageLevel()}] ${cm.message()} (L${cm.lineNumber()})\n")
                        debugConsoleTv?.text = consoleLogs.toString()
                    }
                    return true
                }
            }
            setBackgroundColor(Color.parseColor("#03060D"))
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val reqUri = request?.url ?: return null
                    if (reqUri.host == "localfile.shadiao.app") {
                        val rel = Uri.decode(reqUri.path.orEmpty()).trimStart('/')
                        val baseDir = targetFile.parentFile ?: filesDir
                        val localTarget = if (rel.isEmpty() || rel == targetFile.name) {
                            targetFile
                        } else {
                            File(baseDir, rel).canonicalFile.takeIf {
                                it.path.startsWith(baseDir.canonicalPath) && it.isFile
                            }
                        }
                        if (localTarget != null && localTarget.isFile) {
                            val mime = when (localTarget.extension.lowercase()) {
                                "html", "htm" -> "text/html"
                                "js", "mjs" -> "application/javascript"
                                "css" -> "text/css"
                                "json" -> "application/json"
                                "svg" -> "image/svg+xml"
                                "png" -> "image/png"
                                "jpg", "jpeg" -> "image/jpeg"
                                "webp" -> "image/webp"
                                "wasm" -> "application/wasm"
                                else -> "application/octet-stream"
                            }
                            val headers = mapOf("Access-Control-Allow-Origin" to "*")
                            return WebResourceResponse(mime, "UTF-8", 200, "OK", headers, localTarget.inputStream())
                        }
                    }
                    return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    subtitleTv.text = "HTML · JS/3D动画已启用 · ${formatBytes(targetFile.length())}"
                }
            }
            loadUrl("https://localfile.shadiao.app/" + Uri.encode(targetFile.name))
        }
        bodyContainer.addView(
            webView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        debugPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (220 * d).toInt())
        }
        val evalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
        }
        val evalInput = EditText(this).apply {
            hint = "执行 JS（例如 document.title）"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val evalBtn = Button(this).apply {
            text = "运行"
            textSize = 11.5f
            setOnClickListener {
                val js = evalInput.text?.toString().orEmpty()
                if (js.isNotBlank()) {
                    webView.evaluateJavascript(js) { res ->
                        consoleLogs.append("> $js\n< $res\n")
                        debugConsoleTv?.text = consoleLogs.toString()
                    }
                }
            }
        }
        evalRow.addView(evalInput)
        evalRow.addView(evalBtn)
        debugPanel.addView(evalRow)

        val logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        debugConsoleTv = TextView(this).apply {
            text = "Console 就绪...\n"
            setTextColor(Color.parseColor("#E2E8F0"))
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            setTextIsSelectable(true)
        }
        logScroll.addView(debugConsoleTv!!)
        debugPanel.addView(logScroll)
        bodyContainer.addView(debugPanel)
    }

    private fun initSvgViewer() {
        val d = resources.displayMetrics.density
        var darkBg = false
        lateinit var webView: WebView
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
            setBackgroundColor(Color.parseColor("#1E293B"))
        }
        bar.addView(Button(this).apply {
            text = "切换白底/黑底"
            textSize = 12f
            setOnClickListener {
                darkBg = !darkBg
                val bg = if (darkBg) "#111827" else "#FFFFFF"
                val svgText = runCatching { targetFile.readText() }.getOrDefault("")
                val html = "<html><body style='margin:0;display:flex;align-items:center;justify-content:center;min-height:100vh;background:$bg;'>$svgText</body></html>"
                webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        })
        bodyContainer.addView(bar)
        val svgText = runCatching { targetFile.readText() }.getOrDefault("<p>SVG 读取失败</p>")
        webView = WebView(this).apply {
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            val html = "<html><body style='margin:0;display:flex;align-items:center;justify-content:center;min-height:100vh;background:#FFFFFF;'>$svgText</body></html>"
            loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
        subtitleTv.text = "SVG 矢量图 · ${formatBytes(targetFile.length())}"
        bodyContainer.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun initCsvViewer() {
        val d = resources.displayMetrics.density
        lifecycleScope.launch {
            val lines = withContext(Dispatchers.IO) {
                runCatching { targetFile.readLines().take(500) }.getOrElse { emptyList() }
            }
            if (lines.isEmpty()) {
                showFallbackError("CSV 文件为空")
                return@launch
            }
            val sep = if (targetFile.name.endsWith(".tsv", true)) '\t' else ','
            val hScroll = HorizontalScrollView(this@DocumentViewerActivity)
            val vScroll = ScrollView(this@DocumentViewerActivity)
            val table = TableLayout(this@DocumentViewerActivity).apply {
                setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            }
            lines.forEachIndexed { idx, line ->
                val row = TableRow(this@DocumentViewerActivity)
                DocumentFormatHelper.parseCsvLine(line, sep).forEach { cell ->
                    row.addView(makeCell(cell, isHeader = idx == 0))
                }
                table.addView(row)
            }
            vScroll.addView(table)
            hScroll.addView(vScroll)
            bodyContainer.addView(
                hScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    private fun parseCsvLine(line: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == sep && !inQuotes -> {
                    out.add(sb.toString())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString())
        return out
    }

    private fun makeCell(textValue: String, isHeader: Boolean): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = textValue
            textSize = 12.5f
            maxWidth = (240 * d).toInt()
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
            setBackgroundColor(Color.parseColor(if (isHeader) "#E3F2FD" else "#FFFFFF"))
            setTextColor(Color.parseColor(if (isHeader) "#0D47A1" else "#212121"))
            if (isHeader) setTypeface(null, Typeface.BOLD)
        }
    }

    private fun markdownToSimpleHtml(md: String): String {
        val sb = StringBuilder()
        sb.append("<html><head><meta name='viewport' content='width=device-width, initial-scale=1'>")
        sb.append("<style>body{font-family:sans-serif;padding:14px;line-height:1.6;color:#222;}pre,code{background:#f4f4f4;padding:2px 6px;border-radius:4px;}pre{padding:10px;overflow-x:auto;}h1,h2,h3{color:#1565C0;border-bottom:1px solid #eee;padding-bottom:4px;}blockquote{border-left:4px solid #90CAF9;padding-left:10px;color:#555;}</style></head><body>")
        var inCode = false
        for (rawLine in md.lines()) {
            val line = Html.escapeHtml(rawLine)
            if (rawLine.trim().startsWith("```")) {
                inCode = !inCode
                sb.append(if (inCode) "<pre><code>" else "</code></pre>")
                continue
            }
            if (inCode) {
                sb.append(line).append("\n")
                continue
            }
            val formatted = when {
                rawLine.startsWith("### ") -> "<h3>${line.removePrefix("### ")}</h3>"
                rawLine.startsWith("## ") -> "<h2>${line.removePrefix("## ")}</h2>"
                rawLine.startsWith("# ") -> "<h1>${line.removePrefix("# ")}</h1>"
                rawLine.startsWith("> ") -> "<blockquote>${line.removePrefix("> ")}</blockquote>"
                rawLine.startsWith("- ") || rawLine.startsWith("* ") -> "<li>${line.substring(2)}</li>"
                rawLine.isBlank() -> "<br/>"
                else -> "<p>$line</p>"
            }
            sb.append(formatted)
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    private fun showFallbackError(msg: String) {
        val d = resources.displayMetrics.density
        val tv = TextView(this).apply {
            text = "$msg\n可点击右上角“系统打开”尝试其他应用。"
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#D32F2F"))
            setPadding((24 * d).toInt(), (40 * d).toInt(), (24 * d).toInt(), (24 * d).toInt())
        }
        bodyContainer.addView(tv)
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        }
    }

    override fun onDestroy() {
        pdfBitmap?.recycle()
        pdfBitmap = null
        runCatching { pdfRenderer?.close() }
        runCatching { pdfPfd?.close() }
        runCatching { sqliteDb?.close() }
        super.onDestroy()
    }
}
