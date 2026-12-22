package com.cinemavoice.pro.audio

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Genuine Jon Dattorro (1997) Figure-8 Modulated Plate Reverb
 * — the classic Lexicon 480L / Valhalla VintageVerb topology.
 *
 * Features:
 * - Pre-delay line for clean letter/tajweed clarity
 * - Input bandwidth low-pass filter (eliminates harsh hiss before tank)
 * - 4 series input allpass diffusers (instant silky density, ZERO pipe/tube echoes!)
 * - Coupled Figure-8 cross-feedback tank with slow LFO-modulated allpass delays
 *   (smooth living studio tail with zero metallic comb ringing)
 * - High-frequency damping inside the tank + gentle low-cut on wet return only
 */
class DattorroPlateReverb(sampleRate: Float) {
    private val s = sampleRate / 29761f // Original Dattorro reference clock

    private class DelayLine(size: Int) {
        val buf = FloatArray(max(size, 4))
        var idx = 0

        fun write(x: Float) {
            buf[idx] = x
            idx++
            if (idx >= buf.size) idx = 0
        }

        fun read(delaySamples: Int): Float {
            var r = idx - delaySamples
            while (r < 0) r += buf.size
            while (r >= buf.size) r -= buf.size
            return buf[r]
        }

        fun readFrac(delaySamples: Float): Float {
            val d = delaySamples.coerceIn(1f, (buf.size - 2).toFloat())
            val i0 = d.toInt()
            val frac = d - i0
            val a = read(i0)
            val b = read(i0 + 1)
            return a + (b - a) * frac
        }
    }

    private class Allpass(size: Int, private val coeff: Float) {
        private val line = DelayLine(size)
        private val delayLen = max(size - 1, 1)

        fun process(x: Float): Float {
            val bufOut = line.read(delayLen)
            val v = x - coeff * bufOut
            line.write(v)
            return bufOut + coeff * v
        }
    }

    // Pre-delay line
    private val preDelay = DelayLine((sampleRate * 0.080f).toInt())
    private val preDelaySamples = (sampleRate * 0.024f).toInt() // 24 ms crisp onset

    // Input bandwidth filter + 4 series input diffusers (Dattorro Table 1 ratios)
    private var bwState = 0f
    private val inDiff1 = Allpass((142 * s).toInt(), 0.75f)
    private val inDiff2 = Allpass((107 * s).toInt(), 0.75f)
    private val inDiff3 = Allpass((379 * s).toInt(), 0.625f)
    private val inDiff4 = Allpass((277 * s).toInt(), 0.625f)

    // Left tank
    private val modDelayL = DelayLine((672 * s).toInt() + 64)
    private val modBaseL = (672 * s)
    private val tankDelay1L = DelayLine((4453 * s).toInt())
    private val decayDiff2L = Allpass((1800 * s).toInt(), 0.50f)
    private val tankDelay2L = DelayLine((3720 * s).toInt())
    private var dampL = 0f

    // Right tank
    private val modDelayR = DelayLine((908 * s).toInt() + 64)
    private val modBaseR = (908 * s)
    private val tankDelay1R = DelayLine((4217 * s).toInt())
    private val decayDiff2R = Allpass((2656 * s).toInt(), 0.50f)
    private val tankDelay2R = DelayLine((3163 * s).toInt())
    private var dampR = 0f

    // Cross-feedback state
    private var tankOutL = 0f
    private var tankOutR = 0f

    // Slow lush LFO modulation (prevents static metallic ringing!)
    private var lfoPhaseL = 0.0
    private var lfoPhaseR = 1.57
    private val lfoIncL = 2.0 * PI * 0.65 / sampleRate
    private val lfoIncR = 2.0 * PI * 0.82 / sampleRate
    private val modDepth = 12.0f * s

    // Wet output EQ (keeps low end clean while leaving dry voice untouched!)
    private val wetHighPass = BiquadFilter().apply {
        configureHighPass(sampleRate, 210f, 0.707f)
    }

    // Multi-tap output positions for ultra-dense silky stereo-to-mono plate sum
    private val tapL1 = (266 * s).toInt()
    private val tapL2 = (2974 * s).toInt()
    private val tapL3 = (1913 * s).toInt()
    private val tapR1 = (353 * s).toInt()
    private val tapR2 = (3627 * s).toInt()
    private val tapR3 = (1228 * s).toInt()

    fun process(
        input: Float,
        decay: Float = 0.62f,     // 0.35 (tight studio) .. 0.82 (grand hall)
        damping: Float = 0.36f,   // higher = warmer darker tail
        bandwidth: Float = 0.78f, // input brilliance
        wetMix: Float = 0.34f
    ): Float {
        // Pre-delay + bandwidth smoothing
        preDelay.write(input)
        val pd = preDelay.read(preDelaySamples)
        bwState = bwState * (1f - bandwidth) + pd * bandwidth

        // 4-stage input diffusion -> silky cloud with ZERO discrete echoes
        var d = inDiff1.process(bwState)
        d = inDiff2.process(d)
        d = inDiff3.process(d)
        d = inDiff4.process(d)

        // Update LFOs
        lfoPhaseL += lfoIncL
        if (lfoPhaseL > 2.0 * PI) lfoPhaseL -= 2.0 * PI
        lfoPhaseR += lfoIncR
        if (lfoPhaseR > 2.0 * PI) lfoPhaseR -= 2.0 * PI

        val dec = decay.coerceIn(0.30f, 0.86f)
        val dmp = damping.coerceIn(0.10f, 0.70f)

        // Left Figure-8 branch
        val inL = d + tankOutR * dec
        val mReadL = modDelayL.readFrac(modBaseL + (sin(lfoPhaseL).toFloat() * modDepth))
        val diff1L = -0.70f * inL + mReadL
        modDelayL.write(inL + 0.70f * diff1L)
        tankDelay1L.write(diff1L)
        val td1L = tankDelay1L.read(tankDelay1L.buf.size - 1)
        dampL = td1L * (1f - dmp) + dampL * dmp
        val diff2L = decayDiff2L.process(dampL * dec)
        tankDelay2L.write(diff2L)
        tankOutL = tankDelay2L.read(tankDelay2L.buf.size - 1)

        // Right Figure-8 branch
        val inR = d + tankOutL * dec
        val mReadR = modDelayR.readFrac(modBaseR + (sin(lfoPhaseR).toFloat() * modDepth))
        val diff1R = -0.70f * inR + mReadR
        modDelayR.write(inR + 0.70f * diff1R)
        tankDelay1R.write(diff1R)
        val td1R = tankDelay1R.read(tankDelay1R.buf.size - 1)
        dampR = td1R * (1f - dmp) + dampR * dmp
        val diff2R = decayDiff2R.process(dampR * dec)
        tankDelay2R.write(diff2R)
        tankOutR = tankDelay2R.read(tankDelay2R.buf.size - 1)

        // Sum dense decorrelated plate taps
        val rawWetL = 0.6f * (tankDelay1R.read(tapL1) + tankDelay1R.read(tapL2) - tankDelay2R.read(tapL3))
        val rawWetR = 0.6f * (tankDelay1L.read(tapR1) + tankDelay1L.read(tapR2) - tankDelay2L.read(tapR3))
        val wetMono = wetHighPass.process(0.5f * (rawWetL + rawWetR)).coerceIn(-1.1f, 1.1f)

        // 100% untouched warm dry voice + silky Dattorro plate cloud
        return input + wetMono * wetMix
    }
}
