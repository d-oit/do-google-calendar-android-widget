# d.o.it Agenda visual identity

Custom visual assets for the native Android app and home-screen widget suite.

## Visual direction

- Indigo-to-violet gradient as the primary brand field.
- White calendar mark with navy, blue, coral and cyan agenda details.
- Clear, friendly geometry that remains legible at launcher-icon sizes.
- Brand line: **Your day. At a glance.**

## Assets

- `logo-square.svg`: square icon artwork with gradient background.
- `logo-horizontal.svg`: horizontal logo and tagline.
- `promo-1200x630.svg`: social / repository preview artwork.
- `ic_launcher_foreground.svg`, `ic_launcher_background.svg`, `ic_launcher_monochrome.svg`: editable source components.
- Android vector drawables are in `app/src/main/res/drawable/`.
- Legacy API 24–25 launcher fallbacks are in `app/src/main/res/mipmap-anydpi/`.
- API 26+ adaptive launcher icons continue to use `mipmap-anydpi-v26/`.

The Android launcher icon is vector-based, so it scales cleanly across densities without shipping duplicate raster assets. The monochrome drawable is provided for themed launcher icons on supported Android versions.
