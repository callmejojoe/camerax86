package com.example.camerax86.processing

/** Bright and slightly warm, with open shadows and calm highlights. */
val XLookProfile = ProcessingProfile(
    "x-look", "x-look",
    Look(
        LookProperty.EXPOSURE to 0.15f,
        LookProperty.HIGHLIGHTS to -30f,
        LookProperty.SHADOWS to 25f,
        LookProperty.WHITES to 10f,
        LookProperty.BLACKS to -5f,
        LookProperty.BLACK_LIFT to 10f,
        LookProperty.S_CURVE to 15f,

        LookProperty.TEMPERATURE to 5f,
        LookProperty.TINT to 3f,
        LookProperty.VIBRANCE to 12f,
        LookProperty.SATURATION to -3f,

        LookProperty.ORANGE_HUE to -10f, // towards red
        LookProperty.ORANGE_LUMINANCE to 6f,
        LookProperty.BLUE_HUE to -10f, // towards cyan
        LookProperty.BLUE_SATURATION to 5f,
        LookProperty.GREEN_HUE to -10f, // towards yellow
        LookProperty.GREEN_SATURATION to -5f,

        LookProperty.CLARITY to 10f,
        LookProperty.SHARPNESS to 20f,
        LookProperty.SHARPNESS_RADIUS to 1.3f
    )
)

val XLookLiteProfile = XLookProfile.lite()
