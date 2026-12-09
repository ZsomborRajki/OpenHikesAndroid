# OpenHikes for Android

OpenHikes is a native, local-first hiking map and trail app for Android built
with Kotlin, Jetpack Compose, Material 3 Expressive, Jetpack Navigation 3, and
MapLibre Compose. It requires no account, includes no telemetry, and keeps your
hike library private on your device.

## What’s included

- **Offline-ready maps & terrain:** Free OpenHikes vector, terrain, and dark map
  styles (with on-device shaded relief and contours), optional marked
  hiking-route overlays, and per-country/region offline downloads with optional
  Extra Detail and Copernicus elevation data.
- **GPS recording & trail following:** Foreground-service recording with
  auto-pause, barometric elevation filtering, live trail matching, trail
  following with pace-calibrated ETA and hike reminders, Android 16+ Live
  Updates (standard ongoing notifications on Android 15), a home screen Trail
  widget, and a Quick Settings tile.
- **Personal hike library & GPX:** Local hike library with GPX 1.1 import and
  export, interactive elevation profiles, surface and difficulty analysis,
  route coloring, sorting, and library totals.
- **Trail planning & route editing:** Draw trails along OpenStreetMap paths,
  trim or reshape recorded routes, and review trail-matched sections.
- **Places, photos, weather & community trails:** Save places and photos along a
  trail (with ZIP archive export and shareable walk photo cards), view
  map-linked Open-Meteo forecasts, and search personal hikes, places, and
  curated OpenStreetMap trails.
- **Adaptive layout:** Map-first shell with a persistent bottom sheet on phones
  and a docked side panel on landscape windows, foldables, and tablets.

## Prerequisites

- **JDK 21+** (configured in `build-logic/` and CI).
- **Android SDK Platform 37** (`compileSdk` / `targetSdk` 37, `minSdk` 35),
  configured via `ANDROID_HOME` or `sdk.dir` in a gitignored `local.properties`
  file.
- **Android 15 (API 35) or newer** physical device or emulator to install and
  run the app.
- **Gradle Wrapper (`./gradlew`):** Bundled with the repository (Gradle `9.9.2`,
  AGP `9.5.2`, Kotlin `2.4.21` — see
  [`gradle/libs.versions.toml`](gradle/libs.versions.toml)); no separate Gradle
  installation is needed.

## Build and install

No API keys or secrets setup is required. A clean checkout compiles, installs,
and renders the free OpenHikes map styles (plus OpenFreeMap and OpenStreetMap)
out of the box.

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

Optional local debug map styles (Stadia Maps, Thunderforest) can read
`STADIA_API_KEY` or `THUNDERFOREST_API_KEY` from gitignored `secrets.properties`
or `local.properties`; release builds never embed local developer keys.

## Repository layout

| Path | Role |
|---|---|
| `app/` | Application composition root (`MainActivity`, adaptive map shell, home screen widget, Quick Settings tile). |
| `core/` | Shared pure-JVM domain/codecs (`:core:model`, `:core:common`), storage/network/data, location, MapLibre seam, design system, UI components, and test fakes. |
| `feature/` | Independent vertical feature slices (maps, hikes, recording, walks, trail maker, route editing, offline maps, places, photos, community, weather, settings). |
| `build-logic/` | Composite-build Gradle convention plugins. |
| `gradle/libs.versions.toml` | Single dependency and plugin version catalog. |
| `docs/` | Architecture, testing/roadmap, privacy policy, and terms documentation. |

See [`docs/architecture.md`](docs/architecture.md#module-layout) for the full
module layout and subsystem details.

## Documentation

- [CONTRIBUTING.md](CONTRIBUTING.md) — short path to your first contribution.
- [AGENTS.md](AGENTS.md) — engineering rules, module contracts, verification
  commands, and settled decisions.
- [docs/architecture.md](docs/architecture.md) — module layout, storage and
  backup rules, map/recording mechanics, and Material 3 Expressive mapping.
- [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md) — multi-tier
  testing pyramid, static analysis standards, and vertical-slice roadmap.
- [docs/privacy-policy.md](docs/privacy-policy.md) ·
  [docs/terms.md](docs/terms.md) — privacy policy and terms.

## Feedback & license

Visiting from **Settings → About → Project on GitHub**? Report bugs or share
feedback in
[GitHub Issues](https://github.com/ZsomborRajki/OpenHikesAndroid/issues), and
please include the version shown under **Settings → About → Version** along with
your Android version.

Licensed under the [MIT License](LICENSE).
