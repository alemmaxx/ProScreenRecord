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
    private val onPauseToggle: () -> Unit,
) {
    private var pauseIcon: android.widget.ImageView? = null
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: View? = null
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
        val row = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // pause / resume
        val p = FrameLayout(ctx)
        p.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33000000"))
                setStroke(dp(3), Color.WHITE)
            }
        }, FrameLayout.LayoutParams(size, size))
        val icon = android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.ic_pause)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        }
        p.addView(icon, FrameLayout.LayoutParams(dp(26), dp(26)).apply { gravity = Gravity.CENTER })
        p.setOnClickListener { if (!stopped) onPauseToggle() }
        pauseIcon = icon
        row.addView(p, android.widget.LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(14) })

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
        row.addView(r, android.widget.LinearLayout.LayoutParams(size, size))
        root = row
        try { wm.addView(row, lp) } catch (e: Exception) { root = null }
        update()
    }

    /** Full view during countdown; faint (or hidden) while recording. */
    fun update() {
        val r = root ?: return
        pauseIcon?.setImageResource(if (RecState.state == RecState.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)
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
