package com.cinemavoice.pro.audio

enum class AudioMode(val labelAr: String, val badgeAr: String) {
    NATURAL("عادي", "صوت طبيعي بدون معالجة"),
    PRO_MIC_PODCAST("مايك برو", "عزل ضوضاء + Auphonic"),
    NASHEED_QURAN("إنشاد وقرآن", "ريفيرب Dattorro Plate احترافي")
}

enum class ReverbPreset(
    val labelAr: String,
    val decay: Float,
    val damping: Float,
    val bandwidth: Float,
    val wetMix: Float
) {
    // Calibrated directly to user's preferred recording (1000128831.mp4)
    STUDIO_PLATE("تلاوة استوديو — Dattorro Plate", 0.62f, 0.36f, 0.78f, 0.34f)
}

data class AudioDspConfig(
    val mode: AudioMode = AudioMode.PRO_MIC_PODCAST,
    val noiseIsolation: Float = 0.75f,
    val auphonicPolish: Boolean = true,
    val voiceWarmth: Boolean = true,
    val reverbPreset: ReverbPreset = ReverbPreset.STUDIO_PLATE,
    val monitorEnabled: Boolean = false
)
