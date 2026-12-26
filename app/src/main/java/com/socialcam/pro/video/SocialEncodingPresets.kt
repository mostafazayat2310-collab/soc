package com.socialcam.pro.video

enum class VideoPreset(
    val id: String,
    val labelAr: String,
    val shortSpec: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateMbps: Int
) {
    REELS_30(
        id = "reels_30",
        labelAr = "ريلز / تيك توك",
        shortSpec = "1080×1920 · 30fps · 18Mbps",
        width = 1080,
        height = 1920,
        fps = 30,
        bitrateMbps = 18
    ),
    REELS_60(
        id = "reels_60",
        labelAr = "ناعم 60 فريم",
        shortSpec = "1080×1920 · 60fps · 24Mbps",
        width = 1080,
        height = 1920,
        fps = 60,
        bitrateMbps = 24
    ),
    YOUTUBE_30(
        id = "youtube_30",
        labelAr = "أفقي 16:9",
        shortSpec = "1920×1080 · 30fps · 20Mbps",
        width = 1920,
        height = 1080,
        fps = 30,
        bitrateMbps = 20
    ),
    PRO_MAX(
        id = "pro_max",
        labelAr = "أقصى نقاء",
        shortSpec = "1080×1920 · 30fps · 28Mbps",
        width = 1080,
        height = 1920,
        fps = 30,
        bitrateMbps = 28
    );

    val bitrateBps: Int get() = bitrateMbps * 1_000_000
}

enum class AudioMode(
    val id: String,
    val labelAr: String,
    val subtitleAr: String,
    val hpfHz: Double,
    val useNoiseReduction: Boolean,
    val maxNoiseAttenuationDb: Float,
    val gateThresholdOffsetDb: Float,
    val useAuphonicMastering: Boolean,
    val targetLufs: Float,
    val compressorRatio: Float,
    val useHumNotch: Boolean
) {
    STREET_AUPHONIC(
        id = "street_auphonic",
        labelAr = "عزل الشارع + Auphonic",
        subtitleAr = "عزل هواء وزحمة + ضبط -16 LUFS",
        hpfHz = 115.0,
        useNoiseReduction = true,
        maxNoiseAttenuationDb = -24f,
        gateThresholdOffsetDb = 7.5f,
        useAuphonicMastering = true,
        targetLufs = -16f,
        compressorRatio = 3.8f,
        useHumNotch = true
    ),
    HOME_AUPHONIC(
        id = "home_auphonic",
        labelAr = "عزل البيت + Auphonic",
        subtitleAr = "عزل مروحة وهدوء الغرفة + -16 LUFS",
        hpfHz = 85.0,
        useNoiseReduction = true,
        maxNoiseAttenuationDb = -18f,
        gateThresholdOffsetDb = 5.5f,
        useAuphonicMastering = true,
        targetLufs = -16f,
        compressorRatio = 3.0f,
        useHumNotch = true
    ),
    AUPHONIC_PURE(
        id = "auphonic_pure",
        labelAr = "Auphonic فقط",
        subtitleAr = "وضوح، توازن، De-Esser و -16 LUFS",
        hpfHz = 75.0,
        useNoiseReduction = false,
        maxNoiseAttenuationDb = 0f,
        gateThresholdOffsetDb = 0f,
        useAuphonicMastering = true,
        targetLufs = -16f,
        compressorRatio = 3.2f,
        useHumNotch = true
    ),
    RAW(
        id = "raw",
        labelAr = "خام بدون معالجة",
        subtitleAr = "صوت المايك الأصلي 48kHz",
        hpfHz = 20.0,
        useNoiseReduction = false,
        maxNoiseAttenuationDb = 0f,
        gateThresholdOffsetDb = 0f,
        useAuphonicMastering = false,
        targetLufs = -18f,
        compressorRatio = 1.0f,
        useHumNotch = false
    )
}

data class RecordingResult(
    val filePath: String,
    val fileName: String,
    val durationSec: Double,
    val fileSizeMb: Double,
    val preset: VideoPreset,
    val audioMode: AudioMode
)
