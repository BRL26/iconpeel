# Icon Peel

A tiny Android app that extracts a **monochrome subject** from every installed
app's launcher icon, so it can later be injected as a themed/monochrome icon.

Current stage: **full systemwide injection** through an embedded libxposed
module (Vector), with auto-refresh on app changes and boot, a **Force apply**
button, icon effects (Solid / Translucent / Clear), color modes (Auto /
Material / Custom) and per-app effect exceptions.

## What it does

1. Lists every launcher activity (`MAIN`/`LAUNCHER`) and loads its icon.
2. **Monochrome layer first.** If the adaptive icon declares `<monochrome>`,
   that layer is rendered and stripped down to its alpha shape — the subject.
   (If the mono layer has an opaque background, the contrast cut is used on it.)
3. **Foreground layer.** No monochrome? The adaptive foreground layer is
   rendered alone. If it is already the subject on transparency (not a
   full-bleed plate/badge), its alpha is the subject.
4. **Contrast cut.** Otherwise the icon is cut with `IconCutter`: background
   colours are learned from the icon boundary (k-means in OKLab), every pixel
   is scored by distance to that background, background is flooded in from the
   outside through ambiguous pixels, enclosed background pockets become holes,
   and tiny specks are removed. A confidence score (coverage, colour
   separation, boundary purity) decides between `CUT`, `CUT?` and `NONE`.
5. Each result is a trimmed subject mask, normalised into a canonical 144×144
   px mask that maps to the full 108 dp adaptive-icon layer (1 dp = 4/3 px).

## Margin control

Default margin = **YouTube Music's launcher icon** (measured from a phone
screenshot: 119 px logo inside a 165 px tile → the subject fills 72.1 % of the
visible 72 dp viewport, i.e. **13.9 % ≈ 14 % margin per side**).

- Toggle **Margin control** on to scale every app's extracted **subject** (not
  the subject + background) so it fits inside that margin. This fixes icons
  whose artwork touches the sides.
- The slider adjusts the margin from 0 % to 30 % per side (default 14 %).
- Off: a 4 % per side safe margin (inside the 66 dp safe zone, 92 % usable).

### Icon shape (launcher cut-out)

Launchers mask icons with different cut-outs; pick yours under **Icon shape**
(default **Circle**, or **Square**). The margin is measured against the
chosen cut-out:

- **Circle** (72 dp circle inscribed in the viewport): every subject pixel
  stays inside the circle inset by the margin — the farthest pixel from the
  centre is scaled to `(1 − 2·margin) / 2 × 72 dp`. A circular logo therefore
  fills 72 % of the tile diameter at 14 % (matching YouTube Music), while a
  square logo fills 72 % / √2 ≈ 51 % so its corners never cross the margin.
- **Square** (72 dp square): the subject's bounding box fits the inset square,
  i.e. `(1 − 2·margin) × 72 dp` (69 px of 144 px at 14 %).

## UI

- Header: Force apply + Export, app count + per-method counts, thin progress
  bar, Margin control switch + slider, Icon shape chips (Circle / Square),
  Effect chips (Solid / Translucent / Clear), Color chips (Auto / Material /
  Custom) with hue + lightness sliders when Custom, filter chips
  (All / Mono / FG / Cut / None).
- List: original icon → extracted subject preview (themed tile cut to the
  chosen shape, visible 72 dp viewport).
- Tap an app: detail dialog with original, source layer/subject mask, themed
  preview, **Override** chips (Default / Solid / Translucent / Clear for a
  per-app effect exception), and method/confidence/fill numbers.
- **Force apply** republishes the masks and bumps the generation so every
  hooked process and the launcher drop their caches.
- **Export** writes every 144×144 PNG mask + `report.txt` to
  `/sdcard/Android/data/dev.brl.iconpeel/files/export/` using the current
  margin setting.

## Files

```
app/AndroidManifest.xml
app/res/...                       theme, launcher icon (with monochrome layer)
app/src/dev/brl/iconpeel/
  MainActivity.java               UI: header, list, detail dialog, export
  IconAdapter.java                list rows + filters
  ThemedIconView.java             circular launcher-style mask preview
  IconRepository.java             app list + single-thread worker
  IconExtractor.java              loading layers + decision pipeline
  IconCutter.java                 OKLab contrast / smart cut
  MaskUtils.java                  render, trim, compose, 108 dp geometry
  IconStyle.java                  effects (Solid / Translucent / Clear) + color modes
  MaskStore.java                  publishing masks/index/meta, sync, Force apply
  MasksProvider.java              content://dev.brl.iconpeel.masks read API
  MaskJobService.java             full sync job (boot / app update)
  BootReceiver.java               BOOT_COMPLETED / MY_PACKAGE_REPLACED
  PackageReceiver.java            app add / replace / remove refresh
  xposed/
    IconPeelModule.java           libxposed hooks (app, launcher, system_server)
    MaskClient.java               per-process index/mask cache + observer
    ThemedIconFactory.java        themed AdaptiveIconDrawable builder
    ThemedAdaptiveIconDrawable.java
    MaskDrawable.java             tinted subject mask drawable
    LauncherRefresh.java          LauncherApps callback refresh
app/assets/xposed_init            libxposed entry point
app/META-INF/xposed/               module.prop, java_init.list, scope.list
libs/libxposed-api-102.jar        libxposed API 102
build.sh                          aapt2 + javac + d8 + apksigner (no Gradle)
```

## Systemwide injection

- Embedded libxposed module `dev.brl.iconpeel.xposed.IconPeelModule` (enable in
  Vector and set its scope).
- App processes: `ApplicationPackageManager.loadUnbadgedItemIcon` and
  `LauncherActivityInfo.getIcon(int)`.
- Launcher: `IconProvider.getIcon(...)` (including the protected 4-arg method
  that builds live Clock/Calendar drawables), `getAppDefinedIcon`,
  `getStateForApp` (appends `;iconpeel=<version>` to the persisted state so
  the icon cache goes stale), `TaskIconCache.getIcon`, and a `LauncherApps`
  callback captured for live refresh. `BaseIconFactory.createBadgedIconBitmap`
  is wrapped so our alpha (Translucent / Clear) survives the full-bleed
  renderer instead of being flattened to opaque black.
- system_server: `AppsFilterBase.shouldFilterApplication` lets every process
  reach Icon Peel's mask provider.
- Masks are served by `content://dev.brl.iconpeel.masks` (`index`, `version`,
  `<pkg>`) and pushed to hooked processes via `ContentResolver.notifyChange`.

## Build & install

```bash
./build.sh
adb -s 100.114.179.56:5555 install -r IconPeel.apk   # Tailscale phone
adb -s 100.114.179.56:5555 shell am start -n dev.brl.iconpeel/.MainActivity
```

Uses Android SDK build-tools 37.0.0 and platform android-37; minSdk 33,
targetSdk 37. No Gradle, no AndroidX.

## Limits

- Full-bleed photo/game icons with no distinct subject are flagged `RAW`
  (no subject found); low-contrast cuts show as `CUT?`.
- Only the current user's launcher activities are listed.
- Translucency is composited by Nothing Launcher; the app drawer's dark sheet
  still darkens the glass (as intended).

## Icon effects, colors, exceptions (12/27/26)

- **Effect** (header chips): `Solid` (dark #1B1C22 tile), `Translucent` (Nothing OS `container_frosted_backdrop` frosted glass, 0x66000000 dark / 0x66FFFFFF light fallback; launcher composites the alpha over the live wallpaper), `Clear` (transparent background, subject only).
- **Color**: `Auto` (Nothing neutral ink, light in dark mode / dark in light mode; on Clear uses each icon's extracted accent), `Material` (Material You system_accent1 / system_neutral1 palette, night-aware), `Custom` (hue + lightness sliders).
- **Per-app exceptions** in the app detail dialog: Override chips Default / Solid / Translucent / Clear (stored as `fx_<pkg>` in prefs; Default removes the override).
- **Why translucency needed a launcher hook**: Nothing's icon pipeline renders adaptive icons full-bleed (`BaseIconFactory.createBadgedIconBitmap` fills the bitmap black and clears alpha), which flattened alpha. The module now re-renders `ThemedAdaptiveIconDrawable` onto a transparent bitmap after that call (like the icon pack path), preserving alpha. Verified in launcher DB: glass pixels RGBA (0,0,0,102), Clear background (0,0,0,0) with opaque glyph.
- **Clock fix**: hooked protected `IconProvider.getIcon(PackageItemInfo, ApplicationInfo, int, Supplier)` so live `ClockDrawableWrapper` icons are replaced too. Clock now renders our themed icon.
- Provider index entries now carry the resolved style: `pkg=<crc>@<force>|<effect>|<fgHex>|<bgTopHex>|<bgBottomHex>`.
- Icon pack glyph source was tried and removed (user request).
