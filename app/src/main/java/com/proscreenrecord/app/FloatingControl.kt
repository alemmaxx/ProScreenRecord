package com.proscreenrecord.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/** Round stop button at bottom-right. One tap = stop. */
class FloatingControl(
    private val ctx: Context,
    private val onStop: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null
    private var stopped = false

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.END
        x = dp(18); y = dp(28)
    }

    fun show() {
        if (root != null || !Settings.canDrawOverlays(ctx)) return
        val size = dp(54)
        val r = FrameLayout(ctx)
        val ring = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33000000"))
                setStroke(dp(3), Color.WHITE)
            }
        }
        val square = View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(Color.parseColor("#F0413B")) }
        }
        r.addView(ring, FrameLayout.LayoutParams(size, size))
        r.addView(square, FrameLayout.LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.CENTER })
        r.setOnClickListener {
            if (!stopped) { stopped = true; onStop() }
        }
        root = r
        try { wm.addView(r, lp) } catch (e: Exception) { root = null }
        update()
    }

    /** Full view during countdown; faint (or hidden) while recording. */
    fun update() {
        val r = root ?: return
        r.alpha = when (RecState.state) {
            RecState.COUNTDOWN -> 1f
            else -> if (Prefs.hideDot(ctx)) 0.2f else 0.7f
        }
    }

    fun hide() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }
}
