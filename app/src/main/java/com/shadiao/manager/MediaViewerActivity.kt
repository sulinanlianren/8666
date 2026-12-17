package com.shadiao.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Movie
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.settings.AppRuntimeLogger
import com.shadiao.manager.ui.MtDialogs
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class MediaViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_MEDIA_MODE = "media_mode" // image | video | audio
        const val EXTRA_DISPLAY_TITLE = "display_title"

        const val MODE_IMAGE = "image"
        const val MODE_VIDEO = "video"
        const val MODE_AUDIO = "audio"
    }

    private var currentMode: String = MODE_IMAGE
    private var mediaFiles: List<File> = emptyList()
    private var currentIndex: Int = 0

    private lateinit var titleTv: TextView
    private lateinit var subtitleTv: TextView
    private lateinit var contentContainer: FrameLayout

    // Video & Audio state
    private var videoView: VideoView? = null
    private var videoPlayerRef: MediaPlayer? = null
    private var audioPlayer: MediaPlayer? = null
    private var isLooping = false
    private var playbackSpeed = 1.0f
    private val uiHandler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null
    private var gifRunnable: Runnable? = null
    private var gifPlaying = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filePath = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            Toast.makeText(this, "文件不存在或无法读取", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        currentMode = intent.getStringExtra(EXTRA_MEDIA_MODE) ?: when {
            FileTypeDetector.isVideo(file.name) -> MODE_VIDEO
            FileTypeDetector.isAudio(file.name) -> MODE_AUDIO
            else -> MODE_IMAGE
        }

        val parentDir = file.parentFile
        val siblings = parentDir?.listFiles()
            ?.filter { it.isFile && matchesMode(it.name, currentMode) }
            ?.sortedBy { it.name.lowercase(Locale.getDefault()) }
            .orEmpty()
        mediaFiles = if (siblings.isNotEmpty()) siblings else listOf(file)
        currentIndex = mediaFiles.indexOfFirst { it.absolutePath == file.absolutePath }.coerceAtLeast(0)

        buildRootLayout()
        loadCurrentMedia()
    }

    private fun matchesMode(name: String, mode: String): Boolean {
        return when (mode) {
            MODE_IMAGE -> FileTypeDetector.isImage(name)
            MODE_VIDEO -> FileTypeDetector.isVideo(name)
            MODE_AUDIO -> FileTypeDetector.isAudio(name)
            else -> false
        }
    }

    private fun buildRootLayout() {
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111317"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Toolbar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1B1F26"))
            setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            setOnClickListener { finish() }
        }
        topBar.addView(btnBack)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleTv = TextView(this).apply {
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        subtitleTv = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
            maxLines = 1
        }
        titleCol.addView(titleTv)
        titleCol.addView(subtitleTv)
        topBar.addView(titleCol)

        val btnInfo = makeTopAction("信息") { showCurrentFileInfo() }
        val btnShare = makeTopAction("分享") {
            mediaFiles.getOrNull(currentIndex)?.let { MtDialogs.shareFile(this, it) }
        }
        val btnSystem = makeTopAction("系统打开") {
            mediaFiles.getOrNull(currentIndex)?.let { MtDialogs.openWithSystem(this, it) }
        }
        topBar.addView(btnInfo)
        topBar.addView(btnShare)
        topBar.addView(btnSystem)

        root.addView(topBar)

        contentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(contentContainer)
        setContentView(root)
    }

    private fun makeTopAction(label: String, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            setOnClickListener { onClick() }
        }
    }

    private fun loadCurrentMedia() {
        stopPlaybackResources()
        contentContainer.removeAllViews()
        val file = mediaFiles.getOrNull(currentIndex) ?: return
        val displayTitle = if (mediaFiles.size == 1 && !intent.getStringExtra(EXTRA_DISPLAY_TITLE).isNullOrBlank()) {
            intent.getStringExtra(EXTRA_DISPLAY_TITLE)!!
        } else {
            file.name
        }
        titleTv.text = displayTitle
        val idxStr = if (mediaFiles.size > 1) "${currentIndex + 1}/${mediaFiles.size} · " else ""
        subtitleTv.text = "$idxStr${formatBytes(file.length())}"

        when (currentMode) {
            MODE_IMAGE -> renderImageViewer(file)
            MODE_VIDEO -> renderVideoPlayer(file)
            MODE_AUDIO -> renderAudioPlayer(file)
        }
    }

    private fun renderImageViewer(file: File) {
        val d = resources.displayMetrics.density
        val ext = FileTypeDetector.extOf(file.name)
        if (ext == "gif") {
            val movie = runCatching {
                file.inputStream().buffered().use { Movie.decodeStream(it) }
            }.getOrNull()
            if (movie != null && movie.width() > 0 && movie.height() > 0) {
                renderGifPlayer(file, movie)
                return
            }
        }

        val wrapper = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val zoomView = ZoomImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        var loadedInfo = ""
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ext == "webp") {
                val src = ImageDecoder.createSource(file)
                val drawable = ImageDecoder.decodeDrawable(src)
                zoomView.setImageDrawable(drawable)
                if (drawable is AnimatedImageDrawable) {
                    drawable.start()
                }
                loadedInfo = "${drawable.intrinsicWidth}×${drawable.intrinsicHeight}"
            } else {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                val rawW = opts.outWidth
                val rawH = opts.outHeight
                var sample = 1
                while ((rawW / sample) > 2560 || (rawH / sample) > 2560) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                if (bmp != null) {
                    zoomView.setBitmapWithReset(bmp)
                    loadedInfo = "${rawW}×${rawH}"
                } else {
                    throw IllegalStateException("无法解码图片")
                }
            }
        }.onFailure { err ->
            AppRuntimeLogger.e("MediaViewer", "图片加载失败: ${file.name}", err)
            val errTv = TextView(this).apply {
                text = "图片解码失败：${err.message ?: "不支持的格式"}\n可点击右上角“系统打开”"
                setTextColor(Color.parseColor("#EF9A9A"))
                gravity = Gravity.CENTER
                setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0)
            }
            wrapper.addView(errTv)
        }

        if (loadedInfo.isNotEmpty()) {
            subtitleTv.text = "${subtitleTv.text} · $loadedInfo"
        }

        wrapper.addView(zoomView)

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#AA1B1F26"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        bottomBar.addView(makeControlBtn("上一张", enabled = currentIndex > 0) {
            if (currentIndex > 0) {
                currentIndex--
                loadCurrentMedia()
            }
        })
        bottomBar.addView(makeControlBtn("旋转90°") { zoomView.rotate90() })
        bottomBar.addView(makeControlBtn("还原缩放") { zoomView.resetZoom() })
        bottomBar.addView(makeControlBtn("下一张", enabled = currentIndex < mediaFiles.lastIndex) {
            if (currentIndex < mediaFiles.lastIndex) {
                currentIndex++
                loadCurrentMedia()
            }
        })
        wrapper.addView(bottomBar)
        contentContainer.addView(wrapper)
    }

    private data class GifFrameMeta(val startMs: Int, val delayMs: Int)

    private fun parseGifFrames(file: File, movieDurationMs: Int): List<GifFrameMeta> {
        val frames = mutableListOf<GifFrameMeta>()
        runCatching {
            if (file.length() <= 25L * 1024 * 1024) {
                val bytes = file.readBytes()
                var i = 0
                var pendingDelay = 100
                var accTime = 0
                while (i + 2 < bytes.size) {
                    val b0 = bytes[i].toInt() and 0xFF
                    if (b0 == 0x21 && (bytes[i + 1].toInt() and 0xFF) == 0xF9 && i + 7 < bytes.size) {
                        val blockSize = bytes[i + 2].toInt() and 0xFF
                        if (blockSize == 4) {
                            val rawDelay = ((bytes[i + 5].toInt() and 0xFF) shl 8) or (bytes[i + 4].toInt() and 0xFF)
                            pendingDelay = (rawDelay * 10).let { if (it < 20) 100 else it }
                            i += 8
                            continue
                        }
                    } else if (b0 == 0x2C) {
                        frames.add(GifFrameMeta(accTime, pendingDelay))
                        accTime += pendingDelay
                        pendingDelay = 100
                    }
                    i++
                }
            }
        }
        if (frames.isEmpty()) {
            val dur = movieDurationMs.coerceAtLeast(100)
            val step = 100
            var t = 0
            while (t < dur) {
                frames.add(GifFrameMeta(t, step))
                t += step
            }
            if (frames.isEmpty()) frames.add(GifFrameMeta(0, 100))
        }
        return frames
    }

    @Suppress("DEPRECATION")
    private fun renderGifPlayer(file: File, movie: Movie) {
        val d = resources.displayMetrics.density
        val frames = parseGifFrames(file, movie.duration())
        val w = movie.width().coerceAtLeast(1)
        val h = movie.height().coerceAtLeast(1)
        subtitleTv.text = "${subtitleTv.text} · ${w}×${h} · ${frames.size} 帧"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val zoomView = ZoomImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(zoomView)

        val ctrlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E61B1F26"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
        }

        val infoTv = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#CFD8DC"))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val seekBar = SeekBar(this).apply {
            max = (frames.size - 1).coerceAtLeast(0)
        }

        var frameIndex = 0
        var firstRender = true
        val frameBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frameBitmap)

        fun showFrame(idx: Int) {
            frameIndex = ((idx % frames.size) + frames.size) % frames.size
            val meta = frames[frameIndex]
            frameCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            movie.setTime(meta.startMs)
            movie.draw(frameCanvas, 0f, 0f)
            if (firstRender) {
                zoomView.setBitmapWithReset(frameBitmap)
                firstRender = false
            } else {
                zoomView.invalidate()
            }
            seekBar.progress = frameIndex
            infoTv.text = "帧 ${frameIndex + 1}/${frames.size} · 延迟 ${meta.delayMs} ms"
        }

        lateinit var btnPlayPause: TextView
        fun stopGifLoop() {
            gifPlaying = false
            gifRunnable?.let { uiHandler.removeCallbacks(it) }
            gifRunnable = null
            btnPlayPause.text = "播放"
        }

        fun startGifLoop() {
            if (frames.size <= 1) return
            gifPlaying = true
            btnPlayPause.text = "暂停"
            val r = object : Runnable {
                override fun run() {
                    if (!gifPlaying) return
                    showFrame(frameIndex + 1)
                    val delay = frames[frameIndex].delayMs.toLong().coerceIn(20L, 2000L)
                    uiHandler.postDelayed(this, delay)
                }
            }
            gifRunnable = r
            uiHandler.postDelayed(r, frames[frameIndex].delayMs.toLong().coerceIn(20L, 2000L))
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    stopGifLoop()
                    showFrame(progress)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        ctrlPanel.addView(infoTv)
        ctrlPanel.addView(seekBar)

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        row1.addView(makeControlBtn("上一帧") {
            stopGifLoop()
            showFrame(frameIndex - 1)
        })
        btnPlayPause = makeControlBtn("暂停") {
            if (gifPlaying) stopGifLoop() else startGifLoop()
        }
        row1.addView(btnPlayPause)
        row1.addView(makeControlBtn("下一帧") {
            stopGifLoop()
            showFrame(frameIndex + 1)
        })
        row1.addView(makeControlBtn("导出当前帧") {
            stopGifLoop()
            val outName = "${file.nameWithoutExtension}_frame_${frameIndex + 1}.png"
            val outFile = File(file.parentFile, outName)
            runCatching {
                outFile.outputStream().buffered().use { frameBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }.onSuccess {
                Toast.makeText(this, "已导出：${outFile.name}", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this, "导出失败：${err.message}", Toast.LENGTH_SHORT).show()
            }
        })
        ctrlPanel.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        row2.addView(makeControlBtn("上一张", enabled = currentIndex > 0) {
            if (currentIndex > 0) {
                currentIndex--
                loadCurrentMedia()
            }
        })
        row2.addView(makeControlBtn("全部拆帧 PNG") {
            stopGifLoop()
            val outDir = File(file.parentFile, "${file.nameWithoutExtension}_frames")
            Toast.makeText(this, "正在导出 ${frames.size} 帧到 ${outDir.name}...", Toast.LENGTH_SHORT).show()
            Thread {
                val res = runCatching {
                    outDir.mkdirs()
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val cvs = Canvas(bmp)
                    frames.forEachIndexed { idx, meta ->
                        cvs.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                        movie.setTime(meta.startMs)
                        movie.draw(cvs, 0f, 0f)
                        val outPng = File(outDir, String.format(Locale.US, "frame_%04d.png", idx + 1))
                        outPng.outputStream().buffered().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    bmp.recycle()
                    outDir.absolutePath
                }
                runOnUiThread {
                    res.onSuccess { path ->
                        AlertDialog.Builder(this)
                            .setTitle("GIF 拆帧完成")
                            .setMessage("已导出 ${frames.size} 张 PNG 图片到：\n$path")
                            .setPositiveButton("确定", null)
                            .show()
                    }.onFailure { err ->
                        Toast.makeText(this, "拆帧失败：${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        })
        row2.addView(makeControlBtn("还原缩放") { zoomView.resetZoom() })
        row2.addView(makeControlBtn("下一张", enabled = currentIndex < mediaFiles.lastIndex) {
            if (currentIndex < mediaFiles.lastIndex) {
                currentIndex++
                loadCurrentMedia()
            }
        })
        ctrlPanel.addView(row2)

        root.addView(ctrlPanel)
        contentContainer.addView(root)
        showFrame(0)
        startGifLoop()
    }

    private fun renderVideoPlayer(file: File) {
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val videoFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val vv = VideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        videoView = vv
        videoFrame.addView(vv)
        root.addView(videoFrame)

        // Controls panel
        val ctrlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E61B1F26"))
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
        }

        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val curTimeTv = TextView(this).apply {
            text = "00:00"
            textSize = 12f
            setTextColor(Color.parseColor("#CFD8DC"))
        }
        val seekBar = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
                marginEnd = (8 * d).toInt()
            }
        }
        val totalTimeTv = TextView(this).apply {
            text = "00:00"
            textSize = 12f
            setTextColor(Color.parseColor("#CFD8DC"))
        }
        timeRow.addView(curTimeTv)
        timeRow.addView(seekBar)
        timeRow.addView(totalTimeTv)
        ctrlPanel.addView(timeRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        val btnPlayPause = makeControlBtn("暂停") {}
        val btnSpeed = makeControlBtn("1.0x") {}

        btnRow.addView(makeControlBtn("上一个", enabled = currentIndex > 0) {
            if (currentIndex > 0) {
                currentIndex--
                loadCurrentMedia()
            }
        })
        btnRow.addView(makeControlBtn("-10s") {
            val target = (vv.currentPosition - 10_000).coerceAtLeast(0)
            vv.seekTo(target)
        })
        btnRow.addView(btnPlayPause)
        btnRow.addView(makeControlBtn("+10s") {
            val target = (vv.currentPosition + 10_000).coerceAtMost(vv.duration.coerceAtLeast(0))
            vv.seekTo(target)
        })
        btnRow.addView(btnSpeed)
        btnRow.addView(makeControlBtn("下一个", enabled = currentIndex < mediaFiles.lastIndex) {
            if (currentIndex < mediaFiles.lastIndex) {
                currentIndex++
                loadCurrentMedia()
            }
        })
        ctrlPanel.addView(btnRow)
        root.addView(ctrlPanel)
        contentContainer.addView(root)

        btnPlayPause.setOnClickListener {
            if (vv.isPlaying) {
                vv.pause()
                btnPlayPause.text = "播放"
            } else {
                vv.start()
                btnPlayPause.text = "暂停"
            }
        }

        val speeds = listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)
        btnSpeed.setOnClickListener {
            val nextIdx = (speeds.indexOf(playbackSpeed) + 1) % speeds.size
            playbackSpeed = speeds[nextIdx]
            btnSpeed.text = "${playbackSpeed}x"
            runCatching {
                videoPlayerRef?.let { mp ->
                    mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed)
                }
            }
        }

        var isSeeking = false
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) curTimeTv.text = formatDuration(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                isSeeking = false
                sb?.let { vv.seekTo(it.progress) }
            }
        })

        vv.setOnPreparedListener { mp ->
            videoPlayerRef = mp
            val dur = mp.duration.coerceAtLeast(0)
            seekBar.max = dur
            totalTimeTv.text = formatDuration(dur)
            subtitleTv.text = "${subtitleTv.text} · ${mp.videoWidth}×${mp.videoHeight}"
            runCatching {
                if (playbackSpeed != 1.0f) {
                    mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed)
                }
            }
            vv.start()
            btnPlayPause.text = "暂停"
            startProgressTicker {
                if (!isSeeking) {
                    val pos = runCatching { vv.currentPosition }.getOrDefault(0)
                    seekBar.progress = pos
                    curTimeTv.text = formatDuration(pos)
                }
            }
        }

        vv.setOnCompletionListener {
            btnPlayPause.text = "重播"
        }

        vv.setOnErrorListener { _, what, extra ->
            AppRuntimeLogger.e("MediaViewer", "视频播放失败 ${file.name}: what=$what extra=$extra")
            AlertDialog.Builder(this)
                .setTitle("视频解码失败")
                .setMessage("内置播放器暂不支持该视频编码 (what=$what, extra=$extra)，是否调用系统播放器打开？")
                .setPositiveButton("系统打开") { _, _ -> MtDialogs.openWithSystem(this, file) }
                .setNegativeButton("取消", null)
                .show()
            true
        }

        vv.setVideoURI(Uri.fromFile(file))
    }

    private fun renderAudioPlayer(file: File) {
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding((24 * d).toInt(), (24 * d).toInt(), (24 * d).toInt(), (24 * d).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val badge = TextView(this).apply {
            text = "♫"
            textSize = 56f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#4DB6AC"))
            setPadding(0, 0, 0, (16 * d).toInt())
        }
        val nameTv = TextView(this).apply {
            text = file.name
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val metaTv = TextView(this).apply {
            text = "${FileTypeDetector.extOf(file.name).uppercase(Locale.ROOT)} · ${formatBytes(file.length())}"
            textSize = 13f
            setTextColor(Color.parseColor("#90A4AE"))
            gravity = Gravity.CENTER
            setPadding(0, (6 * d).toInt(), 0, (24 * d).toInt())
        }
        root.addView(badge)
        root.addView(nameTv)
        root.addView(metaTv)

        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val curTimeTv = TextView(this).apply {
            text = "00:00"
            textSize = 12.5f
            setTextColor(Color.parseColor("#CFD8DC"))
        }
        val seekBar = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (10 * d).toInt()
                marginEnd = (10 * d).toInt()
            }
        }
        val totalTimeTv = TextView(this).apply {
            text = "00:00"
            textSize = 12.5f
            setTextColor(Color.parseColor("#CFD8DC"))
        }
        timeRow.addView(curTimeTv)
        timeRow.addView(seekBar)
        timeRow.addView(totalTimeTv)
        root.addView(timeRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (20 * d).toInt(), 0, 0)
        }
        val btnPlayPause = makeControlBtn("暂停") {}
        val btnLoop = makeControlBtn("单曲循环: 关") {}
        btnRow.addView(makeControlBtn("上一首", enabled = currentIndex > 0) {
            if (currentIndex > 0) {
                currentIndex--
                loadCurrentMedia()
            }
        })
        btnRow.addView(btnPlayPause)
        btnRow.addView(btnLoop)
        btnRow.addView(makeControlBtn("下一首", enabled = currentIndex < mediaFiles.lastIndex) {
            if (currentIndex < mediaFiles.lastIndex) {
                currentIndex++
                loadCurrentMedia()
            }
        })
        root.addView(btnRow)
        contentContainer.addView(root)

        val mp = MediaPlayer()
        audioPlayer = mp
        var isSeeking = false
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) curTimeTv.text = formatDuration(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                isSeeking = false
                sb?.let { runCatching { mp.seekTo(it.progress) } }
            }
        })

        btnPlayPause.setOnClickListener {
            if (mp.isPlaying) {
                mp.pause()
                btnPlayPause.text = "播放"
            } else {
                mp.start()
                btnPlayPause.text = "暂停"
            }
        }
        btnLoop.setOnClickListener {
            isLooping = !isLooping
            mp.isLooping = isLooping
            btnLoop.text = if (isLooping) "单曲循环: 开" else "单曲循环: 关"
        }

        runCatching {
            mp.setDataSource(this, Uri.fromFile(file))
            mp.setOnPreparedListener { prepared ->
                val dur = prepared.duration.coerceAtLeast(0)
                seekBar.max = dur
                totalTimeTv.text = formatDuration(dur)
                prepared.isLooping = isLooping
                prepared.start()
                btnPlayPause.text = "暂停"
                startProgressTicker {
                    if (!isSeeking) {
                        val pos = runCatching { prepared.currentPosition }.getOrDefault(0)
                        seekBar.progress = pos
                        curTimeTv.text = formatDuration(pos)
                    }
                }
            }
            mp.setOnCompletionListener {
                if (!isLooping) btnPlayPause.text = "重播"
            }
            mp.setOnErrorListener { _, what, extra ->
                AppRuntimeLogger.e("MediaViewer", "音频播放失败 ${file.name}: what=$what extra=$extra")
                Toast.makeText(this, "音频解码失败，可尝试系统打开", Toast.LENGTH_SHORT).show()
                true
            }
            mp.prepareAsync()
        }.onFailure { err ->
            AppRuntimeLogger.e("MediaViewer", "音频初始化失败 ${file.name}", err)
            Toast.makeText(this, "无法播放该音频: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun makeControlBtn(label: String, enabled: Boolean = true, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(if (enabled) Color.WHITE else Color.parseColor("#607D8B"))
            setBackgroundColor(Color.parseColor("#2A313C"))
            setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (4 * d).toInt()
                marginEnd = (4 * d).toInt()
            }
            isEnabled = enabled
            setOnClickListener { onClick() }
        }
    }

    private fun showCurrentFileInfo() {
        val file = mediaFiles.getOrNull(currentIndex) ?: return
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setMessage(
                "路径：${file.absolutePath}\n" +
                    "大小：${formatBytes(file.length())} (${file.length()} B)\n" +
                    "类型：${FileTypeDetector.extOf(file.name).uppercase(Locale.ROOT)}"
            )
            .setPositiveButton("确定", null)
            .show()
    }

    private fun startProgressTicker(tick: () -> Unit) {
        progressRunnable?.let { uiHandler.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                tick()
                uiHandler.postDelayed(this, 300)
            }
        }
        progressRunnable = r
        uiHandler.post(r)
    }

    private fun stopPlaybackResources() {
        progressRunnable?.let { uiHandler.removeCallbacks(it) }
        progressRunnable = null
        gifPlaying = false
        gifRunnable?.let { uiHandler.removeCallbacks(it) }
        gifRunnable = null
        runCatching { videoView?.stopPlayback() }
        videoView = null
        videoPlayerRef = null
        runCatching {
            audioPlayer?.stop()
            audioPlayer?.release()
        }
        audioPlayer = null
    }

    override fun onPause() {
        super.onPause()
        runCatching {
            if (videoView?.isPlaying == true) videoView?.pause()
            if (audioPlayer?.isPlaying == true) audioPlayer?.pause()
        }
    }

    override fun onDestroy() {
        stopPlaybackResources()
        super.onDestroy()
    }

    private fun formatDuration(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    private class ZoomImageView(context: Context) : AppCompatImageView(context) {
        private val drawMatrix = Matrix()
        private val savedMatrix = Matrix()
        private var currentScale = 1f
        private var minScale = 1f
        private val maxScale = 6f
        private var rotationDeg = 0f
        private var currentBitmap: Bitmap? = null

        private val lastTouch = PointF()
        private var isDragging = false

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val target = (currentScale * factor).coerceIn(minScale * 0.8f, maxScale)
                val applied = target / currentScale
                currentScale = target
                drawMatrix.postScale(applied, applied, detector.focusX, detector.focusY)
                imageMatrix = drawMatrix
                return true
            }
        })

        private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > minScale * 1.4f) {
                    fitToView()
                } else {
                    val target = (minScale * 2.5f).coerceAtMost(maxScale)
                    val factor = target / currentScale
                    currentScale = target
                    drawMatrix.postScale(factor, factor, e.x, e.y)
                    imageMatrix = drawMatrix
                }
                return true
            }
        })

        init {
            scaleType = ScaleType.MATRIX
        }

        fun setBitmapWithReset(bmp: Bitmap) {
            currentBitmap = bmp
            rotationDeg = 0f
            setImageBitmap(bmp)
            post { fitToView() }
        }

        fun rotate90() {
            rotationDeg = (rotationDeg + 90f) % 360f
            fitToView()
        }

        fun resetZoom() {
            fitToView()
        }

        private fun fitToView() {
            val d = drawable ?: return
            val vw = width.toFloat()
            val vh = height.toFloat()
            if (vw <= 0f || vh <= 0f) return
            val dw = d.intrinsicWidth.toFloat().coerceAtLeast(1f)
            val dh = d.intrinsicHeight.toFloat().coerceAtLeast(1f)

            drawMatrix.reset()
            drawMatrix.postTranslate(-dw / 2f, -dh / 2f)
            drawMatrix.postRotate(rotationDeg)

            val rotatedW = if (rotationDeg % 180f == 0f) dw else dh
            val rotatedH = if (rotationDeg % 180f == 0f) dh else dw
            val scale = min(vw / rotatedW, vh / rotatedH)
            minScale = scale
            currentScale = scale

            drawMatrix.postScale(scale, scale)
            drawMatrix.postTranslate(vw / 2f, vh / 2f)
            imageMatrix = drawMatrix
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (currentBitmap != null) fitToView()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (scaleType != ScaleType.MATRIX) return super.onTouchEvent(event)
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    savedMatrix.set(drawMatrix)
                    lastTouch.set(event.x, event.y)
                    isDragging = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isDragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                        val dx = event.x - lastTouch.x
                        val dy = event.y - lastTouch.y
                        drawMatrix.postTranslate(dx, dy)
                        imageMatrix = drawMatrix
                        lastTouch.set(event.x, event.y)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    if (currentScale < minScale) fitToView()
                }
            }
            return true
        }
    }
}
