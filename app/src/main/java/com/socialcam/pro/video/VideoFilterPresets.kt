package com.socialcam.pro.video

enum class SocialFilter(
    val id: String,
    val labelAr: String,
    val defaultSmooth: Float,
    // RGB white-balance multiplier (shifts warm/cool & green/magenta tint)
    val wbR: Float,
    val wbG: Float,
    val wbB: Float,
    // Tone shaping
    val exposure: Float,      // additive lift in linear-ish space
    val contrast: Float,      // 1.0 = neutral
    val shadows: Float,       // >0 lifts dark shadows
    val highlights: Float,    // >0 softens bright highlights (rolloff)
    // Color & skin
    val saturation: Float,    // 1.0 = neutral
    val skinWarmth: Float,    // >0 peach/warm, <0 rosy/cool-pink
    val accentHex: Long
) {
    ORIGINAL(
        id = "original",
        labelAr = "أصل",
        defaultSmooth = 0.0f,
        wbR = 1.00f, wbG = 1.00f, wbB = 1.00f,
        exposure = 0.00f,
        contrast = 1.00f,
        shadows = 0.00f,
        highlights = 0.00f,
        saturation = 1.00f,
        skinWarmth = 0.00f,
        accentHex = 0xFF6B7280
    ),
    IPHONE_ICE_CLEAN(
        id = "iphone_ice_clean",
        labelAr = "آيفون 17 نقي",
        defaultSmooth = 0.42f,
        // Matched to screenshot 1000130996.jpg: cooler-neutral WB, removes yellow cast, crisp rosy-clean skin, vivid blue
        wbR = 0.99f, wbG = 1.00f, wbB = 1.08f,
        exposure = 0.038f,
        contrast = 1.05f,
        shadows = 0.09f,
        highlights = 0.06f,
        saturation = 1.07f,
        skinWarmth = -0.025f, // subtle fresh rosy-pink cheek tint
        accentHex = 0xFF60A5FA
    ),
    IPHONE_GLOW_NATURAL(
        id = "iphone_glow_natural",
        labelAr = "آيفون طبيعي",
        defaultSmooth = 0.35f,
        // Matched to screenshot 1000130995.jpg: balanced natural skin, gentle shadow lift, soft peachy undertone
        wbR = 1.02f, wbG = 1.00f, wbB = 0.99f,
        exposure = 0.022f,
        contrast = 1.04f,
        shadows = 0.07f,
        highlights = 0.05f,
        saturation = 1.04f,
        skinWarmth = 0.020f,
        accentHex = 0xFFA78BFA
    ),
    IPHONE_PEACH_BRIGHT(
        id = "iphone_peach_bright",
        labelAr = "آيفون إشراقة",
        defaultSmooth = 0.48f,
        // Matched to screenshot 1000130994.jpg: airy bright face pop, clean soft peach-pink glow
        wbR = 1.03f, wbG = 1.01f, wbB = 1.03f,
        exposure = 0.048f,
        contrast = 1.02f,
        shadows = 0.11f,
        highlights = 0.08f,
        saturation = 1.06f,
        skinWarmth = 0.030f,
        accentHex = 0xFFF472B6
    ),
    IPHONE_WARM_TITANIUM(
        id = "iphone_warm_titanium",
        labelAr = "تيتانيوم دافئ",
        defaultSmooth = 0.38f,
        // Matched to screenshot 1000130993.jpg: richer warm golden tone, deeper crisp contrast on hair/beard
        wbR = 1.05f, wbG = 1.01f, wbB = 0.95f,
        exposure = 0.016f,
        contrast = 1.09f,
        shadows = 0.05f,
        highlights = 0.07f,
        saturation = 1.09f,
        skinWarmth = 0.042f,
        accentHex = 0xFFF59E0B
    )
}
