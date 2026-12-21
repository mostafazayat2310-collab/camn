package com.cinemavoice.pro.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface

class Camera2Controller(
    private val context: Context,
    private val onCameraError: ((String) -> Unit)? = null
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("Camera2Bg").apply { start() }
    private val handler = Handler(thread.looper)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var currentSurfaceTexture: SurfaceTexture? = null

    var isFrontCamera: Boolean = false
        private set
    var isTorchOn: Boolean = false
        private set

    @Volatile
    var isOpen: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun openCamera(surfaceTexture: SurfaceTexture, useFront: Boolean = isFrontCamera) {
        currentSurfaceTexture = surfaceTexture
        isFrontCamera = useFront
        closeCamera()

        val targetLens = if (useFront) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == targetLens
        } ?: manager.cameraIdList.firstOrNull()

        if (cameraId == null) {
            onCameraError?.invoke("لم يتم العثور على كاميرا في الجهاز")
            return
        }

        // Choose a guaranteed supported 16:9 size <= 1920x1080 for this sensor
        val bestSize = chooseBestPreviewSize(cameraId)
        surfaceTexture.setDefaultBufferSize(bestSize.width, bestSize.height)
        Log.i("CinemaVoiceCam", "Opening camera $cameraId (front=$useFront) at ${bestSize.width}x${bestSize.height}")

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    isOpen = true
                    startPreview(camera, surfaceTexture)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                    isOpen = false
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    isOpen = false
                    Log.e("CinemaVoiceCam", "Camera error code: $error")
                    onCameraError?.invoke("خطأ في الكاميرا (كود $error)")
                }
            }, handler)
        } catch (e: Exception) {
            isOpen = false
            Log.e("CinemaVoiceCam", "openCamera exception", e)
            onCameraError?.invoke("تعذر فتح الكاميرا: ${e.message}")
        }
    }

    private fun chooseBestPreviewSize(cameraId: String): Size {
        return try {
            val chars = manager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            val exact1080 = sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            val hd169 = sizes
                .filter { it.width <= 1920 && it.height <= 1080 && it.width > it.height }
                .filter {
                    val ratio = it.width.toFloat() / it.height.toFloat()
                    kotlin.math.abs(ratio - (16f / 9f)) < 0.08f
                }
                .maxByOrNull { it.width * it.height }
            val anyFallback = sizes
                .filter { it.width <= 1920 && it.height <= 1080 }
                .maxByOrNull { it.width * it.height }
            exact1080 ?: hd169 ?: anyFallback ?: Size(1280, 720)
        } catch (_: Exception) {
            Size(1280, 720)
        }
    }

    private fun startPreview(camera: CameraDevice, surfaceTexture: SurfaceTexture) {
        val surface = Surface(surfaceTexture)
        try {
            previewRequestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                if (!isFrontCamera && isTorchOn) {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                }
            }

            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return
                        captureSession = session
                        val req = previewRequestBuilder?.build() ?: return
                        try {
                            session.setRepeatingRequest(req, null, handler)
                        } catch (e: Exception) {
                            Log.e("CinemaVoiceCam", "setRepeatingRequest failed", e)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e("CinemaVoiceCam", "CaptureSession configure failed")
                        onCameraError?.invoke("فشل تهيئة جلسة التصوير")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            Log.e("CinemaVoiceCam", "startPreview failed", e)
            onCameraError?.invoke("تعذر بدء المعاينة")
        }
    }

    fun switchCamera() {
        val st = currentSurfaceTexture ?: return
        isTorchOn = false
        openCamera(st, !isFrontCamera)
    }

    fun toggleTorch(): Boolean {
        if (isFrontCamera) return false
        isTorchOn = !isTorchOn
        val session = captureSession ?: return isTorchOn
        val builder = previewRequestBuilder ?: return isTorchOn
        builder.set(
            CaptureRequest.FLASH_MODE,
            if (isTorchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
        )
        try {
            session.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) {
        }
        return isTorchOn
    }

    fun closeCamera() {
        isOpen = false
        try {
            captureSession?.close()
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        cameraDevice = null
    }

    fun release() {
        closeCamera()
        thread.quitSafely()
    }
}
