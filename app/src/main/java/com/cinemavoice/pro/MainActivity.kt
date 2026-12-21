package com.cinemavoice.pro

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.cinemavoice.pro.audio.AudioDspConfig
import com.cinemavoice.pro.audio.AudioMode
import com.cinemavoice.pro.audio.ProAudioEngine
import com.cinemavoice.pro.audio.ReverbPreset
import com.cinemavoice.pro.camera.Camera2Controller
import com.cinemavoice.pro.gl.CameraGlPipeline
import com.cinemavoice.pro.gl.CinematicFilter
import com.cinemavoice.pro.media.VideoAudioRecorder

class MainActivity : AppCompatActivity() {

    private lateinit var cameraController: Camera2Controller
    private lateinit var glPipeline: CameraGlPipeline
    private lateinit var audioEngine: ProAudioEngine
    private lateinit var recorder: VideoAudioRecorder

    private val uiHandler = Handler(Looper.getMainLooper())
    private var recordingStartMs = 0L
    private var audioOnlyRecording = false
    private var pendingSurfaceTexture: SurfaceTexture? = null

    private var dspConfig = AudioDspConfig()

    // UI references
    private lateinit var vuBar: ProgressBar
    private lateinit var gateBadge: TextView
    private lateinit var timerText: TextView
    private lateinit var modeStatusText: TextView
    private lateinit var recordBtn: View
    private lateinit var audioOnlySwitch: Switch
    private lateinit var proMicPanel: LinearLayout
    private lateinit var nasheedPanel: LinearLayout
    private lateinit var beautyValueText: TextView

    private val modeChips = mutableMapOf<AudioMode, TextView>()
    private val filterChips = mutableMapOf<CinematicFilter, TextView>()
    private val presetChips = mutableMapOf<ReverbPreset, TextView>()

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (recorder.isRecording) {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt()
                val m = sec / 60
                val s = sec % 60
                timerText.text = String.format("%02d:%02d", m, s)
                uiHandler.postDelayed(this, 500)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        cameraController = Camera2Controller(this) { msg ->
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
        recorder = VideoAudioRecorder(this)

        audioEngine = ProAudioEngine { rms, gateClosed ->
            runOnUiThread {
                vuBar.progress = (rms * 140f).toInt().coerceIn(0, 100)
                if (dspConfig.mode == AudioMode.PRO_MIC_PODCAST) {
                    gateBadge.visibility = View.VISIBLE
                    gateBadge.text = if (gateClosed) "عزل الدوشة: نشط" else "صوتك صافي"
                    gateBadge.setTextColor(
                        if (gateClosed) Color.parseColor("#38BDF8") else Color.parseColor("#4ADE80")
                    )
                } else {
                    gateBadge.visibility = View.GONE
                }
            }
        }

        glPipeline = CameraGlPipeline { surfaceTexture ->
            runOnUiThread {
                pendingSurfaceTexture = surfaceTexture
                openCameraIfReady()
            }
        }

        buildUi()
        ensurePermissionsAndStart()
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
        }

        // Full-screen Camera OpenGL SurfaceView
        val surfaceView = SurfaceView(this).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {}
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    glPipeline.attachPreviewSurface(holder.surface, width, height)
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    glPipeline.detachPreviewSurface()
                }
            })
        }
        root.addView(surfaceView, FrameLayout.LayoutParams(-1, -1))

        // Top Bar: Status, Timer, Flash, Switch Camera
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(42), dp(16), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#CC09090B"), Color.TRANSPARENT)
            )
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val title = TextView(this).apply {
            text = "CinemaVoice Pro"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        modeStatusText = TextView(this).apply {
            text = dspConfig.mode.badgeAr
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
        }
        titleCol.addView(title)
        titleCol.addView(modeStatusText)
        topBar.addView(titleCol)

        timerText = TextView(this).apply {
            text = "00:00"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F87171"))
            visibility = View.GONE
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = roundedBg("#44EF4444", 12)
        }
        topBar.addView(timerText)

        val flashBtn = createIconPill("فلاش") {
            val on = cameraController.toggleTorch()
            Toast.makeText(this, if (on) "تم تشغيل الفلاش" else "تم إيقاف الفلاش", Toast.LENGTH_SHORT).show()
        }
        val switchBtn = createIconPill("تبديل") {
            glPipeline.isFrontCamera = !glPipeline.isFrontCamera
            cameraController.switchCamera()
        }
        topBar.addView(spaceW(8))
        topBar.addView(flashBtn)
        topBar.addView(spaceW(8))
        topBar.addView(switchBtn)

        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Bottom Control Deck
        val bottomDeck = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(22))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(
                    Color.parseColor("#F209090B"),
                    Color.parseColor("#CC09090B"),
                    Color.TRANSPARENT
                )
            )
        }

        // Audio VU Meter + Noise Gate indicator
        val meterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(8))
        }
        val micLabel = TextView(this).apply {
            text = "المايك"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        vuBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(0, dp(6), 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        gateBadge = TextView(this).apply {
            text = "عزل الدوشة: نشط"
            textSize = 11f
            setTextColor(Color.parseColor("#38BDF8"))
        }
        meterRow.addView(micLabel)
        meterRow.addView(vuBar)
        meterRow.addView(gateBadge)
        bottomDeck.addView(meterRow)

        // Cinematic Filter Carousel
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        CinematicFilter.values().forEach { filter ->
            val chip = createChip(filter.labelAr) {
                glPipeline.activeFilter = filter
                updateFilterSelection(filter)
            }
            filterChips[filter] = chip
            filterRow.addView(chip)
            filterRow.addView(spaceW(6))
        }
        filterScroll.addView(filterRow)
        bottomDeck.addView(filterScroll)

        // Skin Beautification Slider
        val beautyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }
        val beautyLabel = TextView(this).apply {
            text = "تحسين البشرة"
            textSize = 12f
            setTextColor(Color.WHITE)
        }
        val beautySeek = SeekBar(this).apply {
            max = 100
            progress = 35
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    glPipeline.beautyLevel = progress / 100f
                    beautyValueText.text = "$progress%"
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        beautyValueText = TextView(this).apply {
            text = "35%"
            textSize = 12f
            setTextColor(Color.parseColor("#FBBF24"))
        }
        beautyRow.addView(beautyLabel)
        beautyRow.addView(beautySeek)
        beautyRow.addView(beautyValueText)
        bottomDeck.addView(beautyRow)

        // Context-Sensitive Pro Mic Panel
        proMicPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#26FFFFFF", 14)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val isoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        isoRow.addView(TextView(this).apply {
            text = "عزل الضوضاء"
            textSize = 12f
            setTextColor(Color.WHITE)
        })
        isoRow.addView(SeekBar(this).apply {
            max = 100
            progress = 75
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    dspConfig = dspConfig.copy(noiseIsolation = p / 100f)
                    audioEngine.config = dspConfig
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        proMicPanel.addView(isoRow)

        val auphonicSwitch = Switch(this).apply {
            text = "تحسين صوت بودكاست (Auphonic Polish)"
            isChecked = true
            setTextColor(Color.WHITE)
            textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                dspConfig = dspConfig.copy(auphonicPolish = checked)
                audioEngine.config = dspConfig
            }
        }
        proMicPanel.addView(auphonicSwitch)
        bottomDeck.addView(proMicPanel)

        // Context-Sensitive Nasheed & Quran Reverb Panel
        nasheedPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#26FFFFFF", 14)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val presetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ReverbPreset.values().forEach { preset ->
            val chip = createChip(preset.labelAr) {
                dspConfig = dspConfig.copy(
                    reverbPreset = preset,
                    reverbMix = preset.mix,
                    reverbSize = preset.roomSize
                )
                audioEngine.config = dspConfig
                updatePresetSelection(preset)
            }
            presetChips[preset] = chip
            presetRow.addView(chip)
            presetRow.addView(spaceW(6))
        }
        presetScroll.addView(presetRow)
        nasheedPanel.addView(presetScroll)

        val revMixRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        revMixRow.addView(TextView(this).apply {
            text = "قوة الريفيرب"
            textSize = 12f
            setTextColor(Color.WHITE)
        })
        revMixRow.addView(SeekBar(this).apply {
            max = 100
            progress = 30
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    dspConfig = dspConfig.copy(reverbMix = (p / 100f) * 0.75f)
                    audioEngine.config = dspConfig
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        nasheedPanel.addView(revMixRow)

        val revSizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        revSizeRow.addView(TextView(this).apply {
            text = "حجم المكان"
            textSize = 12f
            setTextColor(Color.WHITE)
        })
        revSizeRow.addView(SeekBar(this).apply {
            max = 100
            progress = 68
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    dspConfig = dspConfig.copy(reverbSize = 0.25f + (p / 100f) * 0.70f)
                    audioEngine.config = dspConfig
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        nasheedPanel.addView(revSizeRow)
        bottomDeck.addView(nasheedPanel)

        bottomDeck.addView(spaceH(10))

        // Audio Mode Selector Pills
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        AudioMode.values().forEach { mode ->
            val chip = createChip(mode.labelAr) {
                dspConfig = dspConfig.copy(mode = mode)
                audioEngine.config = dspConfig
                updateModeSelection(mode)
            }
            modeChips[mode] = chip
            modeRow.addView(chip)
            modeRow.addView(spaceW(8))
        }
        bottomDeck.addView(modeRow)

        bottomDeck.addView(spaceH(10))

        // Record Controls Row
        val recordRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        audioOnlySwitch = Switch(this).apply {
            text = "صوت فقط"
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        val monitorSwitch = Switch(this).apply {
            text = "سماعة"
            setTextColor(Color.WHITE)
            textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                dspConfig = dspConfig.copy(monitorEnabled = checked)
                audioEngine.config = dspConfig
            }
        }

        recordBtn = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68)).apply {
                marginStart = dp(20)
                marginEnd = dp(20)
            }
            background = recordButtonDrawable(false)
            setOnClickListener { toggleRecording() }
        }

        recordRow.addView(audioOnlySwitch)
        recordRow.addView(recordBtn)
        recordRow.addView(monitorSwitch)
        bottomDeck.addView(recordRow)

        root.addView(bottomDeck, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        updateModeSelection(dspConfig.mode)
        updateFilterSelection(CinematicFilter.ORIGINAL)
        updatePresetSelection(dspConfig.reverbPreset)
    }

    private fun toggleRecording() {
        if (!recorder.isRecording) {
            audioOnlyRecording = audioOnlySwitch.isChecked
            val started = recorder.start(
                audioOnly = audioOnlyRecording,
                width = 1080,
                height = 1920,
                audioEngine = audioEngine
            )
            if (started) {
                if (!audioOnlyRecording) {
                    glPipeline.setEncoderSurface(recorder.encoderInputSurface, 1080, 1920)
                }
                recordingStartMs = System.currentTimeMillis()
                timerText.visibility = View.VISIBLE
                uiHandler.post(timerRunnable)
                recordBtn.background = recordButtonDrawable(true)
                Toast.makeText(
                    this,
                    if (audioOnlyRecording) "بدأ تسجيل الصوت الاستوديو..." else "بدأ تسجيل الفيديو...",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(this, "تعذر بدء التسجيل", Toast.LENGTH_SHORT).show()
            }
        } else {
            glPipeline.setEncoderSurface(null)
            val saved = recorder.stop(audioEngine)
            timerText.visibility = View.GONE
            uiHandler.removeCallbacks(timerRunnable)
            recordBtn.background = recordButtonDrawable(false)
            val folder = if (audioOnlyRecording) "Music/CinemaVoicePro" else "Movies/CinemaVoicePro"
            Toast.makeText(
                this,
                if (saved != null) "تم الحفظ في $folder" else "تم إيقاف التسجيل",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun updateModeSelection(selected: AudioMode) {
        modeStatusText.text = selected.badgeAr
        modeChips.forEach { (mode, view) ->
            val active = mode == selected
            view.background = roundedBg(if (active) "#0284C7" else "#33FFFFFF", 18)
            view.setTextColor(Color.WHITE)
        }
        proMicPanel.visibility = if (selected == AudioMode.PRO_MIC_PODCAST) View.VISIBLE else View.GONE
        nasheedPanel.visibility = if (selected == AudioMode.NASHEED_QURAN) View.VISIBLE else View.GONE
    }

    private fun updateFilterSelection(selected: CinematicFilter) {
        filterChips.forEach { (filter, view) ->
            val active = filter == selected
            view.background = roundedBg(if (active) "#D97706" else "#33FFFFFF", 16)
            view.setTextColor(Color.WHITE)
        }
    }

    private fun updatePresetSelection(selected: ReverbPreset) {
        presetChips.forEach { (preset, view) ->
            val active = preset == selected
            view.background = roundedBg(if (active) "#059669" else "#33FFFFFF", 16)
            view.setTextColor(Color.WHITE)
        }
    }

    private fun ensurePermissionsAndStart() {
        val perms = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (!hasPermissions()) {
            ActivityCompat.requestPermissions(this, perms, 1001)
        } else {
            audioEngine.start()
        }
    }

    private fun hasPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && hasPermissions()) {
            audioEngine.start()
            openCameraIfReady()
        } else {
            Toast.makeText(this, "يجب منح صلاحية الكاميرا والمايك", Toast.LENGTH_LONG).show()
        }
    }

    override fun onPause() {
        super.onPause()
        if (recorder.isRecording) {
            glPipeline.setEncoderSurface(null)
            recorder.stop(audioEngine)
            timerText.visibility = View.GONE
            uiHandler.removeCallbacks(timerRunnable)
            recordBtn.background = recordButtonDrawable(false)
        }
        audioEngine.stop()
        cameraController.closeCamera()
    }

    private fun openCameraIfReady() {
        val st = pendingSurfaceTexture ?: return
        if (hasPermissions() && !cameraController.isOpen) {
            cameraController.openCamera(st, glPipeline.isFrontCamera)
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) {
            audioEngine.start()
            openCameraIfReady()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (recorder.isRecording) {
            glPipeline.setEncoderSurface(null)
            recorder.stop(audioEngine)
        }
        audioEngine.stop()
        cameraController.release()
        glPipeline.release()
    }

    private fun createChip(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.WHITE)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = roundedBg("#33FFFFFF", 16)
        setOnClickListener { onClick() }
    }

    private fun createIconPill(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.WHITE)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = roundedBg("#55000000", 16)
        setOnClickListener { onClick() }
    }

    private fun roundedBg(hex: String, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun recordButtonDrawable(recording: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = if (recording) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
        cornerRadius = if (recording) dp(14).toFloat() else dp(34).toFloat()
        setColor(if (recording) Color.parseColor("#EF4444") else Color.parseColor("#DC2626"))
        setStroke(dp(4), Color.WHITE)
    }

    private fun spaceW(dpVal: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1)
    }

    private fun spaceH(dpVal: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(dpVal))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
