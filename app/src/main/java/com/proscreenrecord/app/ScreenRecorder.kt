package com.proscreenrecord.app

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Bundle
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Screen → H.264 video, phone sound and/or mic → AAC, muxed to MP4.
 * All timestamps are in the System.nanoTime() domain (µs).
 */
@SuppressLint("MissingPermission")
class ScreenRecorder(
    private val projection: MediaProjection,
    private val width: Int,
    private val height: Int,
    private val dpi: Int,
    private val fps: Int,
    private val useMic: Boolean,
    private val usePhone: Boolean,
    private val noiseCancel: Boolean,
    private val out: File,
) {
    companion object {
        private const val VMIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val AMIME = MediaFormat.MIMETYPE_AUDIO_AAC
        private const val RATE = 44100
        private const val CHUNK = 1024 // frames per AAC input

        private fun encoderInfo(): MediaCodecInfo? =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(VMIME, true) } &&
                    info.isHardwareAccelerated
            } ?: MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(VMIME, true) }
            }

        private fun align(v: Int) = max(16, (v / 16) * 16)

        /** Shrink the size until the phone's encoder accepts it. */
        fun fitSize(w0: Int, h0: Int): Pair<Int, Int> {
            val caps = try { encoderInfo()?.getCapabilitiesForType(VMIME)?.videoCapabilities } catch (e: Exception) { null }
            var w = align(w0); var h = align(h0)
            var n = 0
            while (caps != null && !caps.isSizeSupported(w, h) && n < 25) {
                w = align((w * 0.92).toInt()); h = align((h * 0.92).toInt()); n++
            }
            return w to h
        }
    }

    private val lock = Object()
    private val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private lateinit var vEnc: MediaCodec
    private var aEnc: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var vDisplay: VirtualDisplay? = null
    private var micRec: AudioRecord? = null
    private var micMono = false
    private var phoneRec: AudioRecord? = null
    private val effects = mutableListOf<AudioEffect>()

    private var vTrack = -1
    private var aTrack = -1
    private var tracksNeeded = 1
    private var muxStarted = false
    private var needKey = true
    private var syncAsked = false
    private var lastV = -1L
    private var lastA = -1L
    private var videoFrames = 0
    private var baseUs = 0L

    @Volatile private var running = false
    private var paused = false
    private var pauseStartUs = 0L
    private var pausedTotalUs = 0L

    private var vThread: Thread? = null
    private var aThread: Thread? = null

    private fun nowUs() = System.nanoTime() / 1000

    fun start() {
        // ---- video ----
        val info = encoderInfo()
        val caps = try { info?.getCapabilitiesForType(VMIME)?.videoCapabilities } catch (e: Exception) { null }
        var bitrate = (width.toLong() * height * fps * 0.14).toInt().coerceIn(3_000_000, 40_000_000)
        caps?.bitrateRange?.let { bitrate = bitrate.coerceIn(it.lower, it.upper) }

        val fmt = MediaFormat.createVideoFormat(VMIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
        }
        vEnc = if (info != null) MediaCodec.createByCodecName(info.name) else MediaCodec.createEncoderByType(VMIME)
        vEnc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = vEnc.createInputSurface()

        // ---- audio ----
        if (useMic || usePhone) setupAudio()
        tracksNeeded = if (aEnc != null) 2 else 1

        vEnc.start()
        aEnc?.start()
        baseUs = nowUs()
        running = true

        vDisplay = projection.createVirtualDisplay(
            "ProScreenRecord", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null
        )

        vThread = Thread({ videoLoop() }, "rec-video").apply { start() }
        if (aEnc != null) aThread = Thread({ audioLoop() }, "rec-audio").apply { start() }
    }

    private fun setupAudio() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = max(minBuf * 4, RATE * 4 / 2) // ≥ 0.5 s
        fun fmt(mask: Int) = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(mask)
            .build()

        if (usePhone) {
            phoneRec = try {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder()
                    .setAudioFormat(fmt(AudioFormat.CHANNEL_IN_STEREO))
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build()
                    .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            } catch (e: Exception) { null }
        }
        if (useMic) {
            // Noise cancel: voice source (phone's own noise + echo filter), then plain mic as fallback.
            val sources = if (noiseCancel)
                listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)
            else listOf(MediaRecorder.AudioSource.MIC)
            loop@ for (src in sources) {
                micRec = buildMic(src, fmt(AudioFormat.CHANNEL_IN_STEREO), bufSize)
                micMono = false
                if (micRec == null) {
                    micRec = buildMic(src, fmt(AudioFormat.CHANNEL_IN_MONO), bufSize)
                    micMono = micRec != null
                }
                if (micRec != null) break@loop
            }
            if (noiseCancel) micRec?.let { addEffects(it.audioSessionId) }
        }
        if (phoneRec == null && micRec == null) return

        val af = MediaFormat.createAudioFormat(AMIME, RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2 * 2 * 2)
        }
        aEnc = try {
            MediaCodec.createEncoderByType(AMIME).apply { configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
        } catch (e: Exception) {
            phoneRec?.release(); phoneRec = null; micRec?.release(); micRec = null
            null
        }
    }

    private fun addEffects(session: Int) {
        try {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.let { it.enabled = true; effects.add(it) }
        } catch (_: Exception) {}
        try {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.let { it.enabled = true; effects.add(it) }
        } catch (_: Exception) {}
    }

    private fun buildMic(source: Int, f: AudioFormat, size: Int): AudioRecord? = try {
        AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(f)
            .setBufferSizeInBytes(size)
            .build()
            .let { if (it.state == AudioRecord.STATE_INITIALIZED) it else { it.release(); null } }
    } catch (e: Exception) { null }

    // ------------------------------------------------------------------ pause

    fun pause() = synchronized(lock) {
        if (!paused) { paused = true; pauseStartUs = nowUs() }
    }

    fun resume() = synchronized(lock) {
        if (paused) {
            pausedTotalUs += nowUs() - pauseStartUs
            paused = false
            needKey = true
            askSync()
        }
    }

    private fun askSync() {
        if (syncAsked) return
        syncAsked = true
        try { vEnc.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ muxing

    private fun addTrack(video: Boolean, format: MediaFormat) = synchronized(lock) {
        if (muxStarted) return@synchronized
        if (video) vTrack = muxer.addTrack(format) else aTrack = muxer.addTrack(format)
        val have = (if (vTrack >= 0) 1 else 0) + (if (aTrack >= 0) 1 else 0)
        if (have == tracksNeeded) {
            muxer.start()
            muxStarted = true
            needKey = true
            askSync()
        }
    }

    private fun write(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (!muxStarted || paused) {
            if (video) needKey = true
            return@synchronized
        }
        if (video && needKey) {
            if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) { askSync(); return@synchronized }
            needKey = false
            syncAsked = false
        }
        var pts = info.presentationTimeUs - baseUs - pausedTotalUs
        if (pts < 0) return@synchronized
        if (video) {
            if (pts <= lastV) pts = lastV + 1
            lastV = pts
        } else {
            if (pts <= lastA) pts = lastA + 1
            lastA = pts
        }
        val bi = MediaCodec.BufferInfo().apply { set(info.offset, info.size, pts, info.flags) }
        buf.position(info.offset); buf.limit(info.offset + info.size)
        try {
            muxer.writeSampleData(if (video) vTrack else aTrack, buf, bi)
            if (video) videoFrames++
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ loops

    private fun videoLoop() {
        val info = MediaCodec.BufferInfo()
        var deadline = 0L
        try {
            while (true) {
                if (!running) {
                    if (deadline == 0L) deadline = System.currentTimeMillis() + 3000
                    else if (System.currentTimeMillis() > deadline) break
                }
                val idx = vEnc.dequeueOutputBuffer(info, 10_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(true, vEnc.outputFormat)
                    idx >= 0 -> {
                        val buf = vEnc.getOutputBuffer(idx)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && info.size > 0 && buf != null) write(true, buf, info)
                        vEnc.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } catch (_: Exception) {}
    }

    /** Ring buffer of interleaved stereo shorts. */
    private class Fifo(cap: Int) {
        private val a = ShortArray(cap)
        private var r = 0; private var w = 0
        var size = 0; private set
        fun push(src: ShortArray, n: Int, mono: Boolean) {
            if (mono) for (i in 0 until n) { put(src[i]); put(src[i]) }
            else for (i in 0 until n) put(src[i])
        }
        private fun put(s: Short) {
            if (size == a.size) { r = (r + 1) % a.size; size-- }
            a[w] = s; w = (w + 1) % a.size; size++
        }
        fun take(dst: ShortArray, n: Int): Int {
            val k = min(n, size)
            for (i in 0 until k) { dst[i] = a[r]; r = (r + 1) % a.size }
            size -= k
            return k
        }
        fun drop(n: Int) { val k = min(n, size); r = (r + k) % a.size; size -= k }
    }

    private fun pull(rec: AudioRecord?, fifo: Fifo, tmp: ShortArray, mono: Boolean) {
        if (rec == null) return
        while (true) {
            val n = rec.read(tmp, 0, tmp.size, AudioRecord.READ_NON_BLOCKING)
            if (n <= 0) break
            fifo.push(tmp, n, mono)
            if (n < tmp.size) break
        }
    }

    private fun audioLoop() {
        val enc = aEnc ?: return
        val samples = CHUNK * 2
        val fP = Fifo(RATE * 2 * 2)
        val fM = Fifo(RATE * 2 * 2)
        val tmp = ShortArray(4096)
        val bufP = ShortArray(samples)
        val bufM = ShortArray(samples)
        val outBuf = ShortArray(samples)
        val info = MediaCodec.BufferInfo()
        val delayUs = 150_000L
        val maxKeep = RATE * 2 * 6 / 10 // 0.6 s
        val keep = RATE * 2 * 2 / 10    // 0.2 s

        try {
            phoneRec?.startRecording()
            micRec?.startRecording()
            val t0 = nowUs()
            var produced = 0L

            while (running) {
                pull(phoneRec, fP, tmp, false)
                pull(micRec, fM, tmp, micMono)
                if (fP.size > maxKeep) fP.drop(fP.size - keep)
                if (fM.size > maxKeep) fM.drop(fM.size - keep)

                val due = ((nowUs() - t0 - delayUs).coerceAtLeast(0L) * RATE) / 1_000_000L
                if (produced + CHUNK <= due) {
                    java.util.Arrays.fill(bufP, 0); java.util.Arrays.fill(bufM, 0)
                    if (phoneRec != null) fP.take(bufP, samples)
                    if (micRec != null) {
                        fM.take(bufM, samples)
                        if (noiseCancel) gate(bufM, samples)
                    }
                    for (i in 0 until samples) {
                        val s = bufP[i] + bufM[i]
                        outBuf[i] = s.coerceIn(-32768, 32767).toShort()
                    }
                    val pts = t0 + produced * 1_000_000L / RATE
                    produced += CHUNK
                    val idx = enc.dequeueInputBuffer(5_000)
                    if (idx >= 0) {
                        val ib = enc.getInputBuffer(idx)!!
                        ib.clear()
                        ib.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(outBuf, 0, samples)
                        enc.queueInputBuffer(idx, 0, samples * 2, pts, 0)
                    }
                } else {
                    Thread.sleep(4)
                }
                drainAudio(enc, info, false)
            }

            val idx = enc.dequeueInputBuffer(100_000)
            if (idx >= 0) {
                enc.queueInputBuffer(idx, 0, 0, t0 + produced * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainAudio(enc, info, true)
        } catch (_: Exception) {}
    }

    private var gateGain = 1f

    /** Softly lowers quiet background hiss between words. */
    private fun gate(buf: ShortArray, n: Int) {
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
        val rms = kotlin.math.sqrt(sum / n)
        val target = when {
            rms < 180 -> 0.08f
            rms < 450 -> 0.08f + (rms.toFloat() - 180f) / 270f * 0.92f
            else -> 1f
        }
        val start = gateGain
        val end = if (target > gateGain) target else gateGain + (target - gateGain) * 0.25f
        for (i in 0 until n) {
            val g = start + (end - start) * i / n
            buf[i] = (buf[i] * g).toInt().coerceIn(-32768, 32767).toShort()
        }
        gateGain = end
    }

    private fun drainAudio(enc: MediaCodec, info: MediaCodec.BufferInfo, untilEos: Boolean) {
        val deadline = System.currentTimeMillis() + 2000
        while (true) {
            val idx = enc.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(false, enc.outputFormat)
                idx >= 0 -> {
                    val buf = enc.getOutputBuffer(idx)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0 && buf != null) write(false, buf, info)
                    enc.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> if (!untilEos || System.currentTimeMillis() > deadline) return
            }
        }
    }

    // ------------------------------------------------------------------ stop

    /** Finish the file. Returns true if a playable video was written. */
    fun stop(): Boolean {
        running = false
        try { vDisplay?.release() } catch (_: Exception) {}
        try { vEnc.signalEndOfInputStream() } catch (_: Exception) {}
        try { vThread?.join(5000) } catch (_: Exception) {}
        try { aThread?.join(5000) } catch (_: Exception) {}

        try { vEnc.stop() } catch (_: Exception) {}
        try { vEnc.release() } catch (_: Exception) {}
        try { aEnc?.stop() } catch (_: Exception) {}
        try { aEnc?.release() } catch (_: Exception) {}
        try { inputSurface?.release() } catch (_: Exception) {}
        try { phoneRec?.stop() } catch (_: Exception) {}
        try { phoneRec?.release() } catch (_: Exception) {}
        try { micRec?.stop() } catch (_: Exception) {}
        try { micRec?.release() } catch (_: Exception) {}
        effects.forEach { try { it.release() } catch (_: Exception) {} }

        var ok = false
        synchronized(lock) {
            try {
                if (muxStarted && videoFrames > 0) { muxer.stop(); ok = true }
            } catch (_: Exception) { ok = false }
            try { muxer.release() } catch (_: Exception) {}
        }
        return ok
    }

    /** True if phone-sound or mic capture actually started. */
    val hasAudio: Boolean get() = aEnc != null
}
