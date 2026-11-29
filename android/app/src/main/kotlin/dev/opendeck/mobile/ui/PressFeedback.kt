package dev.opendeck.mobile.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.opendeck.mobile.PressEffect
import dev.opendeck.mobile.Vibration
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Key and fader vibration. The Vibrator itself, not View.performHapticFeedback: that obeys the system's
 * touch-vibration switch, which is off on the P20, while this one is switched on in OpenDeck's own Layout menu.
 */
class Haptics(context: Context, level: Vibration) {
    private val vibrator = context.getSystemService(Vibrator::class.java)?.takeIf { it.hasVibrator() }
    private val press = effect(level)
    private val tick = if (level == Vibration.Off) null else effect(Vibration.Light)

    /** A key press was sent. */
    fun press() = play(press)

    /** A fader crossed a 10 % mark. */
    fun tick() = play(tick)

    private fun play(e: VibrationEffect?) {
        val v = vibrator ?: return
        if (e == null) return
        // Android 13+ files an app's short click under touch feedback, which the system switch silences (the 14T
        // drops it as "ignored_for_settings"). Physical emulation, a deck of real keys, has its own intensity.
        // shortcut: Android 11-12 with touch feedback off may still drop it; add an AudioAttributes route if one does.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_PHYSICAL_EMULATION))
        } else {
            v.vibrate(e)
        }
    }

    private fun effect(level: Vibration): VibrationEffect? {
        // Pulse lengths start at what EMUI uses for its own nav keys (30 ms): 10 ms didn't spin the P20's motor up.
        val (id, ms) = when (level) {
            Vibration.Off -> return null
            Vibration.Light -> VibrationEffect.EFFECT_TICK to 20L
            Vibration.Medium -> VibrationEffect.EFFECT_CLICK to 30L
            Vibration.Strong -> VibrationEffect.EFFECT_HEAVY_CLICK to 50L
        }
        // A predefined effect the motor can't play falls back to a pattern that can be silent (on the P20 the
        // tick's fallback is 60 ms off), and Android 10 can't ask first. Otherwise a plain pulse, longer for stronger.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllEffectsSupported(id) == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
        ) return VibrationEffect.createPredefined(id)
        return VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
    }
}

/** The keypad's press feedback, shared by its keys. */
class Feedback(val effect: PressEffect, val haptics: Haptics, val wave: Wave)

/**
 * One key's Glass or Glow animation. Its values are read only in graphicsLayer and the draw phase, so an
 * animation redraws the key and never recomposes it; an idle key runs nothing.
 */
class PressFx(private val scope: CoroutineScope) {
    /** Ripple radius (Glass) or light (Glow), 0..1. */
    val grow = Animatable(0f)

    /** Fades the effect out after the release. */
    val alpha = Animatable(0f)

    /** Glass: how far the key is pressed in. Overshoots below 0 on the way back, so the key pops. */
    val squeeze = Animatable(0f)

    /** The finger in the key's drawing coordinates, px. */
    var at = Offset.Zero
        private set
    private var held = false
    private var sinks = false
    private var rise: Job? = null
    private var fade: Job? = null
    private var bounce: Job? = null

    fun press(point: Offset, growMs: Int, sink: Boolean) {
        at = point
        held = true
        sinks = sink
        fade?.cancel()
        rise = scope.launch {
            alpha.snapTo(1f)
            grow.snapTo(0f)
            grow.animateTo(1f, tween(growMs, easing = FastOutSlowInEasing))
        }
        if (sink) bounce = scope.launch { squeeze.animateTo(1f, spring(stiffness = Spring.StiffnessMedium)) }
    }

    fun release() {
        if (!held) return
        held = false
        val rising = rise
        fade = scope.launch {
            rising?.join() // a tap is released the moment it is sent: let the effect grow before it fades
            alpha.animateTo(0f, tween(FADE_MS))
        }
        if (!sinks) return
        bounce?.cancel()
        bounce = scope.launch {
            if (squeeze.value < 0.7f) squeeze.animateTo(1f, tween(SINK_MS)) // a tap: sink first, then spring back
            squeeze.animateTo(0f, spring(dampingRatio = 0.3f, stiffness = 600f))
        }
    }
}

/**
 * The Wave effect: one glass ring running from the finger over the whole keypad, background and keys alike. It
 * ends past the screen's diagonal, so it runs at the same speed wherever it starts and always leaves the screen.
 */
class Wave(private val scope: CoroutineScope) {
    private val grow = Animatable(1f) // 1: no wave running
    private var origin = Offset.Zero // in the keypad's drawing coordinates, px

    fun start(at: Offset) {
        origin = at
        scope.launch {
            grow.snapTo(0f)
            grow.animateTo(1f, tween(WAVE_MS, easing = LinearOutSlowInEasing))
        }
    }

    fun draw(scope: DrawScope) = with(scope) {
        val g = grow.value
        if (g >= 1f) return@with
        val band = size.minDimension * 0.2f // about 0.6 of a key on a 3-row deck
        val r = (hypot(size.width, size.height) + band) * g // the crest
        val outer = r + band * 0.3f // a short steep front, a long soft tail behind it
        drawRect(
            Brush.radialGradient(
                (r - band).coerceAtLeast(0f) / outer to Color.Transparent,
                r / outer to Color.White.copy(alpha = 0.5f),
                1f to Color.Transparent,
                center = origin,
                radius = outer,
            ),
            alpha = 1f - g * g, // bright across the deck, gone as it leaves
        )
    }
}

/** Glass: a frosted disc spreads from the finger, with a bright rim and a highlight, as light through a lens. */
fun DrawScope.drawGlass(fx: PressFx, shape: Shape) {
    val a = fx.alpha.value
    if (a <= 0f) return
    val at = fx.at
    val g = fx.grow.value
    val far = hypot(max(at.x, size.width - at.x), max(at.y, size.height - at.y))
    val r = max(far * g, 1f)
    drawCircle(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = 0.02f),
            0.6f to Color.White.copy(alpha = 0.08f),
            0.93f to Color.White.copy(alpha = 0.34f),
            1f to Color.Transparent,
            center = at,
            radius = r,
        ),
        radius = r,
        center = at,
        alpha = a,
    )
    drawCircle(Color.White.copy(alpha = 0.5f), radius = r, center = at, alpha = a, style = Stroke(1.dp.toPx()))
    val spot = at - Offset(r, r) * 0.3f
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.28f), Color.Transparent), center = spot, radius = r * 0.45f),
        radius = r * 0.45f,
        center = spot,
        alpha = a,
    )
    // Once the disc covers the key, a pane of glass: light along the top and a lit edge, brightest at the top.
    drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = size.height * 0.55f), alpha = a * g)
    drawOutline(
        shape.createOutline(size, layoutDirection, this),
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.7f), Color.White.copy(alpha = 0.15f))),
        alpha = a * g,
        style = Stroke(3.dp.toPx()), // centred on the clip edge: 1.5 dp shows
    )
}

/** Glow, inside the key's clip: lit from within, brighter toward the rim. Screen blend, so it reads as light. */
fun DrawScope.drawGlow(fx: PressFx, tone: Color, shape: Shape) {
    val k = fx.grow.value * fx.alpha.value
    if (k <= 0f) return
    drawRect(
        Brush.radialGradient(listOf(tone.copy(alpha = 0.15f), tone.copy(alpha = 0.6f)), center = center, radius = size.maxDimension * 0.72f),
        alpha = k,
        blendMode = BlendMode.Screen,
    )
    drawOutline(shape.createOutline(size, layoutDirection, this), tone, alpha = k, style = Stroke(3.dp.toPx()))
}

/** Glow, outside the clip: a halo fading out across the key's half of the gap ([reach] px). */
fun DrawScope.drawHalo(fx: PressFx, tone: Color, shape: Shape, reach: Float) {
    val k = fx.grow.value * fx.alpha.value
    if (k <= 0f || reach < 1f) return
    val outline = shape.createOutline(size, layoutDirection, this)
    // Stacked strokes, the widest reaching the gap's middle: brightest at the key's edge.
    for (i in 1..HALO_STEPS) drawOutline(outline, tone, alpha = k * 0.16f, style = Stroke(2 * reach * i / HALO_STEPS))
}

const val GLASS_MS = 380
const val GLOW_MS = 90
private const val FADE_MS = 320
private const val SINK_MS = 60
private const val WAVE_MS = 650
private const val HALO_STEPS = 5
