# BLEScope — cyberpunk texture pack: prompts for image generation

All assets are generated externally (GPT/image model) and then copied into the app.
Style: **cyberpunk netrunner HUD** — deep black-blue base, thin neon-cyan lines,
magenta accents, glitch/scanline texture, high contrast, no readable text,
no logos, no watermarks, no UI mockups. Keep the centre calm: real UI is drawn on top.

Palette (use in every prompt):
- base `#05080B`, panel `#0B1218`
- cyan `#00E5FF`, magenta `#FF2A6D`, soft mint `#7CFFCB`
- accent glow only, no rainbow gradients

Delivery: PNG, sRGB, no compression artifacts; transparent background where noted.
Minimum size is specified; 2x is welcome for xxhdpi.

## 1. `bg_main.png` — 1080×2400 (opaque)
Prompt: «Dark cyberpunk netrunner UI background, almost black blue base (#05080B),
faint perspective grid fading into the distance, thin neon cyan circuit traces along
the edges, subtle magenta glow in the top-right corner, light film grain, vignette,
no text, no icons, no people, high detail, 4k vertical wallpaper».
Usage: window background of the whole app (MainActivity).

## 2. `bg_panel.png` — 1200×800 (opaque, 9-patch friendly)
Prompt: «Dark sci-fi HUD panel texture, brushed carbon black with faint diagonal
micro-scratches, neon cyan 1px border with cut corners, tiny magenta corner brackets,
very subtle grid, flat lighting, seamless edges, no text».
Usage: cards, dialogs, list item backgrounds (can be tiled).

## 3. `header_banner.png` — 1600×400 (opaque)
Prompt: «Wide cyberpunk HUD header, left 40% almost black for a title, right side
abstract circuit-board traces and glitch stripes in cyan and magenta, thin scanlines,
dark, no text, no logos, cinematic».
Usage: top app bar background (optional, if you want a banner under the toolbar).

## 4. `radar_rings.png` — 1024×1024 (transparent)
Prompt: «Top-down radar HUD overlay, transparent background, concentric thin cyan
circles, tick marks every 30 degrees, faint crosshair, small magenta blips at random
positions, glow, no text, game UI asset».
Usage: RadarView background layer.

## 5. `scanlines.png` — 1080×2400 (transparent)
Prompt: «CRT scanline overlay, transparent PNG, 2px dark lines every 4px, 10%
opacity, slight noise, no colour, no text».
Usage: optional overlay on top of the whole screen.

## 6. Device icons — 6 files, 512×512 each (transparent)
Common prompt suffix: «flat neon line icon, cyan (#00E5FF) 6px stroke, subtle glow,
transparent background, centred, no text, minimal cyberpunk HUD style».
- `ic_headphones.png` — over-ear headphones silhouette
- `ic_watch.png` — smartwatch with strap
- `ic_tracker.png` — location tag / key-finder
- `ic_speaker.png` — portable Bluetooth speaker
- `ic_hid.png` — keyboard/mouse combo
- `ic_device.png` — generic Bluetooth rune
Usage: device list and map markers (currently vector icons in res/drawable).

## 6a. Additional device icons (v2.6) — 512×512 each (transparent)

Common suffix: «flat neon line icon, cyan (#00E5FF) 6px stroke with a thin magenta
accent, subtle outer glow, transparent background, centred, no text, no watermark,
minimal cyberpunk HUD style, 1:1». Generate 3 variants and pick the cleanest silhouette.

Prompts for Astra / image generator:
- `tex_ic_speaker.png` — «portable Bluetooth speaker, rounded rectangular body, visible driver circles, side handle, neon outline».
- `tex_ic_headphones.png` — «over-ear headphones, headband arc and two ear cups, simple side or front view, neon outline».
- `tex_ic_hid.png` — «compact keyboard and mouse side by side, simplified key grid, neon outline».
- `tex_ic_computer.png` — «desktop monitor with stand plus a small laptop silhouette, neon outline».
- `tex_ic_phone.png` — «smartphone outline, rounded corners, tiny screen notch, neon outline».
- `tex_ic_apple.png` — «minimalist stylised apple silhouette with a leaf, single solid glyph, clean edge, no lettering».
- `tex_ic_windows.png` — «minimalist four-pane window glyph, perspective-skewed panes, single solid glyph, no lettering».

Usage: map them in `ScanAdapter.iconFor()` when `Prefs.theme == 3`; keep the vector
fallbacks in `res/drawable/` (`ic_speaker`, `ic_hid`, `ic_computer`, `ic_phone`,
`ic_apple`, `ic_windows`) so the app builds without textures.

## 7. `splash.png` — 1080×1920 (opaque)
Prompt: «Cyberpunk splash screen, black background, centred abstract Bluetooth rune
made of glowing cyan and magenta circuit traces, converging grid, glitch fragments,
no text, no logos».
Usage: launch screen (Android 12 splash API / drawable).

## 8. `empty_state.png` — 800×600 (transparent)
Prompt: «Empty state illustration, cyberpunk HUD, a dim radar sweep with no blips,
broken neon frame, subtle glitch, transparent background, no text».
Usage: empty device list / no results.

## 9. `badge_hex.png` — 512×512 (transparent)
Prompt: «Hexagonal HUD badge, neon cyan outline, dark translucent fill, magenta
inner glow, transparent background, no text».
Usage: profile avatars / favourite marks.

## 10. `noise_overlay.png` — 1080×2400 (transparent, alpha 6–10%)
Prompt: «Subtle analog film noise, transparent PNG, monochrome, no patterns,
no text, tileable».
Usage: final overlay for the "netrunner" feel.

## Negative prompt (for every asset)
«text, letters, watermark, signature, logo, photorealistic people, faces, blurry,
low contrast, RGB rainbow, oversaturated, cartoon, flat white background».

## How to integrate after generation
1. Put PNGs into `app/src/main/res/drawable-nodpi/` (keep the names above).
2. Set `cyber_bg.xml` to reference `@drawable-nodpi/bg_main` instead of the vector grid.
3. For list panels use `bg_panel` as background of item layouts (or a 9-patch).
4. RadarView: draw `radar_rings` first (scaled to the view), then blips.
5. Keep the vector fallbacks in `res/drawable/` so the app still builds without textures.

Recommended generation settings: 4:5 or 9:16 for backgrounds, 1:1 for icons,
CFG 5–7, high steps; generate 3 variants, pick the one with the calmest centre.
