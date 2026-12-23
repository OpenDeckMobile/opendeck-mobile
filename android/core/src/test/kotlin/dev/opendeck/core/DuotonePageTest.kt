package dev.opendeck.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keys a plugin drew in the Duotone style with panels, light text and photos (Media Pages). */
class DuotonePageTest {
    private val blue = DuotoneIcon.Tones(0x3B4C66, 0x4C70A3, 0x67A4FF)
    private val purple = DuotoneIcon.Tones(0x4E3D66, 0x774EA3, 0xB367FF)
    private val n = 144
    private val panel = 0x33435B
    private val ink = 0xE6F0FF
    private val soft = 0xA3C3F0

    private fun key(at: (x: Int, y: Int) -> Int) = IntArray(n * n) { i -> at(i % n, i / n).let { if (it == 0) 0 else 0xFF000000.toInt() or it } }
    private fun recolor(px: IntArray, to: DuotoneIcon.Tones = purple) = px.copyOf().also { DuotoneIcon.recolor(it, n, n, to, to, listOf(blue, purple)) }
    private fun IntArray.at(x: Int, y: Int) = this[y * n + x]

    /** Speckled dark and light, with black and the style's own blues among it: what used to turn into tile or text tones. */
    private fun photo(x: Int, y: Int) = when ((x * 7 + y * 13) % 5) {
        0 -> 0x000000
        1 -> 0x8A4B20
        2 -> 0xF0E0C0
        3 -> blue.bg
        else -> 0x207040
    }

    /** The left half of a channel card: a panel with a photo, then a name and a game. */
    private fun card(picture: (Int, Int) -> Int) = key { x, y ->
        when {
            x < 6 || y !in 6..137 -> blue.bg
            x in 14..97 && y in 14..129 -> picture(x, y)
            x in 110..130 && y in 20..36 -> ink
            x in 110..130 && y in 55..66 -> soft
            x in 110..130 && y in 110..124 -> blue.pri
            else -> panel
        }
    }

    @Test fun aPhotoKeepsItsPixelsAndDoesNotTouchTheText() {
        val source = card(::photo)
        val out = recolor(source)
        for (y in 16..127) for (x in 16..95) assertEquals("$x,$y", 0xFF000000.toInt() or source.at(x, y), out.at(x, y))
        // The same text on a card with another photo, and on the next key without one.
        val other = recolor(card { x, y -> if ((x + y) % 2 == 0) 0xFFFFFF else 0xFFE000 })
        val none = recolor(card { _, _ -> panel })
        for ((x, y) in listOf(120 to 28, 120 to 60, 120 to 117, 104 to 80, 2 to 2)) {
            assertEquals("$x,$y", out.at(x, y), other.at(x, y))
            assertEquals("$x,$y", out.at(x, y), none.at(x, y))
        }
    }

    @Test fun textTintsAndPanelsKeepTheirRanks() {
        val out = recolor(card(::photo))
        fun light(p: Int) = (p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF)
        val name = out.at(120, 28)
        val game = out.at(120, 60)
        val viewers = out.at(120, 117)
        assertTrue(light(name) > light(game) && light(game) > light(viewers))
        assertEquals(purple.pri, viewers and 0xFFFFFF)
        for (p in listOf(name, game, viewers)) assertTrue("${p ushr 24}", p ushr 24 >= 235)
        assertEquals("tile", 0, out.at(2, 2))
        // A panel is a thin veil of (nearly) black: it darkens whatever background the keypad has.
        assertTrue(light(out.at(104, 80)) < 40 && out.at(104, 80) ushr 24 in 25..36)
    }

    @Test fun softEdgesBecomeTransparency() {
        val source = card(::photo)
        source[28 * n + 109] = 0xFF000000.toInt() or DuotoneIcon.mix(panel, ink, 0.5f)
        val p = recolor(source).at(109, 28)
        // Half text, half panel: the text's tone, only slightly darkened by the panel.
        assertTrue("${p ushr 24}", p ushr 24 in 135..150)
        assertTrue((p shr 8 and 0xFF) > 190)
    }

    @Test fun aMarkDrawnOverAPhotoIsRecoloured() {
        val out = recolor(key { x, y ->
            when {
                x !in 10..133 || y !in 10..133 -> blue.bg
                x in 70..85 && y in 70..85 -> blue.pri
                x in 60..95 && y in 60..95 -> blue.bg
                x in 100..120 && y in 20..30 -> ink
                else -> photo(x, y)
            }
        })
        assertEquals(0, out.at(64, 64))
        assertEquals(0xFF000000.toInt() or purple.pri, out.at(77, 77))
    }

    @Test fun aTitleSmoothedPerChannelIsNotAPhoto() {
        // Stream Deck writes titles with ClearType: red, green and blue each cover a stroke a third of a pixel apart.
        fun cover(x3: Int) = ((x3 + 3).mod(24)).let { if (it < 3) it / 3f else if (it < 12) 1f else if (it < 15) (15 - it) / 3f else 0f }
        val source = key { x, y ->
            if (x !in 20..123 || y !in 110..125) blue.bg
            else listOf(16 to -1, 8 to 0, 0 to 1).sumOf { (shift, sub) ->
                val from = blue.bg shr shift and 0xFF
                val to = blue.pri shr shift and 0xFF
                (from + ((to - from) * cover(x * 3 + sub)).toInt()) shl shift
            }
        }
        val out = recolor(source)
        for (i in out.indices) {
            val p = out[i]
            // The blue title turns purple all over: none keeps more green than red.
            if (p ushr 24 > 128) assertTrue("${i % n},${i / n} ${Integer.toHexString(p)}", (p shr 16 and 0xFF) > (p shr 8 and 0xFF))
        }
    }

    @Test fun otherTilesAreNotTakenForPages() {
        // The same layout on a foreign tile goes the general way: its tile goes, its text becomes two-tone.
        val out = recolor(key { x, y -> if (x in 40..100 && y in 40..100) 0xFFFFFF else 0x1DB954 })
        assertEquals(0, out.at(2, 2) ushr 24)
        assertEquals(purple.pri, out.at(70, 70) and 0xFFFFFF)
    }
}
