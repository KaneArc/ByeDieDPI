package io.github.romanvht.byedpi.theme

import io.github.romanvht.byedpi.utility.AccentPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentPaletteTest {
    private fun pixels(color: Int, count: Int) = IntArray(count) { color }

    @Test
    fun picksTheClosestPaletteColor() {
        assertEquals("red", AccentPalette.fromPixels(pixels(0xFFC62828.toInt(), 100)))
        assertEquals("green", AccentPalette.fromPixels(pixels(0xFF388E3C.toInt(), 100)))
    }

    @Test
    fun vividPixelsOutweighGreyBackground() {
        val picture = pixels(0xFF808080.toInt(), 900) + pixels(0xFFE65100.toInt(), 100)
        assertEquals("orange", AccentPalette.fromPixels(picture))
    }

    @Test
    fun colorlessPicturesKeepTheDefaultAccent() {
        assertEquals(AccentPalette.DEFAULT, AccentPalette.fromPixels(pixels(0xFF000000.toInt(), 100)))
        assertEquals(AccentPalette.DEFAULT, AccentPalette.fromPixels(pixels(0xFFFFFFFF.toInt(), 100)))
        assertEquals(AccentPalette.DEFAULT, AccentPalette.fromPixels(IntArray(0)))
    }

    @Test
    fun everyPaletteIdHasAnEntryInTheSettingsArray() {
        // ids are the values stored in the preference, the array in arrays.xml lists the same ones plus from_picture
        assertTrue(AccentPalette.colors.keys.containsAll(listOf("default", "red", "green", "orange", "purple", "teal", "pink", "slate")))
        assertEquals(8, AccentPalette.colors.size)
    }
}
