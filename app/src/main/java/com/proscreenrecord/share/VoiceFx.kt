package com.proscreenrecord.share

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * "Clear voice" chain, always on:
 * mic → low-cut 90 Hz → presence lift → soft gate → compressor + makeup.
 * Phone sound is ducked while you talk. Final mix goes through a limiter.
 */
class VoiceFx(private val rate: Int) {

    private class Biquad(val b0: Float, val b1: Float, val b2: Float, val a1: Float, val a2: Float) {
        private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f
        fun run(x: Float): Float {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    private fun highPass(f: Double, q: Double): Biquad {
        val w = 2 * Math.PI * f / rate; val c = cos(w); val al = sin(w) / (2 * q); val a0 = 1 + al
        return Biquad(((1 + c) / 2 / a0).toFloat(), (-(1 + c) / a0).toFloat(), ((1 + c) / 2 / a0).toFloat(),
            (-2 * c / a0).toFloat(), ((1 - al) / a0).toFloat())
    }

    private fun peak(f: Double, q: Double, db: Double): Biquad {
        val a = 10.0.pow(db / 40); val w = 2 * Math.PI * f / rate; val c = cos(w); val al = sin(w) / (2 * q)
        val a0 = 1 + al / a
        return Biquad(((1 + al * a) / a0).toFloat(), (-2 * c / a0).toFloat(), ((1 - al * a) / a0).toFloat(),
            (-2 * c / a0).toFloat(), ((1 - al / a) / a0).toFloat())
    }

    private fun coef(ms: Double) = exp(-1.0 / (rate * ms / 1000.0)).toFloat()

    // TikTok-style tone: full low-mids, soft highs, no harshness
    private val hp1 = highPass(75.0, 0.707)
    private val hp2 = highPass(75.0, 0.707)
    private val body = peak(110.0, 0.9, 2.0)
    private val warmth = peak(220.0, 0.8, 4.0)
    private val presence = peak(3000.0, 1.0, 0.5)
    private val deHarsh = peak(6000.0, 1.0, -3.0)

    // gate
    private var gEnv = 0f
    private var gGain = 0f
    private val gEnvAtk = coef(1.0); private val gEnvRel = coef(120.0)
    private val gOpen = coef(3.0); private val gClose = coef(220.0)

    // compressor
    private var cEnv = 0f
    private val cAtk = coef(6.0); private val cRel = coef(160.0)
    private val thrDb = -30f; private val ratio = 4f; private val makeupDb = 14f

    // auto level: keeps voice at one steady loudness (like TikTok)
    private var agcEnv = 1e-4f
    private var agcGainDb = 0f
    private val agcAvg = coef(300.0)
    private val agcMove = coef(1200.0)
    private val agcTargetDb = -11f

    // duck
    private var duck = 1f
    private val duckDown = coef(40.0); private val duckUp = coef(450.0)
    private var talkHold = 0

    // limiter
    private var lim = 1f
    private val limRel = coef(80.0)
    private val ceiling = 0.94f

    private fun db(x: Float) = 20f * log10(x + 1e-9f)
    private fun fromDb(d: Float) = 10f.pow(d / 20f)

    /** In-place on interleaved stereo mic samples. Returns nothing; updates ducking state. */
    fun processMic(buf: ShortArray, n: Int) {
        var i = 0
        while (i + 1 < n) {
            var x = (buf[i] + buf[i + 1]) / 65536f   // mono, -1..1

            x = hp2.run(hp1.run(x))
            x = deHarsh.run(presence.run(warmth.run(body.run(x))))

            // soft gate: quiet room hiss between words goes down
            val ax = abs(x)
            gEnv = if (ax > gEnv) gEnvAtk * gEnv + (1 - gEnvAtk) * ax else gEnvRel * gEnv + (1 - gEnvRel) * ax
            val envDb = db(gEnv)
            val target = when {
                envDb < -58f -> 0.3f
                envDb < -46f -> 0.3f + (envDb + 58f) / 12f * 0.7f
                else -> 1f
            }
            gGain = if (target > gGain) gOpen * gGain + (1 - gOpen) * target else gClose * gGain + (1 - gClose) * target
            x *= gGain

            // compressor + makeup: even, close, loud voice
            val cx = abs(x)
            cEnv = if (cx > cEnv) cAtk * cEnv + (1 - cAtk) * cx else cRel * cEnv + (1 - cRel) * cx
            val lvl = db(cEnv)
            val over = lvl - thrDb
            val gainDb = (if (over > 0) -over * (1 - 1 / ratio) else 0f) + makeupDb
            x *= fromDb(gainDb)

            // slow auto level while talking; hold during pauses
            agcEnv = agcAvg * agcEnv + (1 - agcAvg) * x * x
            if (gGain > 0.6f) {
                val lvlRms = 10f * log10(agcEnv + 1e-12f)
                val want = (agcTargetDb - lvlRms).coerceIn(-8f, 14f)
                agcGainDb = agcMove * agcGainDb + (1 - agcMove) * want
            }
            x *= fromDb(agcGainDb)

            // voice detection for ducking (with short hold)
            if (lvl > -40f && gGain > 0.6f) talkHold = rate / 4 else if (talkHold > 0) talkHold--
            val dTarget = if (talkHold > 0) 0.4f else 1f
            duck = if (dTarget < duck) duckDown * duck + (1 - duckDown) * dTarget else duckUp * duck + (1 - duckUp) * dTarget

            val s = (x * 32767f).coerceIn(-32768f, 32767f).toInt().toShort()
            buf[i] = s; buf[i + 1] = s
            i += 2
        }
    }

    /** Current phone-sound level (lower while talking). */
    fun duckGain() = duck

    /** Peak limiter for the final mix. */
    fun limit(x: Float): Float {
        val ax = abs(x)
        val need = if (ax > ceiling) ceiling / ax else 1f
        lim = if (need < lim) need else limRel * lim + (1 - limRel) * 1f.coerceAtMost(need)
        return x * lim
    }
}
