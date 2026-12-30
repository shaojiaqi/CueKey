package com.cuekey.keyboard.media

import kotlin.math.abs

/**
 * Pure Kotlin RGB/HSV bubble background classifier used by [OfflineScreenshotOcrEngine]
 * to distinguish self-sent bubbles (WeChat light/dark green, Feishu/iMessage/Tinder-light blue,
 * or Tinder/Hinge dark-mode high-luminance light/off-white right-aligned bubbles)
 * from neutral incoming bubbles while ignoring dark chat canvas.
 */
object BubbleToneClassifier {

    const val DARK_CANVAS_LUMA_THRESHOLD = 85

    fun isDarkCanvasLuma(luma: Int): Boolean = luma < DARK_CANVAS_LUMA_THRESHOLD

    fun computeLuma(r: Int, g: Int, b: Int): Int =
        (0.299f * r + 0.587f * g + 0.114f * b).toInt()

    fun estimateCanvasLuma(rgbSamples: List<Triple<Int, Int, Int>>): Int {
        if (rgbSamples.isEmpty()) return 255
        val sorted = rgbSamples.map { (r, g, b) -> computeLuma(r, g, b) }.sorted()
        return sorted[sorted.size / 2]
    }

    fun classifyRgb(r: Int, g: Int, b: Int): PixelToneHint =
        classifyRgb(r = r, g = g, b = b, isDarkCanvas = false, isRightAligned = false)

    fun classifyRgb(
        r: Int,
        g: Int,
        b: Int,
        isDarkCanvas: Boolean,
        isRightAligned: Boolean = false
    ): PixelToneHint {
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val chroma = maxC - minC
        val saturation = if (maxC == 0) 0f else chroma.toFloat() / maxC.toFloat()

        // WeChat light green (#95EC69), WeChat dark green (#49BF88 / #3EB575 / #2AAE67 / #286446),
        // WhatsApp dark green (#005C4B)
        val isGreenSelf = g == maxC && g >= 78 && (g - r) >= 16 && (g - b) >= 10 && saturation >= 0.22f

        // Feishu / iMessage / QQ / Telegram / Tinder light blue self bubbles
        val isBlueSelf = b == maxC && b >= 120 && (b - r) >= 18 && saturation >= 0.16f

        // Xiaohongshu coral-pink/red (#FF2442, #FF445C) & Instagram/Messenger purple-violet (#7652F5, #8A4BE2)
        // Restricted to right-aligned bubbles so left-side stickers/avatars/links never flip to SELF_TINT.
        val isCoralOrPurpleSelf = isRightAligned && saturation >= 0.35f && maxC >= 130 && (
            (r == maxC && (r - g) >= 35 && r >= 170) ||
                (b == maxC && r >= 90 && (b - g) >= 40)
            )

        if (isGreenSelf || isBlueSelf || isCoralOrPurpleSelf) {
            return PixelToneHint.SELF_TINT
        }

        val maxDiff = maxOf(abs(r - g), abs(g - b), abs(r - b))
        val luma = computeLuma(r, g, b)

        if (isDarkCanvas) {
            // Dark-canvas social apps (e.g., Tinder/Hinge dark mode) render right-side SELF bubbles
            // in bright neutral off-white/light-gray (#EADEDE - #FFFFFF) and left-side OTHER bubbles
            // in low-luminance dark gray (#24201F - #585858) over a near-black canvas (luma < 25).
            val isHighLumaLightBubble = luma >= 175 && maxDiff <= 30
            if (isHighLumaLightBubble) {
                return if (isRightAligned) PixelToneHint.SELF_TINT else PixelToneHint.UNKNOWN
            }
            val isDarkOtherBubble = maxDiff <= 18 && luma in 25..105
            return if (isDarkOtherBubble) PixelToneHint.OTHER_TINT else PixelToneHint.UNKNOWN
        }

        // Light-canvas / default fallback: neutral white (#F5F5F5-#FFFFFF) or dark-mode gray bubble
        // (#242424-#585858), deliberately excluding pure dark chat canvas (#101010-#1B1B1B, luma < 32).
        val isNeutralBubble = maxDiff <= 12 && (luma >= 218 || luma in 32..88)

        return if (isNeutralBubble) PixelToneHint.OTHER_TINT else PixelToneHint.UNKNOWN
    }

    fun aggregateVotes(samples: List<PixelToneHint>): PixelToneHint {
        var selfVotes = 0
        var otherVotes = 0
        for (hint in samples) {
            when (hint) {
                PixelToneHint.SELF_TINT -> selfVotes++
                PixelToneHint.OTHER_TINT -> otherVotes++
                PixelToneHint.UNKNOWN -> Unit
            }
        }
        return when {
            selfVotes >= 2 && selfVotes > otherVotes -> PixelToneHint.SELF_TINT
            otherVotes >= 2 && otherVotes > selfVotes -> PixelToneHint.OTHER_TINT
            else -> PixelToneHint.UNKNOWN
        }
    }
}
