package com.cinemavoice.pro.camera

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight wrapper around ML Kit Selfie Segmentation (STREAM_MODE)
 * outputting a soft 0..255 foreground alpha mask for real-time OpenGL bokeh blur.
 */
class PortraitSegmenter {
    private val segmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .enableRawSizeMask()
            .build()
    )

    private val busy = AtomicBoolean(false)

    @Volatile
    var latestMaskBuffer: ByteBuffer? = null
        private set

    @Volatile
    var latestMaskW: Int = 0
        private set

    @Volatile
    var latestMaskH: Int = 0
        private set

    fun processBitmap(bitmap: Bitmap) {
        if (!busy.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        val image = InputImage.fromBitmap(bitmap, 0)
        segmenter.process(image)
            .addOnSuccessListener { mask ->
                val rawBuf = mask.buffer ?: return@addOnSuccessListener
                val w = mask.width
                val h = mask.height
                rawBuf.rewind()

                val out = ByteBuffer.allocateDirect(w * h)
                for (i in 0 until w * h) {
                    val conf = rawBuf.float.coerceIn(0f, 1f)
                    // Soft feather around subject edges (0.28 .. 0.72 -> 0 .. 255)
                    val feathered = ((conf - 0.28f) / 0.44f).coerceIn(0f, 1f)
                    out.put((feathered * 255f).toInt().toByte())
                }
                out.rewind()
                latestMaskW = w
                latestMaskH = h
                latestMaskBuffer = out
            }
            .addOnCompleteListener {
                bitmap.recycle()
                busy.set(false)
            }
    }

    fun release() {
        try {
            segmenter.close()
        } catch (_: Exception) {
        }
    }
}
