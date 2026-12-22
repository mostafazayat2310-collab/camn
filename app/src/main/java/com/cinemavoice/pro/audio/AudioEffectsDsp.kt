package com.cinemavoice.pro.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin 48kHz real-time DSP building blocks:
 * - BiquadFilter (HPF, Low-Shelf, Peaking, High-Shelf, Band-Pass)
 * - NoiseSuppressorDsp (Adaptive noise floor + smooth expander/gate)
 * - DeEsserDsp (Dynamic sibilance control around 6.2kHz)
 * - BroadcastCompressorDsp (Soft-knee RMS/peak compressor)
 * - AuphonicLevelerDsp (-16 LUFS style auto-leveler + -1 dBTP limiter)
 * - StudioFreeverbDsp (8 comb + 4 allpass + pre-delay studio reverberator)
 */
class BiquadFilter {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f

    fun configureHighPass(sampleRate: Float, freqHz: Float, q: Float = 0.707f) {
        val w0 = (2.0 * PI * freqHz / sampleRate).toFloat()
        val alpha = sin(w0) / (2f * q)
        val c = cos(w0)
        val a0 = 1f + alpha
        b0 = ((1f + c) / 2f) / a0
        b1 = (-(1f + c)) / a0
        b2 = ((1f + c) / 2f) / a0
        a1 = (-2f * c) / a0
        a2 = (1f - alpha) / a0
    }

    fun configurePeaking(sampleRate: Float, freqHz: Float, gainDb: Float, q: Float) {
        val a = 10.0.pow(gainDb / 40.0).toFloat()
        val w0 = (2.0 * PI * freqHz / sampleRate).toFloat()
        val alpha = sin(w0) / (2f * q)
        val c = cos(w0)
        val a0 = 1f + alpha / a
        b0 = (1f + alpha * a) / a0
        b1 = (-2f * c) / a0
        b2 = (1f - alpha * a) / a0
        a1 = (-2f * c) / a0
        a2 = (1f - alpha / a) / a0
    }

    fun configureLowShelf(sampleRate: Float, freqHz: Float, gainDb: Float, slope: Float = 0.9f) {
        val a = 10.0.pow(gainDb / 40.0).toFloat()
        val w0 = (2.0 * PI * freqHz / sampleRate).toFloat()
        val c = cos(w0)
        val s = sin(w0)
        val alpha = s / 2f * sqrt((a + 1f / a) * (1f / slope - 1f) + 2f)
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        val a0 = (a + 1f) + (a - 1f) * c + twoSqrtAAlpha
        b0 = (a * ((a + 1f) - (a - 1f) * c + twoSqrtAAlpha)) / a0
        b1 = (2f * a * ((a - 1f) - (a + 1f) * c)) / a0
        b2 = (a * ((a + 1f) - (a - 1f) * c - twoSqrtAAlpha)) / a0
        a1 = (-2f * ((a - 1f) + (a + 1f) * c)) / a0
        a2 = ((a + 1f) + (a - 1f) * c - twoSqrtAAlpha) / a0
    }

    fun configureHighShelf(sampleRate: Float, freqHz: Float, gainDb: Float, slope: Float = 0.9f) {
        val a = 10.0.pow(gainDb / 40.0).toFloat()
        val w0 = (2.0 * PI * freqHz / sampleRate).toFloat()
        val c = cos(w0)
        val s = sin(w0)
        val alpha = s / 2f * sqrt((a + 1f / a) * (1f / slope - 1f) + 2f)
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        val a0 = (a + 1f) - (a - 1f) * c + twoSqrtAAlpha
        b0 = (a * ((a + 1f) + (a - 1f) * c + twoSqrtAAlpha)) / a0
        b1 = (-2f * a * ((a - 1f) + (a + 1f) * c)) / a0
        b2 = (a * ((a + 1f) + (a - 1f) * c - twoSqrtAAlpha)) / a0
        a1 = (2f * ((a - 1f) - (a + 1f) * c)) / a0
        a2 = ((a + 1f) - (a - 1f) * c - twoSqrtAAlpha) / a0
    }

    fun configureBandPass(sampleRate: Float, freqHz: Float, q: Float) {
        val w0 = (2.0 * PI * freqHz / sampleRate).toFloat()
        val alpha = sin(w0) / (2f * q)
        val c = cos(w0)
        val a0 = 1f + alpha
        b0 = alpha / a0
        b1 = 0f
        b2 = -alpha / a0
        a1 = (-2f * c) / a0
        a2 = (1f - alpha) / a0
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    fun reset() {
        z1 = 0f
        z2 = 0f
    }
}

/**
 * Adaptive noise gate + soft downward expander that tracks the ambient noise floor
 * (AC, fan, traffic hum) and smoothly attenuates non-speech frames without clipping word starts.
 */
class NoiseSuppressorDsp(sampleRate: Float) {
    private var env = 0f
    private var noiseFloor = 0.008f
    private var gain = 1f
    private val envAttack = exp(-1f / (0.004f * sampleRate))
    private val envRelease = exp(-1f / (0.065f * sampleRate))
    private val gainAttack = exp(-1f / (0.003f * sampleRate))
    private val gainRelease = exp(-1f / (0.140f * sampleRate))
    private val bandDetect = BiquadFilter().apply {
        configureBandPass(sampleRate, 1100f, 0.7f)
    }
    var isGateClosed: Boolean = false
        private set

    fun process(sample: Float, strength: Float): Float {
        if (strength <= 0.01f) {
            isGateClosed = false
            return sample
        }
        val speechBand = abs(bandDetect.process(sample))
        val level = max(abs(sample) * 0.55f, speechBand * 1.15f)
        env = if (level > env) {
            envAttack * env + (1f - envAttack) * level
        } else {
            envRelease * env + (1f - envRelease) * level
        }

        // Track minimum ambient floor slowly
        if (env < noiseFloor * 1.25f) {
            noiseFloor = noiseFloor * 0.9992f + env * 0.0008f
        } else {
            noiseFloor = noiseFloor * 0.99996f + env * 0.00004f
        }
        noiseFloor = noiseFloor.coerceIn(0.002f, 0.045f)

        val threshold = noiseFloor * (1.8f + strength * 2.8f)
        val minGain = (1f - strength * 0.94f).coerceIn(0.05f, 1f)

        val targetGain = if (env >= threshold) {
            isGateClosed = false
            1f
        } else {
            val ratio = (env / max(threshold, 1e-5f)).coerceIn(0f, 1f)
            val shaped = ratio.pow(1.6f + strength * 1.4f)
            isGateClosed = ratio < 0.55f
            minGain + (1f - minGain) * shaped
        }

        gain = if (targetGain > gain) {
            gainAttack * gain + (1f - gainAttack) * targetGain
        } else {
            gainRelease * gain + (1f - gainRelease) * targetGain
        }
        return sample * gain
    }
}

class DeEsserDsp(sampleRate: Float) {
    private val sidechain = BiquadFilter().apply {
        configureBandPass(sampleRate, 6200f, 2.2f)
    }
    private var env = 0f
    private val attack = exp(-1f / (0.002f * sampleRate))
    private val release = exp(-1f / (0.045f * sampleRate))

    fun process(sample: Float): Float {
        val sib = abs(sidechain.process(sample))
        env = if (sib > env) attack * env + (1f - attack) * sib else release * env + (1f - release) * sib
        val thresh = 0.075f
        if (env <= thresh) return sample
        val over = (env / thresh)
        val reduction = (1f / (1f + (over - 1f) * 1.6f)).coerceIn(0.35f, 1f)
        return sample * reduction
    }
}

class BroadcastCompressorDsp(sampleRate: Float) {
    private var envDb = -60f
    private val attack = exp(-1f / (0.008f * sampleRate))
    private val release = exp(-1f / (0.110f * sampleRate))

    fun process(
        sample: Float,
        thresholdDb: Float = -20f,
        ratio: Float = 3.4f,
        makeupDb: Float = 4.5f
    ): Float {
        val absS = max(abs(sample), 1e-6f)
        val inDb = 20f * log10(absS)
        envDb = if (inDb > envDb) {
            attack * envDb + (1f - attack) * inDb
        } else {
            release * envDb + (1f - release) * inDb
        }

        val kneeWidth = 6f
        val diff = envDb - thresholdDb
        val gainReductionDb = when {
            diff <= -kneeWidth / 2f -> 0f
            diff >= kneeWidth / 2f -> diff * (1f - 1f / ratio)
            else -> {
                val x = diff + kneeWidth / 2f
                (1f - 1f / ratio) * (x * x) / (2f * kneeWidth)
            }
        }
        val totalDb = makeupDb - gainReductionDb
        val lin = 10.0.pow(totalDb / 20.0).toFloat()
        return sample * lin
    }
}

/**
 * Auphonic-inspired automatic loudness leveler targeting -16 LUFS for spoken voice
 * followed by a smooth -1.0 dBTP brickwall peak limiter.
 */
class AuphonicLevelerDsp(sampleRate: Float) {
    private var rmsSq = 0.02f * 0.02f
    private var autoGain = 1f
    private val rmsCoeff = exp(-1f / (0.45f * sampleRate))
    private val gainCoeff = exp(-1f / (0.35f * sampleRate))
    private var limGain = 1f
    private val limRelease = exp(-1f / (0.060f * sampleRate))

    fun process(sample: Float, enableLeveler: Boolean): Float {
        var out = sample
        if (enableLeveler) {
            rmsSq = rmsCoeff * rmsSq + (1f - rmsCoeff) * (out * out)
            val rms = sqrt(max(rmsSq, 1e-7f))
            // Only boost when active speech is present (avoid raising quiet noise floor)
            val targetGain = if (rms > 0.015f) {
                (0.158f / rms).coerceIn(0.45f, 3.2f) // ~ -16 dBFS RMS target
            } else {
                autoGain
            }
            autoGain = gainCoeff * autoGain + (1f - gainCoeff) * targetGain
            out *= autoGain
        }

        // True-peak style soft brickwall limiter (-1.0 dBTP ≈ 0.891)
        val ceiling = 0.891f
        val peak = abs(out)
        val needed = if (peak > ceiling) ceiling / peak else 1f
        limGain = if (needed < limGain) {
            needed
        } else {
            limRelease * limGain + (1f - limRelease) * needed
        }
        return (out * limGain).coerceIn(-0.98f, 0.98f)
    }
}

/**
 * Studio algorithmic Freeverb (Jezzar-style) tuned for clean Quran recitation & Nasheed:
 * - Pre-delay line for vocal clarity before reflections start
 * - 8 parallel lowpass-feedback comb filters
 * - 4 series allpass diffusers
 * - High-cut damping so reflections stay warm and silky, never metallic
 */
class StudioFreeverbDsp(sampleRate: Float) {
    private val scale = sampleRate / 44100f

    private class CombFilter(size: Int) {
        private val buf = FloatArray(max(size, 1))
        private var idx = 0
        private var store = 0f

        fun process(input: Float, feedback: Float, damp: Float): Float {
            val out = buf[idx]
            store = out * (1f - damp) + store * damp
            buf[idx] = input + store * feedback
            idx++
            if (idx >= buf.size) idx = 0
            return out
        }
    }

    private class AllpassFilter(size: Int) {
        private val buf = FloatArray(max(size, 1))
        private var idx = 0

        fun process(input: Float): Float {
            val bufOut = buf[idx]
            val out = -input + bufOut
            buf[idx] = input + bufOut * 0.5f
            idx++
            if (idx >= buf.size) idx = 0
            return out
        }
    }

    // Dense 8-comb + 4-allpass Schroeder plate/hall tank
    private val combs = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        .map { CombFilter((it * scale).toInt()) }
    private val allpasses = intArrayOf(556, 441, 341, 225)
        .map { AllpassFilter((it * scale).toInt()) }

    // 5 lush decaying studio early/mid reflection taps (55, 135, 260, 420, 680 ms)
    // Gives the unmistakable rich Islam Sobhi vocal depth & warmth!
    private val maxTapLen = (sampleRate * 0.720f).toInt()
    private val tapBuf = FloatArray(max(maxTapLen, 1))
    private var tapIdx = 0
    private val tapDelays = intArrayOf(
        (sampleRate * 0.055f).toInt(),
        (sampleRate * 0.135f).toInt(),
        (sampleRate * 0.260f).toInt(),
        (sampleRate * 0.420f).toInt(),
        (sampleRate * 0.680f).toInt()
    )
    private val tapGains = floatArrayOf(0.32f, 0.24f, 0.18f, 0.12f, 0.08f)

    // Clean warm reverb return EQ (removes sub-rumble while keeping lush warmth & air)
    private val wetHighPass = BiquadFilter().apply {
        configureHighPass(sampleRate, 200f, 0.707f)
    }
    private val wetLowPass = BiquadFilter().apply {
        configureHighShelf(sampleRate, 6800f, -2.5f)
    }

    // Gentle sidechain breathing (0.78..1.0) so reverb stays AUDIBLE even while reciting!
    private var dryEnv = 0f
    private val duckAttack = exp(-1f / (0.012f * sampleRate))
    private val duckRelease = exp(-1f / (0.280f * sampleRate))

    fun process(sample: Float, roomSize: Float, damping: Float, wetMix: Float, preDelayMs: Float): Float {
        if (wetMix <= 0.001f) return sample

        val absDry = abs(sample)
        dryEnv = if (absDry > dryEnv) {
            duckAttack * dryEnv + (1f - duckAttack) * absDry
        } else {
            duckRelease * dryEnv + (1f - duckRelease) * absDry
        }
        val duckFactor = (1f - (dryEnv * 0.65f)).coerceIn(0.76f, 1.0f)

        // Multi-tap studio hall reflections
        var tapsSum = 0f
        for (i in tapDelays.indices) {
            val rIdx = (tapIdx - tapDelays[i] + tapBuf.size) % tapBuf.size
            tapsSum += tapBuf[rIdx] * tapGains[i]
        }
        tapBuf[tapIdx] = (sample + tapsSum * 0.22f).coerceIn(-1.2f, 1.2f)
        tapIdx = (tapIdx + 1) % tapBuf.size

        // Feed voice + early reflections into lush Freeverb tank
        val feedback = (0.72f + roomSize * 0.22f).coerceIn(0.72f, 0.93f)
        val damp = damping.coerceIn(0.28f, 0.65f)
        val inScaled = (sample + tapsSum * 0.35f) * 0.028f

        var acc = 0f
        for (comb in combs) {
            acc += comb.process(inScaled, feedback, damp)
        }
        var diff = acc
        for (ap in allpasses) {
            diff = ap.process(diff)
        }

        val hallWet = wetLowPass.process(wetHighPass.process(diff)).coerceIn(-1.2f, 1.2f)
        val totalWet = (tapsSum * 0.52f + hallWet * (wetMix * 2.15f)) * duckFactor

        // 100% upfront dry voice + lush rich studio Islam Sobhi hall tail
        return sample + totalWet
    }
}
