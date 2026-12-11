package io.github.romanvht.byedpi.utility

/** The accent colors offered in settings, and the logic that picks the one closest to a picture. */
object AccentPalette {
    const val DEFAULT = "default"
    const val FROM_PICTURE = "from_picture"

    /** Id to RGB. The ids match the entries of the `theme_accents_entries` array. */
    val colors: Map<String, Int> = linkedMapOf(
        DEFAULT to 0x5976DF,
        "red" to 0xD32F2F,
        "green" to 0x2E7D32,
        "orange" to 0xE65100,
        "purple" to 0x7B1FA2,
        "teal" to 0x00796B,
        "pink" to 0xC2185B,
        "slate" to 0x546E7A,
    )

    /** How much a pixel counts when looking for the dominant color: vivid and bright pixels win over grey ones. */
    fun weight(r: Int, g: Int, b: Int): Double {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        if (max == 0) return 0.01
        val saturation = (max - min).toDouble() / max
        return saturation * (max / 255.0) + 0.01
    }

    /** The palette entry closest to an average color. */
    fun nearest(r: Int, g: Int, b: Int): String =
        colors.minByOrNull { (_, rgb) ->
            val dr = r - ((rgb shr 16) and 0xFF)
            val dg = g - ((rgb shr 8) and 0xFF)
            val db = b - (rgb and 0xFF)
            dr * dr + dg * dg + db * db
        }?.key ?: DEFAULT

    /** Picks the entry for [pixels] (ARGB ints), weighted by [weight]. */
    fun fromPixels(pixels: IntArray): String {
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var total = 0.0
        for (pixel in pixels) {
            val pr = (pixel shr 16) and 0xFF
            val pg = (pixel shr 8) and 0xFF
            val pb = pixel and 0xFF
            val w = weight(pr, pg, pb)
            r += pr * w
            g += pg * w
            b += pb * w
            total += w
        }
        if (total == 0.0) return DEFAULT
        val mr = (r / total).toInt()
        val mg = (g / total).toInt()
        val mb = (b / total).toInt()
        // Nearly black or nearly white carries no color: the palette entry closest to it would be arbitrary
        if (maxOf(mr, mg, mb) < 48 || minOf(mr, mg, mb) > 215) return DEFAULT
        return nearest(mr, mg, mb)
    }
}
