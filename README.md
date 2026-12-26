# OpenHikes for Android

OpenHikes is a native, local-first hiking map and trail app for Android built
with Kotlin, Jetpack Compose, Material 3 Expressive, Jetpack Navigation 3, and
MapLibre Compose. It requires no account, includes no telemetry, and keeps your
hike library on your device by default.

Testing a beta? [Get help or send feedback](CONTRIBUTING.md#beta-feedback-and-bug-reports).

## What’s included

- **Offline-ready maps & terrain:** Free OpenHikes vector, terrain, and dark map
  styles (with on-device shaded relief and contours), optional marked
  hiking-route overlays, and per-country/region offline downloads with optional
  Extra Detail and Copernicus elevation data.
- **GPS recording & trail following:** Foreground-service recording with
  auto-pause, barometric elevation filtering, live trail matching, trail
  following with pace-calibrated ETA and hike reminders, Android 16+ Live
  Updates (standard ongoing notifications on Android 15), home screen Trail
  and Trail Stats widgets, and a Quick Settings tile. Optional Background Trail
  Tracking starts following the trail you last opened once you set off along
  it, even with the app closed.
- **Launcher shortcuts & Assistant links:** Long-press the app icon to record
  a hike, make a trail, or reopen one of your two most recently opened hikes.
  Asking the Assistant to start, pause, resume, or stop a hike opens the
  recording screen, which asks before it starts or stops anything.
- **Personal hike library & GPX:** Local hike library with GPX 1.1 import and
  export, interactive elevation profiles, surface and difficulty analysis,
  route coloring, sorting, library totals, and a History of every hike and
  walk you made, month by month.
- **Sharing & library backup:** Share a hike’s GPX file, or its archive with
  photos, through the Android share sheet or Save to Files, or share it as an
  `openhikes.app` link anyone can open in a browser, until you stop it. Open a
  hike someone shared as such a link. Back Up Library and Restore
  Library in Settings move every hike with its walks, places, and photos as
  one file you keep, with no account or server.
- **Google Drive sync (optional).** In Settings → Backup, tap *Connect Google
  Drive* and choose your Google account. OpenHikes syncs your saved hikes and
  walks each time you open the app. Deletions sync too. Photos stay on the
  phone. Building your own copy? See [Drive setup](docs/releasing.md#google-drive-sync).
- **Health Connect (optional):** Save the hikes you record as hiking sessions
  with their route, distance, climb, and pauses. It’s off until you turn it
  on, and OpenHikes only writes to Health Connect, never reads from it.
- **Trail planning & route editing** — Tap the pencil in New Trail and draw with
  one finger. Lift to follow OpenStreetMap paths and add named stops along the
  way. Move the map with two fingers. You can also trim or reshape recorded
  routes and review trail-matched sections.
- **Places, photos, weather & community trails:** Save places and photos along a
  trail (with ZIP archive export and shareable walk photo cards), view
  map-linked Open-Meteo forecasts, and search personal hikes, places, and
  curated OpenStreetMap trails. The first time you open a hike that has no
  photos, OpenHikes adds openly licensed Wikimedia Commons photos taken along
  its line, with their authors and licenses (on by default; turn it off in
  Settings). Forecasts in the United States and its territories come with the
  National Weather Service’s official watches, warnings, and advisories.
- **Wear OS companion:** See the hike your phone is recording on a paired
  watch, in the watch app, a tile, a watch face complication, and an ongoing
  activity, and pause, resume, or stop it from your wrist. Send a hike’s trail
  to the watch and follow it there on its map, even without the phone, with the
  watch’s own location and, with **Junction Warnings** on in the phone’s
  settings, a tap before each junction. Or record a hike on the watch alone, with or without the
  phone: it reaches your phone’s library once the phone is back in reach.
- **Adaptive layout:** Map-first shell with a persistent bottom sheet on phones
  and a docked side panel on landscape windows, foldables, and tablets.
- **Eighteen translations:** Besides English, the app speaks German, French,
  Spanish, Italian, Russian, Polish, Ukrainian, Romanian, Dutch, Croatian,
  Turkish, Greek, Hungarian, Czech, Swedish, Japanese, and Brazilian and
  European Portuguese, with distances, times, and weather formatted for the
  language, and the privacy policy, terms, and support page open in it. Choose
  one for OpenHikes alone in Android’s app language settings.

## Prerequisites

- **JDK 21+** (configured in `build-logic/` and CI).
- **Android SDK Platform 37** (`compileSdk` / `targetSdk` 37, `minSdk` 35),
  configured via `ANDROID_HOME` or `sdk.dir` in a gitignored `local.properties`
  file.
- **Android 15 (API 35) or newer** physical device or emulator to install and
  run the app.
- **Gradle Wrapper (`./gradlew`):** Bundled with the repository; no separate
  Gradle installation is needed. The AGP, Kotlin, and library versions are in
  [`gradle/libs.versions.toml`](gradle/libs.versions.toml).

## Build and install

No API keys or secrets setup is required. A clean checkout compiles, installs,
and renders every map the app offers (the OpenHikes styles, OpenFreeMap and
OpenStreetMap) out of the box. The app is free, with nothing to buy.

```sh
git clone https://github.com/ZsomborRajki/OpenHikesAndroid.git
cd OpenHikesAndroid

# Build the debug APK (app/build/outputs/apk/debug/app-debug.apk)
./gradlew :app:assembleDebug

# Build and install on a connected Android 15+ device or running emulator
./gradlew :app:installDebug
```

Debug builds use the `app.openhikes.debug` application ID so they install side
by side with release builds (`app.openhikes`). You can also open the repository
in Android Studio and run the `app` configuration directly.

## Wear OS companion (optional)

The phone app works on its own; skip this unless you have a watch. You need:

- A **Wear OS 5.1 (API 35) or newer** watch or emulator, paired with your
  Android 15+ phone or phone emulator through the watch’s companion app (for
  emulators, Android Studio’s **Device Manager → Pair Wearable** with a Google
  Play phone image).
- **Google Play services** on both: the phone and watch talk over its Wearable
  Data Layer. Without it the watch finds no phone, and the phone app is
  unaffected.
- **Both apps built on the same machine.** The Data Layer only connects apps
  with the same application ID and signing key. Both debug builds use
  `app.openhikes.debug` and your machine’s default debug keystore, so uninstall
  a copy built elsewhere before installing yours.

Install each app on its own device (`adb devices` lists the serials; a
physical watch joins it through the watch’s wireless debugging setting):

```sh
ANDROID_SERIAL=<phone-serial> ./gradlew :app:installDebug
ANDROID_SERIAL=<watch-serial> ./gradlew :wear:installDebug
```

To check the link:

1. Open OpenHikes on the watch. With nothing recording it soon shows
   **No hike on your phone**.
2. Start recording on the phone. The watch shows **On your phone** first;
   tap it for the time and distance so far.
3. Tap the pause button on the watch and confirm the recording is paused on
   the phone, then tap resume and confirm it’s recording again.
4. Open a saved hike on the phone and tap **Send to Watch**. The phone says
   it was sent once the watch confirms; the trail appears under **Trails from
   your phone** on the watch, where **Follow** shows what’s left. With
   **Junction Warnings** on in the phone’s Settings → Hiking, it also taps
   your wrist before each junction.
5. With nothing recording on the phone, tap **Record a hike** on the watch,
   then **Start hike**, walk a little, and stop it. The watch says the hike
   is kept, then sent once the phone has stored it; it appears in the
   phone’s library as **Watch Hike** with its date.

The watch can’t start the phone’s hike, and it won’t start its own while the
phone records. See
[`docs/architecture.md`](docs/architecture.md#wear-os-companion-wear) for how
the link works.

## Repository layout

| Path | Role |
|---|---|
| `app/` | Application composition root (`MainActivity`, adaptive map shell, home screen widgets, Quick Settings tile). |
| `wear/` | Wear OS companion composition root (watch app, tile, watch face complication, ongoing activity). |
| `core/` | Shared pure-JVM domain/codecs (`:core:model`, `:core:common`), storage/network/data, location, MapLibre seam, Wearable Data Layer link (`:core:wearable`), design system, UI components, and test fakes. |
| `feature/` | Independent vertical feature slices (maps, hikes, recording, walks, trail maker, route editing, offline maps, places, photos, community, weather, settings). |
| `releasetest/` | Journeys that launch the minified release build on a managed emulator. |
| `baselineprofile/` | Records the Baseline Profile the release build ships, on request, and measures what it gains. |
| `build-logic/` | Composite-build Gradle convention plugins. |
| `gradle/libs.versions.toml` | Single dependency and plugin version catalog. |
| `docs/` | Architecture, testing, releasing to Google Play, what the Play Console is told, and the Android record of the privacy policy and terms. |

See [`docs/architecture.md`](docs/architecture.md#module-layout) for the full
module layout and subsystem details.

## Documentation

- [CONTRIBUTING.md](CONTRIBUTING.md) — short path to your first contribution.
- [AGENTS.md](AGENTS.md) — engineering rules, module contracts, verification
  commands, and settled decisions.
- [docs/architecture.md](docs/architecture.md) — module layout, storage and
  backup rules, map/recording mechanics, and Material 3 Expressive mapping.
- [docs/testing.md](docs/testing.md) — multi-tier
  testing pyramid and static analysis standards.
- [docs/releasing.md](docs/releasing.md) — how a tagged release is signed and
  uploaded to Google Play's internal testing, and the one-time setup it needs.
- [docs/google-play.md](docs/google-play.md) — what the Play Console is told: the
  store listing, the declarations, and the release checklist.
- [Privacy policy](https://openhikes.app/privacy/) ·
  [terms](https://openhikes.app/terms/) ·
  [support](https://openhikes.app/support/) — the pages the app gives hikers,
  on openhikes.app in each of the app’s languages and shared with the iOS app.
  [docs/privacy-policy.md](docs/privacy-policy.md) and
  [docs/terms.md](docs/terms.md) are the Android record the first two are
  updated from.

## License

Licensed under the [MIT License](LICENSE).
