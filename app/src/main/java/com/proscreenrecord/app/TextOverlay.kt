package com.proscreenrecord.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/** Ad / link text shown on screen while recording, so it appears in the video. */
class TextOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var view: TextView? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun show() {
        val text = Prefs.overlayText(ctx).trim()
        if (text.isEmpty() || view != null || !Settings.canDrawOverlays(ctx)) return
        val tv = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.9).toInt()
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#B3000000"))
            }
        }
        val pos = Prefs.overlayPos(ctx)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            alpha = 0.8f   // lets taps pass through to the app below (Android 12+)
            gravity = Gravity.CENTER_HORIZONTAL or when (pos) {
                0 -> Gravity.TOP
                1 -> Gravity.CENTER_VERTICAL
                else -> Gravity.BOTTOM
            }
            y = when (pos) { 0 -> dp(24); 1 -> 0; else -> dp(110) }
        }
        try { wm.addView(tv, lp); view = tv } catch (_: Exception) {}
    }

    fun hide() {
        view?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        view = null
    }
}
