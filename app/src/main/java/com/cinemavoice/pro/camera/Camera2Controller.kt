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
import android.view.Surface

class Camera2Controller(private val context: Context) {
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
        } ?: manager.cameraIdList.firstOrNull() ?: return

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    startPreview(camera, surfaceTexture)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                }
            }, handler)
        } catch (_: Exception) {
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
                        captureSession = session
                        val req = previewRequestBuilder?.build() ?: return
                        try {
                            session.setRepeatingRequest(req, null, handler)
                        } catch (_: Exception) {
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {}
                },
                handler
            )
        } catch (_: Exception) {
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
