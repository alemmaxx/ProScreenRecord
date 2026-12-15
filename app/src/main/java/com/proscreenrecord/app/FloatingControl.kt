package com.proscreenrecord.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Invisible hot corner (top-right). Double-tap → recording pauses first,
 * then the controls appear, so they never get into the video.
 */
class FloatingControl(
    private val ctx: Context,
    private val onReveal: () -> Unit,   // pause before showing
    private val onHide: () -> Unit,     // resume after hiding
    private val onStop: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private lateinit var hot: View
    private lateinit var panel: LinearLayout
    private lateinit var time: TextView
    private var open = false

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        x = 0; y = 0
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun show() {
        if (root != null || !Settings.canDrawOverlays(ctx)) return
        try { build(); wm.addView(root, lp) } catch (e: Exception) { root = null }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        val r = FrameLayout(ctx)

        // Fully transparent touch area – nothing is drawn, so nothing is recorded.
        hot = View(ctx)
        val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean { reveal(); return true }
        })
        hot.setOnTouchListener { _, e -> gd.onTouchEvent(e) }
        r.addView(hot, FrameLayout.LayoutParams(dp(52), dp(52)))

        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#F2121A23"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            visibility = View.GONE
        }
        time = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, 0, dp(10), 0)
        }
        panel.addView(time)
        panel.addView(iconButton(R.drawable.ic_play, Color.WHITE) { conceal() }, LinearLayout.LayoutParams(dp(46), dp(46)))
        panel.addView(iconButton(R.drawable.ic_stop, Color.parseColor("#F0413B")) { onStop() },
            LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(6) })
        r.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8); marginEnd = dp(8); gravity = Gravity.END })
        root = r
    }

    private fun iconButton(icon: Int, tint: Int, click: () -> Unit) = ImageButton(ctx).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(tint)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#26FFFFFF")) }
        setPadding(dp(10), dp(10), dp(10), dp(10))
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setOnClickListener { click() }
    }

    private fun reveal() {
        if (open) return
        open = true
        onReveal()                       // pause first
        main.postDelayed({               // then draw the controls
            hot.visibility = View.GONE
            panel.visibility = View.VISIBLE
            update()
        }, 120)
    }

    private fun conceal() {
        if (!open) return
        open = false
        panel.visibility = View.GONE
        hot.visibility = View.VISIBLE
        main.postDelayed({ onHide() }, 400)   // resume once the panel is gone from screen
    }

    fun update() {
        if (root == null || !open) return
        time.text = when (RecState.state) {
            RecState.COUNTDOWN -> RecState.countdownLeft.toString()
            RecState.SAVING -> "…"
            else -> RecState.fmt(RecState.elapsedMs())
        }
    }

    fun hide() {
        main.removeCallbacksAndMessages(null)
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }
}
