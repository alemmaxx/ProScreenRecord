package com.proscreenrecord.share

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import kotlin.math.max

/**
 * Mic yang dah "bersih": buka mic phone + penapis bising phone,
 * kemudian setiap bacaan dihantar melalui VoiceFx (suara gaya TikTok).
 *
 * Output: PCM 16-bit, 44100 Hz, STEREO berselang (L,R,L,R...).
 * Perlu izin RECORD_AUDIO sebelum start().
 *
 * Contoh:
 *   val mic = CleanMic()
 *   mic.start()
 *   val buf = ShortArray(2048)            // 1024 frame stereo
 *   while (recording) {
 *       val n = mic.read(buf)             // n = bilangan sampel
 *       if (n > 0) encoderFeed(buf, n)    // hantar ke AAC encoder / fail
 *   }
 *   mic.stop()
 */
@SuppressLint("MissingPermission")
class CleanMic(private val rate: Int = 44100) {

    private var rec: AudioRecord? = null
    private var mono = false
    private val effects = mutableListOf<AudioEffect>()
    private val fx = VoiceFx(rate)
    private var tmp = ShortArray(0)

    fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val size = max(minBuf * 4, rate * 2)   // ~0.5 s
        // Mod rakaman biasa (suara penuh). VOICE_COMMUNICATION hanya sandaran (bunyi macam panggilan).
        val sources = listOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        )
        for (src in sources) {
            rec = build(src, AudioFormat.CHANNEL_IN_MONO, size); mono = rec != null
            if (rec == null) { rec = build(src, AudioFormat.CHANNEL_IN_STEREO, size); mono = false }
            if (rec != null) break
        }
        val r = rec ?: return false
        try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.let { it.enabled = true; effects.add(it) } } catch (_: Exception) {}
        try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.let { it.enabled = true; effects.add(it) } } catch (_: Exception) {}
        r.startRecording()
        return true
    }

    private fun build(src: Int, mask: Int, size: Int): AudioRecord? = try {
        AudioRecord.Builder()
            .setAudioSource(src)
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(mask).build()
            )
            .setBufferSizeInBytes(size)
            .build()
            .let { if (it.state == AudioRecord.STATE_INITIALIZED) it else { it.release(); null } }
    } catch (e: Exception) { null }

    /**
     * Baca & proses. [out] mesti saiz genap (stereo). Blocking.
     * Pulangkan bilangan sampel stereo yang ditulis.
     */
    fun read(out: ShortArray): Int {
        val r = rec ?: return 0
        val frames = out.size / 2
        val n: Int
        if (mono) {
            if (tmp.size < frames) tmp = ShortArray(frames)
            val got = r.read(tmp, 0, frames)
            if (got <= 0) return 0
            for (i in 0 until got) { out[2 * i] = tmp[i]; out[2 * i + 1] = tmp[i] }
            n = got * 2
        } else {
            n = r.read(out, 0, frames * 2)
            if (n <= 0) return 0
        }
        fx.processMic(out, n)
        for (i in 0 until n) out[i] = (fx.limit(out[i] / 32768f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        return n
    }

    fun stop() {
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        effects.forEach { try { it.release() } catch (_: Exception) {} }
        effects.clear()
        rec = null
    }
}
