# AGENTS.md

Architectural harness, toolchain, conventions, testing gates, and settled
decisions for the Android port of **OpenHikes**. Read this file before creating
modules, writing code, or changing build configuration.

The sibling iOS repository (`/Users/zsomborrajki/Documents/OpenHikes`) is the
**product and domain reference** — not a code or UI template. We port OpenHikes’s
hiking domain, local-first privacy posture, data formats, and user-facing use
cases as a genuinely native Android app.

Supporting reference docs:
- [docs/architecture.md](docs/architecture.md) — full module tree, storage and
  backup layout, shared iOS archive formats, MapLibre/network rules, Live
  Updates details, and Material 3 Expressive component mapping.
- [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md) — 3-tier test
  pyramid, porting `OpenHikesUITests` fixtures/tags, static analysis wiring, and
  the closed Phase 0–24 bootstrap roadmap.

> **Repository status:** The bootstrap roadmap (Phases 0–24) is complete and
> closed, and kept as a record in
> [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md#architectural-bootstrap-roadmap).
> Work since then lands as tested vertical slices tracked in GitHub issues.
> What has shipped is in the closed issues and the git log, never listed here.

---

## Product north star

- **Google Maps’s hiking-oriented little brother.** Map-first, fast, calm, and
  legible outdoors. The live map is the permanent primary surface; hikes,
  recording, route details, and offline maps live in an adaptive sheet or side
  panel over/beside it, and map chrome sits where Google Maps puts it (see
  *Navigation 3 & adaptive map-first shell*).
- **Private and local-first, with no account.** Hikes live on the device and
  work with zero signal. Never introduce mandatory sign-in, telemetry, or a
  server holding a hiker’s private library. Keep the private hike library out of
  Android Auto Backup and exclude device-bound state from device-to-device
  transfers (see *Storage & backup policy*).
- **Foundations before feature parity.** Build clean module boundaries,
  deterministic test seams, adaptive navigation, offline map rendering, and
  rock-solid recording first; add features as tested vertical slices.
- **Native Material 3 Expressive — never iOS gloss.** Do not port Apple’s Liquid
  Glass, blur-heavy overlays, iOS navigation bars, or SF Symbols.

---

## Reference baselines

| Reference repository | What we adopt |
|---|---|
| [`android/nowinandroid`](https://github.com/android/nowinandroid) | Multi-module `:app` + `:core:*` + `:feature:*` graph, `build-logic` convention plugins, offline-first Repositories, UDF, Hilt DI, fakes-over-mocks testing. |
| [`android/androidify`](https://github.com/android/androidify) | **Material 3 Expressive** theming/motion and **Jetpack Navigation 3 (`Nav3`)** in a modern greenfield app. |
| [`android/nav3-recipes`](https://github.com/android/nav3-recipes) | App-owned `SnapshotStateList` back stack, DI-multibound multi-module entry providers, per-entry ViewModel scoping, adaptive scenes. |

---

## House rules

- **Stay inside the module graph.** `:feature:*` modules never depend on each
  other or on an application module (`:app`, `:wear`). Shared state, contracts,
  and models flow through `:core:*`; `:app` is the phone's sole composition root
  and `:wear` the watch's.
- **No legacy Android baggage.** Target modern Android only. Never add XML
  layouts, Fragments, `Navigation 2` (`NavController`/`NavHost`),
  `SharedPreferences`, KAPT, or pre-Android-15 compatibility shims. The one
  layout there is, `widget_recording_clock.xml`, holds the Trail widget’s
  running clock: `RemoteViews` takes a `Chronometer` from nowhere else.
- **No glassmorphism chrome.** Use Material 3 Expressive tonal surface
  containers, dynamic color, and spring motion (`MotionScheme.expressive()`).
- **Secrets & distributed APK hygiene.** The upload key that signs both Play
  bundles is the build's only secret: `release` in `:app` and `:wear` is signed
  only when the `OPENHIKES_UPLOAD_*` environment variables name it
  (build-logic's `UploadSigning`), never from a file in the checkout or a
  Gradle property, and builds unsigned without them; `benchmarkRelease` keeps
  the debug key. Only `.github/workflows/release.yml` signs and uploads to
  Google Play ([docs/releasing.md](docs/releasing.md)): each app's
  `bundleRelease` runs on its own in its own step, without a daemon or the
  build cache, and the upload key reaches those two steps alone, never verify,
  instrumented, or benchmark jobs. Because the upload key signs the bundles,
  the upload to Google Play is a separate, later step that holds no key. The
  build never prints the upload key, its passwords, or its keystore's path
  (`UploadSigningTest`). Never commit secrets, and never embed a
  private or unrestricted provider credential into a distributed APK —
  distributed builds may include only credentials the provider supports for
  public mobile clients with appropriate restrictions. A clean checkout with no
  secrets must compile, run, and render every map the app offers.
- **Recomposition isolation on hot paths.** High-frequency state (GPS fixes,
  recording timer ticks, chart scrub position, camera bounds) must be read only
  in leaf composables or deferred to layout/draw phases — never hoisted into
  root screen recompositions. The optional recomposition trace
  (`-Popenhikes.recompositionTrace`, see
  [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md#recomposition-trace))
  shows which composables a test statement made run and why.
- **Deterministic test seams.** Tests never touch the network, real GPS, wall
  clock, or singletons. Every external dependency sits behind an injectable seam
  in `:core:*` with fakes in `:core:testing` (pure JVM) or
  `:core:testing-android` (Android/Compose). The one bounded exception is
  `:releasetest`'s journey against the minified build, which by design has no
  seams: it takes the device offline and stands in for GPS with the platform's
  test provider, but its walk runs on the device's real clock (see
  [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md#the-minified-release-journey-releasetest)).
- **No fixed sleeps as barriers.** Never use `Thread.sleep` or arbitrary
  `delay(...)` to wait for UI or async work. Use Compose clock/semantics
  synchronization, `waitUntil`, `TestDispatcher`, and Turbine.
- **One focused test class per file**, mirroring production packages/modules.
- **Accessibility is part of every screen’s contract.** Meaningful content
  descriptions, merged composite rows, `48dp` minimum touch targets, semantic
  `testTag`s on leaves (never containers), and `enableAccessibilityChecks()` on
  instrumented suites.
- **Port use cases, not iOS mechanics.** Preserve user goals and domain
  invariants from `OpenHikesUITests`, never SwiftUI/UIKit workarounds.
- **Each fact lives in one place.** Follow *Documentation ownership* below; open
  work lives in GitHub issues, never checked-in TODO lists.

---

## Platform floor & toolchain

Older Android API support is out of scope. Use modern stable and vetted
beta/experimental Jetpack APIs directly.

- **SDK levels:**
  - `compileSdk = 37` (Android 17)
  - `targetSdk = 37` (Android 17 — enforces adaptive resizability at `sw >= 600dp`
    with no opt-out)
  - `minSdk = 35` (Android 15 — edge-to-edge, predictive back via
    `android:enableOnBackInvokedCallback="true"`, modern Photo Picker). Lowered
    from 36 so Android 15 physical test devices can install the app. Android
    16-only APIs stay behind a single wrapper: Live Updates promotion goes
    through `NotificationCompat` / `NotificationManagerCompat`, so Android 15
    shows the regular ongoing foreground-service notification. Never drop below
    35.
- **Build system & runtime:**
  - **Gradle 9.6+** + **Android Gradle Plugin (AGP) 9.5+** (AGP 9.5.0 requires
    Gradle 9.6.0+; uses built-in Kotlin — **never** apply the legacy
    `org.jetbrains.kotlin.android` plugin; enables native AGP Compose screenshot
    test suites).
  - **JDK 21+** for local builds and CI (AGP’s floor is JDK 17, but
    Robolectric’s API 36 and 37 test runtimes require Java 21+).
  - **Version Catalog** (`gradle/libs.versions.toml`) as the single source of
    truth for versions and coordinates.
  - **`build-logic/` composite build** convention plugins:
    - `openhikes.android.application` / `openhikes.android.application.compose`
    - `openhikes.android.library` / `openhikes.android.library.compose`
    - `openhikes.android.feature` (Compose, M3E, Nav3, Hilt, Lifecycle, tests)
    - `openhikes.android.wear.application` (Wear OS app: Compose for Wear OS
      Material 3, no Gradle Managed Devices)
    - `openhikes.android.test` (self-instrumenting `com.android.test` module
      that drives an installed app on the Gradle Managed Devices)
    - `openhikes.android.screenshot` (AGP’s Compose screenshot test suite,
      `src/screenshotTest`)
    - `openhikes.jvm.library` (pure Kotlin JVM — zero Android coupling)
    - `openhikes.hilt` (KSP-backed Hilt — never KAPT)
    - `openhikes.android.room` (Room on KSP with exported schemas checked in
      under the module’s `schemas/`, which are also its unit tests’ assets)
    - `openhikes.lint` (Ktlint + type-resolved Detekt 2.0 + Android/Compose lint)
    - `openhikes.recomposition.trace` (the report tasks of the optional
      recomposition trace; `:core:testing` alone applies it)
    - `openhikes.release` (root project: `releaseVersions`, the version name
      and both version codes from the release tag and run number, which the
      application plugins stamp on `:app` and `:wear`)
    - `openhikes.release.journey` (root project, `:app` and `:releasetest`: the
      minified release journey’s throwaway test certificates)
- **Language & compiler:**
  - **Kotlin 2.3+** with `alias(libs.plugins.compose.compiler)`, Strong Skipping
    Mode enabled, and `allWarningsAsErrors = true` on all project modules.
  - Prefer explicit `@OptIn(...)` at the call site or owning wrapper
    (`ExperimentalMaterial3ExpressiveApi`, `ExperimentalMaterial3AdaptiveApi`,
    Nav3 APIs) over blanket module-wide opt-ins.
- **Core stack:** Jetpack Compose BOM, Material 3 `1.5+` (M3 Expressive),
  `material3-adaptive`, `activity-compose`, Jetpack Navigation 3
  (`navigation3-runtime`, `navigation3-ui`, `lifecycle-viewmodel-navigation3`,
  `adaptive-navigation3`), Hilt (KSP), Coroutines & Flow, `java.time`,
  Room (KSP), Proto DataStore, OkHttp + `kotlinx.serialization`,
  MapLibre Compose (`org.maplibre.compose`) behind `:core:map`,
  `ForegroundService` (`location`), `WorkManager`, and Android 16+ Live Updates.

---

## Architecture & enforceable contracts

### Module dependency rules

See [docs/architecture.md](docs/architecture.md#module-layout) for the full
directory tree. Do not create placeholder `:feature:*` modules ahead of need.

1. `:core:model`, `:core:common`, and `:core:testing` are **pure Kotlin JVM**
   modules (`openhikes.jvm.library`) with zero `android.*` / `androidx.*`
   imports. Domain rules (GPX codecs, `RouteProfile`, `RouteBoundary`,
   `RecordingFixPolicy`, `AutoPauseWatch`, manifest/PMTiles parsing) belong in
   `:core:model` / `:core:common`; shared JVM fakes (`TestClock`,
   `TestDispatchers`, bundled fixtures) belong in `:core:testing` so pure JVM
   modules can consume them as plain JARs.
2. `:core:testing-android` is an Android library depending on `:core:testing`,
   `:core:ui`, `:core:data`, `:core:location`, `:core:map`, and `:core:network`
   for Android/Compose test fakes (`TrailMapHost` fake,
   Robolectric/Compose helpers). Shared `OpenHikesTestTags` live in `:core:ui`.
3. `:core:data` depends on `:core:database`, `:core:datastore`, `:core:network`,
   `:core:model`, `:core:common`, exposing main-safe repository interfaces
   returning `Flow` and `suspend` functions.
4. `:feature:*` modules depend only on `:core:designsystem`, `:core:ui`,
   `:core:model`, `:core:common`, `:core:data` (interfaces), `:core:location`
   (interfaces), `:core:map` (interfaces), and Nav3 runtime/UI, plus
   `:core:testing` and `:core:testing-android` in tests — never on another
   `:feature:*`, Room DAOs, OkHttp, MapLibre SDK types, or `:app`.
5. `:app` is the phone's sole composition root wiring Hilt bindings, the
   adaptive shell, and Nav3 `EntryProvider` multibindings.
6. `:wear` is the Wear OS companion: a second application module
   (`openhikes.android.wear.application`: Compose for Wear OS Material 3, Tiles,
   no Gradle Managed Devices) and the watch's sole composition root. It depends
   only on `:core:model`, `:core:common`, and `:core:wearable` — never on `:app`,
   `:feature:*`, `:core:designsystem`, `:core:ui`, `:core:data`,
   `:core:location`, `:core:map`, or phone storage. Decisions the watch shares
   with the phone (`WatchPhoneRecording`, `WatchMirrorPublication`,
   `WatchCommandWait`, `WatchPhoneLinkState`) are pure value types in
   `:core:model`; the link codec (`WatchLinkCodec`) and transport seam
   (`WearableMessageLink`) live in `:core:common`.
7. `:core:wearable` is the only module that touches `com.google.android.gms.*`
   (the Wearable Data Layer), and only `:app` and `:wear` depend on it. It sends
   `MessageClient` messages to nearby nodes only — never `DataClient`, which can
   sync through the cloud — and degrades to no peers without Play services.
   Tests replace it with `FakeWearableMessageLink`. The one exception is in
   `:app`. `PlayAppReviewPrompt` and its test are the only code that
   uses the Play review library (`com.google.android.play.core.review`): that
   library answers through Play services tasks (`com.google.android.gms.tasks`),
   which they touch and nothing else of `com.google.android.gms.*`.
8. `:releasetest` (`openhikes.android.test`) drives `:app`'s minified
   `benchmarkRelease` build from its own process through UiAutomator, with no
   test hooks in the app, on Gradle Managed Devices only (its connected-device
   runs are refused unless `-Popenhikes.releasetest.connectedDevices=true`).
   It depends on no project module: it keeps its own copies of the test tags
   and map colors it reads (`releasetest/src/appContract`), which `:core:map`'s
   unit tests compile and check against the app's. `benchmarkRelease` alone
   trusts the journey's test anchor, made for each build and never committed,
   and only for the hosts the journey serves; `release` and the Play bundles
   carry no network security config and allow no cleartext traffic, which
   `:app`'s `GooglePlayRecordTest` and the release workflow's bundle check
   enforce.

### Storage & backup policy

- Set `android:allowBackup="false"` and
  `android:dataExtractionRules="@xml/data_extraction_rules"` in `AndroidManifest.xml`
  from Phase 0 (Android Auto Backup defaults to enabled, and on Android 12+
  `allowBackup="false"` alone still allows device-to-device transfers).
- Exclude all app databases, DataStore files, and storage from `<cloud-backup>`
  so private hikes are never uploaded automatically.
- Exclude device-bound state (`TrackJournal` drafts, `HikeLocalState`, offline
  country PMTiles archives, atomic country index) from `<device-transfer>` as
  well, storing non-transferable caches/archives in `noBackupFilesDir` or
  explicitly excluded paths. Device-local Room tables have a DB file of their own
  (`OpenHikesLocalDatabase`), which stays excluded if portable data is ever opted
  into local device transfer.

### Unidirectional Data Flow (UDF)

- Split every screen into a route composable (`collectAsStateWithLifecycle()` +
  `ViewModel` event forwarding) and a stateless screen composable taking
  immutable state + lambdas (used directly by `@Preview`, screenshot tests, and
  component tests; never pass a `ViewModel` into a stateless screen).
- Expose immutable `StateFlow` UI state (`SharingStarted.WhileSubscribed(5_000)`),
  isolating high-frequency streams (GPS, recording clock, scrub index) in narrow
  state holders.
- Model one-off user-visible events (snackbars, prompts, navigation) as state or
  explicit consumed callbacks — never fire-and-forget `SharedFlow`.

### Navigation 3 & adaptive map-first shell

- **App-owned back stack:** Hold a `NavBackStack` (`SnapshotStateList<OpenHikesRoute>`)
  of `@Serializable` route keys via `rememberNavBackStack`, with per-entry
  `ViewModelStoreOwner` via `lifecycle-viewmodel-navigation3`.
- **One entry for a screen asked for from outside:** A notification, widget,
  launcher shortcut, Quick Settings tile, or `openhikes://` link shows its
  screen through the shell’s `returnToOrOpen`, as the activity capsule does. A
  screen already on the back stack is returned to, never stacked again; what
  covers it closes as Back would close it. A screen that may hold Back
  (`HoldsBackRoute`: it asks first, or a save under way would end with it) is
  handed Back instead, and the request waits for its answer. A shared hike’s
  `openhikes.app` link opens over whatever is open instead.
- **Window-size-driven chrome:** Choose bottom sheet vs. docked side panel from
  the **current app window’s `WindowSizeClass`** (including split-screen and
  resizes), not a static `sw >= 600dp` cutoff:
  - **Compact width AND non-compact height (portrait phone / narrow split):**
    Persistent bottom sheet with distinct detents (peek / half / expanded) +
    floating Material 3 Expressive map controls.
  - **Medium/Expanded width OR compact height (landscape phone such as
    800×400dp, unfolded foldable, tablet):** Docked side panel beside the live
    map hosting the **exact same `NavDisplay` and back stack** so rotating,
    unfolding, or resizing preserves routes, ViewModels, and open dialogs.
- **Google Maps chrome conventions:** Hikers should find controls where Google
  Maps taught them to look, drawn in OpenHikes’s own Material 3 Expressive
  theme (never Google’s branding or icons; the button color, shape, and size
  are Google Maps’s, see *Design system*):
  - **Search** is a pill floating over the top of the map on the compact home
    screen that opens the Material 3 full-screen search; on side-panel layouts
    it docks at the top of the panel. Pushed routes hide search.
  - **Home chips** (Community trails, Make a trail, Import GPX, Offline maps) sit in one
    row directly under search in both layouts. *Community trails* is a toggle
    that switches the home sheet and the map between My Hikes and community
    trails; the sheet itself has no tab picker.
  - **My Location** and the primary **Record** button sit at the bottom
    trailing edge, docked just above the sheet. Record is on the home map
    only: a screen opened over it has its own main action (a hike’s *Start
    Hike*), and never a second way to begin beside it. My Location stays on
    every screen the map shows beside, and cycles free → follow → heading-up;
    any hand gesture on the map releases the camera.
  - A short **secondary toolbar** at the top trailing edge holds Map Modes, the
    compass only while the map is turned or tilted, and zoom buttons only on
    side-panel layouts (phones expose zoom as accessibility actions on the
    map).
  - **Sheet screens share one header** (`SheetHeader` in `:core:ui`), never a
    hand-rolled one: a trailing Close button on sheets that show something (a
    hike, a place, a list, settings), and a leading Back arrow on steps inside
    a task with its own outcome (editing a route, drawing a trail, recording).
  - **Settings is not a sheet.** Settings, its pages, and *Offline Maps* opened
    from it fill the window on the compact bottom-sheet layout. On side-panel
    layouts they stay in the panel, which takes the window’s full height at its
    edge; the map beside it is dimmed, holds no floating buttons, and takes no
    touches, and the credits and the activity under way that stay on it can be
    read but not used, by TalkBack or a keyboard either. *Offline Maps* opened
    over the map stays in the sheet, because countries are tapped there.
  - **Contextual actions** live in a scrolling row under the sheet screen’s title.
    Only hike details on the compact bottom-sheet layout move the photo,
    Add Place, and junction warning chips to the top of the map. Side panels
    keep the row under the title. Share, Edit, and Delete stay in the sheet.
  - The **weather** is a small chip (icon and temperature) at the trailing end
    of the sheet’s title: on the home sheet in both lists, on a hike, on a
    community trail, and on the recording. Nothing about the weather floats over
    the map. The chip never shows another place’s temperature: while the app’s
    one reading is about somewhere else, as during a recording, it is an icon
    that opens the forecast for what the sheet shows. Every forecast opens at
    half height, and closing it gives the sheet its height back.
  - A **tap on bare map** on the compact home screen lowers a raised sheet to
    its peek, then hides the sheet and floating chrome until the next tap or
    Back. The map credits and an activity under way stay, and the camera never
    moves.
  - A **long press** on the home map drops a pin there and opens the same sheet
    a searched place gets, without raising the sheet. TalkBack and Switch
    Access drop one at the map’s center through an accessibility action on the
    map.
  - Location permission is requested when the hiker first taps My Location or
    starts an activity, never at launch.
  - Notifications are asked for while a hike runs without them and the app is on
    screen, whatever started it (`HikeNotificationsViewModel`), never before
    Android took the hike’s location request (`isRunning`): a start that fails
    asks nothing. A refusal is remembered and not asked about again; Settings →
    Notifications & Tracking says why no notification shows and opens Android’s
    page for them.
    The *Background Trail Tracking* switch, which needs them, asks on its own.
- **Deepest screen claims the map:** A map-claim coordinator gives camera/overlay
  ownership to the top active back-stack entry, never “last composable entered”.
- **Predictive back & atomic delete:** Every pushed route, dialog, search bar,
  and expanded sheet handles predictive back cleanly. Deleting a hike clears map
  selection and strips all back-stack routes tied to that `hikeId` atomically.

### Core domain, map & recording invariants

Details live in [docs/architecture.md](docs/architecture.md). Enforce these
contracts across every slice:

- **Pause / segment boundaries (`RouteBoundary`):** Recording pauses and GPX
  `<trkseg>` breaks are never distance or trail; length, elevation, projection,
  and surface stats never bridge across a boundary.
- **Hike truth vs. device-local state:** Separate portable hike data (`Hike`,
  `HikeWalk`, `TrailPoint`) from `HikeLocalState` (walk progress, draft
  ownership, offline claims, local paths).
- **History lists what Totals counts:** My Hikes' *History* is exactly the
  outings `LibraryTotals` counts, from the same `LibraryMetricsStore` sweep: a
  recording or timed GPX file once, each walk along a saved trail once, never
  a recording's own walk. A recording whose line lost its times keeps the clock
  of the walk it wrote of itself. The switch starts off at every launch.
- **Bounded titles (grapheme-cluster safe):** Cap hike titles at **128 extended
  grapheme clusters** and **512 UTF-8 bytes**, truncating only on whole extended
  grapheme cluster boundaries (never UTF-16 `String.take(128)`, which cuts 4-byte
  emoji in half and can split flags or ZWJ sequences). Apply the exact same rule
  to typed titles and GPX track names, including filename fallbacks.
- **A library that could not be opened is never treated as empty:** on a
  launch whose databases could not be opened (`LibraryStorage` answers
  `TEMPORARY`) the files stay untouched, and nothing that reconciles disk, a
  system surface, a backup, Health Connect, or another device against the
  library deletes, overwrites, or reports as gone what the empty stand-in lacks.
  Each such consumer asks `LibraryStorage.isDurable()` first; a new one joins
  the list in `LibraryStorage`’s KDoc. Nor is anything added to the stand-in
  that would look saved and be gone at the next launch: imports and saves are
  refused. A hike can still be recorded, one at a time: Stop keeps it on the
  device rather than saving it, no new recording starts until it is saved or
  the hiker discards it, and the first launch that opens the library saves it
  once, as the Stop that kept it would have, before anything can start a
  recording and without the rating prompt.
- **Recording outranks trail following** on notifications, Live Updates,
  widgets, and launcher shortcuts, and the two are never under way together.
  `OutingOwner` (`:core:location`) alone decides which may begin and starts and
  stops the foreground service they share: a walk asks it, the recorder never
  waits for a walk, and neither engine takes the service or GPS from the other.
- **Health Connect is opt-in and write-only:** nothing is written until the
  hiker turns *Save Hikes to Health Connect* on, permission is asked for only
  then, and the manifest declares write permissions alone. Only hikes recorded
  on this device are written, keyed by hike ID so a retry or route edit
  replaces the session and a deletion removes it; the privacy policy lists
  exactly what a session carries.
- **Google Play's rating prompt is asked for at two moments only**, by the
  owner's decision and the same as iOS (`AppReviewPolicy` in `:core:model`): the
  hiker's Save in the app's name question, whatever put it up (the recording
  screen's or the map controls' Stop, the tile's prompt, or an exported
  `ask-stop` link; the link only shows the question, the Save asks), and a walk
  that finished its trail (it reached the end, or *End and Save Hike* once it
  covered as much). Never from a button or at launch, never after a Stop that
  saves without the question (the tile's or a shortcut's direct stop, the
  watch), never after *Retry Save*, never for a walk left
  partway, abandoned, redrawn, or handed to a recording, never under a UI-test
  launch, and never behind a question of the app's own. Play's quota is the
  only pacing, and nothing branches on the outcome, which Play never tells.
  Callers ask through the `AppReviewPrompt` seam (`:core:common`); only `:app`'s
  `PlayAppReviewPrompt` reaches Play, and test graphs bind `FakeAppReviewPrompt`.
- **Background location is opt-in and for one feature:** only *Background
  Trail Tracking* uses location while OpenHikes is closed. Its switch is off by
  default, the in-app disclosure comes before Android's grant is asked for, and
  `ACCESS_BACKGROUND_LOCATION` is requested only from that switch. It watches
  through the platform `LocationManager`, never Play services, keeps its armed
  trail in no-backup storage, and starts nothing while a recording is under
  way; the privacy policy says what it keeps and when it is cleared. Nothing
  runs without notifications allowed. A delivery at the trail is never a walk
  by itself: it only begins a bounded confirmation (`ArrivalConfirmation`) under
  a notification that says so, the walk starts on the same evidence as the
  in-app auto-start, and a walk started with the app closed reads nothing over
  the network.
  A recording or a follow on the phone or the watch, in its `location`
  foreground service started from a tap with the app on screen, is
  while-in-use location, not background location, and asks for no more.
- **One recording, one owner:** the device that started a recording owns it.
  The watch mirrors and drives a phone recording only through the paths the
  Quick Settings tile uses (`RecordingController` pause/resume against the
  session, `QuickSettingsRecordingCoordinator.stopActiveRecording`), with no
  exported phone component; a phone recording outranks the watch's. Community,
  photos, weather, and offline countries stay off the watch; a trail sent to it
  carries only its simplified line, pause breaks, and junction turns, and then
  the map pictures along that line, which the phone draws at the watch's ask:
  the watch itself never fetches or renders a map. Following the trail there
  records nothing, and taps before junctions only with the phone's Junction
  Warnings switch on, off until the phone has said so. The watch's own recording pauses and
  resumes itself by the phone's rule (`AutoPauseWatch`) and the phone's
  Auto-Pause switch; any other pause ends only with the hiker's Resume. A hike
  the watch records alone stays on the watch until the phone answers that it
  stored it, and reaches the library only through `WatchWalkReceiver`, keyed by
  the watch's walk id and
  the digest of the version sent, so a resend is never a second hike and a
  different version is never lost, changing no recording on the phone. An
  automatic send, including the bounded background retry
  (`WatchWalkBackgroundRetry`), transfers nothing while either device records.
  The end of a recording on either device gives waiting hikes an immediate
  chance to go, even if they have spent their background attempts. Opening the
  watch app, saving a stopped hike, Try again, and the phone app starting are
  explicit asks and can send during a recording.
- **Exported links only show or ask:** `openhikes://` links on the exported
  `MainActivity` (widgets, recent-hike shortcuts, Assistant capabilities) never
  start, stop, or discard a recording by themselves. Commands that act arrive
  only through the non-exported `QuickSettingsCommandActivity` trampoline
  (Quick Settings tile, static launcher shortcuts), and every Start lands
  through `QuickSettingsRecordingCoordinator.foregroundStartHandoff()`.
- **Map isolation & attribution:** Keep all `org.maplibre.*` usage inside
  `:core:map` behind `TrailMapHost`; never do synchronous disk/network I/O on
  render threads; always render required OSM/WorldCover/Waymarked/provider
  attributions.
- **Foreground Service & Android 16.0-safe Live Updates:** Active recording and
  background following run in a `location` `ForegroundService` with an atomic
  crash-safe `TrackJournal`. Keep the standard ongoing foreground-service
  notification working on Android 16.0 (`36.0`): `Notification.ProgressStyle` is
  available at API `36.0`, whereas platform
  `Notification.Builder.setRequestPromotedOngoing()` was added in API `36.1`.
  Request Live Update promotion through
  `NotificationCompat.Builder.setRequestPromotedOngoing(true)` (or
  `Notification.EXTRA_REQUEST_PROMOTED_ONGOING` / an explicit
  `Build.VERSION.SDK_INT_FULL` guard for 36.1+), never an unguarded platform
  call, and never custom `RemoteViews` or one-tap lock-screen Stop.

---

## Design system — Material 3 Expressive

- Wrap the app in `MaterialExpressiveTheme` (`material3` `1.5+`) with
  `MotionScheme.expressive()`, supporting light and dark themes from day one.
- Enable Dynamic Color for dark surfaces, with a high-contrast, outdoor-legible
  OpenHikes fallback palette (pinned in screenshot tests for determinism). The
  accent roles (`primary`, `secondary`, and their containers) and the light
  theme’s cards are Google Maps’s teal and near-white on every phone, whatever
  its wallpaper. Teal text reads on a sheet or a card only: on a colored banner,
  an action takes the banner’s own `on…Container` color.
- **Buttons look like Google Maps’s:** a filled `Button` for a screen’s main
  action, `FilledTonalButton` for the others, and `NeutralButton` (`:core:ui`)
  where Material would draw an outline. Take their colors from the theme, and
  give a `NeutralButton` on a card or in a dialog that surface’s color as its
  `ground`, so that it stands out there too. In a sheet, panel, or dialog
  they are 40dp pills inside Material’s own 48dp touch target: never force one
  taller with a `48dp` minimum size. One that floats straight over the map is
  painted at the full 48dp instead, or is a `MapControlButton`, because the map
  wins every tap beside the painted shape.
- Call `enableEdgeToEdge()` in `MainActivity`; draw the map behind system bars
  and consume `WindowInsets` (`safeDrawing` / `navigationBars` / `ime`) in
  chrome and sheets.
- Prefer expressive M3 components (`FloatingToolbar`, `ButtonGroup`,
  `SearchBar`, wavy progress indicators) and Material Symbols
  over bespoke widgets. Verify typography up to `200%` font scale; use crisp
  American English copy in `values/strings.xml`, typographic apostrophes (`’`),
  `<plurals>`, and locale-aware unit/number formatting.
- **Every string ships in all eighteen translations in the same change:** the
  locales in `app/src/main/res/xml/locales_config.xml`, the set the iOS app
  ships. Reuse the iOS String Catalogs’ wording where the English matches, and
  take each language’s form of address, quotes, and words for the app’s things
  from the entries already there. Copy with no words to translate (`%1$s · %2$s`,
  provider names) is `translatable="false"`. `TranslationCatalogTest` (`:app`)
  fails on a missing translation, a dropped or retyped placeholder, a missing
  plural category, or a straight quote; screenshot goldens stay English, except
  the Wear OS matrix, which also records its longest-worded translation (French).

---

## Concurrency & Compose performance

- **Structured concurrency only:** Never use `GlobalScope` or unowned
  `CoroutineScope(...)`. Inject `@IoDispatcher`, `@DefaultDispatcher`,
  `@MainDispatcher`, and `@ApplicationScope` via Hilt.
- **Main-safe repositories:** Switch to `@IoDispatcher` / `@DefaultDispatcher`
  inside repositories and data sources for disk, Room, GPX, PMTiles, and image
  work.
- **Hot-path Compose hygiene:** Never allocate fresh collections or `copy()`
  screen-wide state on high-frequency ticks; pass state-reading lambdas or
  narrow `State<T>` into leaf composables; defer motion/camera transforms to
  `Modifier.offset { ... }` / `Modifier.graphicsLayer { ... }`; cache derived
  lists with `remember(inputs)` or upstream `Flow`.

---

## Build, lint, and test commands

*(CI gates in `.github/workflows/ci.yml` map 1:1 to these commands; `verify`
runs the full gate's tasks in five sequential invocations, the minified release
apps on their own and `:app`'s Robolectric journeys last and alone, so they
never compete for the runner's memory. See
[docs/testing-and-roadmap.md](docs/testing-and-roadmap.md) for the 3-tier test
strategy and static analysis details.)*

```sh
# Format check (Ktlint) and auto-format
./gradlew ktlintCheck
./gradlew ktlintFormat

# Static analysis: type-resolved Detekt 2.0 aggregate (runs JVM detektMain/detektTest
# and Android variant detektDebug tasks; plain `detekt` skips type resolution) +
# Android/Slack Compose lint
./gradlew detektAll lintDebug

# Tier 1 + Tier 2: pure JVM unit tests (`test`, build-logic's included) + Android/Robolectric tests (`testDebugUnitTest`)
./gradlew test testDebugUnitTest

# The release workflow's scripts: the Play upload against a fake Play, and the bundle checks.
# release.yml's dry run runs them on pull requests that touch the release path (docs/releasing.md)
python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'

# Narrow to a single module or test class
./gradlew :core:model:test
./gradlew :feature:hikes:testDebugUnitTest --tests "*.HikeLibraryScreenTest"

# AGP 9.5+ native Compose screenshot test suite (suite: screenshotTest, target: default, variant: debug)
./gradlew testDebugScreenshotTestDefaultTestSuite
./gradlew updateDebugScreenshotTestDefaultTestSuite

# Tier 3: Instrumented E2E & accessibility tests on Gradle Managed Devices
./gradlew pixelPhoneApi36DebugAndroidTest
./gradlew allDevicesDebugAndroidTest

# Optional, never part of the gate: which composables each statement of the chosen
# Robolectric tests made run, and why → build/recomposition-trace/report.md
./gradlew :app:testDebugUnitTest --tests "*.WalkTimeLeftJourneyTest" -Popenhikes.recompositionTrace
# Tier 3: the minified release journey (R8 + resource shrinking, debug-signed)
./gradlew :releasetest:pixelPhoneApi36BenchmarkReleaseAndroidTest

# Full local & CI verification gate before opening a PR
./gradlew ktlintCheck detektAll lintDebug test testDebugUnitTest testDebugScreenshotTestDefaultTestSuite assembleDebug assembleDebugAndroidTest :app:assembleRelease :wear:assembleRelease
```

---

## Settled decisions — do not re-raise

Reopening any item below requires new measured evidence or an explicit owner
decision:

- **Native Kotlin + Jetpack Compose, not KMP/Flutter/React Native.** Authentic
  Android UX (Material 3 Expressive) as a native sibling to the Swift/SwiftUI
  iOS app.
- **Jetpack Navigation 3 (`Nav3`), never Navigation 2.** App-owned back stack
  keeps map camera/selection synchronized cleanly across rotations, folds, and
  window resizes.
- **MapLibre Compose behind `:core:map`, never Google Maps SDK as primary
  renderer.** Renders OpenHikes’s PMTiles vector pipeline and offline countries
  natively without proprietary tile restrictions.
- **No Liquid Glass / frosted glass port.** Material 3 Expressive tonal
  surfaces, dynamic color, and spring motion only.
- **Fakes over mocks in tests.** Keep clean `:core:testing` (pure JVM) and
  `:core:testing-android` (Android/Compose) modules with reusable fakes.
- **Frozen Room schemas with tested migrations.** Both databases export their
  schemas (`exportSchema = true`) to `core/database/schemas/`, checked in and
  frozen at portable version 9 and device-local version 4 before the first
  tester build. Every version bump ships its exported schema, a migration from
  the version before, and a `MigrationTestHelper` test carrying rows written at
  the frozen version across it, and the build's compiled schema identity must
  match the checked-in schema of its version. Only debug builds fall back to
  destructive migration; a release build that cannot open either file (a
  version it cannot migrate, a schema mismatch, a file SQLite reports corrupt)
  keeps both files untouched, runs that launch on temporary storage, and tells
  the hiker.

---

## Documentation ownership

Each fact lives in exactly one place:

| File | What it owns |
|---|---|
| `AGENTS.md` (this file) | Enforceable rules, toolchain floor, module boundaries, contracts, verification commands, and settled decisions. |
| `docs/architecture.md` | Annotated module layout, storage/backup rules detail, shared iOS archive formats, MapLibre/network/Live Updates mechanics, M3E component guide. |
| `docs/testing-and-roadmap.md` | 3-tier test pyramid details, how to run and read the recomposition trace, iOS test-porting workflow (`OpenHikesUITests`, fixtures, tags, `LaunchConfig`), static analysis wiring, the closed Phase 0–24 bootstrap roadmap. |
| `docs/releasing.md` | How a release reaches Google Play: what the release workflow does and checks, what an approval trusts, version numbers, the owner's one-time Play Console, Google Cloud and GitHub setup with the secrets and variables it reads, cutting a release, and what to do when Play refuses one. |
| `README.md` | What OpenHikes for Android is, setup prerequisites, and high-level layout (no engineering rationale). |
| `CONTRIBUTING.md` | Short path to a first contribution; points here for rules. |
| `docs/privacy-policy.md`, `docs/terms.md` | The Android app’s record of its privacy policy and terms (what it sends, stores, and asks permission for), updated in the pull request of each change that alters it. A hiker is given the published pages the app links to, not these files: openhikes.app, from the OpenHikesWeb repository, one page per document for both apps in each app language, updated from these files. |
| `docs/google-play.md` | What the Play Console is told: the store listing, the Data safety, permission, foreground service and Health apps declarations, and the release checklist, updated in the pull request of each change that alters what the app declares (a permission, foreground service type, exported component, network host, or data sent). `GooglePlayRecordTest` (`:app`, `:wear`) fails when the release manifests and its inventory disagree. |
| KDoc headers on owning types | Why a subsystem is designed a given way, measurements, and edge-case arguments. |
| GitHub Issues | Open work, bugs, and undecided product questions. |
