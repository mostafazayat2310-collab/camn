package com.cinemavoice.pro.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import kotlin.math.sqrt

/**
 * Captures 48kHz PCM audio, applies real-time DSP according to the selected AudioMode:
 * - NATURAL: clean bypass with safety peak limiter
 * - PRO_MIC_PODCAST: HPF + Adaptive Noise Isolation + Voice EQ + De-Esser + Broadcast Compressor + Auphonic Leveler
 * - NASHEED_QURAN: Studio Condenser EQ (mud cut + presence + silky air) + Makeup Gain + Gentle Compression + Sidechain-Ducked Freeverb
 */
class ProAudioEngine(
    private val onAudioLevel: (rms: Float, gateClosed: Boolean) -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 48000
        const val CHANNEL_COUNT = 1
        const val FRAME_SAMPLES = 1024
    }

    @Volatile
    var config: AudioDspConfig = AudioDspConfig()

    @Volatile
    private var running = false
    private var audioThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var hwNs: NoiseSuppressor? = null
    private var hwAec: AcousticEchoCanceler? = null

    @Volatile
    var pcmConsumer: ((ShortArray, Int, Long) -> Unit)? = null

    // Podcast DSP chain
    private val podHpf = BiquadFilter().apply { configureHighPass(SAMPLE_RATE.toFloat(), 82f) }
    private val podMudCut = BiquadFilter().apply { configurePeaking(SAMPLE_RATE.toFloat(), 240f, -3.5f, 1.3f) }
    private val podPresence = BiquadFilter().apply { configurePeaking(SAMPLE_RATE.toFloat(), 3100f, 3.8f, 1.0f) }
    private val podAir = BiquadFilter().apply { configureHighShelf(SAMPLE_RATE.toFloat(), 10500f, 2.8f) }
    private val podWarmth = BiquadFilter().apply { configureLowShelf(SAMPLE_RATE.toFloat(), 145f, 2.0f) }
    private val noiseSuppressor = NoiseSuppressorDsp(SAMPLE_RATE.toFloat())
    private val deEsser = DeEsserDsp(SAMPLE_RATE.toFloat())
    private val compressor = BroadcastCompressorDsp(SAMPLE_RATE.toFloat())
    private val leveler = AuphonicLevelerDsp(SAMPLE_RATE.toFloat())

    // Nasheed & Quran Studio Condenser DSP chain (tuned against real room mic spectrum)
    private val vocHpf = BiquadFilter().apply { configureHighPass(SAMPLE_RATE.toFloat(), 90f, 0.707f) }
    private val vocWarmChest = BiquadFilter().apply { configurePeaking(SAMPLE_RATE.toFloat(), 160f, 1.2f, 0.9f) }
    private val vocMudCut = BiquadFilter().apply { configurePeaking(SAMPLE_RATE.toFloat(), 260f, -4.8f, 1.15f) }
    private val vocPresence = BiquadFilter().apply { configurePeaking(SAMPLE_RATE.toFloat(), 3200f, 3.5f, 0.9f) }
    private val vocAir = BiquadFilter().apply { configureHighShelf(SAMPLE_RATE.toFloat(), 8500f, 5.0f) }
    private val vocDeEsser = DeEsserDsp(SAMPLE_RATE.toFloat())
    private val vocComp = BroadcastCompressorDsp(SAMPLE_RATE.toFloat())
    private val studioReverb = StudioFreeverbDsp(SAMPLE_RATE.toFloat())
    private val safeLimiter = AuphonicLevelerDsp(SAMPLE_RATE.toFloat())

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf * 2, FRAME_SAMPLES * 4)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        } catch (_: Exception) {
            null
        } ?: AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return
        }

        try {
            if (NoiseSuppressor.isAvailable()) {
                hwNs = NoiseSuppressor.create(record.audioSessionId)?.apply {
                    enabled = (config.mode == AudioMode.PRO_MIC_PODCAST)
                }
            }
            if (AcousticEchoCanceler.isAvailable()) {
                hwAec = AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                    enabled = (config.mode == AudioMode.PRO_MIC_PODCAST)
                }
            }
        } catch (_: Exception) {
        }

        val trackMin = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(trackMin, FRAME_SAMPLES * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioRecord = record
        audioTrack = track
        running = true
        record.startRecording()
        track.play()

        audioThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val inBuf = ShortArray(FRAME_SAMPLES)
            val outBuf = ShortArray(FRAME_SAMPLES)
            var frameCounter = 0

            while (running) {
                val read = record.read(inBuf, 0, inBuf.size)
                if (read <= 0) continue

                val cfg = config
                try {
                    hwNs?.enabled = (cfg.mode == AudioMode.PRO_MIC_PODCAST && cfg.noiseIsolation > 0.2f)
                    hwAec?.enabled = (cfg.mode == AudioMode.PRO_MIC_PODCAST)
                } catch (_: Exception) {
                }

                var sumSq = 0.0
                for (i in 0 until read) {
                    var s = inBuf[i] / 32768f

                    s = when (cfg.mode) {
                        AudioMode.NATURAL -> {
                            safeLimiter.process(s, enableLeveler = false)
                        }

                        AudioMode.PRO_MIC_PODCAST -> {
                            var p = podHpf.process(s)
                            p = noiseSuppressor.process(p, cfg.noiseIsolation)
                            if (cfg.auphonicPolish) {
                                p = podMudCut.process(p)
                                if (cfg.voiceWarmth) {
                                    p = podWarmth.process(p)
                                }
                                p = podPresence.process(p)
                                p = podAir.process(p)
                                p = deEsser.process(p)
                                p = compressor.process(p)
                                p = leveler.process(p, enableLeveler = true)
                            } else {
                                p = safeLimiter.process(p, enableLeveler = false)
                            }
                            p
                        }

                        AudioMode.NASHEED_QURAN -> {
                            // 1. Cut rumble & boxy room mud (fixes the "far away / muffled" sound)
                            var v = vocHpf.process(s)
                            v = vocWarmChest.process(v)
                            v = vocMudCut.process(v)
                            // 2. Lift vocal presence & condenser air so voice sits right in front
                            v = vocPresence.process(v)
                            v = vocAir.process(v)
                            v = vocDeEsser.process(v)
                            // 3. Gentle optical-style compression + +8 dB makeup gain (no harsh pumping!)
                            v = vocComp.process(v, thresholdDb = -21f, ratio = 2.4f, makeupDb = 8.5f)
                            // 4. Clean sidechain-ducked studio Freeverb (100% dry voice kept intact)
                            val locked = ReverbPreset.ISLAM_SOBHI
                            v = studioReverb.process(
                                sample = v,
                                roomSize = locked.roomSize,
                                damping = locked.damping,
                                wetMix = locked.mix,
                                preDelayMs = locked.preDelayMs
                            )
                            // 5. True-peak safety ceiling
                            safeLimiter.process(v, enableLeveler = false)
                        }
                    }

                    val clamped = (s * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    outBuf[i] = clamped
                    sumSq += (s * s).toDouble()
                }

                val ptsUs = System.nanoTime() / 1000L
                pcmConsumer?.invoke(outBuf, read, ptsUs)

                if (cfg.monitorEnabled) {
                    track.write(outBuf, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                }

                frameCounter++
                if (frameCounter % 3 == 0) {
                    val rms = sqrt(sumSq / read).toFloat().coerceIn(0f, 1f)
                    val gate = cfg.mode == AudioMode.PRO_MIC_PODCAST && noiseSuppressor.isGateClosed
                    onAudioLevel(rms, gate)
                }
            }
        }, "ProAudioDspThread").apply { start() }
    }

    fun stop() {
        running = false
        try {
            audioThread?.join(500)
        } catch (_: InterruptedException) {
        }
        audioThread = null
        try {
            hwNs?.release()
            hwAec?.release()
        } catch (_: Exception) {
        }
        hwNs = null
        hwAec = null
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
    }
}
