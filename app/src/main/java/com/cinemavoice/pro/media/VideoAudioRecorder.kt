package com.cinemavoice.pro.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import com.cinemavoice.pro.audio.ProAudioEngine
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records either:
 * 1) Full MP4 Video (H.264 1080p from OpenGL Surface + processed AAC 48kHz 192kbps)
 * 2) Audio-Only Studio M4A (processed AAC 48kHz 192kbps for Podcast / Quran / Nasheed)
 */
class VideoAudioRecorder(private val context: Context) {
    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private var audioOnlyMode = false
    private var currentUri: Uri? = null
    private var currentPfd: android.os.ParcelFileDescriptor? = null

    @Volatile
    var isRecording = false
        private set

    var encoderInputSurface: Surface? = null
        private set

    private var drainThread: Thread? = null
    private val muxerLock = Any()

    fun start(
        audioOnly: Boolean,
        width: Int = 1080,
        height: Int = 1920,
        audioEngine: ProAudioEngine
    ): Boolean {
        if (isRecording) return false
        audioOnlyMode = audioOnly
        videoTrackIndex = -1
        audioTrackIndex = -1
        muxerStarted = false

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = if (audioOnly) "CinemaVoice_Audio_$stamp.m4a" else "CinemaVoice_Video_$stamp.mp4"
        val mime = if (audioOnly) "audio/mp4" else "video/mp4"

        val outFd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (audioOnly) {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
            val relPath = if (audioOnly) {
                "${Environment.DIRECTORY_MUSIC}/CinemaVoicePro"
            } else {
                "${Environment.DIRECTORY_MOVIES}/CinemaVoicePro"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, values) ?: return false
            currentUri = uri
            context.contentResolver.openFileDescriptor(uri, "rw") ?: return false
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(
                    if (audioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
                ),
                "CinemaVoicePro"
            ).apply { mkdirs() }
            val file = File(dir, name)
            currentUri = Uri.fromFile(file)
            android.os.ParcelFileDescriptor.open(
                file,
                android.os.ParcelFileDescriptor.MODE_READ_WRITE or
                    android.os.ParcelFileDescriptor.MODE_CREATE
            )
        }

        currentPfd = outFd
        muxer = MediaMuxer(outFd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        // Setup AAC Audio Encoder (48kHz, 192kbps Studio Quality)
        val aFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            ProAudioEngine.SAMPLE_RATE,
            ProAudioEngine.CHANNEL_COUNT
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }

        // Setup H.264 Video Encoder if recording video
        if (!audioOnly) {
            val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 12_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoderInputSurface = createInputSurface()
                start()
            }
        } else {
            encoderInputSurface = null
        }

        isRecording = true

        // Feed processed PCM from ProAudioEngine into AAC MediaCodec
        var startPtsUs = -1L
        audioEngine.pcmConsumer = { samples, count, nowUs ->
            if (isRecording) {
                if (startPtsUs < 0) startPtsUs = nowUs
                queueAudioSamples(samples, count, nowUs - startPtsUs)
            }
        }

        drainThread = Thread({
            while (isRecording) {
                drainAudio(false)
                if (!audioOnlyMode) drainVideo(false)
                try {
                    Thread.sleep(8)
                } catch (_: InterruptedException) {
                }
            }
            drainAudio(true)
            if (!audioOnlyMode) drainVideo(true)
            releaseEncoders()
        }, "MuxerDrainThread").apply { start() }

        return true
    }

    private fun queueAudioSamples(samples: ShortArray, count: Int, ptsUs: Long) {
        val codec = audioCodec ?: return
        try {
            val inIdx = codec.dequeueInputBuffer(5000)
            if (inIdx >= 0) {
                val buf: ByteBuffer = codec.getInputBuffer(inIdx) ?: return
                buf.clear()
                val bytes = count * 2
                for (i in 0 until count) {
                    val s = samples[i].toInt()
                    buf.put((s and 0xFF).toByte())
                    buf.put(((s shr 8) and 0xFF).toByte())
                }
                codec.queueInputBuffer(inIdx, 0, bytes, ptsUs, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun drainAudio(endOfStream: Boolean) {
        val codec = audioCodec ?: return
        val info = MediaCodec.BufferInfo()
        try {
            var outIdx = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            while (outIdx >= 0 || outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(muxerLock) {
                        if (!muxerStarted) {
                            audioTrackIndex = muxer!!.addTrack(codec.outputFormat)
                            tryStartMuxerLocked()
                        }
                    }
                } else {
                    val data = codec.getOutputBuffer(outIdx)
                    if (data != null && info.size > 0 && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        synchronized(muxerLock) {
                            muxer?.writeSampleData(audioTrackIndex, data, info)
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
                outIdx = codec.dequeueOutputBuffer(info, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun drainVideo(endOfStream: Boolean) {
        val codec = videoCodec ?: return
        if (endOfStream) {
            try {
                codec.signalEndOfInputStream()
            } catch (_: Exception) {
            }
        }
        val info = MediaCodec.BufferInfo()
        try {
            var outIdx = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            while (outIdx >= 0 || outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(muxerLock) {
                        if (!muxerStarted) {
                            videoTrackIndex = muxer!!.addTrack(codec.outputFormat)
                            tryStartMuxerLocked()
                        }
                    }
                } else {
                    val data = codec.getOutputBuffer(outIdx)
                    if (data != null && info.size > 0 && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        synchronized(muxerLock) {
                            muxer?.writeSampleData(videoTrackIndex, data, info)
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
                outIdx = codec.dequeueOutputBuffer(info, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun tryStartMuxerLocked() {
        val ready = if (audioOnlyMode) {
            audioTrackIndex >= 0
        } else {
            audioTrackIndex >= 0 && videoTrackIndex >= 0
        }
        if (ready && !muxerStarted) {
            muxer?.start()
            muxerStarted = true
        }
    }

    fun stop(audioEngine: ProAudioEngine): Uri? {
        if (!isRecording) return currentUri
        isRecording = false
        audioEngine.pcmConsumer = null
        try {
            drainThread?.join(1500)
        } catch (_: InterruptedException) {
        }
        drainThread = null
        return currentUri
    }

    private fun releaseEncoders() {
        try {
            audioCodec?.stop()
            audioCodec?.release()
        } catch (_: Exception) {
        }
        audioCodec = null

        try {
            videoCodec?.stop()
            videoCodec?.release()
        } catch (_: Exception) {
        }
        videoCodec = null
        encoderInputSurface = null

        synchronized(muxerLock) {
            try {
                if (muxerStarted) muxer?.stop()
                muxer?.release()
            } catch (_: Exception) {
            }
            muxer = null
            muxerStarted = false
        }
        try {
            currentPfd?.close()
        } catch (_: Exception) {
        }
        currentPfd = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            currentUri?.let { uri ->
                try {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, doneValues, null, null)
                } catch (_: Exception) {
                }
            }
        }
    }
}
