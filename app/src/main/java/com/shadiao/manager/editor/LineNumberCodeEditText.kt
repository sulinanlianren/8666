package com.shadiao.manager.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatEditText
import kotlin.math.max

class LineNumberCodeEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    // JVM defaults to false while super() runs; becomes true after field initializers finish.
    private var isInitComplete = false

    private val gutterBgPaint = Paint().apply {
        color = Color.parseColor("#F5F5F5")
        style = Paint.Style.FILL
    }

    private val gutterDividerPaint = Paint().apply {
        color = Color.parseColor("#E0E0E0")
        strokeWidth = 2f
    }

    private val activeLinePaint = Paint().apply {
        color = Color.parseColor("#FFFDE7")
        style = Paint.Style.FILL
    }

    private val lineNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9E9E9E")
        textAlign = Paint.Align.RIGHT
        textSize = textSize * 0.85f
    }

    private val clipRect = Rect()
    private var gutterWidthPx: Int = 0

    var onCursorPositionChanged: ((line: Int, col: Int) -> Unit)? = null

    init {
        isInitComplete = true
        setHorizontallyScrolling(true)
        lineNumPaint.textSize = textSize * 0.85f
        updateGutterWidth()
    }

    fun setWordWrap(enabled: Boolean) {
        setHorizontallyScrolling(!enabled)
        requestLayout()
        invalidate()
    }

    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        if (!isInitComplete) return
        lineNumPaint.textSize = textSize * 0.85f
        updateGutterWidth()
    }

    override fun onTextChanged(
        text: CharSequence?,
        start: Int,
        lengthBefore: Int,
        lengthAfter: Int
    ) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (!isInitComplete) return
        updateGutterWidth()
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!isInitComplete) return
        val txt = text ?: return
        val pos = selStart.coerceIn(0, txt.length)
        var line = 1
        var lastNl = -1
        for (i in 0 until pos) {
            if (txt[i] == '\n') {
                line++
                lastNl = i
            }
        }
        val col = pos - lastNl
        onCursorPositionChanged?.invoke(line, col)
        invalidate()
    }

    private fun updateGutterWidth() {
        if (!isInitComplete) return
        val digits = max(2, lineCount.coerceAtLeast(1).toString().length)
        val charW = lineNumPaint.measureText("0")
        val needed = (charW * (digits + 1.5f)).toInt().coerceAtLeast((30 * resources.displayMetrics.density).toInt())
        if (needed != gutterWidthPx) {
            gutterWidthPx = needed
            setPadding(gutterWidthPx + (8 * resources.displayMetrics.density).toInt(), paddingTop, paddingRight, paddingBottom)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val textLayout = layout
        if (isInitComplete && textLayout != null && canvas.getClipBounds(clipRect)) {
            val left = scrollX.toFloat()
            val right = left + gutterWidthPx

            // 绘制当前光标行浅米黄高亮 (#FFFDE7)
            val selStart = selectionStart.coerceIn(0, text?.length ?: 0)
            val activeLine = textLayout.getLineForOffset(selStart)
            val activeTop = (textLayout.getLineTop(activeLine) + paddingTop).toFloat()
            val activeBottom = (textLayout.getLineBottom(activeLine) + paddingTop).toFloat()
            canvas.drawRect(right, activeTop, (clipRect.right + scrollX).toFloat(), activeBottom, activeLinePaint)

            // 绘制左侧行号栏
            canvas.drawRect(left, clipRect.top.toFloat(), right, clipRect.bottom.toFloat(), gutterBgPaint)
            canvas.drawLine(right, clipRect.top.toFloat(), right, clipRect.bottom.toFloat(), gutterDividerPaint)

            lineNumPaint.textSize = textSize * 0.85f
            val firstLine = textLayout.getLineForVertical(clipRect.top)
            val lastLine = textLayout.getLineForVertical(clipRect.bottom)
            val textX = right - (5 * resources.displayMetrics.density)

            for (line in firstLine..lastLine) {
                val baseline = textLayout.getLineBaseline(line) + paddingTop
                canvas.drawText((line + 1).toString(), textX, baseline.toFloat(), lineNumPaint)
            }
        }
        super.onDraw(canvas)
    }
}
