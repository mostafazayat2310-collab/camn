package com.cinemavoice.pro.audio

enum class AudioMode(val labelAr: String, val badgeAr: String) {
    NATURAL("عادي", "صوت طبيعي بدون معالجة"),
    PRO_MIC_PODCAST("مايك برو", "عزل ضوضاء + Auphonic"),
    NASHEED_QURAN("إنشاد وقرآن", "إعداد إسلام صبحي الجاهز")
}

enum class ReverbPreset(
    val labelAr: String,
    val roomSize: Float,
    val damping: Float,
    val mix: Float,
    val preDelayMs: Float
) {
    ISLAM_SOBHI("إسلام صبحي — تلاوة استوديو", 0.72f, 0.42f, 0.27f, 58f)
}

data class AudioDspConfig(
    val mode: AudioMode = AudioMode.PRO_MIC_PODCAST,
    val noiseIsolation: Float = 0.75f,
    val auphonicPolish: Boolean = true,
    val voiceWarmth: Boolean = true,
    val reverbPreset: ReverbPreset = ReverbPreset.ISLAM_SOBHI,
    val reverbMix: Float = 0.27f,
    val reverbSize: Float = 0.72f,
    val monitorEnabled: Boolean = false
)
