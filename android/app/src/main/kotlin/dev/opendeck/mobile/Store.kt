package dev.opendeck.mobile

import android.content.pm.ActivityInfo
import android.util.Log
import dev.opendeck.core.CryptoBox
import dev.opendeck.core.DuotoneIcon
import dev.opendeck.core.Hex
import dev.opendeck.core.KeyPair
import dev.opendeck.core.Keypad
import dev.opendeck.core.Layout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class StoredDevice(
    val id: String,
    val name: String,
    val cols: Int = Keypad.DEFAULT_LAYOUT.cols,
    val rows: Int = Keypad.DEFAULT_LAYOUT.rows,
    val iconSize: Int = Keypad.DEFAULT_ICON_SIZE,
    /** Gap between keys and corner radius, both in % of the key cell. Client-side only. */
    val gapPercent: Int = 10,
    val cornerPercent: Int = 14,
    /** Round only the four outer corners of the whole grid. */
    val outerCornersOnly: Boolean = false,
    /** Power saving: screen at dimPercent brightness, full brightness for a few seconds after a tap. */
    val powerSave: Boolean = false,
    val dimPercent: Int = 25,
    /** Keypad background, ARGB. Defaults to the blue of the Duotone key style. */
    val backgroundColor: Long = DuotoneBlue.bg,
    /** Background runs from the Duotone blue to the purple, left to right; replaces backgroundColor. */
    val backgroundGradient: Boolean = true,
    /** Recolour icons in the Duotone style; duotoneGradient runs them blue to purple across the columns. */
    val duotoneIcons: Boolean = false,
    val duotoneGradient: Boolean = true,
    /** Keypad orientation, an ActivityInfo.SCREEN_ORIENTATION_* value. */
    val rotationLock: Int = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
    /** Shows a button in the keypad's top bar that opens the Home Assistant app. */
    val homeAssistantButton: Boolean = false,
    /**
     * What a key shows and how the phone vibrates when a press is sent: a [PressEffect] and a [Vibration] name.
     * Strings, not enums: an unknown enum value fails the whole decode, and Store then starts fresh (pairing lost).
     */
    val pressEffect: String = PressEffect.Glass.name,
    val vibration: String = Vibration.Light.name,
) {
    val layout: Layout get() = Layout(cols, rows)
    val effect: PressEffect get() = PressEffect.entries.firstOrNull { it.name == pressEffect } ?: PressEffect.Glass
    val haptic: Vibration get() = Vibration.entries.firstOrNull { it.name == vibration } ?: Vibration.Light

    /**
     * The tones at the left and right edge of the keys in [col], or null to keep icon colours. With the
     * gradient, blue at the grid's left edge runs smoothly to purple at its right edge.
     */
    fun iconTones(col: Int): Pair<DuotoneIcon.Tones, DuotoneIcon.Tones>? {
        if (!duotoneIcons) return null
        if (!duotoneGradient) return DuotoneBlue.tones to DuotoneBlue.tones
        fun at(edge: Int) = DuotoneBlue.tones.blend(DuotonePurple.tones, edge.toFloat() / cols)
        return at(col) to at(col + 1)
    }
}

/** A key's visual answer to a press. Classic dims while held; the others play once the press is sent. */
enum class PressEffect(val label: String) {
    None("None"),
    Classic("Classic"),
    /** A frosted disc spreads from the finger over the key; the key sinks and springs back. */
    Glass("Glass"),
    /** Glass in the key's own tone. The name stays Glow: it is the stored value. */
    Glow("Coloured glass"),
    /** A glass ring runs from the finger across the whole deck. */
    Wave("Wave"),
}

enum class Vibration(val label: String) { Off("Off"), Light("Light"), Medium("Medium"), Strong("Strong") }

/** The Duotone Essentials palettes, as in the Volume Controller NEO key style. */
data class Duotone(val name: String, val bg: Long, val sec: Long, val pri: Long) {
    val tones get() = DuotoneIcon.Tones(bg.toInt(), sec.toInt(), pri.toInt())
}

val DuotoneBlue = Duotone("Blue", 0xFF3B4C66, 0xFF4C70A3, 0xFF67A4FF)
val DuotonePurple = Duotone("Purple", 0xFF4E3D66, 0xFF774EA3, 0xFFB367FF)
val Duotones = listOf(
    DuotoneBlue,
    DuotonePurple,
    Duotone("Orange", 0xFF6A5542, 0xFFA67B50, 0xFFFFB367),
    Duotone("Red", 0xFF623D46, 0xFFA14E5D, 0xFFFF6783),
)

@Serializable
data class StoredHost(
    val workstationID: String,
    val name: String,
    /** "host:port" strings, most recently successful first. */
    val endpoints: List<String> = emptyList(),
    val isAuthenticated: Boolean = false,
    val devices: List<StoredDevice> = emptyList(),
    /** MAC address for Wake-on-LAN, as `00:D8:61:19:4E:A6`; null if not known. */
    val wakeMac: String? = null,
    /** [wakeMac] was read from the phone's neighbour table after a connect, not typed in. */
    val wakeMacLearned: Boolean = false,
    /** Send the magic packet as soon as a connect finds the computer offline. Needs [wakeMac]. */
    val autoWake: Boolean = false,
)

@Serializable
data class StoredState(
    val publicKey: String = "",
    val secretKey: String = "",
    val hosts: List<StoredHost> = emptyList(),
    val lastHostID: String? = null,
    val lastDeviceID: String? = null,
    /**
     * Home Assistant webhook that relays Wake-on-LAN packets when the phone isn't on the computer's Wi-Fi (over a
     * VPN), as `http://192.168.1.4:8123/api/webhook/opendeck_wake`; shared by all computers. Null: not set yet, so
     * it is learned from mDNS on the next Wi-Fi connect. Empty: the user turned it off, never learned again.
     */
    val homeAssistantWebhook: String? = null,
) {
    /** The webhook to call, or null if there is none. */
    val wakeWebhook: String? get() = homeAssistantWebhook?.takeIf { it.isNotEmpty() }

    fun host(id: String?): StoredHost? = hosts.firstOrNull { it.workstationID == id }

    fun upsertHost(id: String, f: (StoredHost?) -> StoredHost): StoredState {
        val old = host(id)
        val new = f(old)
        return copy(hosts = if (old == null) hosts + new else hosts.map { if (it.workstationID == id) new else it })
    }

    fun withHost(id: String, f: (StoredHost) -> StoredHost): StoredState =
        copy(hosts = hosts.map { if (it.workstationID == id) f(it) else it })
}

/** JSON file in app-private storage (spec §8). Main-thread only. */
class Store(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    var state: StoredState = load()
        private set

    private fun load(): StoredState {
        if (!file.exists()) return StoredState()
        return try {
            json.decodeFromString(StoredState.serializer(), file.readText())
        } catch (e: Exception) {
            // Keep the unreadable file for inspection instead of silently overwriting it.
            Log.w(TAG, "unreadable store, starting fresh", e)
            file.renameTo(File(file.path + ".corrupt"))
            StoredState()
        }
    }

    fun update(f: (StoredState) -> StoredState): StoredState {
        val next = f(state)
        if (next == state) return state
        state = next
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(StoredState.serializer(), next))
        if (!tmp.renameTo(file)) Log.e(TAG, "could not replace ${file.path}")
        return next
    }

    /** The persistent Curve25519 identity, generated on first launch. */
    fun keyPair(): KeyPair {
        val sk = try {
            Hex.decode(state.secretKey).takeIf { it.size == 32 }
        } catch (e: Exception) {
            null
        }
        if (sk != null) return KeyPair(CryptoBox.publicKeyOf(sk), sk)
        val kp = CryptoBox.generateKeyPair()
        update { it.copy(publicKey = Hex.encode(kp.publicKey), secretKey = Hex.encode(kp.secretKey)) }
        return kp
    }

    private companion object {
        const val TAG = "OpenDeckStore"
    }
}
