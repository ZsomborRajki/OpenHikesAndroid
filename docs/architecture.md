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
│                                #   & Compose UI helpers
├── wear/                        # Wear OS companion app and composition root:
│                                #   phone-recording mirror, tile, watch face complication,
│                                #   ongoing activity, own recording and its WorkManager retry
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
    ├── settings/                # Settings menu, hiking, notifications & tracking,
    │                            #   health & photos, storage, backup, About
    ├── trailmaker/              # Interactive trail planner (stop search & list,
    │                            #   path-snapping routing, elevation/coloring, save)
    ├── walks/                   # Finished walk summary, shareable walk photo card
    │                            #   picker, editor & exporter
    └── weather/                 # Weather chip for the sheets' headers, hike & place
                                 #   forecast (hourly, daily, wind, daylight, alerts)
```

---

## Regional units

`UserSettingsRepository` combines saved preferences with Android’s system
region, independently of the app language. `RegionalUnitsSource` honors a
measurement system override, otherwise using ICU’s road distance for miles
or kilometers. Android’s temperature preference is independent, so a phone
can show miles and Celsius. Weather pressure and rainfall use their own
ICU conventions, so road miles don’t change those readings to inches.
Changes reach active collectors without a restart. Proto field 1, the former
manual distance unit, is reserved and ignored. Hike data keeps its original
measurements.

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
  opted into local D2D transfer, the device-local database, which already keeps
  `HikeLocalState` in a file of its own (`noBackupFilesDir/openhikes_local.db`),
  stays excluded.
- **No-backup directory:** Store non-transferable files (offline country PMTiles
  archives, atomic offline index, `TrackJournal` files, tile/routing caches, map
  tiles kept with hikes, first-run tip retirement, the map's last viewpoint,
  which says roughly where the hiker has been, saved hikes' thinned map lines,
  the trail Background Trail Tracking is armed for, `datastore/armed_trail.pb`,
  and the last weather reading and the last severe-weather warning a
  notification was posted for, `weather_last_reading*.json`, and the library
  backup or restore under way, `library_transfer.json`) in
  `Context.noBackupFilesDir` (or cache dir where appropriate) as defense in
  depth alongside `dataExtractionRules`.
- **Map tiles browsed:** `BrowsedVectorTiles` (`:core:network`) keeps the
  OpenHikes map's tiles once fetched in `cacheDir/browsed_vector_tiles/`, one
  file a tile holding the archive it came from and its bytes, written to a
  temporary file and renamed. They expire seven days after they were fetched
  and are trimmed to about 200 MB, the ones fetched longest ago first; Android
  may clear them sooner, and *Clear Map Cache* does. One writer at a time: a
  tile asked for before a clear, or from an archive no longer in use, is drawn
  but not written.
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
  tile; a refused or failed write leaves the map drawing from the network as
  before, and a delete that fails says so and leaves the amount showing what is
  left. The maps whose tiles are kept are exactly the catalog entries with
  `keepsBrowsedTiles`: OpenHikes, in all four palettes, which share one tile
  set; a style added later keeps nothing unless its entry says so. What earlier
  versions kept of the Stadia Maps and Thunderforest maps, which Android no
  longer offers, goes at the store's first load after the update, with the
  claim lines naming it, without reading the library.
- **Saved hikes' map lines:** the map, the list rows and the search draw each
  hike as a thinned line of at most 256 points (`LibraryLineOutline`).
  Only the selected hike is drawn from its full route, which is read and decoded
  for that hike alone (`HikeRepository.observeMapRoute`); until it is there, the
  thinned line stands in for it in the look of the selected route.
  `LibraryLineStore` (`:core:data`) reads the library once for all of them,
  thins one hike at a time on one thread, and `KeptLibraryLines` hands the lines
  on to the next launch in `noBackupFilesDir/library-lines/`: one file of about
  4 KB a hike, named by the SHA-256 of its ID, holding a SHA-256 of the stored
  route and `LibraryLineOutline.RULE_VERSION`, the points, and a checksum. New
  lines are drawn first and written afterwards. A file that is missing, damaged,
  or of another route, rule or format costs that hike's thinning again; one that
  cannot be written is skipped. Deleting a hike deletes its file, each reading
  of a durable library deletes the files of hikes it no longer holds, and
  *Remove Original Library Files* deletes them all, also on the temporary launch
  that recovered the library. No Room table: the lines can always be made again,
  so they need no schema version and no migration.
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
  as well. If SQLite confirms corruption and neither file failed to open for
  another reason, the launch notice offers backup recovery. The existing
  importer builds a replacement pair and photo directory in isolation. If
  only the device-local database was damaged, the replacement starts with a
  copy of the healthy portable library and its photos. If only the portable
  database was damaged, recovery keeps the device’s Trail Maker drawing, recent
  stops, and Health Connect links. Hike-local state is rebuilt from the restored
  trails, and queued Health Connect changes from the damaged library are cleared.
  OpenHikes opens and checks the replacements before a journaled swap. An
  interrupted swap rolls back before the next Room open, and a committed swap
  opens the replacement on the next process launch. Both original databases,
  their sidecars, and the original photo directory stay together in
  `noBackupFilesDir/library-recovery/`.
  Settings offers explicit removal of these files in *Backup*.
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
  shares its GPX with *Share GPX File* (built from the journal, with no library
  access) and deletes it with *Discard* behind a question that names it. A
  separate, bounded file in the same no-backup directory holds the recording’s
  GPX waypoint details. Each draft place edit clears that copy before writing
  to the library, then writes a new copy of the committed places. A missing,
  oversized, invalidated, or unreadable copy leaves the route shareable on its
  own. The journal drops the copy when it is saved or discarded. A save marks the journal saved (`markSaved`) before
  deleting it, so a journal whose deletion fails is let go of at the next
  launch, never saved again over the hiker's rename or deletion. SQLite's corruption report later in a launch
  that opened the files on disk closes the file and fails that launch's
  database work like any other error; nothing deletes it. The full list lives
  in `LibraryStorage`'s KDoc.
- **A phone or watch with no storage left still opens the app:** WorkManager
  puts its queue in order when it starts, and writes to its own database each
  time a job starts or ends; a refusal by the storage there ends the process
  unless it is told otherwise. Both apps give it an initialization handler and
  a task executor (`keepRunningOnFullStorage`, one in `:app` and one in
  `:wear`) that log such a refusal and go on; any other failure ends the app as
  before. The executor is a small pool for blocking work, not WorkManager's
  default, which shares the threads that a large library keeps busy at launch.
  A job that was running when the phone or watch restarted is put back in the
  queue by the next start that has room, not by the one that was refused.
  WorkManager may have emptied its queue to open its database again, so no
  request is taken to have survived. A country download that WorkManager no
  longer has is shown as failed and waits for the hiker's Retry, which checks
  the space first: started by itself it could take what the hiker just freed. A
  placed trail widget with no redraw queued is drawn again at the next start
  (`TrailWidgetLostRedraws`) or by Android's own update every six hours, and
  every round that sends a watch hike arms its retry afresh. The library's own
  databases open on some such launches and not on others, by the space their
  logs find to reuse, so `LibraryStorage.isPhoneFull()` has the map shell name
  the storage on either. The watch's home screen asks `WatchStorage` each time
  it shows.
- **Hiker-driven library backup:** With Auto Backup and D2D off, the only way a
  library leaves the phone whole is *Settings → Backup → Back Up Library*, which writes
  one zip to a document the hiker picks (`CreateDocument`); *Restore Library*
  reads one back (`OpenDocument`). No account, no server. The format
  (`LibraryArchiveLayout`, version 1) is:
  - `library.json`: `{"format":"openhikes-library","version":1,…}`. A reader
    refuses a file without one and stops at a newer `version`.
  - `hikes/<n>/hike.json`: one `ArchivedHike` per finished hike, holding the
    `hikes` row (titles, route style, `RouteEdit`, surface and difficulty
    breakdowns), the current, original, and raw routes as point lists with
    `RouteBoundary`, provenance, and motion kept, places, finished walks, and
    photo metadata. `rawRoutePointCount` tells a recording that never kept a raw
    trace (`0`) from one whose trace was lost; backups from before it was written
    leave it out, and `RouteAssembly.isWholeWith` reads the answer from the
    Check Route state. A restore counts a record whose raw trace is not that
    many points as unreadable and adds nothing of it.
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
  - Nothing keeps the process running for a backup or restore: Android may end
    the app in the background, and no foreground service type is declared for
    it. `LibraryTransferJournal` instead writes what the next launch is to say
    to `noBackupFilesDir/library_transfer.json` before the document is opened,
    and strikes it off with the outcome. A record found at
    the next launch that opens the library is a transfer that never finished,
    and the shell says so (`InterruptedLibraryTransferHost`), at each launch
    until the hiker dismisses it. A recording that never began is said first.
  - That launch only reads its own record. It deletes nothing where the hiker
    saves backups, not even an empty file: a folder kept in step with another
    device can put that device's whole backup in the place of the cut-off one,
    under the name the save dialog offers on both, and Android has no way to
    delete a document only if it is still what was looked at. It asks no
    provider either, so the file is named as it was called when the backup
    began, and nobody waits for an answer. Nor does it tell the hiker to delete
    that file, which may be their next backup by then. It does clear what the
    app staged in its own cache, also when the library could not be opened.
    While the app runs, a backup that
    fails deletes the file it opened, as it is still in the middle of writing it.
  - Opening a picked document empties it, so a backup that replaces a file is
    built whole in `cacheDir/library_backup.zip` first (`LibraryBackupWriter`)
    and copied over it only then, from a stream opened before the document is.
    The record calls the older file unchanged only until just before it is
    opened. Without room for both copies, which may share this phone's storage,
    the backup is written straight into the document. If the room is gone by the
    time the copy is due, the backup fails and the older file stays.
  - A picked document, a GPX or archive export included, counts as written only
    once it is synced (`ExportDocumentWriter`): Android takes what is written to
    a file before it has found room for it, and reports a full phone only to a
    sync. Of its errors, only those that mean that the document cannot be synced
    at all are passed over, as for the pipe of a cloud app. A provider that has
    not answered the sync after ten minutes counts as failed. Its document alone
    is not deleted, even if the answer comes a moment later: it may be whole, and
    the deletion could wait just as long.
  - Such a document is held until it is closed after all, which the app no longer
    waits for. Until then another save to it fails before anything is opened,
    whatever is saved: many providers store a document once it is closed, and the
    older backup could replace one already reported as saved. One
    `ExportDocumentWriter` serves the whole app for that reason.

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
    `<trkseg>` preserved as `RouteBoundary`). GPX 1.0 files are imported too.
  - Single-hike `<stem>.zip` archive shared with photos (iOS `HikeArchive`):
    `<stem>/<stem>.gpx`, `<stem>/Photos/photo-N.<ext>` originals linked from
    photo waypoints by relative `<link href>`, and `Credits.txt` for Commons
    copies. Android also writes `Credits.json` (each credited file's path,
    author, license name and link, Commons page, and SHA-1), which iOS neither
    writes nor reads; a restore reads it first and falls back to either app's
    `Credits.txt` layout (`HikeArchiveCredits`). The library import restores it
    through a bounded, staged reader (`HikeArchiveReader`) that never writes an
    entry under its own name. A photo is kept under the format its bytes are
    in, if Android decodes it (`ImageDataFormat`); any other is left out,
    counted, and named in the import’s report, and so is one over 64 MiB, for
    which iOS has no limit. The reader’s other bounds (`HikeArchiveLimits`:
    entries, photos, the GPX, and 2 GiB unpacked in all, skipped entries
    included) refuse the whole archive.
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
  renders OpenHikes’s PMTiles vector tiles, custom Carto styles,
  on-device shaded relief and contour overlays, Waymarked-style hiking-route
  overlays, and offline country archives natively on GPU.
- **Light and dark maps:** a launch in dark mode opens OpenHikes Dark, and one in
  light mode OpenHikes, until the hiker picks a map. A pick is saved with the
  phone’s theme at that moment (`MapStyleChoice`): one that went along with the
  theme switches to its light or dark counterpart at the next launch in the
  other theme, one made against it stays, as do the maps drawn one way only.
  `DarkModeAtLaunch` says what counts as a launch; the map never switches while
  the app is open. Every reader gets the outcome as `UserSettings.mapStyleId`.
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
    `RasterLayer` bands (`openhikes-relief-contour-labels-z12`..`z16`, from z12
    with canonical tiles up to z16) served in-process over
    `openhikes-relief://labels/...`, drawing curved, haloed contour elevation
    figures aligned with the contour line source. Each 512 dp source tile
    covers four 256 dp Carto tiles. The checkerboard marks its northwest and
    southeast quarters, both drawn from the same contour runs.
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
- **Names and symbols on the OpenHikes maps:** `OpenHikesLabelTileComposer`
  combines basemap and extras points on the tile worker. It chooses the app
  language (`name:<language>`, then `name`) and the regional units. MapLibre
  places names and icons independently, with everyday points below street
  names and hiking route signs (`OpenHikesVectorLayerSlot`). A shop’s name
  can go above its icon if the space below is taken. Trail signs, map boards
  and bins come in before Carto’s own zoom for them, as on iOS, in the room
  every other symbol leaves (`OpenHikesIconTurn`). Glyphs come from the
  phone’s sans-serif font (`openhikes-glyphs://`). The bundled sprite
  (`openhikes-sprites://`) carries both Carto palettes and the Android hiking
  symbols as signed distance fields that the active map palette colors.
  Both work offline. To refresh the symbols and zoom rules from the CC0
  OpenStreetMap Carto catalog used by iOS and the app’s vector drawables,
  see `core/map/tools/carto_points.py`.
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

  A refused request keeps the policy’s reason (`TileNetworkDecision.denialReason`)
  up to the screen: each outage type tells Data Saver, which the hiker can turn
  off, apart from being offline, and what is already on the device is still shown.
- **Render-thread discipline:** Never perform synchronous disk I/O or network
  calls on map render threads; decode and prepare route polylines off the main
  thread.
- **Map engine requests:** MapLibre's own HTTP loader cannot name the app (it
  sends `MapLibreNative/1.0` and refuses any other `User-Agent` at the version
  we ship), so nothing goes out through it. `OpenHikesMapResourceProvider`, the
  one `MapResourceProvider` `MapRuntimeConfigurator` hands MapLibre, takes
  every request. It answers `openhikes-relief://`, `openhikes-glyphs://` and
  `openhikes-sprites://` in process. Every web request (OpenStreetMap and OpenFreeMap
  tiles, styles, TileJSON, sprites, glyphs) is
  fetched by `MapHttpResources` through `MapHttpFetcher`, on a client derived
  from the `@TileOkHttpClient` (the OpenHikes `User-Agent`, no cache) with
  MapLibre's own timeouts (30 s to connect, no read, write or call
  timeout). That client has no HTTP cache, so what it fetches is stored only in
  MapLibre's ambient cache.
  `MapHttpResources` sends the cached copy's validators and waits until
  expiry when MapLibre already drew it while fresh. It treats 401 and 403 as
  refusals and 429 as a rate limit. For a copy that must be revalidated,
  MapLibre Compose's `NotModified` cannot carry the flag. The app returns the
  bytes MapLibre gave it or asks for them once without validators. A second
  304 fails and leaves the cache entry alone. Styles, TileJSON, sprites and
  glyphs are retried on MapLibre's `http::errorRetryTimeout` schedule, which
  respects the server's `Retry-After` or `x-rate-limit-reset`. A failed tile
  request ends the load. `MapRequestSlots` keeps up to 20 requests in flight,
  with MapLibre's low-priority revalidations last. When MapLibre drops a
  request, the app cancels its wait or download. The app reads
  `TileNetworkPolicy.decide` immediately before each request and uses the
  policy's `WhileSubscribed` flow to wake held requests. The provider answers
  each request once. Styles, TileJSON, sprites and glyphs are revalidated when
  MapLibre asks for them again, typically on a new map or style. See the
  `MapHttpResources` KDoc before switching to a MapLibre runtime that takes
  the app's `User-Agent`
  (maplibre-native-ffi 0.202612 or later, first used by maplibre-compose
  0.22.0). Preserve refused-map reporting and the OpenStreetMap expiry policy
  when changing loaders.
- **Refused maps:** a map whose server refuses it (a blocked client, a rate
  limit that does not lift) draws
  nothing new, which looked the same as no signal. `MapHttpFetcher` numbers
  each request as it goes out and tells every status a server answers to
  `MapTileRefusalWatch`, which names the catalog map by its tile address.
  Refused: a tile, style or TileJSON answered 401, 403 or 429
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
  draws what it drew this session, or the offline notices speak), and does
  not come back in that showing; closing it keeps it closed for that map this
  session. Nothing drawn or stored changes. The OpenHikes maps' tiles come from OpenHikes's own server through
  `VectorTileNetworkClient`, not MapLibre's requests, and are not watched.
- **Map Cache:** Settings’ *Storage* page sums every `RefetchableCache`
  (`:core:common`) bound into the graph: MapLibre’s ambient cache
  (`MapLibreAmbientCache`, in the database file `MapRuntimeConfigurator` hands
  MapLibre, cleared through MapLibre’s offline storage rather than by deleting
  the open file) and the browsed-tile, square, trail, Overpass, Commons, and
  map-style preview caches (`NetworkCacheModule`). *Clear Map Cache* empties
  only those. Never bind a store holding anything that cannot be fetched again
  (downloaded countries, hikes, photos, journals, drafts, map tiles kept with
  hikes) as one.
- **MapLibre's ambient cache** stores map resources up to
  `MAP_CACHE_BYTE_LIMIT` (50 MiB) and evicts the least recently
  drawn entries when it reaches that limit. The app reads expiry from
  `max-age` or `Expires` and keeps the validators. MapLibre can load an
  expired tile from disk unless it carries `must-revalidate`. A successful
  online revalidation refreshes the entry. MapLibre can keep an already
  rendered tile in memory until its renderer reloads it.
  - **OpenStreetMap** (`tile.openstreetmap.org`) permits re-visits from a cache
    that honors the response headers and prohibits offline downloads. The app
    marks this host's raster tiles `must-revalidate`, so a new cache read
    requires fresh data even when the connection is down. The app uses the
    server's remaining freshness lifetime, accounting for time already elapsed
    from `Date` and `Age`. MapLibre uses the same expiry for fresh reads and
    revalidation, so the app leaves out the seven days in `stale-if-error`.
    The raster source's fixed local URL fragment gives it a new cache key on
    upgrade. Tiles refill on demand from the same official URL, with no
    fragment sent. Normal eviction or *Clear Map Cache* removes old entries.
    [OSMF tile policy](https://operations.osmfoundation.org/policies/tiles/)
  - **OpenFreeMap** (`tiles.openfreemap.org`) limits offline downloads. The ambient
    cache follows the server's expiry and revalidation flag for viewed
    resources, so a stale copy without that flag can be read offline.
    [OpenFreeMap terms](https://openfreemap.org/tos/)
  - For **OpenHikes** (`tiles.openhikes.app`), the vector map and
    downloaded country archives load through the app's own providers and use
    their own offline policy (*The OpenHikes map without a signal*, below).
  - **Stadia Maps and Thunderforest** were available in earlier Android versions.
    Entries from earlier versions leave through normal eviction or
    *Clear Map Cache*.
- **The OpenHikes map without a signal:** `OpenHikesBasemapTileProvider` and
  `OpenHikesExtrasTileProvider` answer each tile from a downloaded country,
  then from the tiles browsed before
  (`BrowsedVectorTiles`, memory then disk, asked before the network policy is),
  then from the server, then from a copy an older archive left, then from the
  tiles kept with hikes. Offline, a tile none of them holds is drawn from the
  nearest parent one does hold, up to four zooms out (`MvtOverzoom`). The live
  map's sources ask for the server's deepest zoom with or without a connection
  and are one and the same through a drop (`OpenHikesVectorSourceSpec`): they
  are made anew once the connection is back only if a tile they asked for before
  that was answered by neither a downloaded country nor the archive in use
  (`MissingMapTiles`). With a connection up throughout, a tile whose server
  failed is asked for again with no gesture (`LiveMapTileRetries`): its MapLibre
  request stays open, since MapLibre repeats none for a tile in view, and is
  answered once the tile can be read. A composed tile drawn without its extras
  is invalidated by itself instead (`ExtrasTileRetryTracker`). Every source waits
  the same way, 61 seconds and then twice as long each time up to five minutes, or
  until a server's `Retry-After` has passed, and nothing is asked for while the
  tile is out of view, the hiker can see no map (the app is in the background, or
  a full-window screen or the full-screen search covers it), or Data Saver says
  no (`TileBackoff`). Ground with no tile at all shows
  the palette's `empty` gray, never the water color; the sea is a water polygon
  at every zoom.
- **Auto-Save Tiles:** while the switch is on and a hike is selected
  (`MapClaimCoordinator`'s top claim), `BrowsedTileKeeper` keeps the tiles the
  map fetches anyway inside that hike's corridor, never one more request. Only
  maps whose terms allow keeping tiles on the device do it, each answer cited
  next to its `MapStyleCatalog` entry (`MapStyle.keepsBrowsedTiles`): the
  OpenHikes maps (basemap and extras to z15, the zoom a trail is read at). A
  kept tile carries no date and is drawn only when the network cannot answer.
  OpenStreetMap's tile server forbids offline use, and OpenFreeMap's terms
  allow only offline downloads the hiker starts and say nothing about keeping
  viewed tiles, so neither is kept. A tile a downloaded country covers is never
  kept, and neither are Hiking Routes squares or terrain relief. Tiles are kept
  by the same two providers: the map gets each tile first; keeping it is
  queued after, on the keeper's own worker. Nothing reads MapLibre's ambient
  cache: a tile MapLibre draws from it is kept the next time MapLibre asks for
  it.
- **Attribution:** `MapAttribution` (`:core:model`) holds the credits:
  OpenStreetMap (ODbL), ESA WorldCover (CC BY 4.0), Copernicus, OpenFreeMap and
  OpenMapTiles, and the Waymarked Trails style credit. The map always shows those
  of the style and the overlays it draws. Map Modes shows them too, and with them
  those of every map and sample pictured there (`MapAttribution.forMapModes`),
  drawn on the map or not.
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
  disk during recording; write the final `Hike` route at Stop (or recover
  after process death). Only a draft with positive local ownership is eligible
  for orphan cleanup. A write that fails ends no recording while the journal
  keeps it for a retry; only retries that run out do. A pause, resume, or stop of
  the hiker’s that a full phone has no room for is marked in the track file in
  place, so a new process does what they asked. With room for neither, the
  recording ends and says so (`TrackJournal`’s KDoc).
- **A hike that ends by itself:** The service is sticky while it is in the
  foreground, so after a kill for memory or a crash Android starts it again and
  the hike goes on by the rules of a launch. Whatever cannot go on, and a
  recording that fails in a living process, is told in one dismissible
  notification while the app is off screen (`InterruptedHikeNotice`), except
  what the hiker had paused or has seen waiting on the recording screen. So is a
  Start that came to nothing (`RecordingSessionState.isStartLost`), which the
  map also says in a dialog once the recording screen is closed: there is no
  activity capsule to say it. It is over only once dismissed or started anew.
  After a
  reboot or an app update, which restart no service,
  `InterruptedHikeCheckReceiver` only tells, as does the alarm of a long
  Auto-Pause where Android did not get to a restart.
  `RecordingForegroundService`’s KDoc says what Android allows and why.
- **Location switched off on the phone:** Android keeps the request for fixes and
  delivers again once Location is on, so `LocationFeed` reports the switch
  (`isLocationOff`) rather than a failed registration. It relies on no single
  callback: the listener’s word and Android's mode and provider broadcasts each
  have the providers read again, as does a request made with Location off, and any
  new fix says that Location is on (`LocationSwitch`).
  - *The break:* every fix says when Location last went off before it
    (`LocationFix.locationOffAtElapsedMillis`). Two fixes that differ in it have a
    `RouteBoundary` between them, however short the outage, so the unseen stretch
    is neither distance, trail, nor time, and *Check Route* has no gap to offer.
  - *The wait:* `LocationOffWatch` tells both engines once Location has stayed off
    for 3 s (30 s when it had just come back, so a switch that flaps is told once).
    The recording or walk then waits in a pause it ends by itself when Location is
    back. A Start, Resume, or recovery with Location off waits the same way. The
    screens and the notification say *Location is off* and open Android’s Location
    page on a tap; the widgets, the tile, and the watch’s mirror show the paused
    outing it is. Going on asks for no service start, which Android refuses from
    the background. After a process death it is an ordinary paused recording or walk.
- **The hike clock (`HikeClock`, `:core:common`):** Every time a hike is made of
  (its fixes, pauses, Auto-Pause's wait, step counts, a followed walk's active
  time) is on one clock, on the phone and on the watch. A location fix is
  stamped on it by its elapsed realtime, never by `Location.time`, which is the
  satellites', so how old a fix is never depends on the device's wall clock. The
  fix carries that elapsed realtime until an engine uses it, and only then is it
  put on the clock (`HikeClock.placed`): a clock changed while the fix waited in
  a queue moves neither its age nor its place.
  While a recording or a walk is under way the clock is the wall clock as it read
  when the hike began, carried on by elapsed realtime: a wall clock changed
  meanwhile moves nothing. The journal, a walk in progress, a walk handed to
  *Record Instead*, and the watch's journal each keep a `HikeClockMark`, which
  a later process carries on from: exactly within one boot (told by Android's
  boot count), and after a reboot by the wall-clock time that passed, never
  behind a time already stored. What runs on the wall clock (a notification's
  stopwatch, a photo's time, dusk) is converted where it meets the hike. How often
  the notification, the widgets, and the watch's mirror are refreshed is timed in
  elapsed realtime, and a changed wall clock is itself a reason to refresh what
  is drawn from it, once: with the next fix, or on Android's time-change
  broadcast (`WallClockChange`) when none comes first. A photo
  taken during a recording while the wall clock was changed is saved without a
  position, since its shutter time may be on either clock. Following on the
  watch keeps no times and does not hold the clock: it only needs a fix's age and
  the time between two fixes (`LocationFix.takenAtMillis`), both elapsed realtime.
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
  - Rate-limit notification updates and expose Pause/Resume actions only (while
    Location is off, the way to Android’s Location page instead) — never a one-tap
    destructive Stop from the lock screen.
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
  says *Near the trail* and watches GPS for up to 15 minutes, counted in elapsed
  realtime: the location request itself ends then, also while the phone sleeps
  and the inexact alarm that ends the notification is late. Only the same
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
- **Hike reminder buttons:** A reminder names the recording or walk it is about,
  and its button acts on that one alone, after restoring what an earlier process
  left open: a reminder outlives the process that posted it. If what was left
  open is another recording, the button leaves it to the app's own start.
  *Resume* opens `QuickSettingsCommandActivity` (below) rather than sending a
  broadcast, because Android lets no receiver open a screen after a tap on a
  notification, and an outing that cannot go on has to be shown
  (`HikeReminderResumeScreen`). An outing without location access, or whose
  service Android refuses, stays paused, its reminder still up. *Pause* never
  needs a screen and stays a broadcast, which ends once the pause is on disk.
- **The reminder of a long Auto-Pause** is an inexact `AlarmManager` wake-up
  (`AutoPauseReminderAlarm`), so it comes while the phone sleeps. Only the
  process that records reminds. One begun for the alarm brings back neither the
  recording nor its service: that recording stopped, and `InterruptedHikeNotice`
  says so, unless the hiker stopped the app themselves (`EndedProcesses`).
  Whatever ends the pause cancels the alarm, and so does that notice, so the
  hiker is told once.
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
  dynamic shortcuts over `openhikes://hike/<id>`, follows renames, disables
  pins of deleted hikes, and enables them again when the hike is back under
  its id (a library restore keeps ids). It uses only `androidx.core`, so
  shortcuts never leave the device.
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
- **Paths (`WatchLinkPaths`, encoded by `WatchLinkCodec` unless another codec is
  named):**
  `recording` (phone push, latest wins, dropped when out of reach),
  `recording/request` (watch asks and opens a watching lease), `command` and
  `command/outcome` (a press and its answer, matched on the command id, never
  retried), `trail` (phone sends one hike's `WatchTrail`, ≤ 96 KiB),
  `trail/received` (the watch's receipt, before the phone says "Sent"),
  `trail/check` (the watch names its kept trails and revisions) answered by a
  refreshed `trail` or `trail/gone`, `trail/map/request` (the watch asks for a
  block of a kept trail's map) answered by one `trail/map/picture` for each
  square (both encoded by `WatchTrailMapCodec`), and the walk transfer (encoded by
  `WatchWalkTransferCodec`): `walk/offer` and `walk/chunk` from the watch,
  `walk/answer` from the phone, and `walk/request` (the phone asks the watch to
  offer what it keeps). `settings` tells the watch whether the phone's
  Auto-Pause and Junction Warnings switches are on, and which unit the phone
  shows distances in (`WatchSettingsLink`): as the phone app starts, when one
  changes, and at each `recording/request`, `trail/received`, `trail/check`, and
  `walk/offer`. The watch keeps each as it last heard it (`KeptPhoneSetting`,
  in `noBackupFilesDir`), a message that leaves one out changes nothing of it,
  and until the watch has heard the switches they are as the phone's start out:
  Auto-Pause on, Junction Warnings off. Only
  the walk transfer and `trail/map/request` start a phone app that is not running, so a watch that was out of
  reach of a change can hold the old settings until then, or until the phone app
  next runs. A new region starts it by itself (`LocaleChangedReceiver`), so a
  watch in reach hears of a new unit with the phone app closed too.
- **One distance unit on the watch (`WatchDistanceUnitSource`):** every figure
  there is measured in meters and drawn in the unit of `settings`, whatever
  unit came with a `recording` reading or a `trail`: the watch's own hike, the
  phone's, the kept trails, the one followed, the tile, the watch face, the
  ongoing activities, and what TalkBack reads. A new unit redraws them all. A
  phone app from before `settings` said the unit still names one with each
  reading of a hike under way and each trail, so the newer of those stands in
  (`WatchDistanceUnit`), the reading's until the watch app's process ends; a
  watch that has never heard from a phone uses its own region's. The tile, the
  watch face, and the notifications never wait for the unit behind the link or
  another message: one in `settings` counts at once, and the kept trails are
  waited for a second at most.
- **Phone half (`:app` `WatchRecordingMirror`):** a live listener while the
  process runs (always, while a recording does), no exported component. Pause
  and resume go to `RecordingController` against the session; Stop goes through
  `QuickSettingsRecordingCoordinator.stopActiveRecording`, so a short hike with
  keepsakes is refused (`FINISH_ON_PHONE`) rather than discarded. A Resume that
  Android refuses, as it can with the app closed, is answered the same way and
  leaves the recording paused. There is no Start: a `location` foreground service
  cannot start from the background.
- **When the phone sends (`WatchMirrorPublication`):** state changes at once;
  figures at the 20 s floor only while the watch is looking (a 90 s lease the
  app renews every 60 s and a tile glance opens); an unchanged walk every
  5 minutes as a keepalive. A command forgets the baseline. The first idle
  push after an active recording marks its end in the existing message, even
  if the watch missed every active reading. Earlier watches read it as an
  ordinary idle push.
- **Watch half:** `:core:wearable`'s `DataLayerListenerService` (Play services'
  bound listener) hands messages to `PhoneLinkReceiver`, which feeds
  `PhoneRecordingRepository`, whose `WatchPhoneLinkState` is the one value
  the app screen, the tile, and the ongoing activity draw from. A reading
  expires after two missed keepalives; silence after a request means nothing is
  recording; an unanswered press ends as `PHONE_UNREACHABLE` and keeps the
  running hike on screen. Asked again, the phone's last answer stays on every
  surface until the next one replaces it, unless it is as old as an expired
  reading; that an ask is out (`isAwaitingAnswer`) is kept apart from it, and
  the watch's own Start waits for that answer.
- **On the watch face (`HikeComplicationService`):** a complication in short
  text, long text, and a ranged value, from the same three states as the app
  and the tile. `WatchGlanceOrder` (`:core:model`) is the one order for the
  tile and the complication: the watch's recording, the phone's, a follow on
  the watch (which the tile does not show), then a hike that waits on the
  hiker. The face is given figures and a state, never a position, trail name,
  or title, since it can be another developer's. `WatchComplicationSync` asks
  the system for an update when `WatchGlanceAsk` says so: at once for a change
  of state, otherwise no more than every five minutes, Android's limit. The
  request is a broadcast on every version of Wear OS
  (`SystemComplicationRefresher` says why the library stays at 1.2.1 for that).
  Between requests the face counts the clock itself. Every glance under way
  ends on the face by itself (30 minutes for the watch's own hike, renewed by
  an alarm while the app lives; 6 hours while paused; the phone's reading when
  it expires) and gives way to a way into the app, which is also all that a
  face without timelines shows. Each start of the process asks once, so a
  restart or an app update leaves nothing old.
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
- **A trail's map (`WatchTrailMap`, `:core:model`):** Wear OS maps take no tile
  overlays and `:wear` has no renderer, so the phone draws the map and the watch
  keeps pictures of it: web-map squares of 384 px, a few over the whole trail
  and one row along its walked line at the finest zoom, up to 16, that stays
  within 160 pictures. Both sides work the same squares out from the line that
  was sent, so none are listed. The watch (`WatchTrailMapRepository`) asks for
  what it lacks a block at a time (`WatchMapBlock`, at most 4 × 4 squares,
  which the phone draws in one go), waits for each block's answers, goes on to
  the next trail after two blocks in a row the phone could not draw, and ends
  the round when the phone goes quiet or out of reach, which it checks before
  each block; the next round starts when a trail arrives, the app opens, the
  phone comes back, or a picture arrives that no round waits for (Android had
  closed the app), and skips what is held. A round nobody asked for waits while
  either device records. On the phone, `WatchTrailMapReceiver` queues expedited
  work for each watch (`WatchTrailMapWorker`), because Android freezes a
  background process long before a block is drawn; `WatchTrailMapDrawer`
  answers only for squares of a hike in the library, with
  `TrailMapPictureRenderer`'s dark look, in WebP of about 8 KB. A 5.5 km trail
  comes to about 45 pictures and 360 KB. `FileWatchMapPictureStore` keeps them
  in `noBackupFilesDir/trail-maps`, by square, so trails share them, and
  squares no kept trail needs are deleted.
- **Following on the watch:** `WatchTrailFollower` (`:core:model`) applies the
  phone's own rules (`LocationFixPolicy`, `RouteProfile`, `TrailWalkCoverage`,
  `JunctionAnnouncer`) to fixes from the platform fused provider every 5 s,
  inside a `location` foreground service (`TrailFollowService`, not exported)
  that runs only while following and stops at the trail's end. Following
  records nothing. It taps before junctions only with the phone's Junction
  Warnings switch on (`WatchJunctionWarningsSwitch`); the next junction is on
  screen either way. A position more than 30 s old is not where the hiker is
  (`WatchFollowPosition.isStaleAt`): the follow screen and the map then say they
  are finding it, and name no turn, until the next fix. Its ongoing activity
  steps aside while the phone or the watch records. `TrailMapScreen` shows the
  hiker on the trail's map with their heading (`WatchCompass`, listened to only
  there, lit). It draws the line even with no pictures, never joins it across a
  pause, names the map's sources whenever a picture is drawn (their full credits
  end the two screens it opens from), and with the wrist down shows thin lines
  on black, moving the hiker, or the dashed ring where they last were, at the
  ambient tick.
- **Recording on the watch (`WatchRecorder`):** the watch owns the walk from
  Start to Stop. Start asks the phone first and refuses while it records or has
  not answered (`WatchStartRefusal`), so there are never two owners of one
  walk. Fixes come from the follow's source and cadence, pass the phone's
  `RecordingFixPolicy` (`WatchRecordingSession`, `:core:model`), and are
  appended to `FileWatchJournalStore` (`noBackupFilesDir/recording`, one JSON
  line each) before the walk counts them; a pause is a journal entry, never
  distance, and the walk's start, each resume, and the first point after the watch's
  wall clock was changed mark the hike clock. Writer and readers share one rule for a point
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
  pauses it and says why, so a walk is never shown recording without it. With
  Location off in the watch's settings, Start, Continue, Resume and Follow begin
  nothing, say so, and offer the setting; switched off under a walk, it ends the
  fixes, which pauses the walk and ends a follow. Neither goes on by itself when
  Location is back. A pause,
  whoever asks for it, stops the clock at once, before the disk has answered, and
  no later fix counts; one the full storage would not take is tried again until
  it is written, and Resume writes it first, so no fix follows an unwritten
  pause. A walk whose hiker stands still pauses itself and resumes when they walk
  on, by the phone's `AutoPauseWatch` over positions alone (`WatchAutoPause`), so
  a rest breaks the same walk at the same places on either device
  (`AutoPauseWalkFixture` holds both recorders to it). That pause alone keeps the
  fixes coming, at the recording's pace, and is its own journal entry, dated from
  the stop: the points kept since are taken back. Its end is journaled in one
  write with the ground walked until the rule was sure of it; while a full disk
  refuses that write the walk stays paused and holds the ground (the last 64
  fixes), which joins the walk however the wait ends. A journal that outlives a
  Stop without the record of such a pause is still known for the kept walk's
  (`WatchWalk.coversJournal`), so one hike never becomes two. The screen offers
  Resume and Stop during it, as the phone's does. It becomes the hiker's, which
  only Resume ends, when a tap on Pause meets it, when the service or Location
  goes, and at once when the switch is turned off. The switch is the phone's
  (`PhoneAutoPauseSwitch`), on until the phone has said otherwise, as with a phone
  app from before it did. The climb and the average speed under the distance are
  the phone's `RecordingDistanceAccumulator` over the watch's own fixes, brought up
  to date by each fix, so they are the saved hike's; the watch has no barometer
  reading, and a figure it cannot say yet is a dash, never 0. A start, a pause, a
  resume, and a stop, also those the walk makes by itself, are each confirmed by one
  tap (`RecordingWristTapper`) once it has happened: a start or resume when the
  journal has it and its service is in the foreground, a pause as it begins, a stop
  when the walk is kept. The tap is left out while a junction warning plays. With
  the wrist down the figures wait for the ambient tick, as the clock does
  (`atAmbientCadence`). Stop always asks,
  writes the walk whole to `FileWatchWalkOutbox` (`noBackupFilesDir/walks`),
  and only then lets the journal go. The sender never offers a walk the
  recorder may still replace (`WatchQueueHold`, ported from iOS #1572): none
  until the journal is read, and never the walk recorded, saved, or waited on.
- **Hand-over (`WatchWalkSender` → `WatchWalkReceiver`):** gzipped JSON
  (`WatchWalkCodec`) named by its SHA-256, offered then sent in 48 KiB chunks,
  each answered by the phone with the next index it wants, so a lost message or
  a restart on either side resumes where it stopped. The phone (`:app`, woken
  by a manifest listener for `walk/offer` and `walk/chunk`) stages chunks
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
  in reach (Play services wakes the listener), either device stopping its
  recording, the process's own retry (60 s, doubling to 30 min, while the
  process lives), and an attempt of the background retry. A watch Stop that
  saves a hike uses its existing asked-for round. A short or unsaved Stop
  starts an automatic round for earlier waiting hikes. The phone's marked idle
  push can start a round even in a fresh watch process. Earlier phones'
  idle pushes can do the same when they replace a running or paused reading.
  Order and dedupe use the phone's reading time. An idle refresh without a
  stop, an expired reading, and a lost connection provide no stop signal.
  The recorder letting go of a walk a round had to leave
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
  the reason for a timed attempt, but still goes in any round that runs,
  including when a recording ends. *The schedule:* a round about to offer a
  walk with attempts left to a phone in reach starts it over just before its
  first message, so a process that is frozen or ends mid-send, or after a
  failed send or a lost or `unavailable` answer, still tries again; attempts then come about 5, 15, 35,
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
  request in a fresh process reads the journal first. It is also in a
  notification that opens the Record screen (`NotificationInterruptedHikeSurface`),
  up until the hiker has chosen: it alerts once for each such walk, and a later
  process start puts it back silently. While a failing disk leaves open whether
  the walk is settled already, none is posted; one the hiker did not allow is
  posted once they do. `InterruptedHikeCheckReceiver` starts the
  process for it after a restart of the watch and after an app update. No
  ongoing activity is posted for such a walk: nothing records.

---

## Material 3 Expressive component mapping

- **Surface hierarchy** uses the local M3 scheme’s `mapControlSurface` and
  `mapSheetSurface`. Light controls and sheets use `surfaceContainerLowest`
  with shadows to separate them from the map. Dark controls use `surfaceBright`
  above a `surface` sheet. Floating chips, small map buttons, and the secondary
  toolbar get a 1dp dark edge where shadows would blend into the map. Selected
  states and Record keep their accents.
- **Accents and light cards:** One teal palette (HCT hue 212) in every scheme.
  The filled and tonal pairs of both themes, the neutral fill, and the light
  theme’s cards are Google Maps’s own values. `dynamicColorScheme` puts them over
  the wallpaper’s colors, so a button looks the same on every phone. All light
  cards are one shade, so a surface nested in a card takes `mapSheetSurface`.
- **Fallback palette:** High-contrast, outdoor-legible stone surfaces and a warm
  trail-blaze tertiary under the same teal accents, used when Dynamic Color is
  off and pinned in screenshot tests. The watch keeps the pine accents
  (`PineWatchPalette`).
- **Expressive widgets:**
  - Map Modes floats in a circle on its own and shares a
    `VerticalFloatingToolbar` with the compass while rotated and zoom on
    side-panel layouts. `MapControlButton` gives the small Map Modes and credit
    surfaces a full 48dp target above the tappable map.
    `FloatingActionButton`s for My Location and, on the home map alone, Record
    dock above the sheet. The compass (`MapCompassButton`) is a drawn red-north needle turned against the
    camera bearing in the draw phase, so rotating the map never recomposes it;
    TalkBack hears which of eight points the map faces. In heading-up, My
    Location shows a heading arrow rather than a compass, so the two never look
    alike.
  - Connected toggle buttons: a `ButtonGroup` for a hike’s *Details* and
    *History*, and a `Row` of `ToggleButton`s with `ButtonGroupDefaults`’ shapes
    and spacing for how far around to look for places.
  - Material 3 `SearchBar` and `ExpandedFullScreenSearchBar` float over the
    map on compact windows. The docked field sits at the top of the side
    panel on wide windows. Both share one `HomeSearchViewModel` and keep
    Settings inside the 48dp search pill, which grows with the text.
  - Settings leaves the sheet (`SettingsPlacement.kt`, `:app`). In the
    bottom-sheet layout `SettingsWindow` gives it the whole window, over the
    sheet, which keeps its height for the way back. In the side-panel layout
    `MapSidePanel` grows to the window’s edges and `SettingsMapScrim` dims the
    map. Both hold the one `NavDisplay`, so turning the phone keeps the page. The
    map is hidden from TalkBack in either. Map credits and an activity under way
    stay up beside the panel, with their buttons disabled. A dark map beside a
    light panel, or a light one beside a dark panel, is covered by the panel’s
    surface behind the status bar, whose icons have one color for both.
  - A place picked from search opens `SearchedPlaceRoute` (`:feature:map`):
    `SheetHeader` with the place’s name and address, *Weather* and *Trails
    nearby* buttons, and its coordinates. Its ViewModel pins the place through
    `MapClaim.placeMarker`, so the pin lives exactly as long as the route owns
    the map, and the shell clears the search once the route leaves the back
    stack.
  - `ElevatedFilterChip` / `ElevatedAssistChip` home chips (`HomeChipRow`)
    under the search pill over the map, flat `FilterChip` / `AssistChip` under
    the docked field in the side panel. The pills are 36dp tall at default
    font scale with 48dp touch targets. The *Community trails* selection is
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
    viewers and the walk share editor keep their own bars, because they draw
    over a photo instead of the sheet.
  - The weather chip (`WeatherChipSlot`, `:feature:weather`) reaches the other
    features through the shell, which alone sees both: `ShellHomeScope.weatherChip`
    for the home sheet’s title in both lists, and `OpenHikesNavigator.weatherChip`
    for the hike, community trail, and recording headers. Each header tells the
    chip which `WeatherSubject` it is about, and the chip compares its key with
    the reading’s, so the two must be made from the same route midpoint. The
    forecast it opens is a plain sheet screen on the sheet’s own surface, and
    `SheetDetentMemory` keeps the sheet’s height from before each open forecast.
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
  - Each screen builds its `SheetContextActions` from its own state and ViewModel.
    `SheetContextActionRow` draws them as tonal buttons, and over the map as
    opaque 48dp pills. Junction warnings are a `FilterChip` in both.
    For compact hike details, `HikeDetailMapActions` lets the top entry supply
    the shell’s row. Its measured height keeps the camera framing, floating
    controls, and expanded sheet clear of the chips. *Add Place* reaches
    the shell, which knows where the map is looking, through
    `AddPlaceRequestRelay` (`:core:map`) so `:feature:*` stays independent of
    `:app`.
  - A scale bar (`MapScaleBarSlot`) that floats above the attribution pill and
    activity capsule while the hiker zooms and fades 1.5 s later, taking no
    layout space so the credits are never squeezed. `MapScaleBarPolicy`
    (`:core:model`) picks the round distance that fits the room the slot is
    given; the bar is the only collector of the per-frame camera scale.
  - `LinearWavyProgressIndicator` for a library backup or restore and for a
    recording being saved or recovered; `CircularProgressIndicator` for downloads
    and Edit Route’s routing.
  - **Material Symbols** vector drawables — never copied SF Symbols.
- **Copy & formatting:** Keep user-visible copy to 1–2 crisp sentences, American
  English in `values/strings.xml`, typographic apostrophes (`’`), `<plurals>`
  (never `if (count == 1)`), and locale-aware `NumberFormatter` / `MeasureFormat`.
