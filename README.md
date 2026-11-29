![OpenDeck Mobile](docs/cover.png)

# OpenDeck Mobile

OpenDeck Mobile is an independent Android app that works as a virtual Stream Deck keypad. It
talks to the Stream Deck desktop application over the local network using the "VSD2"
virtual-device protocol. The app shows the key icons the desktop pushes, and it reports key
presses back to the desktop.

It is not affiliated with or endorsed by Elgato or Corsair. "Stream Deck" is a trademark of its
owner and is used here only to describe what the app interoperates with.

![OpenDeck Mobile keypad](docs/keypad.png)

## Clean-room process

The project was built with two separate teams:

1. **Specification team.** This team studied the original mobile app's observable behaviour and
   wire formats. It wrote `SPEC.md`, which describes the protocol, the message field numbers,
   the crypto construction, the icon formats and the discovery mechanism. The spec contains no
   code from the original app.
2. **Implementation team (this code).** This team worked only from `SPEC.md`, public standards
   (WebSocket, protobuf wire format, NaCl `crypto_box`, BLAKE2b, LZ4 block format, liblzf
   format, DNS-SD) and public libraries. It never read the original APK, its decompilation or
   its native libraries. Where the spec was ambiguous, the choices made are recorded in
   `IMPLEMENTATION_NOTES.md`.

## Interoperability

The protocol is implemented only to the extent needed for the app to interoperate with
desktop software the user already has:

- Plain WebSocket. Each protobuf message travels in one binary frame.
- A Curve25519 key exchange, then XSalsa20-Poly1305 (`crypto_box`) for every frame after the
  hello messages.
- The user pairs the phone by comparing a 6-character code on both screens.
- Hosts are found with mDNS (`_vstreamdeck2._tcp`), by manual `host[:port]` entry, or from the
  text of a pairing QR link.
- The app does no vendor cloud discovery. It makes no network calls except to the computers
  you connect to on your LAN, and to your own Home Assistant webhook when it
  [wakes a computer from away](#wake-from-away-with-home-assistant).

## Project layout

```
android/
  settings.gradle.kts, build.gradle.kts, gradle.properties
  gradle/wrapper/gradle-wrapper.properties   (Gradle 8.10.2)
  core/   pure Kotlin/JVM: protobuf codec, crypto_box, LZ4/LZF, QR/URL parsing,
          keypad math, Session state machine; JUnit tests
  app/    Android app (Compose Material3): NSD discovery, OkHttp WebSocket,
          JSON persistence, screens
```

## Building

You need JDK 17 or newer and the Android SDK (platform 35). The Gradle wrapper (8.10.2) is
checked in, so no local Gradle install is needed:

```
cd android
./gradlew :core:test          # protocol / crypto / codec tests (no Android needed)
./gradlew :app:assembleDebug  # APK in app/build/outputs/apk/debug/
```

You can also open `android/` in Android Studio (Ladybug or newer).

## Using it

1. Start the Stream Deck app on a computer on the same network.
2. Open OpenDeck. Computers it finds appear automatically. You can also tap **Add host** and
   enter `192.168.x.y[:port]`, or paste the pairing QR link.
3. Tap the computer, then tap **Pair**. Accept the request on the computer after checking that
   it shows the same 6-character code as the phone.
4. Choose a virtual device. The first one ("OpenDeck") is created automatically. The keypad
   opens full-screen and keeps the screen on.

On a phone used only as a keypad, you can set OpenDeck as the home app. To have it come back on its own after
an update (from Obtainium, for example), allow it **Display over other apps** in Android's app settings, or run
`adb shell appops set dev.opendeck.mobile SYSTEM_ALERT_WINDOW allow`. Android 10 and newer block an app in the
background from opening a screen unless it has that permission. OpenDeck uses it for nothing else. On Huawei
phones (EMUI) also set **Battery > App launch > OpenDeck** to manual with all three switches on. Otherwise EMUI
won't start the app for the "updated" broadcast and it stays closed.

Long-press a saved computer to open its Wake-on-LAN settings. When the computer doesn't answer,
OpenDeck can send it a magic packet. The MAC address is learned on connect, or you can type it.

## Wake from away with Home Assistant

A Wake-on-LAN packet is a broadcast on the computer's own network. It doesn't cross a VPN and
doesn't reach home from another Wi-Fi, so the phone can only wake the computer while it's on the
same Wi-Fi. If [Home Assistant](https://www.home-assistant.io) runs on that network, it can send
the packet for the phone. OpenDeck calls a webhook on it with the computer's MAC address, and a
small automation sends the packet. The webhook needs no account or access token.

**1. Set up Home Assistant once.** Open the **Terminal & SSH** add-on and run:

```
curl -fsSL https://raw.githubusercontent.com/OpenDeckMobile/opendeck-mobile/main/homeassistant/setup.sh | sh
```

[`homeassistant/setup.sh`](homeassistant/setup.sh) backs up `configuration.yaml` and appends
`wake_on_lan:` (unless the file already has it) plus an automation named
**OpenDeck Wake-on-LAN** with the webhook `opendeck_wake`. Then it checks the configuration and
restarts Home Assistant. If the check fails, it restores the backup. Running it twice changes
nothing.

On an install without that add-on (Container, Core), download the script, run
`sh setup.sh /path/to/config` and restart Home Assistant. You can also paste the block from the
script into `configuration.yaml` by hand.

**2. Let the phone find it.** Connect to a computer once while the phone is on the home Wi-Fi.
OpenDeck finds Home Assistant through mDNS and fills in the webhook,
`http://<home-assistant-ip>:8123/api/webhook/opendeck_wake`. It's in the Wake-on-LAN settings,
where you can also type it or clear it to turn it off. The **Home Assistant setup** button there
opens this section.

**3. Wake from away.** With the VPN on, waking works as at home. The phone calls the webhook
through the VPN and Home Assistant sends the packet on the LAN. When the phone is also on Wi-Fi,
it sends its own packet as well.

Things to know:

- The VPN must route the phone to Home Assistant's LAN address. A Tailscale subnet router or a
  WireGuard tunnel into the home network both work.
- The webhook accepts only calls from local addresses (`local_only: true`), so it can't be
  reached through Home Assistant Cloud or an internet-facing URL. A VPN that masquerades the
  phone as a LAN address passes; Tailscale subnet routers do by default. If yours shows the phone
  with its VPN address and the automation never runs, check its traces in Home Assistant.
- Anyone on your network who knows the webhook can make Home Assistant send a magic packet. They
  could already send one themselves, so this adds no new access. The automation ignores bodies
  without a well-formed MAC address.
- Home Assistant answers every webhook call with HTTP 200, even when the automation is missing.
  If waking from away does nothing, open **Settings > Automations > OpenDeck Wake-on-LAN** and
  look at its traces.

## Faders

Some plugins draw one fader across two neighbouring keys, a + key and a − key. The virtual-device
protocol only carries key presses, so those keys can only step the value. If the computer runs a
fader helper on TCP port 28199, OpenDeck asks it which key pairs on the shown page are faders.
On those keys the knob follows the finger: where you touch the fader is the value. A tap or a
hold still steps. Without the helper nothing changes.

The wire format is in `core/.../Sliders.kt`. The helper is
[DeckSliders](https://github.com/OpenDeckMobile/DeckSliders), a small Windows program. It reads
the page's Stream Deck profile, decides which pairs are faders, and applies the drag to Volume
Controller NEO app volumes and to
[streamdeck-brightness](https://github.com/OpenDeckMobile/streamdeck-brightness). The port is
unauthenticated, so only allow it from your local network.
