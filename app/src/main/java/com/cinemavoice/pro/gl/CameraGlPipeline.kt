package com.cinemavoice.pro.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.cinemavoice.pro.camera.PortraitSegmenter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Persistent OpenGL ES 2.0 pipeline:
 * - Supports live Portrait Video background bokeh via ML Kit Selfie Segmentation
 * - Keeps MediaCodec encoder surface & 0-based PTS intact during mid-recording camera switches
 */
class CameraGlPipeline(
    private val onCameraSurfaceReady: (SurfaceTexture) -> Unit
) {
    private val glThread = HandlerThread("CameraGlThread").apply { start() }
    private val glHandler = Handler(glThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null

    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewW = 1080
    private var previewH = 1920
    private var encW = 1080
    private var encH = 1920

    private var program = 0
    private var oesTexId = 0
    private var maskTexId = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private val texMatrix = FloatArray(16)

    private val portraitSegmenter = PortraitSegmenter()
    private var frameCounter = 0

    // Low-res FBO readback buffer for feeding ML Kit cleanly without stalling UI
    private var readbackBuf: ByteBuffer? = null
    private val readbackW = 180
    private val readbackH = 320

    @Volatile
    private var encoderStartPtsNs: Long = -1L

    @Volatile
    var beautyLevel: Float = 0.28f

    @Volatile
    var portraitEnabled: Boolean = false

    @Volatile
    var activeFilter: CinematicFilter = CinematicFilter.STUDIO_CLEAN

    @Volatile
    var isFrontCamera: Boolean = false

    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uTexMatrixLoc = 0
    private var uMirrorXLoc = 0
    private var uCropScaleLoc = 0
    private var uBeautyLoc = 0
    private var uPortraitEnabledLoc = 0
    private var uPortraitMaskLoc = 0
    private var uFilterLoc = 0
    private var uTexelSizeLoc = 0

    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    private val quadTexCoords: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
            position(0)
        }

    fun attachPreviewSurface(surface: Surface, width: Int, height: Int) {
        glHandler.post {
            previewW = width
            previewH = height
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                initEgl()
                initGlResources()
            }
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, previewSurface)
                previewSurface = EGL14.EGL_NO_SURFACE
            }
            previewSurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                surface,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            cameraSurfaceTexture?.let { onCameraSurfaceReady(it) }
        }
    }

    fun detachPreviewSurface() {
        glHandler.post {
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, previewSurface)
                previewSurface = EGL14.EGL_NO_SURFACE
            }
        }
    }

    fun setEncoderSurface(surface: Surface?, width: Int = 1080, height: Int = 1920) {
        glHandler.post {
            encoderStartPtsNs = -1L
            if (encoderSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, encoderSurface)
                encoderSurface = EGL14.EGL_NO_SURFACE
            }
            if (surface != null && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                encW = width
                encH = height
                encoderSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    eglConfig,
                    surface,
                    intArrayOf(EGL14.EGL_NONE),
                    0
                )
            }
        }
    }

    fun release() {
        glHandler.post {
            portraitSegmenter.release()
            cameraSurfaceTexture?.setOnFrameAvailableListener(null)
            cameraSurfaceTexture?.release()
            cameraSurfaceTexture = null
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, previewSurface)
                previewSurface = EGL14.EGL_NO_SURFACE
            }
            if (encoderSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, encoderSurface)
                encoderSurface = EGL14.EGL_NO_SURFACE
            }
            if (program != 0) GLES20.glDeleteProgram(program)
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            glThread.quitSafely()
        }
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        Matrix.setIdentityM(texMatrix, 0)
    }

    private fun initGlResources() {
        val pbuf = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0
        )
        EGL14.eglMakeCurrent(eglDisplay, pbuf, pbuf, eglContext)

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, GlFilters.VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, GlFilters.FRAGMENT_SHADER)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(it, GLES20.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] == 0) {
                Log.e("CinemaVoiceGL", "Program link error: ${GLES20.glGetProgramInfoLog(it)}")
            }
        }

        aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uMirrorXLoc = GLES20.glGetUniformLocation(program, "uMirrorX")
        uCropScaleLoc = GLES20.glGetUniformLocation(program, "uCropScale")
        uBeautyLoc = GLES20.glGetUniformLocation(program, "uBeauty")
        uPortraitEnabledLoc = GLES20.glGetUniformLocation(program, "uPortraitEnabled")
        uPortraitMaskLoc = GLES20.glGetUniformLocation(program, "uPortraitMask")
        uFilterLoc = GLES20.glGetUniformLocation(program, "uFilter")
        uTexelSizeLoc = GLES20.glGetUniformLocation(program, "uTexelSize")

        val texIds = IntArray(2)
        GLES20.glGenTextures(2, texIds, 0)
        oesTexId = texIds[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        // Portrait segmentation mask texture (default white = all foreground)
        maskTexId = texIds[1]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val initMask = ByteBuffer.allocateDirect(1).apply { put(0xFF.toByte()); rewind() }
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, 1, 1, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, initMask)

        cameraSurfaceTexture = SurfaceTexture(oesTexId).apply {
            setDefaultBufferSize(1920, 1080)
            setOnFrameAvailableListener({ renderFrame() }, glHandler)
        }

        EGL14.eglDestroySurface(eglDisplay, pbuf)
    }

    private fun updateMaskTextureIfNeeded() {
        if (!portraitEnabled) return
        val buf = portraitSegmenter.latestMaskBuffer ?: return
        val mw = portraitSegmenter.latestMaskW
        val mh = portraitSegmenter.latestMaskH
        if (mw <= 0 || mh <= 0) return
        buf.rewind()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, mw, mh, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, buf)
    }

    private fun captureFrameForPortrait() {
        if (!portraitEnabled) return
        frameCounter++
        if (frameCounter % 3 != 0) return
        val buf = readbackBuf ?: ByteBuffer.allocateDirect(readbackW * readbackH * 4)
            .order(ByteOrder.nativeOrder()).also { readbackBuf = it }
        buf.rewind()
        // Render quick clean unblurred pass at tiny resolution for ML Kit
        drawQuad(readbackW, readbackH, forceDisablePortrait = true)
        GLES20.glReadPixels(0, 0, readbackW, readbackH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val bmp = Bitmap.createBitmap(readbackW, readbackH, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        // Flip vertically because OpenGL origin is bottom-left
        val m = android.graphics.Matrix().apply { postScale(1f, -1f, readbackW / 2f, readbackH / 2f) }
        val upright = Bitmap.createBitmap(bmp, 0, 0, readbackW, readbackH, m, false)
        bmp.recycle()
        portraitSegmenter.processBitmap(upright)
    }

    private fun renderFrame() {
        val st = cameraSurfaceTexture ?: return
        if (previewSurface == EGL14.EGL_NO_SURFACE) return

        EGL14.eglMakeCurrent(eglDisplay, previewSurface, previewSurface, eglContext)
        st.updateTexImage()
        st.getTransformMatrix(texMatrix)

        captureFrameForPortrait()
        updateMaskTextureIfNeeded()

        drawQuad(previewW, previewH, forceDisablePortrait = false)
        EGL14.eglSwapBuffers(eglDisplay, previewSurface)

        if (encoderSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, encoderSurface, encoderSurface, eglContext)
            drawQuad(encW, encH, forceDisablePortrait = false)
            val nowNs = System.nanoTime()
            if (encoderStartPtsNs < 0L) encoderStartPtsNs = nowNs
            val relPtsNs = (nowNs - encoderStartPtsNs).coerceAtLeast(0L)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderSurface, relPtsNs)
            EGL14.eglSwapBuffers(eglDisplay, encoderSurface)
        }
    }

    private fun drawQuad(viewW: Int, viewH: Int, forceDisablePortrait: Boolean) {
        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val srcAspect = 9f / 16f
        val dstAspect = viewW.toFloat() / viewH.coerceAtLeast(1).toFloat()
        val scaleX = if (dstAspect < srcAspect) srcAspect / dstAspect else 1f
        val scaleY = if (dstAspect > srcAspect) dstAspect / srcAspect else 1f

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glUniform1i(uPortraitMaskLoc, 1)

        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform1f(uMirrorXLoc, if (isFrontCamera) 1f else 0f)
        GLES20.glUniform2f(uCropScaleLoc, scaleX, scaleY)
        GLES20.glUniform1f(uBeautyLoc, if (forceDisablePortrait) 0f else beautyLevel)
        GLES20.glUniform1f(uPortraitEnabledLoc, if (portraitEnabled && !forceDisablePortrait) 1f else 0f)
        GLES20.glUniform1i(uFilterLoc, if (forceDisablePortrait) 3 else activeFilter.id)
        GLES20.glUniform2f(uTexelSizeLoc, 1f / viewW.coerceAtLeast(1), 1f / viewH.coerceAtLeast(1))

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, quadVertices)

        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e("CinemaVoiceGL", "Shader compile error: ${GLES20.glGetShaderInfoLog(shader)}")
        }
        return shader
    }
}
