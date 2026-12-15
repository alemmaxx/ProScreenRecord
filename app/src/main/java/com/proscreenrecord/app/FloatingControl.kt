package com.proscreenrecord.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Small draggable pill over other apps: tap to show Pause / Stop. */
class FloatingControl(
    private val ctx: Context,
    private val onPauseToggle: () -> Unit,
    private val onStop: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private lateinit var dot: View
    private lateinit var time: TextView
    private lateinit var pauseBtn: ImageButton
    private lateinit var stopBtn: ImageButton
    private var expanded = false

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = Prefs.floatX(ctx)
        y = Prefs.floatY(ctx)
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun show() {
        if (root != null || !Settings.canDrawOverlays(ctx)) return
        try {
            build()
            wm.addView(root, lp)
        } catch (e: Exception) {
            root = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        val r = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#E6121A23"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }

        val handle = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), dp(8), dp(6))
        }
        dot = View(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#F0413B")) }
        }
        handle.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)))
        time = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(8), 0, 0, 0)
            text = "00:00"
        }
        handle.addView(time)
        r.addView(handle)

        pauseBtn = iconButton(R.drawable.ic_pause, Color.WHITE) { onPauseToggle() }
        stopBtn = iconButton(R.drawable.ic_stop, Color.parseColor("#F0413B")) { onStop() }
        r.addView(pauseBtn, LinearLayout.LayoutParams(dp(42), dp(42)))
        r.addView(stopBtn, LinearLayout.LayoutParams(dp(42), dp(42)))
        setExpanded(false)

        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        lp.x = (ox + dx).toInt(); lp.y = (oy + dy).toInt()
                        try { wm.updateViewLayout(root, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) Prefs.setFloatPos(ctx, lp.x, lp.y) else setExpanded(!expanded)
                    true
                }
                else -> false
            }
        }
        root = r
    }

    private fun iconButton(icon: Int, tint: Int, click: () -> Unit) = ImageButton(ctx).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(tint)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#22FFFFFF")) }
        setPadding(dp(9), dp(9), dp(9), dp(9))
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setOnClickListener { click() }
        (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(4)
    }

    private fun setExpanded(on: Boolean) {
        expanded = on
        val v = if (on) View.VISIBLE else View.GONE
        pauseBtn.visibility = v
        stopBtn.visibility = v
        root?.alpha = if (on) 1f else 0.75f
    }

    fun update() {
        if (root == null) return
        val st = RecState.state
        time.text = when (st) {
            RecState.COUNTDOWN -> RecState.countdownLeft.toString()
            RecState.SAVING -> "…"
            else -> RecState.fmt(RecState.elapsedMs())
        }
        dot.alpha = if (st == RecState.PAUSED) 0.35f else 1f
        pauseBtn.setImageResource(if (st == RecState.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)
        pauseBtn.isEnabled = st == RecState.RECORDING || st == RecState.PAUSED
        pauseBtn.alpha = if (pauseBtn.isEnabled) 1f else 0.4f
    }

    fun hide() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }
}
