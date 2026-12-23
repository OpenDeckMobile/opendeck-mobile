package dev.opendeck.core

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.system.exitProcess

private val PALETTES = mapOf(
    "blue" to DuotoneIcon.Tones(0x3B4C66, 0x4C70A3, 0x67A4FF),
    "purple" to DuotoneIcon.Tones(0x4E3D66, 0x774EA3, 0xB367FF),
    "orange" to DuotoneIcon.Tones(0x6A5542, 0xA67B50, 0xFFB367),
    "red" to DuotoneIcon.Tones(0x623D46, 0xA14E5D, 0xFF6783),
)

/**
 * The app's own recolouring, for icon files on a computer: see .claude/skills/duotone-icons.
 *   ./gradlew -q :core:duotone --args="IN.png OUT.png [blue|purple|orange|red] [glyph % of the key, 64] [tile]"
 * Transparent around the glyph; `tile` puts the palette's own tile behind it, for Stream Deck key images.
 */
fun main(args: Array<String>) {
    val tones = PALETTES[args.getOrElse(2) { "blue" }]
    val share = args.getOrElse(3) { "64" }.toIntOrNull()
    if (args.size < 2 || tones == null || share == null || share !in 10..100) {
        System.err.println("IN.png OUT.png [${PALETTES.keys.joinToString("|")}] [glyph %, 10-100] [tile]")
        exitProcess(2)
    }
    val img = requireNotNull(ImageIO.read(File(args[0]))) { "${args[0]} is not a picture Java can read" }
    val (w, h) = img.width to img.height
    require(w == SIZE && h == SIZE) { "${args[0]} is ${w}x$h, not ${SIZE}x$SIZE: run it through fetch_icon.py first" }
    val px = img.getRGB(0, 0, w, h, null, 0, w)
    DuotoneIcon.recolor(px, w, h, tones, tones, PALETTES.values.toList())

    // The tile around the glyph is gone now, so every icon can be brought to the same size.
    val seen = px.indices.filter { px[it] ushr 24 >= 32 }
    require(seen.isNotEmpty()) { "${args[0]}: nothing is left, the glyph is as light as its tile" }
    val (x0, x1) = seen.minOf { it % w } to seen.maxOf { it % w }
    val (y0, y1) = seen.minOf { it / w } to seen.maxOf { it / w }
    val glyph = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, w, h, px, 0, w) }.getSubimage(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    val k = SIZE * share / 100.0 / max(glyph.width, glyph.height)
    val (gw, gh) = (glyph.width * k).roundToInt() to (glyph.height * k).roundToInt()
    val out = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB)
    out.createGraphics().run {
        if (args.getOrNull(4) == "tile") {
            color = java.awt.Color(tones.bg)
            fillRect(0, 0, SIZE, SIZE)
        }
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        drawImage(glyph, (SIZE - gw) / 2, (SIZE - gh) / 2, gw, gh, null)
        dispose()
    }
    ImageIO.write(out, "png", File(args[1]))
}

/** A Stream Deck key. The recolouring is tuned for it: at 288 px the tile fill leaked into YouTube's red along its soft edge. */
private const val SIZE = 144
