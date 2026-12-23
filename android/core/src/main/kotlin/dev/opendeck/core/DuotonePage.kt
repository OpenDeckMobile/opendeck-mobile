package dev.opendeck.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Recolours keys that a plugin already drew in the Duotone style with more than its three colours: text in light
 * tints of the primary, panels a shade darker than the tile, and photos (Media Pages' channel cards and covers).
 * [DuotoneIcon]'s general path reads such a key as one glyph: a photo's tones decided the text's, so letters came
 * out hollow and changed colour where a word crosses into the next key, and dark parts of the photo became tile.
 * Here every drawn colour has one fixed meaning, the same on every key, and photos keep their pixels.
 */
internal object DuotonePage {
    /** A colour of the style: a tile shade ([dark]: opacity of black over the keypad background) or a glyph [tone]. */
    private class Ink(val rgb: Int, val dark: Float, val tone: Float?)

    /** The style's colours for one pack palette, and the pairs that touch each other: antialiasing blends those. */
    private class Style(from: DuotoneIcon.Tones) {
        /** Two colours and what blends them; [near] is a cheap no for a colour that can't be within KNOWN of any blend. */
        class Pair(val a: Ink, val b: Ink) {
            private val box = IntArray(6) { k ->
                val x = a.rgb shr 8 * (k / 2) and 0xFF
                val y = b.rgb shr 8 * (k / 2) and 0xFF
                if (k % 2 == 0) min(x, y) - KNOWN else max(x, y) + KNOWN
            }

            fun near(c: Int) = (c and 0xFF) in box[0]..box[1] && (c shr 8 and 0xFF) in box[2]..box[3] && (c shr 16 and 0xFF) in box[4]..box[5]
            fun at(c: Int) = DuotoneIcon.project(c, a.rgb, b.rgb)
            fun off(c: Int, at: Float) = DuotoneIcon.dist(c, DuotoneIcon.mix(a.rgb, b.rgb, at))
        }

        private val shades = SHADES.map { Ink(DuotoneIcon.mix(from.bg, 0, it), it, null) }
        private val tones = listOf(Ink(from.sec, 0f, 0f), Ink(from.pri, 0f, 1f)) + TINTS.map { Ink(DuotoneIcon.mix(from.pri, 0xFFFFFF, it), 0f, 1f + it) }

        /** What a flat area can be drawn in. The last shade only occurs inside tinted pictures. */
        val flat = shades.dropLast(1) + tones
        val tiles = shades.dropLast(1)
        val pairs = shades.dropLast(1).flatMap { s -> tones.map { Pair(s, it) } } +
            shades.zipWithNext(::Pair) + Pair(shades.last(), tones[0]) + Pair(tones[0], tones[1])
        /** The pack's own three colours and their blends: a key with nothing else is left to the palette swap. */
        val plain = listOf(Pair(shades[0], tones[0]), Pair(shades[0], tones[1]), Pair(tones[0], tones[1]))
    }

    /** Recolours [px] in place; false if it isn't such a key and nothing was changed. [rgb] is [px] with transparent as black. */
    fun recolor(px: IntArray, rgb: IntArray, w: Int, h: Int, main: Int, palettes: List<DuotoneIcon.Tones>, glyph: DuotoneIcon.GlyphTones): Boolean {
        val style = palettes.map(::Style).firstOrNull { s -> s.tiles.any { DuotoneIcon.dist(it.rgb, main) <= FLAT } } ?: return false
        // Hot path: most pixels repeat the colour before them, so only a new run looks its colour up.
        val fits = HashMap<Int, Fit>()
        var last = Fit(rgb[0], style)
        var lastColour = rgb[0]
        val fit = Array(px.size) { i ->
            if (rgb[i] != lastColour) {
                lastColour = rgb[i]
                last = fits.getOrPut(lastColour) { Fit(lastColour, style) }
            }
            last
        }
        val extra = fit.count { it.extra }
        if (extra < max(1, px.size / MIN_EXTRA_DIVISOR) || extra < fit.count { it.foreign }) {
            if (!hasPicture(fit, w, h)) return false
        }
        val photo = photo(rgb, fit, w, h, style)
        for (i in px.indices) {
            px[i] = if (photo != null && photo[i]) 0xFF000000.toInt() or rgb[i] else fit[i].paint(i % w, i / w, glyph)
        }
        return true
    }

    /** The pair of style colours that explains [c] best, and how far from the first to the second it is. */
    private class Fit(c: Int, style: Style) {
        private val pair: Style.Pair
        private val u: Float
        val known: Boolean
        val plain: Boolean
        /** Drawn in the style, with a colour the pack doesn't have. */
        val extra: Boolean
        /** Neither the pack's nor the style's. */
        val foreign: Boolean

        init {
            var best = Int.MAX_VALUE
            var p = style.pairs[0]
            for (q in style.pairs) {
                if (!q.near(c)) continue
                val d = q.off(c, q.at(c))
                if (d < best) {
                    best = d
                    p = q
                }
            }
            pair = p
            u = p.at(c)
            known = best <= KNOWN
            plain = style.plain.any { it.near(c) && it.off(c, it.at(c)) <= PLAIN }
            extra = !plain && best <= PLAIN
            foreign = !plain && !extra
        }

        fun paint(x: Int, y: Int, glyph: DuotoneIcon.GlyphTones): Int {
            val a = pair.a
            val b = pair.b
            val to = b.tone ?: return alpha(a.dark + (b.dark - a.dark) * u) // two tile shades
            val from = a.tone
            if (from != null) return 0xFF000000.toInt() or glyph.color(x, y, from + (to - from) * u)
            // A glyph tone covering [u] of a tile shade.
            val out = u + a.dark * (1 - u)
            if (alpha(out) == 0) return 0
            return alpha(out) or DuotoneIcon.mix(0, glyph.color(x, y, to), u / out)
        }

        private fun alpha(v: Float) = (v * 255).roundToInt() shl 24
    }

    /**
     * Whether some square of the key is mostly beyond the pack's colours. A title Stream Deck wrote on a pack icon
     * isn't: its edges are smoothed per colour channel, so they fit no blend, but its strokes and the tile do.
     */
    private fun hasPicture(fit: Array<Fit>, w: Int, h: Int): Boolean {
        val s = max(3, w / PICTURE_DIVISOR)
        for (y in 0..h - s step s / 2) for (x in 0..w - s step s / 2) {
            var plain = 0
            for (dy in 0 until s) for (dx in 0 until s) if (fit[(y + dy) * w + x + dx].plain) plain++
            if (plain * 4 <= s * s) return true
        }
        return false
    }

    /**
     * The key's photo: the box around the pixels the style can't explain, less the flat drawn areas in it (the
     * tile around a rounded corner, a play mark) and their soft edges. Null without one.
     * ponytail: one box per key; two photos with text between them would need one box each.
     */
    private fun photo(rgb: IntArray, fit: Array<Fit>, w: Int, h: Int, style: Style): BooleanArray? {
        var x0 = w
        var x1 = -1
        var y0 = h
        var y1 = -1
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            if (fit[i].known) continue
            // Lone pixels are where a drawn colour blends with a third one.
            val around = listOf(i - 1, i + 1, i - w, i + w).count { !fit[it].known }
            if (around < 2) continue
            // Its neighbours belong to it too: this loop leaves out the key's outermost pixels.
            x0 = min(x0, x - 1)
            x1 = max(x1, x + 1)
            y0 = min(y0, y - 1)
            y1 = max(y1, y + 1)
        }
        if (x1 < 0) return null
        val drawn = BooleanArray(rgb.size)
        val seen = BooleanArray(rgb.size)
        val queue = IntArray(rgb.size)
        val minArea = w * h / FLAT_DIVISOR
        for (start in rgb.indices) {
            if (seen[start]) continue
            val c = style.flat.firstOrNull { DuotoneIcon.dist(it.rgb, rgb[start]) <= FLAT }?.rgb ?: continue
            var head = 0
            var tail = 0
            seen[start] = true
            queue[tail++] = start
            while (head < tail) DuotoneIcon.forNeighbours(queue[head++], w, h) { j ->
                if (!seen[j] && DuotoneIcon.dist(c, rgb[j]) <= FLAT) {
                    seen[j] = true
                    queue[tail++] = j
                }
            }
            if (tail >= minArea) for (k in 0 until tail) drawn[queue[k]] = true
        }
        return BooleanArray(rgb.size) { i ->
            val x = i % w
            val y = i / w
            if (x !in x0..x1 || y !in y0..y1 || drawn[i]) return@BooleanArray false
            if (!fit[i].known) return@BooleanArray true
            for (dy in -EDGE..EDGE) for (dx in -EDGE..EDGE) {
                if (x + dx in 0 until w && y + dy in 0 until h && drawn[i + dy * w + dx]) return@BooleanArray false
            }
            true
        }
    }

    /** Tile shades, as the share of black over the tile: the tile, a panel on it, the darkest tone of a tinted picture. */
    private val SHADES = listOf(0f, 0.12f, 0.35f)
    /** Text colours, as the share of white in the primary: secondary text, main text. */
    private val TINTS = listOf(0.39f, 0.83f)
    /** Max channel difference to a style colour's blend for a pixel to count as drawn in it. */
    private const val KNOWN = 16
    /** The same for the pack's own three colours. */
    private const val PLAIN = 8
    /** A key needs 1 / this of its pixels (52 at 144 px) in the style's extra colours, or a picture, to be handled here. */
    private const val MIN_EXTRA_DIVISOR = 400
    /** The square [hasPicture] looks for, as a share of the key's width (18 px at 144 px). */
    private const val PICTURE_DIVISOR = 8
    /** Flat areas match their colour this closely, and are at least 1 / FLAT_DIVISOR of the key (41 px at 144 px). */
    private const val FLAT = 2
    private const val FLAT_DIVISOR = 500
    /** How many pixels a drawn shape's soft edge can be from its flat inside. */
    private const val EDGE = 2
}
