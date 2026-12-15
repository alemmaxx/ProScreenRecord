package com.proscreenrecord.app

import android.content.Context

/** Short BM / EN texts. */
object T {
    @Volatile var en = false
    private val m = mapOf(
        "tab_record" to ("Rakam" to "Record"),
        "tab_gallery" to ("Galeri" to "Gallery"),
        "tab_settings" to ("Tetapan" to "Settings"),
        "ready" to ("Sedia" to "Ready"),
        "recording" to ("Merakam" to "Recording"),
        "paused" to ("Dijeda" to "Paused"),
        "starting" to ("Mula dalam %d" to "Starting in %d"),
        "saving" to ("Menyimpan…" to "Saving…"),
        "audio" to ("Suara" to "Audio"),
        "a_none" to ("Tiada" to "None"),
        "a_mic" to ("Mic" to "Mic"),
        "a_phone" to ("Phone" to "Phone"),
        "a_both" to ("Mic + Phone" to "Mic + Phone"),
        "audio_hint" to ("Sesetengah app sekat bunyi" to "Some apps block audio"),
        "pause" to ("Jeda" to "Pause"),
        "resume" to ("Sambung" to "Resume"),
        "stop" to ("Berhenti" to "Stop"),
        "quality" to ("Kualiti" to "Quality"),
        "q_native" to ("Asal" to "Native"),
        "fps" to ("FPS" to "FPS"),
        "countdown" to ("Kiraan" to "Countdown"),
        "off" to ("Tiada" to "Off"),
        "after" to ("Bila mula" to "On start"),
        "af_home" to ("Ke skrin utama" to "Go home"),
        "af_stay" to ("Kekal" to "Stay"),
        "version" to ("Versi" to "Version"),
        "empty" to ("Belum ada rakaman" to "No recordings yet"),
        "count" to ("%d video · %s" to "%d videos · %s"),
        "saved_phone" to ("Disimpan: Movies/ProScreenRecord" to "Saved: Movies/ProScreenRecord"),
        "on_phone" to ("Di phone" to "On phone"),
        "share" to ("Kongsi" to "Share"),
        "rename" to ("Tukar nama" to "Rename"),
        "delete" to ("Padam" to "Delete"),
        "delete_q" to ("Padam video ini?" to "Delete this video?"),
        "cancel" to ("Batal" to "Cancel"),
        "ok" to ("OK" to "OK"),
        "rec_done" to ("Rakaman disimpan" to "Recording saved"),
        "need_mic" to ("Perlu izin mic untuk suara" to "Mic permission needed for audio"),
        "cancelled" to ("Dibatalkan" to "Cancelled"),
        "failed" to ("Gagal" to "Failed"),
        "rec_failed" to ("Gagal rakam" to "Recording failed"),
        "name_used" to ("Nama sudah ada" to "Name already used"),
    )

    fun t(k: String): String = m[k]?.let { if (en) it.second else it.first } ?: k
}

/** App settings. */
object Prefs {
    const val A_NONE = 0
    const val A_MIC = 1
    const val A_PHONE = 2
    const val A_BOTH = 3

    private fun sp(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun lang(c: Context) = sp(c).getString("lang", "bm")!!
    fun setLang(c: Context, v: String) = sp(c).edit().putString("lang", v).apply()

    fun audio(c: Context) = sp(c).getInt("audio", A_BOTH)
    fun setAudio(c: Context, v: Int) = sp(c).edit().putInt("audio", v).apply()

    /** 0 = native, 1 = 1080p, 2 = 720p */
    fun quality(c: Context) = sp(c).getInt("quality", 1)
    fun setQuality(c: Context, v: Int) = sp(c).edit().putInt("quality", v).apply()

    fun fps(c: Context) = sp(c).getInt("fps", 30)
    fun setFps(c: Context, v: Int) = sp(c).edit().putInt("fps", v).apply()

    fun countdown(c: Context) = sp(c).getInt("countdown", 3)
    fun setCountdown(c: Context, v: Int) = sp(c).edit().putInt("countdown", v).apply()

    fun goHome(c: Context) = sp(c).getBoolean("goHome", true)
    fun setGoHome(c: Context, v: Boolean) = sp(c).edit().putBoolean("goHome", v).apply()

    fun savedSet(c: Context): Set<String> = sp(c).getStringSet("saved", emptySet())!!.toSet()
    fun markSaved(c: Context, name: String, on: Boolean) {
        val s = savedSet(c).toMutableSet()
        if (on) s.add(name) else s.remove(name)
        sp(c).edit().putStringSet("saved", s).apply()
    }
}

/** Live recording state, shared by service and screen. */
object RecState {
    const val IDLE = 0
    const val COUNTDOWN = 1
    const val RECORDING = 2
    const val PAUSED = 3
    const val SAVING = 4

    @Volatile var state = IDLE
    @Volatile var countdownLeft = 0
    @Volatile var doneCounter = 0
    @Volatile var lastOk = true

    private var startMs = 0L
    private var pausedTotal = 0L
    private var pauseAt = 0L

    @Synchronized fun begin() {
        startMs = System.currentTimeMillis(); pausedTotal = 0; pauseAt = 0; state = RECORDING
    }
    @Synchronized fun pause() {
        if (state == RECORDING) { pauseAt = System.currentTimeMillis(); state = PAUSED }
    }
    @Synchronized fun resume() {
        if (state == PAUSED) { pausedTotal += System.currentTimeMillis() - pauseAt; state = RECORDING }
    }
    @Synchronized fun elapsedMs(): Long = when (state) {
        RECORDING -> System.currentTimeMillis() - startMs - pausedTotal
        PAUSED -> pauseAt - startMs - pausedTotal
        else -> 0L
    }

    fun fmt(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%02d:%02d", m, sec)
    }
}
