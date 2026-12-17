package com.shadiao.manager

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.shadiao.manager.settings.ThemeHelper

class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val launchRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!com.shadiao.manager.settings.AppSettings(this).showSplashAnimation) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        val isDark = ThemeHelper.isDarkMode(this)
        val bgColor = Color.parseColor(if (isDark) "#181B20" else "#E3F2FD")
        val titleColor = Color.parseColor(if (isDark) "#F5F7FA" else "#1565C0")
        val subColor = Color.parseColor(if (isDark) "#9AA0A6" else "#546E7A")
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor

        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bgColor)
        }

        val livingIcon = LivingFolderSplashView(this).apply {
            val boxSz = (128 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(boxSz, boxSz)
        }

        val title = TextView(this).apply {
            text = "SD管理器"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(titleColor)
            gravity = Gravity.CENTER
            alpha = 1f
            translationY = 0f
            setPadding(0, (12 * d).toInt(), 0, 0)
        }

        val subtitle = TextView(this).apply {
            text = "双栏文件管理 · 轻量逆向套件"
            textSize = 12f
            setTextColor(subColor)
            gravity = Gravity.CENTER
            alpha = 1f
            setPadding(0, (4 * d).toInt(), 0, 0)
        }

        root.addView(livingIcon)
        root.addView(title)
        root.addView(subtitle)
        setContentView(root)

        Thread { com.shadiao.manager.tools.SdNativeEngine.isAvailable() }.start()
        livingIcon.startAnimation()

        val textAnim = AnimatorSet().apply {
            startDelay = 0L
            playTogether(
                ObjectAnimator.ofFloat(title, View.ALPHA, 0f, 1f).setDuration(360L),
                ObjectAnimator.ofFloat(title, View.TRANSLATION_Y, 12 * d, 0f).apply {
                    duration = 360L
                    interpolator = DecelerateInterpolator()
                },
                ObjectAnimator.ofFloat(subtitle, View.ALPHA, 0f, 1f).setDuration(420L)
            )
        }
        textAnim.start()

        handler.postDelayed(launchRunnable, 150L)
    }

    override fun onDestroy() {
        handler.removeCallbacks(launchRunnable)
        super.onDestroy()
    }

    /**
     * 方案一：文件夹开盖 + 蓝色安卓小人探头眨眼 + SD 盖章落印
     */
    private class LivingFolderSplashView(context: Context) : View(context) {

        private var bodyProgress = 0.88f
        private var bodyAlpha = 1f
        private var flapTilt = 0f      // 0..1..0 (张开回弹)
        private var botProgress = 0f   // 0..1 (探头)
        private var eyeScaleY = 1f     // 1 -> 0.1 -> 1 (眨眼)
        private var sdProgress = 0.9f    // 0..1 (盖章)
        private var sdAlpha = 1f

        private val folderBackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1565C0")
            style = Paint.Style.FILL
        }
        private val folderFlapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E88E5")
            style = Paint.Style.FILL
        }
        private val antennaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64B5F6")
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeCap = Paint.Cap.ROUND
        }
        private val botHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E3F2FD")
            style = Paint.Style.FILL
        }
        private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1565C0")
            style = Paint.Style.FILL
        }
        private val sdTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        private val folderBackPath = Path().apply {
            moveTo(16f, 32f)
            cubicTo(16f, 25f, 21f, 20f, 28f, 20f)
            lineTo(48f, 20f)
            lineTo(56f, 30f)
            lineTo(92f, 30f)
            cubicTo(99f, 30f, 104f, 35f, 104f, 42f)
            lineTo(104f, 90f)
            cubicTo(104f, 97f, 99f, 102f, 92f, 102f)
            lineTo(28f, 102f)
            cubicTo(21f, 102f, 16f, 97f, 16f, 90f)
            close()
        }

        private val botHeadPath = Path().apply {
            moveTo(36f, 58f)
            cubicTo(36f, 41f, 47f, 33f, 60f, 33f)
            cubicTo(73f, 33f, 84f, 41f, 84f, 58f)
            close()
        }

        private val flapRect = RectF(16f, 52f, 104f, 102f)

        fun startAnimation() {
            val bodyScaleAnim = ValueAnimator.ofFloat(0.4f, 1f).apply {
                duration = 430L
                interpolator = OvershootInterpolator(1.7f)
                addUpdateListener {
                    bodyProgress = it.animatedValue as Float
                    invalidate()
                }
            }
            val bodyAlphaAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220L
                addUpdateListener {
                    bodyAlpha = it.animatedValue as Float
                    invalidate()
                }
            }
            val flapAnim = ValueAnimator.ofFloat(0f, 1f, 0f).apply {
                startDelay = 180L
                duration = 520L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    flapTilt = it.animatedValue as Float
                    invalidate()
                }
            }
            val botAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = 220L
                duration = 560L
                interpolator = OvershootInterpolator(1.9f)
                addUpdateListener {
                    botProgress = it.animatedValue as Float
                    invalidate()
                }
            }
            val blinkAnim = ValueAnimator.ofFloat(1f, 0.1f, 1f, 0.1f, 1f).apply {
                startDelay = 780L
                duration = 380L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    eyeScaleY = it.animatedValue as Float
                    invalidate()
                }
            }
            val sdScaleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = 520L
                duration = 380L
                interpolator = OvershootInterpolator(1.8f)
                addUpdateListener {
                    sdProgress = it.animatedValue as Float
                    invalidate()
                }
            }
            val sdAlphaAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = 520L
                duration = 180L
                addUpdateListener {
                    sdAlpha = it.animatedValue as Float
                    invalidate()
                }
            }

            AnimatorSet().apply {
                playTogether(
                    bodyScaleAnim,
                    bodyAlphaAnim,
                    flapAnim,
                    botAnim,
                    blinkAnim,
                    sdScaleAnim,
                    sdAlphaAnim
                )
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = minOf(width, height) / 120f
            if (s <= 0f || bodyAlpha <= 0f) return

            canvas.save()
            canvas.translate((width - 120f * s) / 2f, (height - 120f * s) / 2f)
            canvas.scale(s, s)

            // 整体落位缩放与偏移
            val bScale = bodyProgress.coerceAtLeast(0.01f)
            val bDy = (1f - bodyProgress).coerceIn(0f, 1f) * -32f
            canvas.translate(0f, bDy)
            canvas.scale(bScale, bScale, 60f, 60f)

            val alphaInt = (bodyAlpha.coerceIn(0f, 1f) * 255).toInt()
            folderBackPaint.alpha = alphaInt
            folderFlapPaint.alpha = alphaInt

            // 1. 文件夹后壳
            canvas.drawPath(folderBackPath, folderBackPaint)

            // 2. 蓝色安卓小人探头（夹在后壳与前盖之间）
            if (botProgress > 0.01f) {
                val botAlpha = (botProgress.coerceIn(0f, 1f) * alphaInt).toInt()
                antennaPaint.alpha = botAlpha
                botHeadPaint.alpha = botAlpha
                eyePaint.alpha = botAlpha

                val botDy = (1f - botProgress) * 26f
                val botSy = 0.45f + 0.55f * botProgress.coerceAtLeast(0f)

                canvas.save()
                canvas.translate(0f, botDy)
                canvas.scale(1f, botSy, 60f, 58f)

                canvas.drawLine(46f, 36f, 40f, 25f, antennaPaint)
                canvas.drawLine(74f, 36f, 80f, 25f, antennaPaint)
                canvas.drawPath(botHeadPath, botHeadPaint)

                // 左眼与右眼眨眼
                canvas.save()
                canvas.scale(1f, eyeScaleY, 50f, 48f)
                canvas.drawCircle(50f, 48f, 3.4f, eyePaint)
                canvas.restore()

                canvas.save()
                canvas.scale(1f, eyeScaleY, 70f, 48f)
                canvas.drawCircle(70f, 48f, 3.4f, eyePaint)
                canvas.restore()

                canvas.restore()
            }

            // 3. 文件夹前盖（开盖微倾动画）
            canvas.save()
            val flapSy = 1f - 0.16f * flapTilt
            canvas.scale(1f, flapSy, 60f, 102f)
            canvas.skew(-0.06f * flapTilt, 0f)
            canvas.drawRoundRect(flapRect, 12f, 12f, folderFlapPaint)
            canvas.restore()

            // 4. SD 字样盖章落印
            if (sdAlpha > 0.01f) {
                sdTextPaint.alpha = (sdAlpha.coerceIn(0f, 1f) * 255).toInt()
                val sdScale = 1.9f - 0.9f * sdProgress
                canvas.save()
                canvas.scale(sdScale, sdScale, 60f, 76f)
                canvas.drawText("SD", 60f, 85f, sdTextPaint)
                canvas.restore()
            }

            canvas.restore()
        }
    }
}
