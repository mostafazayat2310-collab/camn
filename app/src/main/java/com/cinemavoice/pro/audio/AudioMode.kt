package com.cinemavoice.pro.audio

enum class AudioMode(val labelAr: String, val badgeAr: String) {
    NATURAL("عادي", "صوت طبيعي بدون معالجة"),
    PRO_MIC_PODCAST("مايك برو", "عزل ضوضاء + Auphonic"),
    NASHEED_QURAN("إنشاد وقرآن", "ريفيرب استوديو نقي")
}

enum class ReverbPreset(
    val labelAr: String,
    val roomSize: Float,
    val damping: Float,
    val mix: Float,
    val preDelayMs: Float
) {
    GRAND_MOSQUE("مسجد / حرم", 0.88f, 0.32f, 0.50f, 40f),
    WARM_STUDIO("استوديو دافئ", 0.68f, 0.48f, 0.38f, 24f),
    CLEAN_HALL("قاعة نقية", 0.78f, 0.40f, 0.44f, 30f),
    CLEAR_RECITATION("تلاوة صافية", 0.54f, 0.55f, 0.28f, 16f)
}

data class AudioDspConfig(
    val mode: AudioMode = AudioMode.PRO_MIC_PODCAST,
    val noiseIsolation: Float = 0.75f,
    val auphonicPolish: Boolean = true,
    val voiceWarmth: Boolean = true,
    val reverbPreset: ReverbPreset = ReverbPreset.WARM_STUDIO,
    val reverbMix: Float = 0.38f,
    val reverbSize: Float = 0.68f,
    val monitorEnabled: Boolean = false
)
