package io.github.jpzh.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jpzh.Prefs
import kotlin.math.abs

/**
 * 悬浮字幕：两个 window。
 *  1) 字幕本体：全宽、不接收触摸（点穿到下面的 App），半透明圆角块。
 *  2) 右侧小圆钮：上下拖动改变字幕高度，单击临时收起/展开字幕。
 *
 * 所有方法都自己 post 到主线程，调用方在哪个线程调都行。
 */
class SubtitleOverlay(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var root: FrameLayout? = null
    private var jpView: TextView? = null
    private var zhView: TextView? = null
    private var cardLp: WindowManager.LayoutParams? = null

    private var handle: TextView? = null

    private var attached = false
    private var userHidden = false
    private var fadeTask: Runnable? = null

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    private fun defaultY(): Int {
        val saved = Prefs.overlayY
        return if (saved >= 0) saved else (screenHeight() * 0.72).toInt()
    }

    fun show() {
        main.post {
            if (attached) return@post
            try {
                attachCard()
                attachHandle()
                attached = true
            } catch (t: Throwable) {
                attached = false
                safeRemove(root)
                safeRemove(handle)
                root = null
                handle = null
            }
        }
    }

    fun update(jp: String, zh: String, bilingual: Boolean) {
        main.post {
            val z = zhView
            val j = jpView
            val r = root
            if (z == null || j == null || r == null) return@post

            val hasZh = zh.isNotBlank()
            val size = Prefs.fontSizeSp.toFloat()

            z.text = if (hasZh) zh else jp
            z.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (hasZh) size else (size - 2).coerceAtLeast(10f))

            val showJp = bilingual && hasZh && jp.isNotBlank()
            j.text = jp
            j.visibility = if (showJp) View.VISIBLE else View.GONE
            j.setTextSize(TypedValue.COMPLEX_UNIT_SP, (size - 7).coerceAtLeast(10f))

            if (!userHidden) {
                r.visibility = View.VISIBLE
                r.alpha = 1f
            }
            scheduleFade()
        }
    }

    fun clear() {
        main.post {
            zhView?.text = ""
            jpView?.text = ""
        }
    }

    fun hide() {
        main.post {
            fadeTask?.let { main.removeCallbacks(it) }
            safeRemove(root)
            safeRemove(handle)
            root = null
            jpView = null
            zhView = null
            handle = null
            cardLp = null
            attached = false
        }
    }

    private fun safeRemove(v: View?) {
        if (v == null) return
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
        }
    }

    private fun scheduleFade() {
        fadeTask?.let { main.removeCallbacks(it) }
        val task = Runnable {
            root?.let { r ->
                r.animate().alpha(0f).setDuration(450).withEndAction {
                    if (r.alpha == 0f) r.visibility = View.INVISIBLE
                }.start()
            }
        }
        fadeTask = task
        main.postDelayed(task, 6500)
    }

    private fun attachCard() {
        val size = Prefs.fontSizeSp.toFloat()

        val jp = TextView(context).apply {
            setTextColor(0xFFD9E2EC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (size - 7).coerceAtLeast(10f))
            gravity = Gravity.CENTER
            maxLines = 3
            visibility = View.GONE
        }

        val zh = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 3
            setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
        }

        val block = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(10), dp(16), dp(11))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xB8000000.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
            addView(
                jp,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                zh,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val outer = FrameLayout(context).apply {
            setPadding(dp(10), 0, dp(10), 0)
            addView(
                block,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            )
            visibility = View.INVISIBLE
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = defaultY()
        }

        wm.addView(outer, lp)
        root = outer
        jpView = jp
        zhView = zh
        cardLp = lp
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHandle() {
        val tv = TextView(context).apply {
            text = "字"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            alpha = 0.35f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC1F2A37.toInt())
                setStroke(dp(1), 0x66FFFFFF)
            }
        }

        val lp = WindowManager.LayoutParams(
            dp(38),
            dp(38),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(8)
            y = defaultY() + dp(6)
        }

        var startY = 0
        var startRaw = 0f
        var moved = false

        tv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = lp.y
                    startRaw = e.rawY
                    moved = false
                    v.alpha = 0.95f
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dy = (e.rawY - startRaw).toInt()
                    if (abs(dy) > dp(4)) moved = true
                    val ny = (startY + dy).coerceIn(0, (screenHeight() - dp(64)).coerceAtLeast(0))
                    lp.y = ny
                    wm.updateViewLayout(v, lp)
                    val cl = cardLp
                    val r = root
                    if (cl != null && r != null) {
                        cl.y = ny - dp(6)
                        wm.updateViewLayout(r, cl)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                    v.alpha = 0.35f
                    if (moved) Prefs.overlayY = lp.y else toggleVisible()
                    true
                }

                else -> false
            }
        }

        wm.addView(tv, lp)
        handle = tv
    }

    private fun toggleVisible() {
        userHidden = !userHidden
        val r = root ?: return
        if (userHidden) {
            fadeTask?.let { main.removeCallbacks(it) }
            r.visibility = View.INVISIBLE
        } else {
            r.visibility = View.VISIBLE
            r.alpha = 1f
            scheduleFade()
        }
    }
}
