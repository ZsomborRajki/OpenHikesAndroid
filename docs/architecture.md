# Architecture Reference

Supporting architectural detail for OpenHikes on Android. Enforceable rules,
toolchain pins, and settled decisions live in [AGENTS.md](../AGENTS.md).

---

## Module layout

Vertical feature slices on top of focused core modules, modeled on
`android/nowinandroid`:

```text
OpenHikesAndroid/
├── build-logic/                 # Gradle convention plugins (composite build)
├── gradle/
│   └── libs.versions.toml       # Single dependency & plugin catalog
├── app/                         # Composition root, MainActivity, Nav3 host,
│                                #   adaptive map shell, debug launch harness,
│                                #   Google Play in-app review behind AppReviewPrompt
├── core/
│   ├── model/                   # Pure JVM: Hike, HikeWalk, TrailPoint,
│   │                            #   RouteProfile, RouteBoundary, coordinates,
│   │                            #   tile/offline manifest models (zero Android deps)
│   ├── common/                  # Pure JVM: Coroutine dispatchers, Clock,
│   │                            #   Result/error types, geometry, GPX codecs,
│   │                            #   grapheme-safe HikeTitle/BoundedText utilities
│   ├── designsystem/            # MaterialExpressiveTheme, color schemes,
│   │                            #   typography, motion tokens, reusable M3E chrome
│   ├── ui/                      # Shared hiking UI components (HikeRow, elevation
│   │                            #   profile plot, stats rows, map overlays/controls,
│   │                            #   full-screen photo viewer, shared OpenHikesTestTags)
│   ├── database/                # Room database(s), DAOs, local-vs-portable entities
│   ├── datastore/               # Proto DataStore for user settings
│   ├── network/                 # OkHttp clients, PMTiles range reader, manifests,
│   │                            #   Overpass/tile network policy
│   ├── data/                    # Repositories (single source of truth), GPX
│   │                            #   import/export, file stores, orphan sweeps
│   ├── location/                # Location feed abstraction, FGS recording engine,
│   │                            #   crash-safe TrackJournal, AutoPauseWatch,
│   │                            #   motion sensors, RecordingFixPolicy,
│   │                            #   Live Updates controller
│   ├── map/                     # Map surface contract + MapLibre Compose adapter,
│   │                            #   PMTiles/offline country source, route renderers
│   ├── wearable/                # The only Play services module: Wearable Data
│   │                            #   Layer MessageClient behind WearableMessageLink
│   ├── testing/                 # Pure JVM: TestClock, TestDispatchers, domain &
│   │                            #   repository fakes, bundled GPX/graph fixtures
│   └── testing-android/         # Android/Compose: TrailMapHost fake, Robolectric
│                                #   & Compose UI helpers (depends on :core:testing)
├── wear/                        # Wear OS companion app and composition root:
│                                #   phone-recording mirror, tile, ongoing activity,
│                                #   own recording and its WorkManager retry
│                                #   (depends on :core:model, :core:common,
│                                #   :core:wearable only)
├── releasetest/                 # Test-only module: UiAutomator journeys that
│                                #   drive the installed, minified :app build
│                                #   (benchmarkRelease) from their own process
└── feature/
    ├── community/               # Community trail browse/search, trail preview &
    │                            #   import, Wikimedia Commons area photos & viewer
    ├── hikes/                   # Hike library (list, sort, search, GPX import),
    │                            #   hike detail (stats, rename/delete, walk
    │                            #   controls, export), route style, library totals
    │                            #   & History
    ├── map/                     # Map Modes sheet (styles, hiking-routes toggle),
    │                            #   map search results pane, searched-place sheet
    ├── offlinemaps/             # Country/region catalog, Extra Detail & Elevation
    │                            #   Data toggles, download & storage management
    ├── photos/                  # Full-screen hike photo viewer, device-library
    │                            #   photo discovery & import
    ├── places/                  # Trail place detail & creator, Places Around
    │                            #   Trail, Places Nearby, recording place picker
    ├── recording/               # Live hike recording screen, pause/resume/stop/
    │                            #   discard flows, auto-pause UI, live places/photos
    ├── routeedit/               # Route trimmer chart, stretch edits (snap/reverse/
    │                            #   loop/revert), trail-matching review checks
    ├── settings/                # App settings (units, recording & Live Updates,
    │                            #   offline/photo storage, auto-save, About)
    ├── trailmaker/              # Interactive trail planner (stop search & list,
    │                            #   path-snapping routing, elevation/coloring, save)
    ├── walks/                   # Finished walk summary, shareable walk photo card
    │                            #   picker, editor & exporter
    └── weather/                 # Floating map weather badge, hike & place forecast
                                 #   detail (hourly, daily, wind, daylight, alerts)
```

---

## Storage, backup & device-transfer layout

Android Auto Backup defaults to enabled and includes Room databases, DataStore
files, and internal app files. In addition, on Android 12+ (`targetSdk >= 31`),
`android:allowBackup="false"` disables cloud backup but still permits direct
device-to-device (D2D) transfers unless explicitly excluded.

From Phase 0, configure `app/src/main/AndroidManifest.xml` with:
- `android:allowBackup="false"`
- `android:dataExtractionRules="@xml/data_extraction_rules"`

Rules for `res/xml/data_extraction_rules.xml` and on-disk storage:
- **`<cloud-backup>`:** Exclude all domains (`root`, `file`, `database`,
  `sharedpref`, `external`, `device_root`, `device_file`, `device_database`,
  `device_sharedpref`) so a hiker’s private library, preferences, and local
  drafts are never automatically uploaded to cloud backup.
- **`<device-transfer>`:** Exclude all device-bound state — active recording
  drafts (`TrackJournal`), `HikeLocalState` (walk progress, draft ownership,
  offline claims, local paths), and offline country PMTiles archives plus their
  atomic index. Until an explicit portable-only transfer story exists, exclude
  the entire app from `<device-transfer>` as well; if portable hike data is ever
  opted into local D2D transfer, isolate `HikeLocalState` in a separate Room
  database file excluded from `<device-transfer>`.
- **No-backup directory:** Store non-transferable files (offline country PMTiles
  archives, atomic offline index, `TrackJournal` files, tile/routing caches,
  map tiles kept with hikes, first-run tip retirement, the map's last
  viewpoint, which says roughly where the hiker has been, Google Play's last
  "no" to OpenHikes Pro, and the trail Background Trail Tracking is armed for,
  `datastore/armed_trail.pb`) in `Context.noBackupFilesDir` (or cache dir where
  appropriate) as defense in depth alongside `dataExtractionRules`.
- **Map tiles kept with hikes (*Auto-Save Tiles*):** `FileKeptTileStore`
  (`:core:data`) keeps them in `noBackupFilesDir/kept-map-tiles/`: each tile once
  under `tiles/<source>/<z>/<x>/<y>.tile`, and each hike's claims in
  `claims/<hex hike id>.claims`, one `<source> <z> <x> <y>` line per tile. No
  Room table, so a schema reset or a library that reads empty cannot touch
  them. A tile is written to a temporary file, synced and renamed; a claim is
  appended and synced after its tile, and `load()` drops claims whose tile is
  missing and sweeps tiles no claim holds. The rules (`KeptTileRules`,
  `KeptTileCorridor`, `KeptTileClaims`, `KeptTileSource` in `:core:model`) are
  iPhone's: a 1.5 km corridor around the route, cut at pauses; 3,000 tiles a
  hike; claims per source, tile and hike, shared by overlapping hikes. Deleting
  a hike or its recording draft releases its claims, and a saved or reverted
  route edit releases those outside the new corridor
  (`KeptTileAwareHikeRepository`, inside `DurableLibraryHikeRepository`'s
  refusal and only on a durable launch); a tile goes only when no hike claims
  it. A released hike keeps nothing more, even from a tile queued before the
  delete, until it is selected again and the library still holds it; an edited
  route keeps nothing outside its new corridor. Nothing lets go of tiles
  because a library read lacks their hike. Only the hiker's
  *Delete All Saved Tiles* or a hike's delete button removes them otherwise;
  *Clear Map Cache* never does. A write needs 200 MB of free space beyond the
  tile, and Stadia's kept tiles stay within 45 MB together
  (`KeptTileQuota.STADIA`: Stadia's 100 MB a device, less all MapLibre's
  ambient cache could hold of Stadia's tiles; Map Modes never writes a
  Stadia sample to disk); a refused
  or failed write leaves the map drawing from the network as before, and a
  delete that fails says so and leaves the amount showing what is left. The
  maps whose tiles are kept are exactly the catalog entries with
  `keepsBrowsedTiles`: OpenHikes (in all four palettes, which share one tile
  set), and the Pro styles Stadia Outdoors, Stamen Terrain and Thunderforest
  Outdoors; a style added later keeps nothing unless its entry says so. A Pro
  style's tiles are kept and served only while `MapStyleCatalog.renderable`
  lets that style draw: while OpenHikes Pro is locked they are neither kept
  nor answered, and never answer another style's requests, but they stay on
  the device and in the Storage amount, and draw again when Pro comes back.
- **Schema changes never drop the library:** both Room schemas are exported
  to `core/database/schemas/` and frozen (see *Settled decisions* in
  `AGENTS.md`). Release builds carry migrations only (`OpenHikesMigrations`);
  debug builds add the destructive fallback. `OpenHikesDatabases` builds the
  portable and device-local databases together, and the first use of either
  opens both files. If either cannot be opened (no migration path, a newer
  version, a schema identity mismatch, a disk error, a file SQLite reports
  corrupt), both files are closed untouched and the launch runs on in-memory
  stand-ins. Neither of the framework helper's two ways of deleting a file is
  open to it: `allowDataLossOnRecovery = false` stops the retry-then-delete,
  and `KeepingCallback` answers SQLite's corruption report by closing the file
  rather than deleting it, so a report while opening turns the launch temporary
  as well.
  `LibraryStorage` (`:core:common`) answers `TEMPORARY` for such a launch, and
  the map shell shows *Saved Hikes Unavailable*. The empty stand-in is no
  evidence any hike is gone, so every consumer that reconciles against the
  library asks `LibraryStorage.isDurable()` first and leaves alone what it
  would otherwise delete: the orphaned-photo sweep is skipped, photos go to a
  folder of their own in the cache, the recording engine records into its
  journal alone and keeps a stopped recording there, untouched, for the first
  launch that can save it (see below), Health Connect is neither filed with
  nor written to, the Trail widget's selected and pinned snapshots and the
  launcher's recent-hike shortcuts are left as they are, a paired watch is
  offered no trail and its trail check goes unanswered, and *Back Up Library*
  and *Restore Library* say the saved hikes can't be opened, and the first-run
  tips do not take the hiker for a new one. Nor is a hike added to the
  stand-in, where it would look saved and be gone at the next launch: GPX and
  hike-archive imports, shared links, community trails and Trail Maker saves
  are refused, each saying so. A recording is the exception, because a hike
  under way cannot wait for a fixed library: `DefaultRecordingController`
  starts, pauses, resumes and recovers it from the `TrackJournal` alone, with
  no draft and no orphan sweep, and offers no photo or place, which would have
  no hike to join. Stop finishes the journal as it always does (end, pauses,
  the name asked for or the one the save would take) and then keeps it rather
  than saving: `stop` answers `RecordingKeptException`, the state carries
  `KeptRecording`, the recording screen, the map's Stop, the Quick Settings
  tile and the watch each say the hike is kept. A hike can still be recorded,
  one at a time: Stop keeps it on the device rather than saving it, no new
  recording starts until it is saved or the hiker discards it, and the first
  launch that opens the library saves it once, as the Stop that kept it would
  have, before anything can start a recording and without the rating prompt.
  That save is the interrupted-recording recovery that runs at launch and
  before every start, exactly as it saves a Stop the process died during: the
  same hike, recorded walk, History entry and Health Connect filing. A stopped
  hike's journal is left byte for byte as it is by every later temporary
  launch (a recording still under way is resumed and appended to, as on any
  launch), and by every recovery that cannot save it (a draft that cannot be
  written, a journal that cannot be read): that keeps it as `KeptRecording`
  waiting for `SAVE_RETRY`, tried again at the next launch, the next start and
  the hiker's *Try again*. Nothing but its save or the hiker's *Discard*
  overwrites or deletes it, and `TrackJournal.start` refuses to. The kept
  hike's card on the recording screen shows its name, date, distance and time,
  shares it with *Share GPX File* (the file its save will make, built from the
  journal by `RecordedHike.gpx` and written by `prepareGpxShareFile` into the
  share cache, the library untouched) and deletes it with *Discard* behind a
  question that names it. A save marks the journal saved (`markSaved`) before
  deleting it, so a journal whose deletion fails is let go of at the next
  launch, never saved again over the hiker's rename or deletion. SQLite's corruption report later in a launch
  that opened the files on disk closes the file and fails that launch's
  database work like any other error; nothing deletes it. The full list lives
  in `LibraryStorage`'s KDoc.
- **Hiker-driven library backup:** With Auto Backup and D2D off, the only way a
  library leaves the phone whole is *Settings → Back Up Library*, which writes
  one zip to a document the hiker picks (`CreateDocument`); *Restore Library*
  reads one back (`OpenDocument`). No account, no server. The format
  (`LibraryArchiveLayout`, version 1) is:
  - `library.json`: `{"format":"openhikes-library","version":1,…}`. A reader
    refuses a file without one and stops at a newer `version`.
  - `hikes/<n>/hike.json`: one `ArchivedHike` per finished hike, holding the
    `hikes` row (titles, route style, `RouteEdit`, surface and difficulty
    breakdowns), the current, original, and raw routes as point lists with
    `RouteBoundary`, provenance, and motion kept, places, finished walks, and
    photo metadata.
  - `hikes/<n>/photos/<k>.<ext>`: photo originals, named by
    `ArchivedPhoto.file`. Folder and file names are counters, never ids or
    titles.
  - Never written: `HikeLocalState`, recording and Trail Maker drafts, track
    journals, offline archives, and a photo's photo-library asset id.
  - Restore merges by hike id. A hike already in the library stays exactly as
    it is, so restoring twice adds nothing. Child ids another hike owns get
    fresh ids. Each hike commits in its own transaction after its photos are
    written. The archive is staged under `cacheDir` by a bounded single-pass
    reader (`LibraryArchiveReader`). It caps entries, hikes, photos, per-entry
    bytes, and total decompressed bytes, also capped by free space. Records go
    through `LibraryArchiveSanitizer`, which applies GPX import's text, point,
    and coordinate bounds.

## Health Connect (`:core:data`)

*Save Hikes to Health Connect* writes each hike recorded on this device as one
hiking session (route, distance, elevation gain, pause segments), off by
default and write-only. Every rule sits above the `HealthConnectGateway` seam
(`PlatformHealthConnectGateway` over `androidx.health.connect:connect-client`,
bound alone in `HealthConnectModule` so test graphs swap in
`FakeHealthConnectGateway`):

- `HealthConnectAwareHikeRepository` files each finished recording (switch on),
  route edit, revert, and deletion with `HealthConnectHikeExport` before the
  change commits, so a process ended in between still leaves it owed.
- Filings live in the device-local `health_connect_export` table and outlive
  their hike so a deletion can still remove the session. Every record carries a
  client record ID derived from the hike's ID and a version per filing, so a
  retry or an edit replaces the session instead of adding a second one.
- Owed writes and removals are retried from `MainActivity.onStart`; a refusal
  owes nothing more. The rationale `activity-alias` Health Connect requires
  opens the privacy policy (see *Privacy policy, terms & support page*), which
  lists exactly what a session carries.

## OpenHikes Pro & Google Play Billing

One monthly subscription (`ProSubscription.PRODUCT_ID`,
`app.openhikes.pro.maps.monthly`, base plan `monthly`, `P1M`) unlocks the styles
`MapStyleCatalog` marks `requiresPro`: OpenHikes Dark, OpenHikes Terrain Dark,
Stadia Outdoors, Stamen Terrain, and Thunderforest Outdoors. The layers, from
Play to pixels:

- **Seam (`:core:common`):** `SubscriptionStore` asks what the account owns,
  what the product's offers are, launches a purchase, acknowledges one, and
  streams purchase updates, in plain value types (`StorePurchase`,
  `StoreSubscriptionOffer`, `StoreAnswer`). `ProOfferSelection` picks what the
  paywall sells: the `monthly` base plan's auto-renewing `P1M` price, or a free
  trial offer on that plan ending in the same price. Nothing else is sold.
- **Play (`:app` only):** `PlayBillingSubscriptionStore` is the only code that
  imports `com.android.billingclient` (Play Billing Library 9, pending
  purchases on, automatic service reconnection), bound alone in the release
  source set's `BillingModule`. It launches the purchase flow over the screen
  in front (`ScreenInFront`, shared with the rating prompt), queries
  subscriptions with suspended ones included, and answers "unavailable" when
  the phone has no Play Store (checked before connecting, so no connection is
  attempted), Play billing is missing, or a UI-test launch is running. It
  connects at every foreground and not only once the hiker touches Pro:
  purchases also arrive outside the app (a promo code redeemed in the Play
  Store, a resubscription from Play's subscription center, a new phone), and
  Play refunds and revokes any purchase not acknowledged within three days.
  The debug source set's `BillingModule` binds `LaunchGrantedSubscriptionStore`
  instead: Play, unless the debug-only `ui_test_grants_pro` launch extra
  (`LaunchConfig.grantsPro`) grants Pro for a manual check. Release has no
  reader for it, and `ReleaseProGrantContractTest` fails if `src/main` or
  `src/release` ever names it. `TestBillingModule` / `AndroidTestBillingModule`
  bind `FakeSubscriptionStore`, which owns nothing: a test that picks a Pro
  style grants it (`ownsPro()`, `FakeProEntitlementRepository.subscribed()`).
- **Entitlement (`:core:data`):** `ProEntitlementRepository` turns Play's
  answers into `ProEntitlement` (`ENTITLED`, `NOT_ENTITLED`, `UNKNOWN`) and the
  paywall's `ProStatus`. A purchase grants Pro only once `PURCHASED` and not
  suspended (an account hold or pause locks it; a grace period keeps it);
  `PENDING` is shown, never granted. Unacknowledged purchases are acknowledged,
  and retried on every refresh until Play takes it. Answers are applied in the
  order they were asked, so a slow old answer never overwrites a newer one.
  Refreshes run from `MainActivity.onStart`, when the paywall opens, and after
  every purchase update, which covers restore on a new install, renewals,
  revocations, and refunds. A purchase sheet that never reports back ends
  after `PURCHASE_OUTCOME_TIMEOUT_MILLIS` (ten minutes) by reading what the
  account owns, and Restore ends it at once, so Subscribe and Try Again never
  stay disabled until the process dies. A failure (Play unreachable, a
  transient error, no Play Store) is never an answer: it is never remembered,
  gives way to Play's next real answer, and while nothing is known this run it
  locks, except that a failed check keeps waiting when Play said "yes" within
  `UNANSWERED_GRACE_MILLIS` (three days). So nobody but a recent subscriber can
  hold the `UNKNOWN` window open by keeping Play from answering. Offline is not a
  failure: Play answers from its own cache. An account on hold gets no Subscribe button, only the line that its
  payment needs fixing and Google Play's subscription page.
- **Memory (`:core:datastore`):** Play's last real answer
  (`ProEntitlementMemoryStore`, `noBackupFilesDir/datastore/pro_entitlement.pb`,
  excluded from backup and device transfer): a "no", or the time of a "yes".
  A relaunch after a "no" starts locked and asks no billed provider for a tile
  before Play answers; a "yes" only lets a failed check wait out its grace, and
  never unlocks a launch by itself. Until the memory is read, `entitlement`
  emits nothing.
- **Gate (`:core:model`):** `ProEntitlement.allows(style)` and
  `tapAction(style)`. `UNKNOWN` allows drawing a stored Pro style (the last
  answer was not a "no") but makes its Map Modes card wait. Every place that
  turns `UserSettings.mapStyleId` into a drawn style goes through
  `MapStyleCatalog.renderable(id, keys, entitlement)`: `MapBasemapCoordinator`,
  `MapShellViewModel`, `MapModesViewModel`, `OfflineMapsViewModel`,
  `HikeDetailViewModel`, `RouteStyleViewModel` (the ground under the line's
  swatches), `WalkShareViewModel` (the share card's dark look), and
  `MapLibreTrailMapRenderer`'s `resolveMapStylePlan`, which gates again on the
  entitlement it collects itself, so a keyed tile URL cannot reach MapLibre
  without Pro whatever id a caller hands it. The map's backdrop, country
  outlines, status bar and floating chrome follow the drawn style, never the
  stored one, so a locked dark choice draws the light map in light chrome.
  The stored choice is never overwritten, so a lapsed style comes back with
  Pro. The widgets and the watch draw no basemap, and a library backup carries
  no settings, so none of them can restore a Pro style.
- **Screens (`:feature:map`, `:feature:settings`):** Map Modes locks a Pro card
  (`MapStyleTapAction.UNLOCK`) and opens `ProPaywallRoute`, which the shell
  raises to the expanded detent; billed Pro previews load only for a
  subscriber. A stored Pro choice the hiker cannot draw stays their selected
  card, locked, and `MapModesUiState.lockedChoice` adds one line under the
  cards saying the free map is shown until they subscribe; the card of the map
  actually drawn is not marked selected. Choosing a free map replaces the
  stored choice. Nothing else tells them: no dialog, no banner over the map,
  nothing at launch. The paywall lists `MapStyleCatalog.proStyles(keys)`
  with each style's Map Modes name and summary, so it sells exactly what the
  gate locks and nothing a build without keys cannot draw. Its price, renewal
  terms, the line that everything else stays free (Google Play asks for
  whether a subscription is required, with no action needed to read it) and
  Subscribe, with any message about buying, stay pinned under that
  scrolling list in the sheet and the side panel; where pinning them would
  leave less than a whole feature row of list, they lead the screen and the
  list follows. The choice is made in one measure pass from the offer as it is
  now against the room at rest (the expanded sheet, which the sheet hands its
  content as `LocalRoomToExpand`), so the sheet moving never changes it and a
  message arriving re-decides it at once (`PaywallBody`). Settings' OpenHikes
  Pro row always shows: it opens the paywall, or Google Play's subscription page
  (`ProSubscription.manageUrl`) for a subscriber.

Adding a Pro style (such as a Stadia satellite style) is a catalog entry with
`requiresPro = true` and its key slot, its `MapStyleId`, name and summary
strings, attribution, and swatch; the gate, paywall, and Map Modes follow.

---

## Shared domain & server formats (aligned with iOS OpenHikes)

Keep core hiking semantics aligned across iOS and Android unless an explicit
decision diverges them:

- **Title bounding (`HikeTitle` / `BoundedText`):** Mirror iOS’s `HikeTitle`
  rule in pure-JVM `:core:common` using extended grapheme cluster segmentation
  (`java.text.BreakIterator.getCharacterInstance()`, which implements Unicode
  UAX #29 extended grapheme clusters on JDK 20+ and Android ICU without pulling
  any `android.*` dependency into `:core:common`): trim surrounding whitespace,
  cap at **128 extended grapheme clusters** and **512 UTF-8 bytes**, and
  truncate strictly on whole extended grapheme cluster boundaries so 128
  four-byte emoji fit within 512 bytes and flags, combining marks, or ZWJ
  sequences are never split. Apply to user-entered titles, renamed titles, and
  imported GPX track names including the filename stem fallback.
- **Shared public infrastructure & archive formats:**
  - `tiles.openhikes.app` `manifest.json` (basemap + extras PMTiles archives;
    HTTP `410` triggers manifest refresh).
  - `countries/manifest.json` and per-country/region PMTiles archives (ISO 3166
    area codes; US/CA/RU split by state/province/region; z14 base + z15 *Extra
    Detail*; verified by byte length + SHA-256 before atomic move into place).
    Every download also takes the area's day hikes (`trails`), trail graph
    (`routing`), and places (`places`) squares with no switch, and *Elevation
    Data* adds its heights (`elevation`); the routing-graph, place, trail-cell,
    and elevation sources read those squares before their disk caches and the
    server, and an installed area brings a file its same build gains at the next
    catalog read.
  - `routing` PMTiles graph archives (`TrailGraphSquareFile` format).
  - `routes` PMTiles hiking-routes archives (`RouteSquareFile`, `OHRS` v1):
    four levels of squares (4°, 1°, 0.5° and 0.25°, archive zooms 7, 9, 10
    and 11), each a tile at its own row and column, listed under `routes` in
    the tile server’s `manifest.json`. Never part of an offline country.
  - Standard GPX 1.1 import/export (one hike per track, places as waypoints,
    `<trkseg>` preserved as `RouteBoundary`).
  - Single-hike `<stem>.zip` archive shared with photos (iOS `HikeArchive`):
    `<stem>/<stem>.gpx`, `<stem>/Photos/photo-N.<ext>` originals linked from
    photo waypoints by relative `<link href>`, and `Credits.txt` for Commons
    copies. Android also writes `Credits.json` (each credited file's path,
    author, license name and link, Commons page, and SHA-1), which iOS neither
    writes nor reads; a restore reads it first and falls back to either app's
    `Credits.txt` layout (`HikeArchiveCredits`). The library import restores it
    through a bounded, staged reader (`HikeArchiveReader`) that never writes an
    entry under its own name.
- **Offline country ownership:** Own downloaded PMTiles through an atomic index
  file beside the archives (never a Room query on map render threads). An
  unreadable index sweeps nothing; filenames from the network are validated
  against a strict safe-filename allowlist before touching the filesystem.
- **Privacy policy, terms & support page:** published at `openhikes.app` from
  the OpenHikesWeb repository, one page per document for both apps:
  `https://openhikes.app/privacy/`, `/terms/` and `/support/` in English, and
  `/<lang>/privacy/` and so on in each other language the site publishes
  (`LegalLinks`, `:core:model`). Settings’ *About* rows and the Health Connect
  rationale open the page in the language the app’s strings are shown in,
  which `legalPages()` (`:core:ui`) reads from the `app_language_tag` string
  each translation sets to its `locales_config.xml` tag, so Android’s own
  resource resolution (per-app language, regions, Portugal or Brazil) decides
  it. `docs/privacy-policy.md` and `docs/terms.md` are the Android record (see
  *Documentation ownership* in `AGENTS.md`); OpenHikesWeb checks its
  translations against the English headings and dates.

---

## Map & offline tiles (`:core:map`)

- **Engine:** MapLibre Native / **MapLibre Compose** (`org.maplibre.compose`)
  renders OpenHikes’s PMTiles vector tiles, custom Carto/outdoor styles,
  on-device shaded relief and contour overlays, Waymarked-style hiking-route
  overlays, and offline country archives natively on GPU.
- **Terrain styles (shaded relief & contours):** Android’s *OpenHikes Terrain*
  and *OpenHikes Terrain Dark* styles do not raise a 3D terrain surface when
  the camera pitches; the map remains flat. Instead, `OpenHikesVectorBaseLayers`
  inserts `OpenHikesReliefLayers` strictly above ground fills and beneath water,
  buildings, roads, paths, and POIs, compositing three 2D relief layers derived
  on-device from Copernicus WorldDEM-30 elevation squares (`ReliefSquaresSource`,
  online or from offline country archives):
  - **Shaded relief overlay (`OpenHikesReliefShadingLayer`):** A `RasterLayer`
    (`openhikes-relief-shading`, from z11 with source tiles up to z15) served
    in-process over `openhikes-relief://shade/...` by
    `OpenHikesReliefResourceProvider` and `OpenHikesReliefTileRenderer`.
  - **Contour lines (`OpenHikesReliefContourLayers`):** Plain and index
    `LineLayer`s (`openhikes-relief-contours-plain` and
    `openhikes-relief-contours-index`, from z12 with canonical tiles up to z16)
    backed by a `CustomGeometrySource` (`OpenHikesReliefContourTileProvider`)
    in the active distance unit.
  - **Contour labels (`OpenHikesReliefContourLabelsLayer`):** Zoom-pinned
    `RasterLayer` bands (`openhikes-relief-contour-labels-z13`..`z16`, from z13
    with canonical tiles up to z16) served in-process over
    `openhikes-relief://labels/...`, drawing curved, haloed contour elevation
    figures aligned with the contour line source.
- **Hiking Routes:** drawn by the app from the `routes` squares as MapLibre
  line and symbol layers (a `CustomGeometrySource` whose tiles wait for every
  square they overlap), in Waymarked Trails’ look figure for figure, over
  whichever map is chosen and under the OpenHikes maps’ points of interest.
  Over a map drawn dark (OpenHikes Dark and Terrain Dark, read from the style
  drawn, never the phone’s theme) the international, national and local lines
  lie on a thin light casing so they keep 3:1 against the ground
  (`HikingRoutesStyle.OverDarkMap`); a light map draws Waymarked’s figures
  unchanged. Squares are kept in the app’s cache directory and drawn offline
  once seen; the layer is never auto-saved or downloaded with a country.
- **Names on the OpenHikes maps:** one `SymbolLayer` (`openhikes-name-labels`)
  over a label source composed on-device from the basemap and extras tiles
  (`OpenHikesLabelTileComposer`): places, water, summits, passes and huts in
  the app language (`name:<language>`, then `name`), with heights in the
  chosen units. Its glyphs are drawn from the phone’s own sans-serif font in
  process (`openhikes-glyphs://`, `OpenHikesGlyphResourceProvider`), so names
  show offline and no font server is called. The OpenHikes maps’ layers stack
  in the order `OpenHikesVectorLayerSlot` lists, names on top.
- **Seam:** Expose `MapCameraState`, `MapOverlayState`, `MapInteractionEvents`,
  and `TrailMapHost` from `:core:map`. In JVM/Robolectric UI tests,
  `:core:testing-android` binds a lightweight semantic fake exposing
  `testTag("trail-map")` and observable camera/overlay state.
- **Provider & network policy:** Respect tile provider terms (never
  bulk-download OSMF raster tiles; OpenHikes map downloads by country). Split
  network requests into:
  - **Interactive** (user viewing the map) — allowed on cellular, blocked when
    offline or under Data Saver.
  - **Speculative** (offline country downloads & prefetching) — unmetered/Wi-Fi
    only, paused under Battery Saver or elevated thermal status.
- **Render-thread discipline:** Never perform synchronous disk I/O or network
  calls on map render threads; decode and prepare route polylines off the main
  thread.
- **Map engine requests:** MapLibre's own HTTP loader cannot name the app (it
  sends `MapLibreNative/1.0` and refuses any other `User-Agent` at the version
  we ship), so nothing goes out through it. `OpenHikesMapResourceProvider`, the
  one `MapResourceProvider` `MapRuntimeConfigurator` hands MapLibre, takes
  every request: the `openhikes-relief://` and `openhikes-glyphs://` ones are
  answered in process, and every web request (OpenStreetMap, OpenFreeMap,
  Stadia Maps, Thunderforest tiles, styles, TileJSON, sprites, glyphs) is
  fetched by `MapHttpResources` through `MapHttpFetcher`, on a client derived
  from the `@TileOkHttpClient` (the OpenHikes `User-Agent`, no cache) with
  MapLibre's own timeouts (30 s to connect, no read, write or call
  timeout). That client has no HTTP cache, so what it fetches is stored only in
  MapLibre's ambient cache (and, for kept tiles, `BrowsedTileKeeper`'s store),
  and adds no third store to what `KeptTileQuota.STADIA` counts.
  `MapHttpResources` does what MapLibre's loader did, read from its source: one
  request per request asked; a copy MapLibre drew while still fresh revalidated
  only once it expires; validators on every revalidation; statuses and caching
  headers read as MapLibre reads them (401/403 a refusal, 429 a rate limit, a
  failed connection a lost connection; `must-revalidate` kept, `no-cache` not a
  flag); a *not modified* answer for a drawn copy whose server says
  `must-revalidate` answered in full instead, since MapLibre Compose's
  `NotModified` cannot carry the flag; styles, TileJSON, sprites and glyphs
  asked again on MapLibre's own schedule (`http::errorRetryTimeout`, never
  before a server's `Retry-After` or `x-rate-limit-reset`); a tile asked once;
  at most 20 in flight, MapLibre's low-priority revalidations after everything
  else (`MapRequestSlots`); and a request MapLibre drops cancelled, whether it
  waits or downloads. Nothing is sent while interactive requests are not
  allowed: `TileNetworkPolicy.decide` is read live immediately before every
  request (the policy's `WhileSubscribed` flow only wakes a waiting request),
  and a held request goes out by itself once they are. It asks nothing of a
  host only keyed maps use (Stadia Maps, Thunderforest) unless one of them
  passes `MapStyleCatalog.renderable`, checked again immediately before each
  request goes out. MapLibre's log lines, which can name a request's URL, go
  through `KeyRedactingMapLogger`, so no provider key reaches logcat. One
  thing MapLibre's loader did is not done: it kept an answered style, TileJSON,
  sprite or glyph request open and asked again at each later expiry while the
  map lived, and a resource provider answers a request once, so a resource is
  asked about again only when MapLibre asks for it again (fewer requests, never
  more). `MapHttpResources` is the one seam to delete once the app runs a
  MapLibre release whose runtime takes the app's `User-Agent`
  (maplibre-native-ffi 0.202612 or later, first used by maplibre-compose
  0.22.0); its KDoc lists what goes and what stays, refused maps among them.
- **Refused maps:** a map whose server refuses it (an account or key it no
  longer accepts, a blocked client, a rate limit that does not lift) draws
  nothing new, which looked the same as no signal. `MapHttpFetcher` numbers
  each request as it goes out and tells every status a server answers to
  `MapTileRefusalWatch`, which names the catalog map by its tile address
  (never by key). Refused: a tile, style or TileJSON answered 401, 403 or 429
  (a style or TileJSON counts as four tiles). Served: a tile answered 2xx, 304
  or 404 (a tile outside coverage: not drawn, but the server answered this
  client, so it ends a run of refusals). Never counted: a lost connection, a
  timeout, a 5xx, a request never sent offline or under Data Saver, a refused
  revalidation of a copy MapLibre already drew (the ambient cache keeps
  drawing it), sprites and glyphs. Refusals of one map make a run, ordered by
  when each request was sent (a served tile sent after the run's first
  refusal ends it, however late its answer; one sent before does not), and
  bounded in time (a refusal over 60 s after the last starts a new run). A
  run tells after four outright refusals, or 429s still coming 30 s after the
  first, or, for a map that has served nothing since it was chosen, 30 s after
  a first screen limited all at once, checked once by a delayed check so a
  hiker who does not move the map is told too; and it is told only once it
  has held 3 s with nothing served, so nothing flashes up. `RefusedMapPolicy`
  (`:core:model`) then has `MapBasemapCoordinator` show
  `MapBasemapNotice.TilesRefused` for the map drawn, only when no offline
  notice is showing: *This map can’t load right now* with *Switch Map*, which
  opens Map Modes (never closes it). `MapRefusalTelling`, the rule the watch
  and `FakeMapTileRefusals` share, tells a map once each time the hiker puts
  it on screen: the coordinator reports the chosen style, as drawn, so only a
  switch to another map and back, or a new launch, is a new showing; a lost
  connection, a rotation or the downloaded map standing in is not. The notice
  goes when a tile comes through or requests stop being allowed (the map then
  draws what it holds, or the offline notices speak), and does not come back
  in that showing; closing it keeps it closed for that map this session.
  Nothing drawn or stored changes: `MapStyleCatalog.renderable` still decides
  the map. The OpenHikes maps' tiles come from OpenHikes's own server through
  `VectorTileNetworkClient`, not MapLibre's requests, and are not watched.
- **Map Cache:** Settings’ *Storage* section sums every `RefetchableCache`
  (`:core:common`) bound into the graph: MapLibre’s ambient cache
  (`MapLibreAmbientCache`, in the database file `MapRuntimeConfigurator` hands
  MapLibre, cleared through MapLibre’s offline storage rather than by deleting
  the open file) and the square, trail, Overpass, Commons, and map-style preview
  caches (`NetworkCacheModule`). *Clear Map Cache* empties only those. Never
  bind a store holding anything that cannot be fetched again (downloaded
  countries, hikes, photos, journals, drafts, map tiles kept with hikes) as
  one.
- **MapLibre's ambient cache against the tile hosts' terms:** it holds every
  tile and resource the map fetched, up to `MAP_CACHE_BYTE_LIMIT` (50 MiB,
  MapLibre Native's default, set by `MapRuntimeConfigurator` because Stadia's
  quota counts it), and past that deletes the least recently drawn: by size,
  never by age. It reads `max-age`, `must-revalidate`, `Expires` and the
  validators, not `no-store` or `stale-if-error`; draws a stored tile at once
  unless it expired and must be revalidated; online the app's
  `MapHttpResources` revalidates it when it expires (at once when it came with
  no expiry), as the engine's own loader did; and offline it keeps drawing it
  however old. MapLibre offers no way to drop one provider's tiles or the
  expired ones, only to resize, clear or expire the whole cache. Per host, as
  read on December 19, 2026: Stadia's offline guide asks for the headers
  observed and expired entries revalidated whenever possible, allows a stale
  tile offline, and calls MapLibre Native's storage at its default
  configuration within its limits, though its terms' item 5 speaks of data
  "not retained for longer than the HTTP caching headers, or 7 days";
  Thunderforest lets apps keep tiles past their expiry until fresh ones come;
  OpenFreeMap's terms limit offline downloads and say nothing about a cache of
  viewed tiles. For OpenStreetMap it is not established: the OSMF policy asks
  for its caching headers honoured and does not permit offline use, its tiles
  allow a stale copy for 7 days (`stale-if-error=604800`), and the engine
  draws one offline however old, until size evicts it: OpenStreetMap sends no
  `must-revalidate`. The engine's requests now go through the app (see *Map
  engine requests*), which hands the cache the same expiry and flag the
  engine's own loader stored, so this is unchanged. The evidence, with the source lines
  and quotes, is on `useAmbientCache` (`MapLibreAmbientCache.kt`) and the
  `MapStyleCatalog` entries.
- **Auto-Save Tiles:** while the switch is on and a hike is selected
  (`MapClaimCoordinator`'s top claim), `BrowsedTileKeeper` keeps the tiles the
  map fetches anyway inside that hike's corridor, never one more request. Only
  maps whose terms allow keeping tiles on the device do it, each answer cited
  next to its `MapStyleCatalog` entry (`MapStyle.keepsBrowsedTiles`): the
  OpenHikes maps (basemap and extras to z15, the zoom a trail is read at), Stadia
  Outdoors and Stamen Terrain (Stadia's terms §8: 100 MB a device, of which
  kept tiles take at most 45 MB), and Thunderforest Outdoors. A kept tile
  carries no date and is drawn only when the network cannot answer, then
  however old, as Stadia's offline guide and Thunderforest's terms allow.
  OpenStreetMap's tile server forbids offline use, and OpenFreeMap's terms
  allow only offline downloads the hiker starts and say nothing about keeping
  viewed tiles, so neither is kept. A tile a downloaded
  country covers is never kept, and neither are Hiking Routes squares or
  terrain relief. Vector tiles are kept by `OpenHikesVectorTileProviders`;
  raster tiles go through `KeptRasterTiles`, which takes those maps' tile
  requests from `MapHttpResources` (in the same `MapResourceProvider`) only
  while the switch is on or tiles are kept. It
  answers fresh drawn tiles without a request, revalidates the rest with
  `If-None-Match`/`If-Modified-Since` (asking for the whole tile instead when
  the selected hike needs it kept), and with no signal answers from kept
  tiles. The map gets each tile first; keeping it is queued after, on the
  keeper's own worker. Nothing reads MapLibre's ambient cache: a tile MapLibre
  draws from it is kept the next time MapLibre asks for it. Fresh bytes of a
  kept tile replace the kept copy whatever hike is selected and whether the
  switch is on (Thunderforest's are dropped, not kept stale, when they cannot
  be). Offline, an OpenHikes tile not kept is drawn from a kept or downloaded
  parent up to four zooms out (`MvtOverzoom`) rather than left blank. A raster
  map with tiles kept is not treated as a cold miss offline where kept tiles
  lie under the camera at about the zoom shown
  (`MapBasemapSession.keptStyleIds`); elsewhere the downloaded map is
  offered.
- **Attribution:** Render OpenStreetMap (ODbL), ESA WorldCover (CC BY 4.0),
  Waymarked Trails style credit, and any enabled optional tile provider
  attributions visibly in map chrome and Map Modes.
- **Live location dot:** `HikerPositionFeed` (`:core:location`) is a cold
  foreground feed of fused/GPS fixes combined with the rotation-vector compass,
  corrected to true north. It is separate from `LocationFeed`, whose single
  listener and energy profile belong to recording and trail following, and it
  holds platform listeners only while collected, so a backgrounded map stops
  them. `TrailMapHost` takes the position and a `HikerTrackingMode`; the
  MapLibre renderer draws the dot with `LocationIndicatorLayer` and follows the
  hiker *inside the renderer* so fixes and compass ticks never recompose the
  shell. Camera targets come from the pure `MyLocationPolicy`, which
  `FakeTrailMapRenderer` applies too, and a hand gesture is reported through
  `MapInteractionEvents.onUserCameraGesture` to release tracking.

---

## Background recording & Android system integration

- **Foreground Service (`foregroundServiceType="location"`):** Owns active
  recording and background trail following independently of UI lifecycle.
- **Crash-safe `TrackJournal`:** Append fixes, pauses, and resumes atomically on
  disk during recording; write the final `Hike` route at Stop (or recover on
  next launch after process death). Only a draft with positive local ownership
  is eligible for orphan cleanup.
- **Live Updates & Android 16.0 compatibility:**
  - Declare `android.permission.POST_PROMOTED_NOTIFICATIONS` in the manifest.
  - Build ongoing foreground-service notifications with
    `Notification.ProgressStyle` (API `36.0`) / `NotificationCompat.ProgressStyle`
    and **never** custom `RemoteViews`.
  - Because platform `Notification.Builder.setRequestPromotedOngoing(boolean)`
    was added in API `36.1` while `minSdk = 35` allows Android 15 and Android
    `16.0` (`36.0`) devices, request promotion via
    `NotificationCompat.Builder.setRequestPromotedOngoing(true)` (from
    `androidx.core:core` `1.17+`, or `Notification.EXTRA_REQUEST_PROMOTED_ONGOING`
    / a `Build.VERSION.SDK_INT_FULL` check for `36.1+`), keeping the regular
    ongoing foreground-service notification fully functional on Android 15 and
    16.0. On Android 15, `NotificationCompat.ProgressStyle` falls back to a
    standard progress notification and `NotificationManagerCompat`
    reports that promotion is unavailable.
  - Rate-limit notification updates and expose Pause/Resume actions only — never
    a one-tap destructive Stop from the lock screen.
- **Auto-Pause motion evidence:** `SensorMotionFeed` reads the platform step
  counter (`ACTIVITY_RECOGNITION`, offered from a chip under the recording
  sheet's title or the Settings row, after an in-app explanation) and the
  significant-motion trigger while a recording captures fixes with Auto-Pause
  on, through the `StepCountSensor`, `SignificantMotionSensor`, and
  `MotionSensorAccess` seams in `:core:common`. `MotionEvidence` (`:core:model`)
  turns them into on foot, moving, stationary, or unknown. It never reports a
  vehicle, which stays a GPS-speed decision in `AutoPauseWatch`, and GPS speed
  outranks its stillness. Stillness waits for a completed flush of the
  non-wake-up counter and expires without one, and `AutoPauseWatch` ends a still
  run on any other answer, so stale or thin evidence falls back to positions
  alone. The evidence marks no recording point, so it never changes distance.
  The running `location` foreground service is what
  lets the sensors deliver in the background, so no other service type is
  declared. Play services activity recognition is not used, keeping
  `com.google.android.gms.*` inside `:core:wearable`.
- **Step-count distance across GPS gaps:** `StepCounterDistanceEvidenceSource`
  reads the same shared counter registration under the same conditions, plus
  the hiker's Continue on the version of the Motion Sensors explanation that
  names this use (`MotionSensorsDisclosure`, recorded in
  `motion_disclosure_accepted_version`). Readings stay in memory for the
  recording under way and are never written to the journal, the hike, GPX,
  backup, or Health Connect. At Stop, `StepDistanceEvidence` turns the count
  across each sparse leg into a distance range: `StepCountCredibility` decides
  whether the count is a walk between the fixes at all, `StrideCalibrator` takes
  the stride from this recording's own dense, well-fixed blocks within 30
  minutes of the leg and within 25% of its walking cadence (rests left out), and
  the range's relative error (30–40%) from how much those blocks vary and how
  few they are. A gap steeper than every block it is calibrated on gives no
  evidence. Where GPS alone settles a leg, the count acts only when it rules
  GPS's path out at twice its stated error; otherwise the leg is saved exactly
  as GPS alone saves it, so a count never turns a settled save into a review.
  Where GPS alone leaves a leg open, the count settles it only when no other
  path fits. A count wrong by up to twice its estimate never leaves a confident
  path nobody walked where GPS alone was right or would have asked
  (`TrailMatcherLegs.evidenceThatActs`). The whole answer is bounded by
  `DISTANCE_EVIDENCE_BUDGET_MILLIS`.
- **Background Trail Tracking (`BackgroundTrailTracker`, `:core:location`):**
  Off by default. Turning the Settings switch on shows the Play-required
  disclosure, then asks for each grant still missing: precise location while
  in use, notifications, then *Allow all the time* in the app's settings page.
  The trail last opened with *Follow This Trail* on is armed as a
  `TrailArrivalFence` (walked pieces, never bridging a pause, at most 1,000
  points, or no fence at all) in `armed_trail.pb`. `TrailArming`,
  `TrailArrivalDecision`, and `ArrivalConfirmation` (`:core:model`) hold every
  rule; Android sits behind `TrailArrivalWatch`, `ArmedTrailStore`,
  `BackgroundLocationAccessSource`, and `BackgroundAllowancesSource` (fakes in
  `:core:testing`). `AndroidTrailArrivalWatch` asks the platform
  `LocationManager` (fused provider when present, never Play services) for
  balanced-power updates delivered to the non-exported `TrailArrivalReceiver`
  through a `PendingIntent`. Android throttles them to a few an hour for a
  closed app, and a restricted battery may stop them; Settings promises no
  start time. A delivery at the line is not a walk: once the hiker has been
  seen away from the trail since it was armed (`ArmedTrail.seenAway`), it
  starts `TrailWalkController.confirmArrival` in the `location` service, which
  says *Near the trail* and watches GPS for up to 15 minutes. Only the same
  evidence the in-app auto-start needs (`PendingWalkStart`: two steps and
  100 m along the line, on foot) turns it into the walk, in the service
  already running; otherwise it gives up and leaves nothing, and the next
  arrival needs the hiker seen away again. A GPS fix well away from the line
  (a drive past) gives up at once, and the notification's *Not Now* ends it.
  On a launch whose library could not be opened (`LibraryStorage`), the
  tracker keeps the stored arming and confirms no arrival. A walk started this way reads
  junctions only from the phone until the app is opened. Starting the service
  from a closed app rests on AOSP's location-delivery allowlist
  (`LocationProviderManager`), which is not documented for apps and which a
  phone maker could change; see `BackgroundTrailTracker`'s KDoc. When Android
  refuses the service, `TrailArrivalNotifier` posts a *You’re at* notice that
  opens the trail. `BackgroundTrailTrackingRestartReceiver` re-arms after
  `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`; every process start re-arms too.
  A walk starting on the trail, Follow turned off, the hike deleted, or the
  switch turned off clears the arming and stops the updates; notifications or
  location taken back keep the arming and stop the updates.
- **Energy discipline:** Stop GPS updates completely when paused with movement
  reminders off. Adapt location interval/accuracy under Battery Saver or thermal
  throttling. Do not tick UI timers or redraw map overlays while backgrounded.
- **Launcher shortcuts & Assistant links:** The static shortcuts in
  `res/xml/shortcuts.xml` (*Record a hike*, *Make a trail*) target the
  non-exported `QuickSettingsCommandActivity` trampoline with
  `QuickSettingsCommand` wire values. A launcher starts a shortcut as OpenHikes
  itself, so it can reach the trampoline where no other app can, and the
  trampoline’s empty task affinity keeps a static shortcut’s
  `FLAG_ACTIVITY_CLEAR_TASK` from clearing the hiker’s screens.
  `foregroundStartHandoff()` settles recovery, shows a recording under way,
  and asks before ending a followed trail. The Assistant’s start and stop
  exercise capabilities use `openhikes://recording/ask-start` and
  `openhikes://recording/ask-stop`, which open the recording screen with the
  question up; pause and resume use `openhikes://recording`. Their targets are
  `url-template`s, so they need no package name; the static shortcuts name
  theirs through the per-variant `shortcut_target_package` res value.
  `RecentHikeShortcutPublisher` keeps the two most recently opened hikes as
  dynamic shortcuts over `openhikes://hike/<id>`, follows renames, and
  disables pins of deleted hikes. It uses only `androidx.core`, so shortcuts
  never leave the device.
- **Shared hike links:** `MainActivity` also claims `https://openhikes.app/<id>`
  (22 letters and digits, one trailing slash at most; `android:autoVerify`,
  verified once the site serves a matching `assetlinks.json`).
  `IncomingSharedHikeLink` passes only what `SharedHikeLinkId.fromLink` accepts
  to `SharedHikeRoute`, which shows the hike over the map through its map claim's
  `previewRoute` and saves nothing until the hiker taps *Add to My Hikes*.
- **Google Play rating prompt:** `AppReviewPolicy` (`:core:model`) decides the
  two moments; callers ask through `AppReviewPrompt` (`:core:common`) with its
  `walkWasKept` and `walkWasEndedAndSaved` helpers. The recording screen and the
  map controls ask after a successful Save in their name question, whatever put
  it up: their own Stop, or the tile's prompt or an exported `ask-stop` link
  through `RecordingEntryCoordinator`. `QuickSettingsRecordingCoordinator`'s
  direct save (tile, static shortcuts, watch) never reaches the question and has
  no prompt to ask. The hike sheet's and the map controls' *End and Save Hike*
  report the walk they kept; and the walk engine reports every walk it keeps, so
  one that reached its end asks wherever the hiker is. `PlayAppReviewPrompt` (`:app`,
  `com.google.android.play:review`, not `review-ktx`, which would bring
  Fragments) makes its `ReviewManager` on the first moment, hops to the main
  thread, and asks only while `MainActivity` is resumed (`ScreenInFront`),
  again when Play answers; a UI-test launch, a missing Play Store, a refused
  request, or a throwing library ends quietly. The library declares no
  permission and no keep rules; it merges Play Core's non-exported
  `PlayCoreDialogWrapperActivity`.

---

## Wear OS companion (`:wear`)

The watch is a second application module (`openhikes.android.wear.application`)
with the phone's SDK floor (`minSdk 35`, Wear OS 5.1+), the same package name
(the Data Layer only connects apps that share one and a signing key), and no
Gradle Managed Devices. It was built in three slices: the first mirrors and
drives the phone's recording, the second follows a trail sent from the phone
with junction haptics, and the third records a hike on the watch alone with its
own crash-safe journal and hands it to the phone's library.

- **Transport:** `WearableMessageLink` (`:core:common`) over `MessageClient`
  (`:core:wearable`), to `Node.isNearby` peers found by capability
  (`res/values/wear.xml` in each app, matching `WatchLinkPaths`). No
  `DataClient`, no cloud node, no account. Without Play services the link has
  no peers and the phone app is unaffected.
- **Paths (`WatchLinkPaths`, encoded only by `WatchLinkCodec`):**
  `recording` (phone push, latest wins, dropped when out of reach),
  `recording/request` (watch asks and opens a watching lease), `command` and
  `command/outcome` (a press and its answer, matched on the command id, never
  retried), `trail` (phone sends one hike's `WatchTrail`, ≤ 96 KiB),
  `trail/received` (the watch's receipt, before the phone says "Sent"),
  `trail/check` (the watch names its kept trails and revisions) answered by a
  refreshed `trail` or `trail/gone`, and the walk transfer (encoded by
  `WatchWalkTransferCodec`): `walk/offer` and `walk/chunk` from the watch,
  `walk/answer` from the phone, and `walk/request` (the phone asks the watch to
  offer what it keeps).
- **Phone half (`:app` `WatchRecordingMirror`):** a live listener while the
  process runs (always, while a recording does), no exported component. Pause
  and resume go to `RecordingController` against the session; Stop goes through
  `QuickSettingsRecordingCoordinator.stopActiveRecording`, so a short hike with
  keepsakes is refused (`FINISH_ON_PHONE`) rather than discarded. There is no
  Start: a `location` foreground service cannot start from the background.
- **When the phone sends (`WatchMirrorPublication`):** state changes at once;
  figures at the 20 s floor only while the watch is looking (a 90 s lease the
  app renews every 60 s and a tile glance opens); an unchanged walk every
  5 minutes as a keepalive. A command forgets the baseline.
- **Watch half:** `:core:wearable`'s `DataLayerListenerService` (Play services'
  bound listener) hands messages to `PhoneLinkReceiver`, which feeds
  `PhoneRecordingRepository`, whose `WatchPhoneLinkState` is the one value
  the app screen, the tile, and the ongoing activity draw from. A reading
  expires after two missed keepalives; silence after a request means nothing is
  recording; an unanswered press ends as `PHONE_UNREACHABLE` and keeps the
  running hike on screen.
- **Sent trails:** `WatchTrailPackaging` (`:core:model`) simplifies the
  route per walked piece (Douglas–Peucker at 2, 4, 8, then 16 m, pause ends
  always kept, coordinates rounded to 5 decimals) to at most 2,000 points, and
  refuses a trail that still doesn't fit rather than splitting it across
  messages. Junctions are mapped from the full route onto the simplified line.
  `WatchTrailShelf` decides on the watch: newest send wins, doubles and older
  copies change nothing, a refresh never brings back a trail the hiker
  removed (removals are remembered for a day), at most 10 trails.
  `FileWatchTrailStore` keeps it in one file in `noBackupFilesDir`, deleted when
  empty. The phone's library stays the authority: it keeps no list of what it
  sent.
- **Following on the watch:** `WatchTrailFollower` (`:core:model`) applies the
  phone's own rules (`LocationFixPolicy`, `RouteProfile`, `TrailWalkCoverage`,
  `JunctionAnnouncer`) to fixes from the platform fused provider every 5 s,
  inside a `location` foreground service (`TrailFollowService`, not exported)
  that runs only while following and stops at the trail's end. Following
  records nothing. Its ongoing activity steps aside while the phone or the
  watch records.
- **Recording on the watch (`WatchRecorder`):** the watch owns the walk from
  Start to Stop. Start asks the phone first and refuses while it records or has
  not answered (`WatchStartRefusal`), so there are never two owners of one
  walk. Fixes come from the follow's source and cadence, pass the phone's
  `RecordingFixPolicy` (`WatchRecordingSession`, `:core:model`), and are
  appended to `FileWatchJournalStore` (`noBackupFilesDir/recording`, one JSON
  line each) before the walk counts them; a pause is a journal entry, never
  distance. Writer and readers share one rule for a point
  (`WatchWalk.isValidPoint`, a course of 360 kept as 0). Reading never changes
  the file: a torn last line is left out, a whole line that no longer reads
  costs that record alone, and the point after it always starts a new piece of
  line, since the lost record may have been a pause. A journal found at launch is an interrupted
  walk to continue (the gap becomes a pause), save, or discard; one that cannot
  be read is never taken for none. `WatchRecordingService` (`location`, not
  exported) carries an ongoing activity whose stopwatch runs from the walk's
  clock, and stops itself when the walk is no longer active. Start and Continue
  start it on the tap, before waiting for the phone, and Resume again; a start
  Android refuses begins nothing and says so, and a service lost under a walk
  pauses it and says why, so a walk is never shown recording without it. Stop always asks,
  writes the walk whole to `FileWatchWalkOutbox` (`noBackupFilesDir/walks`),
  and only then lets the journal go. The sender never offers a walk the
  recorder may still replace (`WatchQueueHold`, ported from iOS #1572): none
  until the journal is read, and never the walk recorded, saved, or waited on.
- **Hand-over (`WatchWalkSender` → `WatchWalkReceiver`):** gzipped JSON
  (`WatchWalkCodec`) named by its SHA-256, offered then sent in 48 KiB chunks,
  each answered by the phone with the next index it wants, so a lost message or
  a restart on either side resumes where it stopped. The phone (`:app`, woken
  by a manifest listener for `walk/offer` and `walk/chunk` only) stages chunks
  in `noBackupFilesDir/watch-walks`, checks the digest, and saves the walk with
  `HikeRepository.saveWatchWalk`, as a hike whose id is the walk's id and
  digest (`WatchWalkReceiver.hikeIdOf`), in one transaction that does nothing
  if the hike exists. A ledger of stored versions (id and digest, synced before
  the answer) answers a resend `stored` even after the hike was deleted; the
  same id with other bytes is another version and becomes a hike of its own,
  never `stored` for the first. An intent written before the save, settled by
  whether the hike exists at the next offer or launch, makes every crash point
  end in one hike and a remembered version. Only `stored`
  lets the watch delete its copy; `unavailable` (the library is not durable or
  the save failed) keeps it for the next round (60 s, doubling to 30 min, while
  the watch app's process lives; the background retry below; and whenever the
  phone comes back in reach or asks); `rejected` (a walk the
  phone cannot read or that is too short) keeps it on the watch, shown, with
  its rejection written beside it (`WatchWalkRejection`: the walk's digest,
  the phone app's version the answer named, and the watch app's version), and
  those bytes are not offered again until the phone asks for walks
  (`WALK_REQUEST`, naming its app's version) from another version, the watch
  app is updated, or the hiker taps Try again; Discard hike, confirmed,
  deletes it. Storing a walk changes no
  recording, writes nothing to Health Connect, and asks for no Play rating.
- **When a walk is offered:** a round runs when the hiker or the phone asks for
  one: the watch app on screen (once a showing, `OnEachShowing`: not again for
  a recomposition or a configuration change), Stop (or Save) on the watch, the
  phone asking (`walk/request`, as its app starts with a durable library), and
  the hiker's Try again. It also runs when nobody asked: the phone coming back
  in reach (Play services wakes the listener), the process's own retry (60 s,
  doubling to 30 min, while the process lives), and an attempt of the
  background retry. The recorder letting go of a walk a round had to leave
  behind runs that round again, asked for if it was. The watch app's process
  starting is not a reason for a round: the tile, the phone's pushes, and the
  background retry start it far more often than a walk waits.
- **Never in the middle of a recording, unless asked:** a round nobody asked
  for asks `WatchWalkRecordingCheck` before each of its messages, the first
  among them, whether a recording is under way on the watch (recording, paused,
  or a Start waiting on the phone) or on the phone (the mirror, or the phone's
  answer to `recording/request` when this process has heard nothing), and
  sends nothing more once one is; it ends as a round that left its walks
  unsent, so the process's own retry and the background retry try again later.
  A round the hiker or the phone asked for does not ask, as before this retry:
  opening the watch app, Stop, Try again, or the phone's app starting sends a
  waiting walk during a recording on either device, since storing a walk
  changes no recording.
- **Background retry (`WatchWalkBackgroundRetry`, `:core:model`):** one unique
  WorkManager work (`WorkManagerWatchWalkRetryScheduler`, `REPLACE`), whose
  attempts (`WatchWalkRetryWorker`, through a Hilt entry point) run only while
  the battery is not low, with no network constraint (the link to the phone is
  not a network). *The bound:* each attempt that finds a walk waiting that a
  round would offer, with attempts left, counts one against every such walk,
  by its id and the digest of its bytes (`WatchWalkRetryCount`, written beside
  the walk in the outbox before the attempt looks any further, and deleted with
  the walk), whatever it then finds: no phone, a recording, a failed send, or a
  process ended mid-attempt. A version of a walk gets at most four, however
  often the retry is armed again and whoever arms it, so a phone whose app
  keeps dying and asking buys no more wake-ups. A walk past its bound is never
  the reason for an attempt, but still goes in any round that runs, for the
  next ask. *The schedule:* a round about to offer a walk with attempts left to
  a phone in reach starts it over just before its first message, so a process
  that is frozen or ends mid-send, or after a failed send or a lost or
  `unavailable` answer, still tries again; attempts then come about 5, 15, 35,
  and 75 minutes in (a 5-minute initial delay, then exponential back-off from
  10 minutes, which WorkManager caps at 5 hours). These are minimums, counted
  from the end of each run, that Doze and the standby bucket stretch. While an
  attempt runs, a round started meanwhile leaves the schedule to it: the attempt
  reads the walks again after its round and goes on while any has attempts
  left, at the schedule's next, longer, wait; one that settled its outcome
  before reading them (no phone, nothing due, its count not written) arms the
  schedule as it ends instead. A round that leaves no walk with
  attempts left lets the work go, unless an attempt runs. Each attempt waits for
  the recorder to read its journal and checks, at run time and cheapest first:
  a walk with attempts left (the disk), a phone in reach (no message
  otherwise), and then, in its round, no recording under way. WorkManager starts
  on demand (`OpenHikesWatchApplication` is its `Configuration.Provider`, and
  the manifest removes its startup initializer).
- **Surfaces:** the recording's ongoing activity is a plain local-only ongoing notification
  (no foreground service: mirroring holds no sensor) whose stopwatch runs from
  the reading's `elapsedRealtime` anchor. The tile shows minute-precision time,
  distance, and trail, the trail only when the whole line fits the screen and
  font size the request names (`TileDetailLine`, an estimate that errs toward
  the distance alone, since ProtoLayout cannot measure text), and offers Pause
  or Resume through one-use clickable ids
  (`TileClickTokens`); Stop asks for confirmation in the app. Its title says
  which device records, and the watch's own walk, when there is one, is the one
  it shows. With neither recording, a walk of the watch's that waits on the
  hiker (interrupted when the app died, unreadable, or not saved) shows there,
  and the tile opens the app on it, one tap from Continue and Save; a tile
  request in a fresh process reads the journal first. No ongoing activity is
  posted for it: nothing records, and nothing runs to post one until the
  process is started again.

---

## Material 3 Expressive component mapping

- **Surface hierarchy:** Separate controls and sheets from the map using M3
  tonal surface containers (`surfaceContainerLow`..`surfaceContainerHighest`),
  crisp elevation shadows, and rounded M3 Expressive shapes — no blur/glass.
- **Fallback palette:** High-contrast, outdoor-legible nature palette (forest /
  moss primary, warm trail-blaze tertiary, neutral stone surfaces) used when
  Dynamic Color is off and pinned in screenshot tests.
- **Expressive widgets:**
  - `VerticalFloatingToolbar` for secondary map controls (Map Modes, compass
    while rotated, zoom on side-panel layouts), and `FloatingActionButton`s for
    My Location and the primary Record action docked above the sheet. The
    compass (`MapCompassButton`) is a drawn red-north needle turned against the
    camera bearing in the draw phase, so rotating the map never recomposes it;
    TalkBack hears which of eight points the map faces. In heading-up, My
    Location shows a heading arrow rather than a compass, so the two never look
    alike.
  - `SplitButton` and `ButtonGroup` / shape-morphing toggle buttons for primary
    actions (Record / Follow, Map Modes, route style swatches).
  - Material 3 `SearchBar` + `ExpandedFullScreenSearchBar` floating over the
    map on the compact home screen; a docked search field at the top of the
    side panel on wide windows. Both share one `HomeSearchViewModel`.
  - A place picked from search opens `SearchedPlaceRoute` (`:feature:map`):
    `SheetHeader` with the place’s name and address, *Weather* and *Trails
    nearby* chips, and its coordinates. Its ViewModel pins the place through
    `MapClaim.placeMarker`, so the pin lives exactly as long as the route owns
    the map, and the shell clears the search once the route leaves the back
    stack.
  - `ElevatedFilterChip` / `ElevatedAssistChip` home chips (`HomeChipRow`)
    under the search pill over the map, flat `FilterChip` / `AssistChip` under
    the docked field in the side panel. The *Community trails* selection is
    shell state (`ShellNavControllers`), so it survives pushed routes, and both
    hosts read it from `ShellHomeScope.chips`. The first-run tip explaining a
    chip sits directly beneath the row: over the map, or at the top of the
    sheet in the side panel and while the compact sheet is fully expanded (it
    then stops beneath the chips). `HomeChipTips` (`:core:model`) picks the tip
    and its host. *Make a trail* and *Offline maps* always open at the half
    detent, because both are used by tapping the map.
  - `SheetHeader` (`:core:ui`) on every sheet screen: a title that wraps,
    optional subtitle, the screen’s own actions, and its
    `SheetContextActionRow`. A title that does not fit beside the actions takes
    a second line; at large text, or when two lines are not enough, the actions
    move to a row under the title instead. The whole header stays within 45% of
    the window’s height, so in a short window (a landscape phone’s side panel)
    a long name at large text ends in an ellipsis after the lines that fit and
    the screen’s own list keeps the rest; tapping the title shows it whole in a
    dialog.
    Photo
    viewers, the walk share editor, and the weather sheet keep their own bars,
    because they draw over a photo or a sky gradient instead of the sheet.
  - Both photo viewers (a hike’s photos, Community and Commons photos) are one
    `FullScreenPhotoViewer` (`:core:ui`) over the whole window: black behind
    the photo, which draws behind the system bars, a top bar of actions and a
    credit bar along the foot that keep clear of them, and a tap that clears
    both bars and the system bars. Pinch and double-tap zoom and the drag down
    that closes it are plain state holders (`PhotoZoomState`,
    `PhotoDismissState`); a fitted photo leaves sideways drags to the pager, a
    zoomed one pans first. TalkBack and Switch Access get zoom, page, and bar
    actions on the photo. A Commons photo’s source and license are each a link
    (`PhotoCaption`). The viewer routes are `FullWindowRoute`s on the same
    Nav3 back stack, so the shell moves the one `NavDisplay` out of the sheet
    or side panel while one is on top (`FullWindowTransitions` cut across that
    edge). The viewer holds the deepest map claim but draws no pins: *Show on
    Map* frames the photo’s spot and closes onto the screen beneath with its
    pin open (`MapClaimCoordinator.claimBeneath`,
    `TrailPhotosOverlayState.openPhotoPin`).
  - `AssistChip` / `FilterChip` action row (`SheetContextActionRow`) under a
    sheet screen’s title for contextual map actions. Each screen builds its
    `SheetContextActions` from its own state and ViewModel; *Add Place* reaches
    the shell, which knows where the map is looking, through
    `AddPlaceRequestRelay` (`:core:map`) so `:feature:*` stays independent of
    `:app`.
  - A scale bar (`MapScaleBarSlot`) that floats above the attribution pill and
    activity capsule while the hiker zooms and fades 1.5 s later, taking no
    layout space so the credits are never squeezed. `MapScaleBarPolicy`
    (`:core:model`) picks the round distance that fits the room the slot is
    given; the bar is the only collector of the per-frame camera scale.
  - Wavy progress indicators / `LoadingIndicator` for downloads and routing.
  - **Material Symbols** vector drawables — never copied SF Symbols.
- **Copy & formatting:** Keep user-visible copy to 1–2 crisp sentences, American
  English in `values/strings.xml`, typographic apostrophes (`’`), `<plurals>`
  (never `if (count == 1)`), and locale-aware `NumberFormatter` / `MeasureFormat`.
