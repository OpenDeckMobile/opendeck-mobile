---
name: duotone-icons
description: Make key icons in the deck's Duotone style (blue, purple, orange or red). Use whenever a Stream Deck key, plugin page or preview needs an icon or logo in that style, or when an existing one looks hand-made. Takes the real icon (website, app store, local file) and runs it through the app's own recolouring code.
---

# Duotone icons

Never draw a logo or symbol by hand as SVG paths: it comes out as a bad copy. Take the real icon, then let
`DuotoneIcon` (the code the app recolours keys with) turn it into two tones.

Needs Python with Pillow, and JDK 17 or newer. Run everything from the repository root.

## 1. Get the real icon

A brand or an app:

```
python .claude/skills/duotone-icons/fetch_icon.py app:Reddit reddit.png
python .claude/skills/duotone-icons/fetch_icon.py https://www.youtube.com youtube.png
python .claude/skills/duotone-icons/fetch_icon.py path/to/icon.ico out.png
```

`app:NAME` takes the store artwork (512 px) and prints whose app it found: check that it is the right one. A website
often has only a 16 to 64 px favicon; the script says when the source is too small. SVG icons are skipped.

A plain symbol (back, close, volume): use the Duotone Essentials icon pack if it is installed, under
`%APPDATA%\Elgato\StreamDeck\IconPacks\com.calebleigh.duotoneessentials<colour>.sdIconPack\icons`. Its red edition has
brand icons the other colours lack. Pack icons go through step 2 as well: they only swap palettes there.

## 2. Recolour it

```
cd android
./gradlew -q :core:duotone --args="IN.png OUT.png blue 64 tile"
```

- Use absolute paths, or paths relative to `android/core`. No spaces: `--args` splits on them.
- Palette: `blue`, `purple`, `orange` or `red`.
- Number: how much of the key the glyph's longer side fills, in percent. 64 for a key with only an icon, about 50 when
  a label goes under it.
- `tile` puts the palette's own background behind the glyph. Use it for a finished key image, so the app recognises
  the palette and recolours it with the rest of the deck. Leave it out for an icon that gets drawn onto something else.

## 3. Look at it

Open the result at key size next to the original. Try another source (`app:` instead of the site, or the other way
round) when:

- **bits float in the corners**: the artwork has a drawn rim;
- **the edge is jagged**: the source had a transparent background, one on a flat colour comes out smoother;
- **the glyph is all one tone** but the logo needs two, or the other way round: a logo on a coloured tile usually keeps
  two tones, one on white or transparent keeps one.

If no source works, fix `DuotoneIcon.kt` and add a case to `DuotoneIconTest`. Don't retouch the picture.
