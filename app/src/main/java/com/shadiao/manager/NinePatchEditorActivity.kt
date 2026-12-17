package com.shadiao.manager

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.shadiao.manager.settings.ThemeHelper
import java.io.File
import java.io.FileOutputStream

/**
 * Interactive .9.png Nine-Patch visual editor (#11):
 * Allows toggling top/left stretch markers and bottom/right content padding markers,
 * live stretch preview (1x~3x), and saving as valid .9.png with #FF000000 1px borders.
 */
class NinePatchEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE_PATH = "file_path"
    }

    private lateinit var sourceFile: File
    private lateinit var workBitmap: Bitmap
    private lateinit var editorView: NinePatchCanvasView
    private lateinit var previewView: NinePatchStretchPreview
    private lateinit var statusTv: TextView
    private var activeEdge = Edge.TOP
    private var previewScale = 1.8f

    enum class Edge(val label: String) {
        TOP("上边(横向拉伸)"),
        LEFT("左边(纵向拉伸)"),
        BOTTOM("下边(横向内容)"),
        RIGHT("右边(纵向内容)")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
        sourceFile = File(path)
        val raw = BitmapFactory.decodeFile(sourceFile.absolutePath)
        if (raw == null || raw.width < 3 || raw.height < 3) {
            Toast.makeText(this, "无法解码图片或尺寸过小", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Ensure mutable ARGB_8888 bitmap with 1px 9-patch border
        workBitmap = if (sourceFile.name.endsWith(".9.png", true)) {
            raw.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            Bitmap.createBitmap(raw.width + 2, raw.height + 2, Bitmap.Config.ARGB_8888).apply {
                val c = Canvas(this)
                c.drawBitmap(raw, 1f, 1f, null)
            }
        }

        val d = resources.displayMetrics.density
        val dark = ThemeHelper.isDarkMode(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(if (dark) "#121418" else "#F4F6F9"))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#2B3440"))
            setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
        }
        topBar.addView(TextView(this).apply {
            text = "← 返回"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding((8 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = "点九图编辑器：${sourceFile.name}"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(Button(this).apply {
            text = "保存 .9.png"
            textSize = 12f
            setOnClickListener { saveNinePatch() }
        })
        root.addView(topBar)

        statusTv = TextView(this).apply {
            text = "在画布边缘点击或滑动即可绘制/擦除黑线 | 尺寸 ${workBitmap.width}x${workBitmap.height}"
            textSize = 12f
            setTextColor(Color.parseColor(if (dark) "#CBD5E1" else "#475569"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        }
        root.addView(statusTv)

        // Edge selector row
        val edgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((6 * d).toInt(), (2 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
        }
        val edgeButtons = mutableListOf<Button>()
        Edge.entries.forEach { edge ->
            val btn = Button(this).apply {
                text = edge.label.substringBefore("(")
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins((2 * d).toInt(), 0, (2 * d).toInt(), 0)
                }
                setOnClickListener {
                    activeEdge = edge
                    edgeButtons.forEachIndexed { idx, b ->
                        b.alpha = if (Edge.entries[idx] == edge) 1.0f else 0.55f
                    }
                    statusTv.text = "当前编辑：${edge.label} — 点击或拖动设置黑线"
                }
            }
            edgeButtons.add(btn)
            edgeRow.addView(btn)
        }
        edgeButtons[0].alpha = 1.0f
        for (i in 1 until edgeButtons.size) edgeButtons[i].alpha = 0.55f
        root.addView(edgeRow)

        editorView = NinePatchCanvasView(this)
        root.addView(editorView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.3f))

        val previewLabel = TextView(this).apply {
            text = "实时拉伸预览（拖动滑块测试横向/纵向拉伸）"
            textSize = 12f
            setTextColor(Color.parseColor(if (dark) "#93C5FD" else "#1D4ED8"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
        }
        root.addView(previewLabel)

        val scaleBar = SeekBar(this).apply {
            max = 250
            progress = 80
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    previewScale = 1.0f + (progress / 100f)
                    previewView.invalidate()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        root.addView(scaleBar)

        previewView = NinePatchStretchPreview(this)
        root.addView(previewView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.9f))

        setContentView(root)
    }

    private fun saveNinePatch() {
        val outName = if (sourceFile.name.endsWith(".9.png", true)) sourceFile.name else "${sourceFile.nameWithoutExtension}.9.png"
        val outFile = File(sourceFile.parentFile, outName)
        runCatching {
            FileOutputStream(outFile).use { fos ->
                workBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        }.onSuccess {
            Toast.makeText(this, "已保存点九图：${outFile.name}", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, "保存失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private inner class NinePatchCanvasView(ctx: android.content.Context) : View(ctx) {
        private val borderPaint = Paint().apply {
            color = Color.parseColor("#607D8B")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        private val activePaint = Paint().apply {
            color = Color.parseColor("#EF4444")
            style = Paint.Style.FILL
        }
        private val imgRect = Rect()
        private var paintModeDraw = true

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pad = 32
            val availW = (width - pad * 2).coerceAtLeast(1)
            val availH = (height - pad * 2).coerceAtLeast(1)
            val scale = minOf(availW.toFloat() / workBitmap.width, availH.toFloat() / workBitmap.height)
            val drawW = (workBitmap.width * scale).toInt()
            val drawH = (workBitmap.height * scale).toInt()
            val left = (width - drawW) / 2
            val top = (height - drawH) / 2
            imgRect.set(left, top, left + drawW, top + drawH)

            canvas.drawBitmap(workBitmap, null, imgRect, null)
            canvas.drawRect(imgRect, borderPaint)

            // Highlight active 1px edge markers clearly
            val bw = workBitmap.width
            val bh = workBitmap.height
            val pxW = drawW.toFloat() / bw
            val pxH = drawH.toFloat() / bh
            for (x in 1 until bw - 1) {
                if (workBitmap.getPixel(x, 0) == Color.BLACK) {
                    canvas.drawRect(left + x * pxW, top.toFloat() - 6f, left + (x + 1) * pxW, top + 6f, activePaint)
                }
                if (workBitmap.getPixel(x, bh - 1) == Color.BLACK) {
                    canvas.drawRect(left + x * pxW, top + drawH - 6f, left + (x + 1) * pxW, top + drawH + 6f, activePaint)
                }
            }
            for (y in 1 until bh - 1) {
                if (workBitmap.getPixel(0, y) == Color.BLACK) {
                    canvas.drawRect(left - 6f, top + y * pxH, left + 6f, top + (y + 1) * pxH, activePaint)
                }
                if (workBitmap.getPixel(bw - 1, y) == Color.BLACK) {
                    canvas.drawRect(left + drawW - 6f, top + y * pxH, left + drawW + 6f, top + (y + 1) * pxH, activePaint)
                }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (imgRect.width() <= 0 || imgRect.height() <= 0) return false
            val normX = ((event.x - imgRect.left) / imgRect.width()).coerceIn(0f, 0.999f)
            val normY = ((event.y - imgRect.top) / imgRect.height()).coerceIn(0f, 0.999f)
            val bx = (normX * workBitmap.width).toInt().coerceIn(1, workBitmap.width - 2)
            val by = (normY * workBitmap.height).toInt().coerceIn(1, workBitmap.height - 2)

            val (px, py) = when (activeEdge) {
                Edge.TOP -> bx to 0
                Edge.BOTTOM -> bx to (workBitmap.height - 1)
                Edge.LEFT -> 0 to by
                Edge.RIGHT -> (workBitmap.width - 1) to by
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    paintModeDraw = workBitmap.getPixel(px, py) != Color.BLACK
                    workBitmap.setPixel(px, py, if (paintModeDraw) Color.BLACK else Color.TRANSPARENT)
                    invalidate()
                    previewView.invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    workBitmap.setPixel(px, py, if (paintModeDraw) Color.BLACK else Color.TRANSPARENT)
                    invalidate()
                    previewView.invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private inner class NinePatchStretchPreview(ctx: android.content.Context) : View(ctx) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val innerW = (workBitmap.width - 2).coerceAtLeast(1)
            val innerH = (workBitmap.height - 2).coerceAtLeast(1)
            val dstW = (innerW * previewScale * 2.0f).toInt().coerceIn(16, width - 32)
            val dstH = (innerH * previewScale * 1.4f).toInt().coerceIn(16, height - 24)
            val left = (width - dstW) / 2
            val top = (height - dstH) / 2
            val src = Rect(1, 1, workBitmap.width - 1, workBitmap.height - 1)
            val dst = Rect(left, top, left + dstW, top + dstH)
            canvas.drawBitmap(workBitmap, src, dst, null)
        }
    }
}
