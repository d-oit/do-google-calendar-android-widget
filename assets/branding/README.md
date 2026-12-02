# d.o.it Agenda visual assets

Custom visual identity for the Android app and home-screen widget suite.

## Design
- Indigo-to-violet field, clean white calendar glyph.
- Coral and cyan schedule blocks distinguish events without looking like Google's Calendar brand.
- Horizontal lockup tagline: “Your day. At a glance.”

## Artwork package
See the downloadable `calendar-brand-assets.zip` generated alongside this repository update for the full set: 1024px master icon, horizontal and square logos, 1200×630 promo graphic, adaptive-icon SVG source artwork, monochrome source, and density-sized legacy launcher PNGs.

## Android integration
The repository already references adaptive launcher resources at `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`. Use the foreground/background artwork as the source for Android vector drawables and the monochrome artwork for themed icons. Use density PNGs as legacy fallbacks.
