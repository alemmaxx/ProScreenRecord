package com.proscreenrecord.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

class RecordService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "rec_quiet"
        private const val NID = 7
    }

    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: ScreenRecorder? = null
    private var partFile: File? = null
    private var stopping = false
    private var useMic = false
    private var usePhone = false
    private var floating: FloatingControl? = null
    private var textOverlay: TextOverlay? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (RecState.state == RecState.RECORDING || RecState.state == RecState.PAUSED) {
                notifyNow()
                handler.postDelayed(this, 1000)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        T.en = Prefs.lang(this) == "en"
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> stopRec()
            ACTION_PAUSE -> doPause()
            ACTION_RESUME -> doResume()
        }
        return START_NOT_STICKY
    }

    private fun doPause() { recorder?.pause(); RecState.pause(); notifyNow() }
    private fun doResume() { recorder?.resume(); RecState.resume(); notifyNow() }

    private fun start(intent: Intent) {
        if (projection != null) return
        createChannel()
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)

        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val audio = Prefs.audio(this)
        val micBusy = try {
            getSystemService(android.media.AudioManager::class.java).activeRecordingConfigurations.isNotEmpty()
        } catch (e: Exception) { false }
        useMic = micOk && !micBusy && (audio == Prefs.A_MIC || audio == Prefs.A_BOTH)
        usePhone = micOk && (audio == Prefs.A_PHONE || audio == Prefs.A_BOTH)

        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (useMic && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        RecState.state = RecState.COUNTDOWN
        RecState.countdownLeft = Prefs.countdown(this)
        try {
            startForeground(NID, buildNotif(), type)
        } catch (e: Exception) {
            fail(); return
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = try { if (data != null) mpm.getMediaProjection(code, data) else null } catch (e: Exception) { null }
        if (p == null) { fail(); return }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { handler.post { stopRec() } }
        }, handler)

        if (Prefs.floating(this)) {
            floating = FloatingControl(this,
                onStop = {
                    recorder?.pause()   // cut the video at the tap
                    stopRec()
                },
                onPauseToggle = {
                    when (RecState.state) {
                        RecState.RECORDING -> doPause()
                        RecState.PAUSED -> doResume()
                    }
                }
            ).also { it.show() }
        }
        countdownStep()
    }

    private fun countdownStep() {
        if (stopping) return
        if (RecState.countdownLeft > 0) {
            notifyNow()
            handler.postDelayed({ RecState.countdownLeft--; countdownStep() }, 1000)
        } else {
            begin()
        }
    }

    private fun begin() {
        val p = projection ?: return fail()
        val real = DisplayMetrics()
        val disp = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION") disp.getRealMetrics(real)

        var w = real.widthPixels
        var h = real.heightPixels
        val shortSide = min(w, h)
        val target = when (Prefs.quality(this)) { 1 -> 1080; 2 -> 720; 3 -> 2160; else -> shortSide }
        if (target != shortSide && (target < shortSide || Prefs.quality(this) == 3)) {
            val s = target.toDouble() / shortSide
            w = (w * s).roundToInt(); h = (h * s).roundToInt()
        }
        val (fw, fh) = ScreenRecorder.fitSize(w, h)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val part = File(Store.dir(this), "ProScreen_$stamp.mp4.part")
        partFile = part
        try {
            val r = ScreenRecorder(p, fw, fh, real.densityDpi, Prefs.fps(this), useMic, usePhone, Prefs.noise(this), part)
            r.start()
            recorder = r
        } catch (e: Exception) {
            fail(); return
        }
        RecState.begin()
        textOverlay = TextOverlay(this).also { it.show() }
        notifyNow()
        handler.postDelayed(ticker, 1000)
    }

    private fun fail() {
        RecState.lastOk = false
        handler.post { Toast.makeText(this, T.t("rec_failed"), Toast.LENGTH_SHORT).show() }
        finish(false)
    }

    private fun stopRec() {
        if (stopping) return
        stopping = true
        handler.removeCallbacksAndMessages(null)
        val r = recorder
        recorder = null
        if (r == null) { finish(false); return }
        RecState.state = RecState.SAVING
        notifyNow()
        Thread {
            val ok = r.stop()
            handler.post {
                val part = partFile
                var saved = false
                if (part != null) {
                    if (ok) saved = part.renameTo(File(part.parentFile, part.name.removeSuffix(".part")))
                    if (!saved) part.delete()
                }
                RecState.lastOk = saved
                if (!saved) Toast.makeText(this, T.t("rec_failed"), Toast.LENGTH_SHORT).show()
                finish(saved)
            }
        }.start()
    }

    private fun finish(@Suppress("UNUSED_PARAMETER") ok: Boolean) {
        stopping = true
        handler.removeCallbacksAndMessages(null)
        floating?.hide(); floating = null
        textOverlay?.hide(); textOverlay = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        RecState.state = RecState.IDLE
        RecState.doneCounter++
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (recorder != null) {
            val r = recorder; recorder = null
            try { r?.stop() } catch (_: Exception) {}
            partFile?.let { f -> f.renameTo(File(f.parentFile, f.name.removeSuffix(".part"))) }
            RecState.state = RecState.IDLE
            RecState.doneCounter++
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notification

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "ProScreenRecord", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                }
            )
        }
    }

    private fun pi(action: String, req: Int) = PendingIntent.getService(
        this, req, Intent(this, RecordService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotif(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = when (RecState.state) {
            RecState.COUNTDOWN -> String.format(T.t("starting"), RecState.countdownLeft)
            RecState.PAUSED -> T.t("paused") + " · " + RecState.fmt(RecState.elapsedMs())
            RecState.SAVING -> T.t("saving")
            else -> T.t("recording") + " · " + RecState.fmt(RecState.elapsedMs())
        }
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_blank)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentTitle("ProScreenRecord")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        when (RecState.state) {
            RecState.RECORDING -> b.addAction(R.drawable.ic_pause, T.t("pause"), pi(ACTION_PAUSE, 1))
            RecState.PAUSED -> b.addAction(R.drawable.ic_play, T.t("resume"), pi(ACTION_RESUME, 2))
        }
        if (RecState.state != RecState.SAVING) b.addAction(R.drawable.ic_stop, T.t("stop"), pi(ACTION_STOP, 3))
        return b.build()
    }

    private fun notifyNow() {
        floating?.update()
        try {
            getSystemService(NotificationManager::class.java).notify(NID, buildNotif())
        } catch (_: Exception) {}
    }
}
