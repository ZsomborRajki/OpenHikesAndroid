# Testing Strategy & Bootstrap Roadmap

Supporting testing workflow, static analysis wiring, and the completed
bootstrap roadmap for OpenHikes on Android. Enforceable rules and verification
commands live in [AGENTS.md](../AGENTS.md).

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
     push to `main`, in parallel with `verify`. A failing journey or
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

Every other test runs a debug build. Release turns on R8 (full mode) and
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
- **`benchmarkRelease` differs from `release` in three things only:** the debug
  key, `<profileable android:shell="true">`, which the Baseline Profile plugin
  adds for its benchmarks, and a network security config
  (`app/src/benchmarkRelease/AndroidManifest.xml`) that trusts the release
  journey's test anchor, beside Android's own certificate authorities, for
  `tiles.openhikes.app` and `api.open-meteo.com` alone, with cleartext refused
  as everywhere. Its code, R8 rules and resources are release's, plus the
  anchor (`res/raw/release_journey_anchor.der`) and the config. build-logic's
  `ReleaseJourneyConventionPlugin` makes the anchor and the server certificate
  it signs (EC P-256, two years) in `build/release-journey/` whenever that
  folder is empty; the anchor's private key is dropped once it has signed, and
  the server's key goes only into `:releasetest`'s APK, as an asset; the tasks
  that copy it, merge and compress the assets, and package the APK are never
  cached. None of it is in the repository, the key reaches no build cache, and
  nothing prints either. A shipping
  build can never take it: `:app`'s `GooglePlayRecordTest`, which every unit
  test run of `:app` runs, fails when `release`'s merged manifest names a
  network security config or allows cleartext traffic, as
  [google-play.md](google-play.md) tells the Data safety form it has neither,
  and the release workflow's bundle check fails a bundle with the anchor's
  subject or the config's name anywhere in it ([releasing.md](releasing.md)).
- **`:releasetest` drives it from outside.** It is a `com.android.test` module
  (`openhikes.android.test`) with `targetProjectPath = ":app"` that builds only
  its `benchmarkRelease` variant. It is self-instrumenting, so the test process
  lives in its own package and outlives a force-stop of the app, and it runs
  without the Test Orchestrator, whose `clearPackageData` would clear the test
  package's own data. `:baselineprofile` is another module of this kind.
- **What `MinifiedReleaseJourneyTest` does:** grants the app's permissions up
  front, takes the device out of signal (`NoSignal`: airplane mode, Wi-Fi and
  mobile data off, checked through `ConnectivityManager`), replaces GPS with a
  test provider walking north from Thumsee once a second (`WalkingGps`),
  launches the app, and waits until MapLibre has drawn the default style's own
  background across the middle of the map. It starts recording, collects three
  points, sends the app to the background and checks the recording foreground
  service's ongoing notification (`OngoingNotificationDecision`: an ordinary
  ongoing notification without promotion APIs on Android 15 / API 35, and an
  ongoing foreground-service notification on API 36+ without requiring Android
  to grant promotion), returns to the recording screen, pauses and resumes
  (checking the paused controls and collecting another point after resuming),
  stops and saves the hike under a title, and turns the phone on its side and
  back with the hike's details open (the activity is recreated and the back
  stack's route keys are serialized and read back); on its side it waits until
  the map beside the panel shows the hike's line over that background. The
  line can show its base tint (`RouteTint.palette`) or the default elevation
  shading (`RouteShade.scale`) once grades are available. The test closes the
  details via Back, finds the hike in My Hikes, force-stops the app, launches
  it cold, verifies offline map redraw, reopens the saved route from My Hikes
  (verifying its title, rotation/resize, and Back), hosts the app's trail
  widget (`TrailGlanceWidgetReceiver`, found by its manifest name among the
  app's widgets) in an `AppWidgetHost` of its own, picks the hike on the
  widget's setup screen, and waits until the widget's spoken description, the
  only place it gives a title, names it. Any crash the app logged on the way
  fails the journey, even one the next screen hid.
- **What `MinifiedReleaseNetworkJourneyTest` does:** clears the app's data,
  grants its permissions, takes the device out of signal, brings up the closed
  network (below), starts the walking GPS, and launches the app. It waits
  until the middle of the map shows the default style's land
  (`OpenHikesMapLand.Light`), which only a basemap tile from the server draws,
  then until the weather chip reads the served forecast's 12 °C (`12°`, or
  `54°` on a device set to Fahrenheit). The land proves the app fetched the
  tile server's manifest through its manifest client, decoded it
  (`VectorTileArchiveManifest`), adopted the archive it names, asked for tiles
  of that archive through its tile client, and handed them to MapLibre; the
  chip proves the forecast came through the tile client, gzip-encoded as
  Open-Meteo sends it, was inflated by OkHttp's transparent gzip, and decoded
  (`OpenMeteoResponsePayload`). It clears the app again at the end, so the
  manifest it adopted never reaches the other journey. It takes about 10
  seconds on a local emulator. The other clients and sources share the same
  OkHttp, TLS stack and decoding library but are not exercised: the map
  engine's requests (`MapHttpFetcher`, raster and remote styles only), style
  previews, offline country downloads, the square archives the served manifest
  does not list (trails, routes, routing, places, elevation), Overpass,
  Wikidata, Wikimedia Commons, NWS alerts and shared hike links. Nor are
  HTTP/2 (the proxy speaks HTTP/1.1, the real hosts h2) or OkHttp's disk cache
  (every answer is `no-store`).
- **The closed network** (`ClosedNetwork`) is the app's only network during
  that journey. The device stays offline as in the first journey; a VPN of the
  test APK's (`ClosedNetworkVpn`, consent given by app op, so no dialog) is
  set up for the app alone and gives it an online network whose HTTP proxy is
  a server in the test process (`ClosedNetworkProxy`, on loopback) and whose
  every other address leads into the VPN's interface, which nothing answers.
  The proxy opens no connection of its own: it ends a tunnel to a journey
  host itself, with TLS from the build's server certificate, answers what
  `ServedPlan` plans for (the manifest, any tile of the served archive, the
  forecast, sent only gzip-encoded) and refuses the rest with `404` (`406` for
  a forecast request that does not accept gzip), and refuses a tunnel to any
  other host with `403`. Whatever the app sends around the proxy (a DNS query, a
  socket that ignores it) is read off the VPN's interface and dropped. Each is
  logged (`ClosedNetworkLog`), and every failing step says what was served,
  refused, and dropped, so a failure points at the request path or the
  decoding; a passing run logs it under `ReleaseJourney`. Choosing the
  OpenStreetMap raster style during such a run, by hand, shows the map
  engine's requests (`MapHttpFetcher`) refused as `CONNECT
  tile.openstreetmap.org:443 (403)`, with nothing sent around the proxy.
- **Why a VPN, not the global proxy setting.** The app asks for nothing while
  `ConnectivityManager` reports no network with internet
  (`TileNetworkPolicy`), so with the device offline a global
  `settings put global http_proxy` reaches nothing: tried on the API 36
  managed device, the app sent no request at all. With a network, OkHttp
  does follow that setting in a process started after it (it even outranks a
  VPN's proxy), but the device would then be online for real, and anything
  that ignored the proxy would reach the internet. The VPN keeps the device
  offline and catches what ignores the proxy. The certificate has to be in the
  build: release-like builds trust no user certificate, and a managed device
  runs with a read-only system image, whose certificate store a test cannot add
  to.
- **Android's own error dialogs are dealt with at every wait.** A struggling
  emulator's System UI or launcher can raise "isn't responding" over the app,
  and UiAutomator then sees only that dialog's window. Before each look,
  `OpenHikesDevice` checks for the system's error dialog by its resource ids
  (`android:id/aerr_*`, never its words): another process's is dismissed with
  Wait (or Close, for one that keeps stopping) and logged under the
  `ReleaseJourney` tag, and a step that fails later counts the dismissals in its
  message. The app's own dialog, told by its label in the title, fails the
  journey at once, as does one whose title cannot be read or is cut short, and
  two dialogs at once, whose buttons share their ids. The decision
  (`ErrorDialogDecision`) is plain Kotlin in `releasetest/src/journeyRules`,
  which `:core:map`'s unit tests compile, as `:releasetest` runs none of its
  own, and `ErrorDialogDecisionTest` checks it there.
- **They read no server on the internet, but run on the real clock.** The
  minified app keeps no test hooks, so nothing points it at fakes: in the
  first journey, with no signal, it runs its real no-signal path (its tile
  sources refuse to fetch, and MapLibre still calls them), so what the journey
  checks on the map, the style's background and the app's own layers, comes
  from the build alone; in the second, the app asks its real hosts and the
  closed network answers. An outage of `tiles.openhikes.app` or Open-Meteo
  fails neither. The app has no clock seam either, and a
  build that added one would no longer be the one testers install, so the walk
  is the bounded exception to the deterministic-seam rule in `AGENTS.md`: each
  fix carries the device's own time, as a GPS chip's does, the walk is paced by
  it, and the journey checks nothing that depends on the time.
- **Steps live in `OpenHikesDevice`** (in `releasetest/src/device`, which
  `:baselineprofile` compiles too) and find leaves by test tags, which
  Compose exposes as resource ids where a root sets `testTagsAsResourceId` (the
  shell, the widget's setup activity, and `QuestionWindow`). No class of the
  app's is on the test
  APK's classpath, so the journeys keep their own copies of the tags and map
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
  fails the step if it cannot). Its result joins the job summary, and on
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
  says otherwise. **It has not been measured yet;** the numbers belong in that class's
  KDoc. Only a phone's times count for much: an emulator's say at best whether
  there is a difference. It stops when OpenHikes is installed on the device, as measuring
  would delete its hikes.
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
  both `main` files as baselines. Two runs of the same code do not count the
  same: a journey does real work on background threads between the frames of
  Compose’s test clock, so whether two updates land in one frame or two, and
  how many frames an animation gets, differs from run to run. Over every `:app`
  journey, runs of the same code agreed on which composables recompose in a
  test for 98.7% of them and on how often for about 78%, and the largest
  difference for one composable in one test was 12 runs. A machine at load 19
  and at load 56 gave the same figures, so it is the tests’ own thread
  scheduling, not how busy the machine is. Two baselines measure that noise,
  and only a count that lies farther outside both than they lie from each other
  is listed. A change smaller than the noise cannot be told from it: pin one
  with a test instead.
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
  script and the connected-device guard have tests of their own, which `verify`
  runs before the gate and which need only a JDK:
  `python3 -m unittest discover -s .github/scripts -p 'test_*.py'`.

---

## Architectural bootstrap roadmap

The app was bootstrapped in the phases below: Phase 0 for the harness, then
one vertical slice each for Phases 1–24. All of them are complete and the list
is closed: it is the record of how the foundations were built, not a plan and
not a description of the app today. Each entry describes its phase as it
landed, and later work has renamed or replaced some of what an entry names.
Work since Phase 24 is tracked in
[GitHub Issues](https://github.com/ZsomborRajki/OpenHikesAndroid/issues) and
recorded in the git log; never add a phase here.

1. **Phase 0 — Harness & CI skeleton:**
   - Gradle 9.6+ wrapper, AGP 9.5+, JDK 21+ toolchain/CI runtime,
     `libs.versions.toml`, `build-logic` convention plugins.
   - Initial modules: `:app`, `:core:model`, `:core:common`,
     `:core:designsystem`, `:core:ui`, `:core:testing` (pure JVM),
     `:core:testing-android` (Android/Compose).
   - `AndroidManifest.xml` backup/extraction policy (`allowBackup="false"`,
     `dataExtractionRules="@xml/data_extraction_rules"`).
   - Ktlint, type-resolved `detektAll`, Android Lint + Slack Compose lints,
     AGP native `screenshotTest` suite wiring, GitHub Actions CI running
     `ktlintCheck detektAll lintDebug test testDebugUnitTest testDebugScreenshotTestDefaultTestSuite assembleDebug assembleDebugAndroidTest`, and
     passing pure-JVM + Android smoke tests.
2. **Phase 1 — Adaptive Map-First Shell & Settings (Slice 1):**
   - `MaterialExpressiveTheme` (dynamic + outdoor nature fallback).
   - Nav3 `NavBackStack` + adaptive bottom sheet / docked side panel driven by
     the **current app window’s `WindowSizeClass`** (Medium/Expanded width *or*
     Compact height, reacting live to rotation, fold, and split-screen resize).
   - `:core:map` seam with MapLibre Compose + fake test map in
     `:core:testing-android`, `LaunchConfig` debug harness, `:feature:settings`
     backed by Proto DataStore, and Tier 2 + Tier 3 UI/a11y tests matching iOS’s
     launch, orientation/adaptivity, and settings use cases.
3. **Phase 2 — Hike Library, GPX Import & Detail (Slice 2):**
   - Room database (portable entities vs. `HikeLocalState`), GPX 1.1 parser and
     exporter with `RouteBoundary`, `RouteProfile`, grapheme-cluster-safe
     `HikeTitle` / `BoundedText`, `:feature:hikes` (list, search, detail,
     rename, delete with confirmation & atomic stack cleanup, interactive
     elevation profile), and ported Tier 1/2/3 tests using `ThumseeLoopFast.gpx`.
4. **Phase 3 — Recording Engine & Live Updates (Slice 3):**
   - `location` `ForegroundService`, `RecordingFixPolicy`, crash-safe
     `TrackJournal`, `AutoPauseWatch`, Android 16.0-safe Live Updates
     (`Notification.ProgressStyle` + `NotificationCompat.Builder.setRequestPromotedOngoing`),
     `:feature:recording` UI, and deterministic spoofed-track tests.
5. **Phase 4 — OpenHikes Vector Map & Offline Countries (Slice 4):**
   - PMTiles reader + `tiles.openhikes.app` manifest integration in
     `:core:network` / `:core:map`, `:feature:offlinemaps` with `WorkManager`
     downloads, SHA-256 verification, atomic country index in `noBackupFilesDir`,
     and seeded offline-map UI tests.
6. **Phase 5 — Trail Following & Walks (Slice 5):**
   - Pure-JVM directed walk coverage (`TrailWalkCoverage`), DIN 33466 &
     pace-calibrated ETA (`WalkTimeLeft`), `OffTrailWatch`, and spoken
     `JunctionAnnouncer` in `:core:model`.
   - Room v2 walk history + device-local `walk_in_progress_json` (`noBackupFilesDir`)
     and `junction_warnings_enabled` Proto DataStore preference.
   - `TrailWalkController`, `AndroidJunctionVoice`, dual-mode
     `RecordingForegroundService`, and Android 16.0-safe Live Updates following
     mode (with recording outranking following).
   - `:feature:walks` Hike Summary + `WalkOverlayState` map highlight,
     `:feature:hikes` Details/History M3 Expressive tabs & walk controls,
     `:app` Walk Started pill / Time-Left bubble / Junction Warnings toolbar
     button / off-trail & recording-conflict dialogs, and ported Tier 1/2/3 +
     screenshot tests.
7. **Phase 6 — Map Modes & Style Switcher (Slice 6):**
   - Pure-JVM `MapStyleCatalog`, `MapProviderKeys`, `TilePreviewFrame`, and
     `MapAttribution.forMapModes` in `:core:model` (preserving OSMF &
     Thunderforest no-bulk-download invariants and key-gated fallback).
   - Multi-style MapLibre Compose rendering (OpenHikes vector, OpenFreeMap
     Liberty vector, OpenStreetMap raster, plus local-debug-only Stadia &
     Thunderforest raster styles) and `HttpMapStylePreviewProvider` 2×2 tile
     compositing in `:core:map`. (The Stadia Maps and Thunderforest styles and
     `MapProviderKeys` were later removed, #398.)
   - `:feature:map` Map Modes screen (`MapModesRoute`) with horizontal style
     cards, stylized cartographic swatches + live tile previews, Clean Map vs.
     Hiking Routes visual cards, Offline Maps summary row, and accessible linked
     attribution footer.
   - `:app` floating toolbar Map Modes button keeping the live map visible in
     both portrait half-sheet and landscape/tablet side-panel layouts, plus
     ported Tier 1/2/3 & screenshot tests.
8. **Phase 7 — Route Editing (Slice 7):**
   - Pure-JVM route-editing domain (`RouteShape`, `RouteCarriedEnds`,
     `RouteTrim`, `RouteStep`/`RouteSteps`, `RouteEdit`, `RouteTrimLine`,
     `EditedLine`, and `RouteStretchRouter`) in `:core:model`.
   - Room v3 `hike_original_route_chunks` & `route_edit_json`, cascade-safe
     in-place hike updates, atomic `RouteEditStore` (preserving original route
     geometry, updating only recorded walks, and invalidating local elevation
     caches), and active-walk `ROUTE_CHANGED` invalidation across
     `:core:database`, `:core:data`, and `:core:location`.
   - Isolated `RouteEditOverlayState`, cut/kept/stretch/pull MapLibre layers,
     draggable map handles, and non-blocking long-press route pull in
     `:core:map`.
   - `:feature:routeedit` Material 3 Expressive trimmer chart, live figures,
     one-tap *Not on Foot* drive removal, *Change a Stretch* (*Follow Trails*,
     *Straighten*, *Remove*), *Whole Route* actions (*Reverse*, *Out and Back*,
     *Close Loop*, *Start Loop Here*), *Undo*, and *Revert to Original*, wired
     from `:feature:hikes` and `:app` with ported Tier 1/2/3 & screenshot
     tests.
9. **Phase 8 — Trail Maker (Slice 8):**
   - Pure-JVM OSM trail routing graph & draft domain (`TrailGraph`,
     `TrailGraphIndex`, `TrailDraftEngine`, `TrailMakerModels`,
     `TrailGraphSquareFile` `OHGS` v1 binary codec with Liang-Barsky bounds
     clipping, `SquareArchive` manifest support, `HikeTitle.drawn`, and
     bundled iOS graph fixtures `ThumseeRidgePath`, `ThumseeTwinPaths`, and
     `ThumseeLoopTrails`) across `:core:model`, `:core:common`, and
     `:core:testing`.
   - Device-local Room v3 `trail_draft` & `trail_stop_recents` tables in
     `noBackupFilesDir`, cached `HttpRoutingGraphSquareDataSource` (30-day TTL,
     32-file cap, HTTP `200`/`204`/`410`/`429` + in-flight coalescing),
     `OfflineFirstTrailDraftRepository`, `OsmTrailLegRouter`,
     `AndroidStopPlaceSearchSource`, `HikeRepository.saveDrawnTrail`, and
     production `TrailGraphRouteStretchRouter` (upgrading Phase 7 Route Editing
     stretch routing to real OSM trails) across `:core:database`,
     `:core:network`, and `:core:data`.
   - Isolated `TrailDraftOverlayState`, solid/dashed/alternative leg layers,
     time bubbles, draggable numbered stop pins, long-press pin drop with leg
     insertion hit-testing, and fake test renderer hooks across `:core:map` and
     `:core:testing-android`.
   - `:feature:trailmaker` Material 3 Expressive stop list (add, reorder,
     delete, drag, tap-to-inspect), Hiking/Walking/Cycling/Driving modes,
     Follow Paths vs. Straight toggle, alternative path picker, live figures,
     offline/unmatched notices with Retry, place card for dropped pins & placed
     stops, in-tree stop search (My Location, recents, geocoder results), and
     Save Trail naming flow wired into `:app`'s adaptive shell & root floating
     toolbar with ported Tier 1/2/3 & screenshot tests.
10. **Phase 9 — Places Along a Trail (Slice 9):**
    - Pure-JVM places, search, and Wikidata domain (`TrailPlaceSymbol`,
      `TrailPlaceOsm`, `TrailPlaceFact`, `TrailPlaceOrder`,
      `TrailPlaceHolding`, `TrailPlaceCorridorSearch`, `PlaceSquareGrid`,
      `TrailPointQuery`, `PlacesNearbyFrame`, `NearbyPlaceSuggestions`,
      `WikidataPlace`/`WikidataPhoto`, `OHPS` v2 `PlaceSquareFile`,
      `TrailPointDecoding`, `WikidataQuery`/`CommonsPhotoQuery`, GPX `<wpt>`
      `<link href>` OSM round-trip, and bundled `ThumseeLoopPlaces.gpx` fixture)
      across `:core:model`, `:core:common`, and `:core:testing`.
    - Proto DataStore `shows_place_pins` & `hidden_place_symbols`, Room v4
      `trail_points` OSM/facts/Wikidata schema, `HikePlaceStore` (deduplication,
      own-only edit guard, cascade-safe recording draft survival), in-memory
      32-entry `WikidataPlaceLookup`, `noBackupFilesDir` cached
      `HttpPlaceSquareDataSource` & `OverpassPlaceDataSource`,
      `HttpWikidataPlaceSource`, and launch-aware UI test scenarios across
      `:core:datastore`, `:core:database`, `:core:network`, and `:core:data`.
    - `TrailPlacesOverlayState`, `MapCameraTracker`, and interactive MapLibre +
      fake place pins, pale candidate pins, center placement pin, long-press
      drop, and *Search This Area* pill hooks across `:core:map` and
      `:core:testing-android`.
    - `:feature:places` Material 3 Expressive place detail (inline editing,
      OSM/Wikidata facts, Wikipedia extract + CC BY-SA 4.0 license, Wikimedia
      Commons photo + author/license credit dialog, Show on Map, Share, Remove),
      map-pan *Add Place*, *Places Around Trail* (kind chips, reach selector,
      in-place add & card preview, *Search This Area*), *Places Nearby*, and
      live recording place picker wired into `:feature:hikes`,
      `:feature:recording`, `:core:location` (`holdsKeepsakes`), and `:app`
      with Tier 1/2/3 & screenshot tests.
11. **Phase 10 — Photos Along a Trail (Slice 10):**
    - Pure-JVM photo domain & archive codecs (`HikePhoto`, `HikePhotoLicense`,
      `PhotoMatchEvidence`, `OrderedHikePhotos`, `PhotoUnavailableReason`,
      `PhotoCreditPlacement`, `PhotoMapPin`, `ExportedHikeArchive`,
      `PhotoTrailAnchor`, `HikePhotoTimeline`, `RecordedRouteLegs`,
      `HikeWalkPhotoTimeline`, `HikePhotoSearchPlan`, `LibraryPhotoMatcher`,
      `PickedPhotoPlacement`, `PhotoCaptureDate`, `ImageDataFormat`,
      `HikePhotoArchiveBuilder` `.zip` exporter with GPX photo `<wpt>` links &
      `Credits.txt`, and GPX timed photo waypoint parsing) across `:core:model`
      and `:core:common`.
    - Room v5 `hike_photos` with CASCADE on hike deletion and place-unfiling on
      place removal, `DiskHikePhotoStore` (`noBackupFilesDir/hike_photos/`,
      512 px thumbnails, 32 MiB LRU cache, EXIF orientation baking, orphan
      reclamation), lossless `PhotoMetadataCodec` EXIF time/GPS/Commons credit
      stamping,
      `MediaStorePhotoLibraryMirror` (`Pictures/OpenHikes`),
      `HikePhotoImportStore` (disk-first durability, dedupe/refiling, fingerprint
      guard), and 30-minute recording shutter-time anchoring across
      `:core:database`, `:core:data`, and `:core:location`.
    - `TrailPhotosOverlayState`, `PhotoCaptureController`, `HikePhotoStrip`,
      and MapLibre + fake tinted photo pin markers & 4:3 thumbnail callout
      previews across `:core:designsystem`, `:core:ui`, `:core:map`, and
      `:core:testing-android`.
    - `:feature:photos` dark full-screen swipeable gallery viewer (chronological
      paging, Show on Map & tap-to-re-expand, Share, confirmed Delete with
      auto-close on last photo, Commons license credit dialog, unavailable
      recovery views) and *Find Photos of This Hike* discovery (untimed guard,
      since #419, review of system Photo Picker selections, live route-fingerprint refresh,
      sequential import with partial-failure retry).
    - Integrated across `:feature:hikes` (Photos section, *Share Hike with
      Photos* `.zip`, map photo pins persisting across History tab),
      `:feature:places` (place photos, staged Add Place photos, *Places Around*
      / *Places Nearby* card photos, gallery preservation on place removal),
      `:feature:recording`, `:feature:settings` (read-only *Photos* storage
      row), and `:app` (`FileProvider`, `PhotoCaptureHost`, floating camera /
      library controls, full-window landscape gallery mode, and Tier 1/2/3 &
      screenshot tests).
12. **Phase 11 — Library Totals, Sorting & Map Library Lines (Slice 11):**
    - Pure-JVM library ordering, totals, and thinned map-line algorithms
      (`HikeListSort`, `HikeListOrder`, `RouteElevationRevision` /
      `RouteElevationMeasurement`, antimeridian-aware `LibraryFootprint`,
      balanced interval-tree `RecordedClocks`, `LibraryTotals` with same-ground
      overlap deduplication, directed walk climb, and redrawn-trail climb
      withholding, two-pass `LibraryLineOutline` thinning, and
      `LibraryLineHitTest`) across `:core:model`.
    - Proto DataStore `hike_list_sort`, transactional custom ordering on
      `HikeLocalStateDao`, walk-count observation on `HikeWalkDao`, off-main
      `LibraryMetricsStore` (totals sweep, background `Hilliest` elevation
      validation, chunk-hash-cached `LibraryLine` outlines, atomic debug batch
      seeding), and `RouteEditStore` elevation-cache upsert across
      `:core:common`, `:core:datastore`, `:core:database`, and `:core:data`.
    - `MapLibraryLineOverlay`, `buildLibraryLineRenderPlan`, and faded
      oldest-first MapLibre `LibraryLineOverlayLayers` drawn beneath selected
      routes in `:core:map`, plus `:app`'s `MapShellViewModel` selected/library
      line separation, Trail Maker suppression, and map tap-to-open hit-testing
      (disabled during active recording, photo callouts, or selected route
      taps).
    - Material 3 Expressive `HikeLibrarySortBar`, accessible reorder mode with
      pinned active hike, predictive back exit, and scroll-to-top behavior in
      `:core:ui` & `:feature:hikes`; reactive `LibraryTotalsScreen` with
      grouped `LibraryMonthChart`, clickable personal records opening
      `HikeDetailRoute`, error/retry card, and counting/redrawn footnotes,
      verified with Tier 1/2/3, Robolectric journey, and Compose screenshot
      tests.
13. **Phase 12 — Trail Analysis & Route Coloring (Slice 12):**
    - Pure-JVM trail breakdown & route-shading algorithms (`TrailSurface`,
      `TrailDifficulty` SAC T1–T6, `TrailBreakdown`, `TrailBreakdownAnalyzer`,
      `HikeTrailAnalysis`, `RouteColoring`, `RouteShade`, `RouteShadeStretch`,
      `RouteSteepness` with smoothed grade windows & short-run absorption, and
      `RouteShadeBlend` boundary sub-step blending) across `:core:model`, plus
      `FakeTrailGraphProvider` in `:core:testing`.
    - Proto DataStore `route_coloring` (defaulting to `Elevation`), Room v6
      persisted `surfaceMetersJson` / `difficultyMetersJson` columns with
      revision-checked `HikeRepository.saveTrailBreakdowns` and route-edit /
      revert clearing in `RouteEditStore`, cache-only
      `RoutingGraphSquareDataSource.readCachedRegion`, and bounded 24-region
      `ArchiveTrailGraphProvider` corridor completeness across `:core:datastore`,
      `:core:database`, `:core:network`, and `:core:data`.
    - Blended GeoJSON `ShadedRouteLineLayer` and per-shade
      `ShadedArrowheadLayers` layered over selected hikes and Trail Maker drafts
      in `:core:map` while preserving route draw order and line patterns.
    - Material 3 Expressive `TrailSurfaceSection`, `TrailDifficultySection`,
      `RouteColoringPicker`, and `RouteShadeKey` in `:core:ui`; Hike Detail
      off-main OSM breakdown analysis & capsule bar cards with coverage
      footnotes, Route Style *All Hikes* shared *Color By*, Trail Maker
      cache-only difficulty shading (`TrailDraftShadingController`) & *On the
      Map* card (with `Elevation` disabled and explanatory note), and
      `MapShellViewModel` off-main steepness / difficulty route shading across
      `:feature:hikes`, `:feature:trailmaker`, and `:app`, verified with Tier
      1/2, Robolectric journey, and Compose screenshot tests.
14. **Phase 13 — Elevation Enrichment (Copernicus WorldDEM-30) (Slice 13):**
    - Pure-JVM Copernicus DEM grid & route-fill domain (`ElevationSquare`,
      `ElevationPost`, `ElevationPostPlace`, `ElevationCredit`,
      `ElevationSquareGrid` covering all six latitude bands, antimeridian wrap,
      and bilinear interpolation; `RouteElevationRequest` pause-end-pinning
      sampling; `RouteHeightSamples` distance-weighted, pause-safe
      interpolation; `ElevationFailure`, `ElevationFetchResult`,
      `RouteElevationSource`, `HikeElevationFill`, `ElevationArchiveSource`,
      and `OfflineFileRole.ELEVATION`) across `:core:model`, `OHEL` v1 binary
      `ElevationSquareFile` codec and `LaunchConfig.elevationScenarioName` in
      `:core:common`, and `FakeRouteElevationSource` in `:core:testing`.
    - `VectorTileArchiveManifest.json` elevation archive entry and
      `HttpElevationSquareDataSource` (`noBackupFilesDir/elevation_squares`
      256-file 30-day LRU cache, dimension validation, HTTP `200`/`204`
      sea-level/`410` single-retry/`429` cooldown, bounded concurrency, and
      in-flight coalescing) in `:core:network`.
    - `DownloadedElevationSquares` served from `OfflineCountryArchives` (newest
      build wins on overlap) with same-build catalog top-up in
      `OfflineCountryReconciler` / `DefaultOfflineCountryRepository`,
      offline-first `ElevationSquareLibrary` (64-square cap),
      `LaunchAwareRouteElevationSource` (`ui_test_elevation=seeded|refused|withheld`),
      and atomic cascade-safe `HikeRepository.fillHikeElevation` updating
      portable route chunks and `hike_local_state` climb/descent caches in
      `:core:data`.
    - Material 3 Expressive `ElevationPlaceholderCard` in `:core:ui`; Hike
      Detail automatic one-time DEM enrichment & reading/empty placeholder;
      `MapShellViewModel` `RouteElevationRevision`-keyed steepness re-shading;
      Trail Maker 2 s debounced `TrailDraftElevationController`, live
      climb/descent header figures (`TrailMakerRouteHeader`), climb-adjusted
      travel times & alternative time bubbles, steepness shading masking
      degraded legs, unlocked `Elevation` coloring option, and saving drawn
      trails with interpolated heights; and verbatim Copernicus WorldDEM-30
      attribution in Settings About across `:feature:hikes`,
      `:feature:trailmaker`, `:feature:settings`, and `:app`, verified with
      Tier 1/2, Robolectric journey, and Compose screenshot tests.
15. **Phase 14 — Offline Maps Elevation Data Toggle & Per-Country Add/Remove Offers (Slice 14):**
    - Pure-JVM optional-extra domain (`OfflineCountryExtra`,
      `OfflineCountryOffer`, `InstalledCountryRecordSerializer` backward-safe
      strict decoding, `OfflineFileRole.isElevation` / `isOptional`,
      `OfflineCountry.files(withDetail, withElevation)` / `byteCount`,
      `OfflineCountriesState.includesElevation`, `recovering`, `isSettled`,
      `wants`, `addition`, `removal`, `filesToRetry`, and
      `UserSettings.offlineCountriesElevationData`) across `:core:model`.
    - Proto DataStore `offline_countries_elevation_data` (defaulting to `true`)
      in `:core:datastore`, seeded `"downloaded"` launch scenario (`SI` with
      *Extra Detail*) across `:core:network` and `:core:data`, and
      non-destructive *Extra Detail* / *Elevation Data* switch handling in
      `DefaultOfflineCountryRepository` / `OfflineCountryReconciler` (one-tap
      `extendCountry` / `trimCountry`, mandatory-only `bringGainedFiles`,
      recovering-country offer & start suppression, abandoning dropped staged
      files on smaller retries, ending retries cleanly when switches turn off
      or server moves past an installed build, and pruning already-installed
      `pending.json` entries at launch).
    - Material 3 Expressive *Elevation Data* toggle card beneath *Extra
      Detail*, `"Downloaded with elevation"` / `"Downloaded without elevation"`
      row status copy, and whole-sentence per-country Add/Remove offer buttons
      in `:feature:offlinemaps` (plus elevation-aware Hike Detail offline
      dialog sizing in `:feature:hikes`), verified with Tier 1/2/3, Robolectric
      journey, and Compose screenshot tests.
16. **Phase 15 — Community: Curated OSM Trails & Wikimedia Commons Photos (Slice 15):**
    - Pure-JVM curated-trail and Wikimedia Commons domain (`CommunityIdentity`,
      `CommunityOrigin`, `CommunityListing`, `CuratedTrail`, `CuratedTrailFacts`,
      `TrailWaymark`, `CuratedTrailNotice` / `Outage` / `Outcome`,
      `TrailCellGrid`, `CuratedTrailQuery`, `CuratedTrailAssembler`,
      `CommunityQueryPolicy`, `CommonsTrailPhoto`, `CommonsTrailPhotos`,
      `CommonsAreaPhotos`, `CommonsAreaPhotoGroup`, `PhotoCreditPlacement`,
      `OHTC` v1 `TrailCellFile`, `CuratedTrailOverpassDecoder`,
      `CuratedTrailTags`, `CommonsDate`, and `CommonsPhotoQuery`) across
      `:core:model` & `:core:common`, plus `FakeCuratedTrailSource` /
      `FakeCommonsPhotoSource` in `:core:testing`.
    - Room v7 `imported_from_listing_id` + index on `hikes` in `:core:database`;
      shared `OverpassRetryDeadline`, offline-country `-trails-<build>.pmtiles`
      (`DownloadedTrailCells`), R2 `trails-<build>/11/<col>/<row>.bin`
      `HttpTrailCellDataSource`, ≤40 km `HttpOverpassCuratedTrailDataSource`,
      and single-flight `CommonsRequestGate` + `HttpCommonsPhotoSource` in
      `:core:network`; offline-first `OfflineFirstCuratedTrailSource`,
      `LaunchAwareCuratedTrailSource` / `LaunchAwareCommonsPhotoSource`
      (`ui_test_community=curated|commons|empty|offline|rate_limited|unavailable|partial`),
      `CommunityStagingManager`, and transactional `CommunityImportStore` with
      partial-photo retry & library totals exclusion in `:core:data`.
    - `CommunityOverlayState`, `MapLibreCommunityLayers` (thinned trail lines,
      active preview route, head pins with saved badge, and area Commons photo
      thumbnail pins/clusters), `MapCameraTracker` zoom-eligibility tracking,
      and `PendingTrailPlanDestination` handoff to Trail Maker across
      `:core:map`, `:core:testing-android`, and `:feature:trailmaker`.
    - New `:feature:community` module with `CommunitySessionStore`,
      `CommunityBrowseScreen` (live area name, OSM attribution, Saved badge,
      outage/empty states), `CommunityTrailPreviewScreen` (Copernicus DEM
      elevation enrichment & scrubbing, OSM trail analysis, progressive Commons
      photo strip, waymark/trail facts, direct toolbar `+` and full-width import
      with partial-photo retry), dark full-screen `CommunityPhotoViewerScreen`
      (portrait/landscape credit placement, license dialog, `FileProvider` share),
      `CommonsPhotoDetailScreen` (*Plan a Trail Here*, *Show on Map*, Share),
      and `CommonsPhotoGroupScreen` cluster grid — wired into `:app`'s Material
      3 Expressive *My Hikes* / *Community* segmented home sheet, *Search This
      Area* pill & dismissible notice overlay, and Nav3 routes, verified with
      Tier 1/2, Robolectric journey (`CommunityJourneyTest`), and Compose
      screenshot tests (`CommunityScreensScreenshotTest`).
17. **Phase 16 — Recording Trail Matching, Barometric Elevation & Route Review (Slice 16):**
    - Pure-JVM HMM Viterbi trail matcher (`TrailMatcher`, `TrailMatcherRouting`
      with Yen’s k-shortest simple paths, `TrailMatcherLegs`,
      `TrailMatcherModels`, `TrailGraphCorridor.gapBridgingCoordinates`),
      `RecordingElevationFilter` (barometric deltas + 0.02 slow GPS anchoring),
      `RecordingTrailContext`, `RecordingTrailNames`, `RouteReviewSection`,
      reversible `RouteAssembly` / `RouteCheck`, piece-aware
      `RouteTrimLine.metersMatching`, `RecordingPreparation.prepareForSave`, and
      trail/city/loop-aware grapheme-safe `RecordingTitle` across `:core:model`
      & `:core:common`.
    - Room v8 `hike_raw_route_chunks` table & DAO in `:core:database`; atomic
      raw-trace & `RouteEdit(assembly, notOnFoot)` persistence in
      `RecordingDraftStore`, `RouteEditStore.markRouteChecksLooked`, and
      `ArchiveTrailGraphProvider.prefetchAround` in `:core:data`.
    - `AndroidBarometerFeed` (`Sensor.TYPE_PRESSURE`),
      `RecordingDistanceEvidenceSource`, sliding-window
      `RecordingLiveTrailMatcher` (background z12 square prefetch, snapped live
      polyline while keeping `pointCount` equal to accepted GPS fixes, live
      `currentTrail` + stale dimming, and Stop-time gap-corridor matching with
      optional distance corroboration), and barometric auto-pause elevation
      gating in `:core:location` plus fakes in `:core:testing-android`.
    - Material 3 Expressive live trail context banner (`RecordingTrailLine`) in
      `:feature:recording`, Hike Detail *Check Route* notice card
      (`HikeRouteCheckNoticeCard`) in `:feature:hikes`, dashed orange focused
      check highlight (`focusedCheckSegments`) in `:core:map`, and Edit Route
      *Sections to Check* (`RouteChecksCard`) + *Looks Good*
      (`RouteLooksGoodButton`) reversible Trail / GPS / Alternative review with
      map bounds focusing and handle anchor preservation in `:feature:routeedit`,
      verified with Tier 1/2, Robolectric journey
      (`RecordingTrailMatchingJourneyTest`), and Compose screenshot tests.
18. **Phase 17 — Shareable Walk Photo Card (Slice 17):**
    - Pure-JVM walk share geometry, metrics, and layout domain
      (`WalkShareRouteShape` antimeridian-safe & pause-splitting unit-square
      projection, walk-scoped `WalkShareFigures` with directed climb and
      route-changed omission, `WalkShareOfferedPhotos` ordering walk photos
      first while excluding place-only and Wikimedia Commons licensed copies,
      `WalkShareLayout` edge/wordmark clamping, horizontal center snapping,
      1–4 figure menu ordering, TalkBack step/center/region rules, JSON
      round-trip sanitization, and `WalkSharePhotoFrame` aspect-fill zoom/pan
      clamping) plus grapheme/byte-safe `GpxExporter.shareCardFileName` across
      `:core:model` & `:core:common`.
    - Proto DataStore `walk_share_layout_json` persistence and
      `UserSettingsRepository.setWalkShareLayout` across `:core:datastore`,
      `:core:data`, and `:core:testing-android`.
    - `WalkShareRoute` (`HikeScopedRoute`) and shared `OpenHikesTestTags` in
      `:core:ui`, Material Symbols (`TrendingDown`, `Speed`,
      `FormatListBulleted`) in `:core:designsystem`, and full-window adaptive
      hosting in `:app` (`OpenHikesApp` / `ShellNavigationHostState`) preserving
      the chosen photograph, framing, and editor state across portrait ↔
      landscape rotations while hiding map chrome underneath.
    - Walk Summary *Share* top-bar action and full Walk Share flow in
      `:feature:walks`: Material 3 Expressive *Choose a Photo* picker (device
      Photo Picker + eligible hike photos grid), single-pass unconstrained
      clamped layout editor (`WalkShareEditablePhoto`, `WalkShareEditableBox`,
      `WalkShareCanvasComponents`) isolating active drag/pinch gestures to leaf
      composables with yellow center-snap guide, dashed selection outline,
      floating dark tonal `WalkShareBoxControls` pill (*Card*/*Text*/*Line*,
      *White*/*Trail*, and 1–4 *Figures* menu), full TalkBack positioning &
      zoom actions with spoken ninth announcements, and off-main
      `WalkShareCardRenderer` / `DefaultWalkShareCardExporter` rendering
      `1080 px`-wide JPEGs shared via `FileProvider` — verified with Tier 1/2,
      native-graphics pixel renderer tests, Robolectric E2E journey
      (`WalkShareJourneyTest`), and Compose screenshot tests
      (`WalkShareScreenScreenshotTest`).
19. **Phase 18 — OpenHikes Terrain & Dark Map Styles (Slice 18):**
    - Pure-JVM map style catalog and on-device relief pipeline across
      `:core:model` & `:core:common`: `OpenHikes Dark`, `OpenHikes Terrain`,
      and `OpenHikes Terrain Dark` (`MapStyleId`, `MapStyleCatalog`,
      `MapChrome`, `OpenHikesVectorPaletteId`, `MapReliefStyle`), Copernicus
      WorldDEM-30 `MapAttribution.forOpenHikesTerrain`, `Mercator` inverse
      helpers, `ElevationSquarePosts` / `ElevationMosaic` antimeridian-wrapping
      bilinear DEM sampling with partial coverage survival, `ReliefSmoothing`
      per-row latitude-adaptive Gaussian & 3-pass broad running-mean smoothing,
      `ReliefHeights` seam-free z11–z14+ shared tile grids, `ReliefShading` NW
      315°/45° fine + broad hillshade (`LIGHT`, `DARK`, `DARK_OVERLAY`),
      `ReliefContours` marching-squares saddle-disambiguated contours with
      metric (100/50/20/10 m) & imperial (400/200/80/40 ft) steps, and
      deterministic `ReliefContourFigures` chessboard placement.
    - Offline-first relief squares engine across `:core:network` & `:core:data`:
      disk-cached `ElevationSquareDiskCache`, partial-tolerant
      `ElevationSquareDataSource.readCachedSquares` / `fetchAvailableSquares`
      with HTTP 410 retirement refresh, and `DefaultReliefSquaresSource`
      (country archives → disk cache → remote, 32-square & 24-tile LRU caches
      invalidated on `archiveRevision`, per-square in-flight coalescing, and
      UI-test offline guard).
    - Native MapLibre Compose terrain, contours & palettes in `:core:map`:
      explicit `OpenHikesCartoLightPalette`, `OpenHikesTerrainLightPalette`,
      and `OpenHikesDarkPalette`; `OpenHikesReliefTileRenderer` (256×256
      bilinear-cropped relief shading PNGs + 512×512 curved `drawTextOnPath`
      haloed contour figure PNGs); `OpenHikesReliefResourceProvider`
      (`openhikes-relief://shade` & `labels` with provisional revalidation for
      partial tiles); `OpenHikesReliefContourTileProvider` (`CustomGeometrySource`
      GeoJSON contours); and strictly ordered `OpenHikesVectorStyleLayers`
      (ground fills → shading → contours → contour figures → water/buildings/
      roads/boundaries/paths/ridges/cliffs/POIs).
    - Material 3 Expressive Map Modes swatches & summaries, offline-country
      eligibility across all four OpenHikes styles (`supportsOfflineCountries`),
      unit-aware `MapOverlayState.distanceUnit`, and zero-overhead map-matched
      `OpenHikesMapChromeTheme` floating map controls (preserving system theme
      on dialogs and pinned palettes in previews) across `:core:designsystem`,
      `:core:ui`, `:feature:map`, `:feature:offlinemaps`, `:feature:hikes`, and
      `:app` — verified with Tier 1/2 (373 JVM + 492 Android/Robolectric tests),
      native-graphics tile renderer tests, Robolectric E2E journey
      (`MapModesJourneyTest`), and Compose screenshot tests (88 goldens).
20. **Phase 19 — Weather on Map & Forecast Sheet (Slice 19):**
    - Pure-JVM weather domain across `:core:model` & `:core:common`: WMO 4677
      `WeatherConditionCode` / `WeatherIcon`, `WeatherCredit` (Open-Meteo
      CC BY 4.0), `WeatherSnapshot`, `WeatherConditions`, `WeatherWind`,
      `WeatherUvIndex`, `WeatherFeel`, `WeatherDaylight`, `WeatherToday` /
      `WeatherForecastDay` cross-timezone & DST day boundaries,
      `WeatherAlerts` (`Active` / `Clear` / `Unavailable`), `WeatherSubject` &
      `WeatherFocus` (active recording pin precedence & 25 km trail radius),
      `WeatherRequestState` (8-entry LRU, owed-movement throttling, 5 s → 30 s
      → 2 m → 15 m backoff), `WeatherAlertWatch` (pass-scoped retraction &
      64-entry cap), WCAG 4.5:1 verified `WeatherSky` palettes,
      `WeatherTemperatureSpan` / `WeatherTemperatureColor`, `WeatherSunPath` &
      pure-astronomy `SolarCivilDusk`, strict SI `WeatherReadingCodec`,
      `OpenMeteoResponseDecoder`, and `WeatherLaunchScenarios`
      (`seeded|alerts|stale|arctic|unavailable`), plus pure-JVM and Android
      fakes in `:core:testing` and `:core:testing-android`.
    - Keyless `HttpOpenMeteoWeatherDataSource` honoring `TileNetworkPolicy` in
      `:core:network`; atomic `noBackupFilesDir` `FileWeatherReadingStore`,
      locality-only `AndroidWeatherPlaceNameSource`,
      `LaunchAwareWeatherReadingSource`, `AndroidWeatherAlertNotifier`, and
      serialized actor `DefaultWeatherRepository` (cold-launch restore,
      concurrent per-subject refreshes, single-deadline timer, and alert
      deduplication) in `:core:data`.
    - 15 Material Symbols weather drawables in `:core:designsystem`;
      `WeatherDetailRoute`, kebab-case `WEATHER_*` tags, single-rounding
      `WeatherReadingFormatter`, and `WeatherForecastClock` in `:core:ui`.
    - New `:feature:weather` module with leaf-isolated `WeatherBadgeSlot` /
      `WeatherBadge` (staleness deadline dimming + matched TalkBack copy) and
      Material 3 Expressive `WeatherDetailScreen` (pinned sky backdrop,
      no-scroll top & full footer Open-Meteo attribution, hero, 12-hour hourly
      strip, 7-day thermal gradient range bars with 200% font-scale reflow,
      Feels Like & UV spectrum paired tiles, Canvas wind compass rose, Canvas
      daylight sun-arc card with remaining light & civil dusk, weather detail
      context tiles, severe warnings, honest status/age card, and retryable
      unavailable state); plus `:feature:settings` About *Weather Data* credit
      and `:app` adaptive sheet / landscape side-panel wiring with recording /
      walk / trail focus coordination — verified with Tier 1/2, Robolectric E2E
      journey (`WeatherJourneyTest`), and Compose screenshot tests
      (`WeatherScreensScreenshotTest`).
21. **Phase 20 — Unified Map Search (Personal Hikes, OSM Trails by Name & Places) (Slice 20):**
    - Pure-JVM name folding, memoized library ranking, query gating, and
      circle-bounded OSM title search across `:core:model`, `:core:common`, and
      `:core:testing`: `HikeNameMatch` (NFKD case-, diacritic-, and
      width-insensitive prefix-first matching shared with
      `OfflineCountryDirectoryBuilder`), memoized `displayTitle` `HikeSearch`,
      committed-echo gating `SearchQueryPolicy` / `SearchQueryAction`,
      `MapPlaceSuggestion` / `MapSearchFailure` / `MapSearchResult` /
      `MapPlaceSearchSource`, `CommunityTitleRequest` /
      `CuratedTrailTitleAnswer`, 25–50 km `CommunityQueryPolicy.titleSearchArea`
      & `isEquivalentRegion`, antimeridian-safe `CuratedTrailAssembler.reachesCircle`
      & `drawnInOrder`, tag-first `TrailCellFile.namedCandidatesIn`,
      `MapSearchLaunchScenarios`, and pure-JVM `FakeMapPlaceSearchSource` /
      area-aware `FakeCuratedTrailSource`.
    - Offline-first 3-tier `OfflineFirstCuratedTrailSource.trailsMatching`
      (downloaded offline countries → disk-cached trail squares → remote R2
      squares, never calling Overpass, caching matched routes in memory for
      instant preview, reporting `isMissingSquares` on partial reads) and
      region-biased `AndroidMapPlaceSearchSource` (with global fallback and
      `TileNetworkPolicy` offline classification) +
      `LaunchAwareMapPlaceSearchSource` (`ui_test_map_search=seeded|offline|throttled|empty|unavailable`)
      in `:core:data`.
    - Shared Material 3 Expressive `PlaceSearchRow`, `HikeRow(showDeleteButton)`,
      and `MAP_SEARCH_*` test tags in `:core:ui`; `MapCameraTracker` settled
      region / title-search circle helpers in `:core:map`;
      `CommunityTitleSearchController` wired into `CommunitySessionStore`
      (moved-map re-query, missed-square retry, synchronous edit invalidation,
      debounce flush, and preview resolution without opening the Community tab)
      in `:feature:community`; and `HikeSearch`-backed filtering in
      `:feature:hikes`.
    - Material 3 Expressive `MapSearchResultsPane` (*Your Hikes*, *Community
      Hikes* with Saved badges & OSM credit, *Maps* places, *Search Maps for
      “…”* fallback row, and *Near Here* Community trails) and
      `MapSearchFailureDialog` in `:feature:map`; wired into `:app` via
      `HomeSearchViewModel` and `HomeSheetHost` with IME Search submission,
      committed-query echo suppression, map camera framing (`FitBounds` /
      `MoveTo`), `WeatherRepository.focusOnPlace` coordination, and sheet
      detent lowering to reveal the map — verified with Tier 1/2, Robolectric
      E2E journey (`UnifiedMapSearchJourneyTest`), and Compose screenshot tests
      (`MapSearchResultsScreenshotTest`).
22. **Phase 21 — Hike Reminders & Dusk Warnings (Slice 21):**
    - Pure-JVM hike reminder and safety warning domain in `:core:model`:
      `HikeReminderPolicy`, `DuskWatch` (once-per-walk civil dusk crossing
      `now < civilDusk && finishAt > civilDusk` with polar-summer & post-dusk
      silence), `StillnessWatch` (15-minute running stillness pause suggestion),
      `HikeReminderKind` / `HikeReminderUrgency` / `HikeReminderAction` /
      `HikeReminderPayload` / `HikeReminder`, `HikeWarningState` (proposal,
      commitment, dusk expiration, refused-post retraction, and independent
      permission-free in-app off-trail departure watch), `OffTrailWatch.retractReport`,
      and `PausedMovementWatch.spend` / `dropOwedReminder` / `refund` (replaying
      subsequent samples and drops on refused notification delivery).
    - Notification delivery, background actions, and unified reminder
      orchestration in `:core:location`: dual-channel
      `AndroidHikeReminderNotifier` (`openhikes_hike_safety_alerts` high
      importance vs. `openhikes_hike_reminders` default importance, delayed
      `LONG_AUTO_PAUSE` coroutine scheduling & cancellation, unit/locale/time-zone
      `HikeReminderFormatter`), `HikeReminderActionHandler` & internal
      `HikeReminderActionReceiver` executing background `Pause` / `Resume`
      notification buttons without launching UI, and single-authority FIFO
      `DefaultHikeReminderController` enforcing recording-over-walk precedence,
      one-shot ON→OFF preference sweeps, foreground authorization reconciliation,
      and refused-post refund/retraction; plus `FakeHikeReminderNotifier` in
      `:core:testing-android` and Hilt test modules.
    - Integrated into `DefaultRecordingController` / `RecordingLifecycleSupport`
      / `RecordingAutoPauseSupport` / `RecordingRecoverySupport` (switching to
      `RecordingEnergyProfile.PausedWatch` when paused with reminders active and
      stopping GPS completely when disabled or permission-refused, 15-minute
      stillness pause suggestion, and 30-minute long auto-pause reminder),
      `DefaultTrailWalkController` / `TrailWalkRuntimeState` /
      `TrailWalkRecoverySupport` (paused walk movement reminders in either
      direction, off-trail notification + in-app `OffTrailQuestionDialog`
      parity, and pace-calibrated civil dusk warnings via
      `WeatherRepository.daylightForWalk` returning `WalkDaylight` with the
      matched snapshot’s time zone),
      `MainActivity.onStart()` foreground authorization reconciliation, and
      updated *Hike Reminders* summary copy & screenshot goldens in
      `:feature:settings` — verified with Tier 1/2 (`DuskWatchTest`,
      `StillnessWatchTest`, `HikeReminderModelsTest`, `HikeWarningStateTest`,
      `OffTrailWatchTest`, `DefaultHikeReminderControllerTest`,
      `AndroidHikeReminderNotifierTest`, `HikeReminderActionHandlerTest`,
      `RecordingRemindersIntegrationTest`, `TrailWalkRemindersIntegrationTest`),
      Robolectric E2E journey (`HikeRemindersJourneyTest`), and Compose
      screenshot tests.
23. **Phase 22 — Map Activity Capsule (Slice 22):**
    - Pure-JVM capsule visibility, precedence, and stale-answer prompt domain
      in `:core:model`: `MapActivity` (`Recording` / `Walk`),
      `CapsulePauseControl`, `MapActivityCapsuleControls`,
      `MapActivityCapsulePolicy` (recording always outranks walking; stands down
      when the activity’s own screen is on top; hides Pause before a recording
      session starts and hides Stop/Pause during `RECOVERING`/`SAVING`/`FAILED`),
      `AskedWalkKey`, `RecordingStopPromptState`, `WalkEndPromptState`, and
      consumed `ActivityEnding` / `ActivityEndingEvent` outcomes.
    - Walk instance keying (`TrailWalkSessionState.walkStartedAtEpochMillis` &
      `activeWalkKey`) across `:core:location` and `FakeTrailWalkController` in
      `:core:testing-android`.
    - Shared Material 3 `ActivityStopDialogs` (`RecordingStopSaveDialog`,
      `RecordingStopConfirmDiscardDialog`, `RecordingDiscardConfirmationDialog`,
      `WalkEndConfirmationDialog`, `WalkEndRefusedDialog`,
      `WalkPhaseRefusedDialog`, `WalkPermissionIssueDialog`) and
      `ACTIVITY_CAPSULE_*` semantic test tags in `:core:ui`, unified across
      `:feature:recording` (adding explicit second confirmation for *Discard*
      from the name dialog and stale-session protection in `RecordingViewModel`),
      `:feature:hikes`, and `:app`.
    - Material 3 Expressive floating `MapActivityCapsule` /
      `MapActivityCapsuleSlot`, `MapActivityCapsuleCoordinator`, and
      `ShellActivityCapsuleDialogs` in `:app`: layout-phase positioning directly
      above `AttributionPill` over the bottom sheet (portrait) and bottom-start
      beside the side panel (landscape/tablet), leaf-isolated `StateFlow` stats
      and 1 Hz tabular clocks that unsubscribe when hidden or on the activity’s
      own screen, toolbar Record button stepping aside during active recording,
      return-to-activity status tap, atomic draft-owned route removal on
      discard, and Hike Detail / Walk Summary navigation on save/end — verified
      with Tier 1/2 (`MapActivityCapsulePolicyTest`,
      `MapActivityCapsuleCoordinatorTest`), Robolectric E2E journey
      (`MapActivityCapsuleJourneyTest`), and Compose screenshot tests
      (`MapActivityCapsuleScreenshotTest`).
24. **Phase 23 — First-Run Contextual Tips (Slice 23):**
    - Pure-JVM tip queues, audience policy, launch gating, and map placement
      domain in `:core:model`: nine pinned-ID tips (`FirstRunTip`) across three
      ordered queues (`FirstRunTipQueue`: `MAIN`, `RECORDING`, `MAKER`) plus
      standalone `OFFLINE_MAPS`, `FirstRunTipsState`,
      `FirstRunTipsStorageSnapshot`, `TipLaunch` (`LIVE` / `FRESH` / `OFF`,
      disabling tips by default under UI testing and whenever storage fails),
      `CreationTipsAudience` (retiring `RECORD_HIKE` and `MAKE_TRAIL` together
      for existing hikers, ignoring `isRecording` drafts, and persisting
      `isNewHiker` when a hiker begins their first hike from the map toolbar),
      and `MapTipPlacement`.
    - `LaunchConfig.showsTips` and debug-only `ui_test_tips` intent override in
      `:core:common` & `:app`; device-local `first_run_tips.proto` /
      `ProtoFirstRunTipsStore` stored in `noBackupFilesDir/datastore/first_run_tips.pb`
      (or isolated cache file under `FRESH` UI tests) propagating read failures
      in `:core:datastore`; serialized FIFO `DefaultFirstRunTipsRepository` in
      `:core:data` and `FakeFirstRunTipsRepository` in `:core:testing-android`.
    - Material Symbols `TouchApp` & `AltRoute` in `:core:designsystem`; shared
      Material 3 Expressive `FirstRunTipCard` & `FirstRunTipPresentation`
      (tonal surface container with optional directional speech-bubble pointer,
      control-matched icon badge, `48dp` Close button, map tap absorption, and
      `200%` font-scale wrapping) plus `MAP_TIP` / `firstRunTip*` tags in
      `:core:ui`.
    - Integrated across `:app` (`MapShellViewModel` post-seed library
      observation, leaf-isolated `MapTipOverlaySlot` pointing at Record, Make a
      Trail, and Search This Area while adapting to `OpenHikesMapChromeTheme`
      and side-panel/sheet geometry, plus `CommunityTabTipSlot` below the home
      tab picker), `:feature:recording` (`ADD_PLACE` waiting for the first GPS
      fix), `:feature:places` (`PLACES_NEARBY` retiring `ADD_PLACE`),
      `:feature:map` (standalone `OFFLINE_MAPS`), and `:feature:trailmaker`
      (`MAKER_MAP_STOPS` & `MAKER_ROUTE_CHOICE` replacing the always-on gesture
      hint) — verified with Tier 1/2 unit tests, Robolectric E2E journey
      (`FirstRunTipsJourneyTest`), and Compose screenshot tests
      (`FirstRunTipsScreenshotTest`).
25. **Phase 24 — Home Screen Trail Widget & Quick Settings Tile (Slice 24):**
    - Pure-JVM widget & control domain in `:core:model` & `:core:common`:
      pause-boundary-preserving `TrailWidgetLineDecimator` (prioritizing longest
      paused leg ends within the point budget while ensuring omitted pauses
      still break solid runs), `SharedTrailSnapshot`,
      `SharedRecordingSnapshot`, `SharedWeatherReading` (canonical Celsius,
      3-hour expiry, subject-matched to `Hiker` / `Trail(hikeId)` / `Place`),
      `TrailWidgetPolicy` (recording always outranks selected & pinned trails;
      pinned widgets never fall back to the selected trail; ordered metric
      candidates with compact/medium/large limits), read-only navigation
      `TrailWidgetDeepLink` (`openhikes://hike/<id>`, `openhikes://recording`),
      antimeridian-safe `TrailWidgetProjection`, `HikeRecordingControlState` /
      `QuickSettingsToggleOutcome`, `EmptySessionDiscardResult`, and strict
      schema-v1 `WidgetSnapshotCodec`.
    - Atomic SHA-256-keyed device-local `FileWidgetSnapshotStore` under
      `noBackupFilesDir/widget/` with reactive `snapshotVersion`,
      `WidgetUpdateDispatcher`, and `WidgetWeatherPublisher` (conflated
      non-loading publishing into `DefaultWeatherRepository`, keeping the corner
      during `Loading`, clearing on `Unavailable`/`Idle`, and scheduling expiry
      refreshes) in `:core:data`; `FakeWidgetSnapshotStore` &
      `FakeWidgetUpdateDispatcher` in `:core:testing-android`.
    - Live snapshot publishers & single-authority Quick Settings control in
      `:core:location` & `:feature:recording`: `RecordingWidgetSync` (start,
      first point, 15 m throttled trace updates + redraws, pause/resume, fail,
      clear), `TrailWalkWidgetSync` (45 s throttled + lifecycle walk progress &
      live fix matching the walked hike without overwriting a different selected
      trail, with recording-gated redraws), `QuickSettingsRecordingCoordinator`
      (settling cold recovery, foreground Activity start handoff for Android 16+
      while-in-use location eligibility, walk-end confirmation handoff, direct
      save for walked recordings, lock-verified `discardSessionIfEmpty` for
      empty recordings, and foreground keepsakes discard prompt), and
      `RecordingEntryCoordinator` stop-prompt handoff into `RecordingViewModel`
      + `RESUMED` lifecycle gating in `RecordingScreen`.
    - Shared `TrailWidgetFormatter` (delegating to `HikeMetricsFormatter` &
      `WeatherReadingFormatter` without repeating distance in TalkBack speech)
      and `WIDGET_CONFIG_*` tags in `:core:ui`.
    - Native Jetpack Glance `TrailGlanceWidget` / `TrailGlanceWidgetReceiver`
      (observing pin preferences, snapshot revisions, distance unit, and
      `WidgetRefreshSignal` inside live sessions), anti-aliased topographic-grid
      `TrailWidgetBitmapRenderer`, reconfigurable Material 3 Expressive
      `TrailWidgetConfigActivity`, `TrailWidgetSnapshotCoordinator`,
      `GlanceWidgetUpdateDispatcher` + WorkManager `TrailWidgetExpiryWorker`,
      read-only `openhikes://` navigation routing in `MainActivity` /
      `OpenHikesApp`, non-exported `QuickSettingsCommandActivity` trampoline +
      `QuickSettingsCommandRelay` for trusted foreground commands, and
      lock-screen-gated `HikeRecordingTileService` Quick Settings tile in `:app`
      — verified with Tier 1/2 unit/Glance/Tile tests, Robolectric E2E journey
      (`TrailWidgetJourneyTest`), and Compose screenshot tests
      (`TrailWidgetScreenshotTest`).
