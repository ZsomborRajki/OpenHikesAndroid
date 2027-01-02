# Testing OpenHikes on Android

For the project's rules and verification commands, see [AGENTS.md](../AGENTS.md).

---

## Multi-tier testing pyramid

We use an **Acceptance-Test-Driven, vertical-slice workflow** adapted from iOS
OpenHikes’s `OpenHikesUITests`:

1. **Tier 1 — Fast JVM Unit Tests (`src/test`, pure Kotlin / JUnit + Truth/kotlin.test + Turbine):**
   - Covers `:core:model`, `:core:common`, repositories, Room/DAO logic,
     ViewModels, `RecordingFixPolicy`, `AutoPauseWatch`, GPX codecs,
     `HikeTitle` grapheme bounding, and PMTiles/manifest parsers.
   - Room migrations: `MigrationTestHelper` builds each database at every
     exported version from the frozen one, from the checked-in schemas in
     `core/database/schemas/` (the module’s unit-test assets), migrates it to
     the current version, and reads back rows written at the frozen version.
     A test per database checks the build's compiled schema identity against
     the checked-in schema of its version. `OpenHikesDatabasesTest` opens a
     release-configured library over older, newer, unreadable and corrupt
     files and finds them still on disk, and each consumer that reconciles
     against the library has a test on a temporary launch.
   - Runs in seconds on every change via `./gradlew test testDebugUnitTest`
     (`test` runs pure JVM modules; `testDebugUnitTest` runs Android modules).
   - **Fakes over mocks:** Share pure-JVM fakes in `:core:testing` and
     Android/Compose fakes in `:core:testing-android` rather than brittle mock
     frameworks asserting call order.
2. **Tier 2 — Fast JVM Compose UI Scenario & Screenshot Tests (`src/test` + Robolectric + Hilt + `createAndroidComposeRule`):**
   - **Home for the majority of ported `OpenHikesUITests` scenarios.**
   - Drives real Material 3 Expressive screens, real Nav3 back stack, in-memory
     Room DB, and deterministic fake map/location/offline-catalog seams via
     Compose semantics — without booting an emulator. Requires **JDK 21+** for
     Robolectric’s API 36/37 runtimes.
   - **Application under test:** every `@HiltAndroidTest` in `:app` names
     `@Config(application = JourneyApplication_Application::class)` (from
     `app.openhikes.testing`), never `HiltTestApplication`. Its application
     coroutine scope is cancelled, and its children awaited, when Robolectric
     terminates the application at the end of each test, so a collector left
     running cannot touch the next test’s torn-down Android environment; a Hilt
     test on any other application fails with that line. Tests that name no
     application run on a plain `Application` (`robolectric.properties`), and
     only `OpenHikesApplicationTest` starts the real `OpenHikesApplication`.
   - **Large text needs native graphics:** a test that sets a font scale and
     looks at the layout carries `@GraphicsMode(GraphicsMode.Mode.NATIVE)`.
     Robolectric’s default graphics make every character about one pixel wide,
     so no word is ever too long for its place and the test passes whatever the
     layout does. It is set for a class or a test, not for a whole module: it
     makes `:app`’s unit tests about a tenth slower.
   - Paired with **AGP 9.5+ native Compose screenshot test suites**
     (`src/screenshotTest/kotlin`, suite `screenshotTest`, default target,
     `debug` variant) executed via `./gradlew testDebugScreenshotTestDefaultTestSuite`
     and refreshed via `./gradlew updateDebugScreenshotTestDefaultTestSuite`
     across light/dark themes, compact phone + expanded tablet windows, and up
     to `200%` font scale.
3. **Tier 3 — Instrumented E2E & Accessibility Tests (`src/androidTest` on Gradle Managed Devices):**
   - Focused journeys requiring a real Android OS runtime: MapLibre rendering,
     Foreground Service + location + Live Update notification lifecycle
     (including Android 16.0 compatibility), predictive back & configuration/
     split-screen resizes, document picker intents, and automated
     Accessibility Test Framework checks (`composeTestRule.enableAccessibilityChecks()`).
   - Executed reproducibly on **Gradle Managed Devices** (a Pixel phone and a
     Pixel Tablet, defined in `build-logic`; no foldable, so no journey covers a
     fold), with each test
     in its own process and cleared app data through the AndroidX Test
     Orchestrator, so memory never carries over and one crash cannot abort
     the journeys after it.
   - **In CI:** the `instrumented` job in `.github/workflows/ci.yml` runs
     `pixelPhoneApi36DebugAndroidTest` and `pixelTabletApi36DebugAndroidTest`
     on separate KVM-enabled `ubuntu-latest` runners for every pull request and
     push to `main`, in parallel with `verify`. Each module with `src/androidTest`
     must execute at least one test on each device. A failing journey or
     accessibility check fails that device’s check and is listed in the job
     summary; reports, JUnit XML, and per-test logcat upload as the
     `instrumented-<device>` artifact, with each device's whole log under
     `build/emulator-logs/` (`device-logcat-debug.txt`, and
     `device-logcat-release.txt` for the minified journey): the per-test
     logcat ends where a test's process dies, so the reason is only there.
     Like `verify`, these checks report on
     every pull request but are not required status checks for merging.

**The Wear OS companion (`:wear`)** has no Gradle Managed Device. Its decisions
are pure value types in `:core:model` (Tier 1); its link, tile content and
layout, watch face complication, ongoing activity, and screen run under Robolectric with
`FakeWearableMessageLink` and a plain `Application` (Tier 2), so no test touches
Play services or boots a watch image. What TalkBack reads on the tile is checked
twice: from the layout's semantics, read back from the built proto in every
state and shipped language, and from the tile as a watch draws it, inflated by
the tiles renderer (`tiles-renderer`) and read through its accessibility nodes.
The renderer is a `debugImplementation` dependency, used by nothing in the app,
because a test dependency's resources are not visible to an app module's unit
tests and the renderer cannot inflate without them.

Its screens and its tile have goldens in the same screenshot suite
(`wear/src/screenshotTest`), which the gate's
`testDebugScreenshotTestDefaultTestSuite` runs with the phone's:

- **One matrix for every golden:** `@WatchScreenPreviews` and
  `@WatchTilePreviews` (`WatchPreviews.kt`) record each screen and tile layout
  on a small (192 dp) and a large (227 dp) round watch, at the largest Wear OS
  font size (`1.24`), and in French — the watch's translation with the longest
  strings on these screens — alone and at that size (the exception to English
  goldens that `AGENTS.md` records). The renderer draws them
  round (`isScreenRound` is true, the corners outside the screen transparent),
  so a golden shows what the bezel cuts.
- **Adding a screen:** one function marked `@PreviewTest` and
  `@WatchScreenPreviews` that draws the stateless screen (never its route or
  ViewModel) inside `WatchScreenshotHost`, which adds the watch theme with its
  pine palette and the app scaffold's curved time, stopped at 10:10. Sample
  data lives in `WatchScreenshotFixtures`. A screen that needs its ViewModel to
  draw is split into route and screen first.
- **The tile:** ProtoLayout, not Compose. A function marked `@PreviewTest` and
  `@WatchTilePreviews` returns a `TilePreviewData` (`tiles-tooling-preview`)
  built the way `PhoneRecordingTileService` builds its tile; the engine renders
  it through the tiles tooling's renderer (`tiles-tooling`), as Android
  Studio's tile preview does. Both libraries are on the suite's classpath only.
- **Recording:** `./gradlew :wear:updateDebugScreenshotTestDefaultTestSuite`,
  after deleting the goldens a change should redraw (the update task keeps a
  golden that differs by less than the 0.1% limit). Open every golden it
  writes: the point is to see clipped text, content under the bezel, and
  buttons cut by the curve.

### The minified release journey (`:releasetest`)

Release turns on R8 (full mode) and
resource shrinking, and what they break (a renamed Proto DataStore field, a
serialized route key, a Hilt entry point, a Room database, a Glance or
WorkManager class looked up by name, MapLibre's native bridge, OkHttp and its
TLS, a `@Serializable` model a server's answer decodes into) fails only at run
time, and only in that build. Two journeys therefore launch it.

- **The build under test is `:app`'s `benchmarkRelease` build type:**
  `initWith(release)`, so it gets release's R8 rules, resource shrinking,
  application ID, and release-only sources (`src/release/kotlin`, which has no
  launch test hooks), but is signed with the debug key so a managed device can
  install it. `release` is signed only by the release workflow, with the
  upload key ([releasing.md](releasing.md)), and this build type keeps the
  debug key whatever release gets. The name is the one the AndroidX Baseline Profile
  plugin gives its release-like build type, so that plugin (see
  [below](#the-baseline-profile-baselineprofile)) adopts this one rather than
  adding a second.
- The Baseline Profile plugin makes this build profileable. Its test-only trust
  anchor covers `tiles.openhikes.app` and `api.open-meteo.com`. See
  `ReleaseJourneyConventionPlugin` for certificate generation and handling.
- **`:releasetest` drives it from outside.** It is a `com.android.test` module
  (`openhikes.android.test`) with `targetProjectPath = ":app"` that builds only
  its `benchmarkRelease` variant. It is self-instrumenting, so the test process
  lives in its own package and outlives a force-stop of the app, and it runs
  without the Test Orchestrator, whose `clearPackageData` would clear the test
  package's own data. `:baselineprofile` is another module of this kind.
- `MinifiedReleaseJourneyTest` follows a recording offline through saving,
  rotation, a cold launch and the Trail widget.
- `MinifiedReleaseNetworkJourneyTest` checks the basemap and weather from
  `ClosedNetwork`, the only network the app can reach in this journey.
  The other clients and sources share the same
  OkHttp, TLS stack and decoding library but are not exercised: the map
  engine's requests (`MapHttpFetcher`, raster and remote styles only), style
  previews, offline country downloads, the square archives the served manifest
  does not list (trails, routes, routing, places, elevation), Overpass,
  Wikidata, Wikimedia Commons, NWS alerts and shared hike links. Nor are
  HTTP/2 (the proxy speaks HTTP/1.1, the real hosts h2) or OkHttp's disk cache
  (every answer is `no-store`).
- Both journeys use the device clock and reach no public server. See
  `NoSignal`, `WalkingGps` and `ErrorDialogs` for the device setup and failure rules.
- **Steps live in `OpenHikesDevice`** (in `releasetest/src/device`, which
  `:baselineprofile` compiles too) and find leaves by test tags, which
  Compose exposes as resource ids where a root sets `testTagsAsResourceId` (the
  shell, the widget's setup activity, and `QuestionWindow`). No class of the
  app's is on the test APK's classpath, so the journeys keep their own copies of the tags and map
  colors they read (the light map’s, so both journeys hold the device in light
  mode, `LightMode`), and of the hosts and payloads the closed network serves, in
  `releasetest/src/appContract` (`AppTestTags`, `AppMapLook`, `ServedHosts`,
  `ServedManifest`, `ServedForecast`); `:core:map`'s unit tests compile that
  folder, and `ReleaseJourneyContractTest` fails when a copy no longer matches
  the app, or a payload no longer decodes, with the app's own decoder, to what
  the journey looks for. A
  new journey reuses these steps and adds the tags it needs there; a screen on
  a new Compose root needs that semantics flag before UiAutomator can see its
  tags.
- **A missing keep rule goes in the module that owns the code** as a consumer
  rule (`consumer-rules.pro`, wired through `consumerProguardFiles`) with the
  reason beside it, like `:core:datastore`'s rule for protobuf-lite fields.
  A failing run's stack traces name R8's short class names; retrace them with
  `app/build/outputs/mapping/benchmarkRelease/mapping.txt`.
- **Run it locally** with
  `./gradlew :releasetest:pixelPhoneApi36BenchmarkReleaseAndroidTest` (or
  `pixelPhoneApi35BenchmarkReleaseAndroidTest` /
  `pixelPhoneApi37BenchmarkReleaseAndroidTest`, or the
  `releaseBoundaryDevicesGroupBenchmarkReleaseAndroidTest` group for API 35, 36, and
  37). On CI, `.github/workflows/release-boundary-check.yml` runs the bounded
  API 35 / 36 / 37 lane on manual dispatch without release signing or Play
  credentials. Results,
  logcat, and the window dumped on a failure land under
  `releasetest/build/outputs/androidTest-results/managedDevice/benchmarkrelease/`.
- **Managed devices only.** On a phone plugged in for `connectedCheck` the
  journey would install the app under its release ID (AGP uninstalls the tested
  APKs afterwards, taking a debug-signed install's hikes with them), turn
  location on, replace GPS for every app, and turn the radios off. So
  `connectedCheck` and `connectedAndroidTest` leave `:releasetest` out, and
  asking for `:releasetest:connectedBenchmarkReleaseAndroidTest` fails before
  anything builds unless `-Popenhikes.releasetest.connectedDevices=true` is
  passed. `verify` checks both by dry run
  (`.github/scripts/check-release-journey-device-guard.sh`), which fails too
  when the dry run does not list `:app`'s connected run and `:releasetest`'s own
  anchors, since a list without them shows nothing. Android Studio's
  run button on the test class asks for that connected-device run, so it
  fails the same way; run the managed-device task above instead.
- **In CI:** `verify` builds `:app:assembleRelease :wear:assembleRelease` in a
  stage of their own, so R8 or resource shrinking failing breaks the gate. The
  phone leg of `instrumented` alone (an R8 break does not depend on the screen)
  builds the minified app and `:releasetest` after the debug APKs, before any
  emulator boots, and runs both release journeys after the debug journeys,
  even when one of those failed, once the debug journeys' emulator is gone
  (`.github/scripts/stop-lingering-emulator.sh` ends it if it lingers, and
  fails the step if it cannot). Both cases named by the release boundary
  check must run and pass. Their results join the job summary, and on
  failure the R8 mapping uploads as the `release-journey-r8-mapping` artifact.
  The watch's release build is built but never launched, since it has no
  managed device.

### The Baseline Profile (`:baselineprofile`)

A Baseline Profile lists the classes and methods Android compiles when it
installs the app; without one, the first launches interpret them. The libraries
bring rules of their own (Compose, DataStore, coroutines and a few more), and AGP
merges them into every release build. `app/src/release/generated/baselineProfiles/`
adds what the app itself, its map and its other libraries run in a tester's first
minutes.

- **Recording one** (a few minutes on an idle machine, on the managed phone):

  ```sh
  ./gradlew :app:generateReleaseBaselineProfile
  ```

  `BaselineProfileGenerator` walks through the launch, the home sheet, the start of a
  recording, My Hikes and a hike's details, offline and with the release
  journeys' walking GPS, and the task writes the two files, to be committed. It
  records `nonMinifiedRelease` (release without R8, debug-signed), so the files
  hold the names in the source; R8 rewrites them to its own in `release` and
  `benchmarkRelease`, which both read them. `startup-prof.txt`, what the launch
  alone ran, has R8 lay that code out together.
- **No build records one.** Building, testing and CI read the checked-in files,
  and need no device for them.
- **When to record again:** before a release
  ([releasing.md](releasing.md#cutting-a-release)), and when
  `BaselineProfileTest` (`:app`) fails, which it does once more than a tenth of the app's
  classes the profile names are gone. A stale rule breaks nothing: Android compiles
  that much less, and what replaced it is interpreted at first.
- **Measuring what it gains,** on a phone or a running emulator (`adb devices`
  lists their serials), with nothing else running on the computer:

  ```sh
  python3 baselineprofile/compare.py --serial <device>
  ```

  It builds `benchmarkRelease` with and without the checked-in profile (the
  libraries' rules are in both) and runs `FirstMinutesBenchmark`, a cold start and
  the first drag of the home sheet, on the two by turns, ten rounds unless `--rounds`
  says otherwise. Each run moves any existing `build/baseline-profile-comparison/rounds.json`
  to `rounds.previous.json` in the same directory. It saves each complete pair in
  the new `rounds.json`, warns about a partial comparison and fails if no pair
  completes. The benchmark’s KDoc records the emulator results and how host load affected
  them. Use a phone to measure what a hiker experiences. Use a dedicated device
  without OpenHikes, its retained data or the benchmark runner. The script pins
  the adb connection and refuses to replace installed packages. Each comparison
  build gets random package IDs for the app and runner. Cleanup targets only
  those IDs and checks the install path and version code. Use `--no-build` to
  reuse the last comparison’s APKs and IDs. If any APK or its build record is
  missing or stale, run again without that flag. Keep the cached APKs for
  this script alone and run one comparison at a time. Use USB because the
  benchmark turns Wi-Fi off. It enables location and airplane mode, leaving
  the mobile data switch alone.
  Each test restores the previous settings. The script checks them again
  after runner cleanup and restores them if instrumentation was interrupted.
  If the connection breaks or the script is killed, check those settings
  manually. A disconnect or changed install can also leave a benchmark APK
  behind. Check the device before removing
  anything, as uninstalling OpenHikes deletes its hikes.
- **Managed devices only**, like `:releasetest` and for the same reasons, unless
  `-Popenhikes.releasetest.connectedDevices=true` is passed; `compare.py` is the
  deliberate exception.

---

## Recomposition trace

An optional tool for the *Recomposition isolation on hot paths* rule, and the
Android counterpart of the iOS repository’s `Scripts/render-trace.sh`. It is
never part of the gate: without its property nothing is installed, no task is
added to a build, and tests run as they always do.

```sh
# Any Robolectric selection; report in build/recomposition-trace/report.md
./gradlew :app:testDebugUnitTest --tests "*.WalkTimeLeftJourneyTest" -Popenhikes.recompositionTrace

# Another folder, compared against earlier runs (one recompositions.tsv each)
./gradlew :app:testDebugUnitTest --tests "*JourneyTest" \
  -Popenhikes.recompositionTrace=build/trace-branch \
  -Popenhikes.recompositionTrace.baseline=build/trace-main-1/recompositions.tsv,build/trace-main-2/recompositions.tsv
```

- **What it records:** for each statement of each test, every `app.openhikes`
  composable whose body ran, how often, and why: it was newly composed, state
  it reads itself changed (named by the type the state holds, since a state has
  no name), or a composable above it ran again and could not skip it, and then
  which of its arguments differed, by position. A composable Compose skipped is
  not listed. No test changes: the recorder is
  started by a Robolectric plugin in `:core:testing-android`
  (`RecompositionTraceRecorder`), and finds the statement on the composing
  thread’s stack.
- **Where it works:** Robolectric tests of modules with
  `:core:testing-android` on their test classpath, which is `:app`, every
  `:feature:*`, and `:core:data`. It sees composition only. Work deferred to
  layout or draw (`Modifier.offset { }`, `Modifier.graphicsLayer { }`) is what
  the rule asks for and does not show.
- **Reading `report.md`:** it leads with the comparison when baselines were
  given, then *Hot spots* (a composable whose own state changed three times or
  more in one statement, in one place on screen), then every test, statement by
  statement. A count is a question, not a verdict. A leaf that shows a ticking
  value should run once a tick; the root of a screen should not run because a
  GPS fix arrived. Look for a composable that runs in a statement that has
  nothing to do with it, or once per fix, frame, or keystroke.
  `recompositions.tsv` has the same counts for a spreadsheet or a later
  comparison.
- **Working on one screen:** read `areas/<area>.md` (`feature.hikes`, `shell`,
  `core.ui`), which sums every test that showed that part of the app. *Where
  recompositions start* ranks the composables that read a changed state by how
  many other bodies each dragged along; *What could not be skipped* lists what
  they dragged, with the arguments that differed. For an unstable type such as
  a class with a `var`, a new instance can differ even when its value is equal.
  A lambda can also change when its captures change. `none` means the compiler
  reported no change in the first 20
  arguments it exposes to the tracer. A composition local change can cause
  such a run. Trace the whole tier to include the `:app` journeys where real
  ViewModels drive the screen.
- **Comparing a change:** trace `main` twice and the branch once, and pass
  both `main` files as baselines. `RecompositionComparison` uses their difference
  to estimate how much counts vary between runs. Pin small changes with tests.
- **Pinning what it finds:** a fix earns a test that fails without it.
  `ComposableRunWatch` (`:core:testing-android`) notes the composables under a
  package that run while it is open, for an assertion that a change left part
  of the screen alone (`WalkTimeLeftJourneyTest`). It shares the one tracer a
  process has with the recorder, so a test never sets its own.

---

## Porting use cases from iOS `OpenHikesUITests`

- **One vertical slice at a time:** Write Tier 1 domain tests and Tier 2 Compose
  scenario tests *first* from the matching iOS use cases, then implement the
  Android architecture and UI until green. Do not pre-write failing tests for
  unbuilt slices.
- **Shared fixtures (`:core:testing`):** Reuse the exact bundled fixtures from
  iOS (`ThumseeLoopFast.gpx`, `ThumseeRidgePath`,
  `ThumseeTwinPaths`, `ThumseeLoopTrails`, seeded offline country catalog) in
  pure-JVM `:core:testing` so both pure JVM tests and Android/Compose tests
  assert identical coordinates, distances, elevation profiles, and route-matching
  edge cases.
- **Shared semantic tag vocabulary (`:core:ui`):** Keep kebab-case `testTag`
  constants aligned with iOS accessibility identifiers where concepts match
  (`trail-map`, `map-sheet`, `map-search`, `clear-search-button`,
  `settings-button`, `settings-screen`, `import-gpx-button`, `hike-title-field`,
  `recording-phase`, `recording-point-count`, `offline-country-AT`,
  `offline-maps-search`, etc.) inside a central `OpenHikesTestTags` object in
  `:core:ui`. Enable `Modifier.semantics { testTagsAsResourceId = true }` at
  every Compose root whose tags UiAutomator reads
  ([which do](#the-minified-release-journey-releasetest)): it does not reach into
  another root, such as a dialog’s window.
- **Debug-only launch harness (`LaunchConfig`):** Mirror iOS’s
  `AppLaunchEnvironment` for instrumented runs (in-memory DB, isolated
  DataStore, pre-imported GPX fixture, seeded offline countries, forced
  save/delete failures, simulated offline mode) compiled **only in `debug`
  builds**. `release` builds return `LaunchConfig.Production` with zero test
  hooks compiled in.
- **Port invariants, not iOS workarounds:** Never port tests that only guarded
  SwiftUI/UIKit quirks (e.g., ghost nav-bar height offsets, `.fileImporter` on
  sheets, `isHittable` workarounds); assert the underlying Android/M3 user
  outcome instead.

---

## Static analysis standards

- **Ktlint:** Zero-config formatting gate (`./gradlew ktlintCheck` /
  `./gradlew ktlintFormat`); run before every commit/PR.
- **Type-resolved Detekt 2.0 (`dev.detekt`):** Plain `./gradlew detekt` runs
  syntax-only without type resolution and skips type-aware rules. Wire a root
  aggregate task `./gradlew detektAll` in `build-logic` (`openhikes.lint`) that
  depends on the type-resolved JVM source-set tasks (`detektMain`, `detektTest`)
  and Android variant tasks (`detektDebug` and any registered debug test variant
  tasks), enforcing complexity ceilings, file/function length hygiene, coroutine
  rules, and no wildcard/unused imports.
- **Screenshot-test sources are linted too:** every module with a
  `src/screenshotTest` source set, the watch's included, runs ktlint over it
  (`ktlintScreenshotTestSourceSetCheck` under `ktlintCheck`, which fails on what
  `runKtlintCheckOverScreenshotTestSourceSet` finds, and
  `runKtlintFormatOverScreenshotTestSourceSet` under `ktlintFormat`) and
  type-resolved detekt (`detektDebugScreenshotTest`, under `detektAll`), so CI's
  `verify` needs no extra command. AGP's screenshot suites are neither
  `android.sourceSets` entries nor variant test components, which is all both
  plugins read, so `LintConventionPlugin` wires them itself; its KDoc says how.
  Because that wiring could again go quiet and read nothing, every module's
  `verifyScreenshotTestLintCoverage`, under both `ktlintCheck` and `detektAll`,
  fails when either tool's task does not read a Kotlin file under
  `src/screenshotTest` or a suite's folder, and says how to fix it. The
  screenshot convention plugin (`openhikes.android.screenshot`) applies
  `openhikes.lint` itself, so no module has screenshot tests without both. Previews
  follow the same rules as other code, with one decision in
  `config/detekt/detekt.yml`: `TooManyFunctions` does not count `@PreviewTest`
  functions, because each is one golden named after its function and file, while
  their helpers still count. Fix a finding in place, without renaming a preview
  or changing what it draws, so no golden moves.
- **Android Lint + `com.slack.lint.compose:compose-lint-checks`:** Enforces
  Compose state hoisting, modifier forwarding/reuse, slot rules, missing content
  descriptions, and Android API safety with `warningsAsErrors = true`.
  `:app`'s lint checks its dependencies too (`checkDependencies`), so a string or
  other resource that no module uses fails it (`UnusedResources`); a library's
  own lint cannot see who uses its resources.
- **No silent skips:** CI must verify test tasks actually executed tests
  (including both `test` and `testDebugUnitTest`) and never silently matched
  zero classes. Screenshot tests are checked module by module: every module
  with a `src/screenshotTest` source set, the watch's included, must have run
  some of its own.
- **A hung test run explains itself:** `verify` runs its two test steps under
  `.github/scripts/run-with-hang-dump.sh`, which past a limit prints every test
  JVM's threads twice, ends those JVMs, and so fails the build with its reports.
  The limits and the durations they were chosen from are in the comments of
  `.github/workflows/ci.yml`: a limit has to stay well above a healthy run, and
  the job's own timeout above every limit with the time the dumps take. The
  script, the connected-device guard and the managed emulator wrapper have
  tests of their own, which `verify` runs before the gate and which need only a JDK:
  `python3 -m unittest discover -s .github/scripts -p 'test_*.py'`.
