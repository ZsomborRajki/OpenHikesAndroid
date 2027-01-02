# Architecture Reference

Supporting architectural detail for OpenHikes on Android. Enforceable rules,
toolchain pins, and settled decisions live in [AGENTS.md](../AGENTS.md).

---

## Module layout

Vertical feature slices on top of focused core modules. The reference projects
are [`android/nowinandroid`](https://github.com/android/nowinandroid) for the
modules, the data layer, and testing,
[`android/androidify`](https://github.com/android/androidify) for Material 3
Expressive and Navigation 3 in one app, and
[`android/nav3-recipes`](https://github.com/android/nav3-recipes) for the back
stack and its entry providers.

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
│   │                            #   RecordingFixPolicy, AutoPauseWatch,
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
│   │                            #   crash-safe TrackJournal, motion sensors,
│   │                            #   Live Updates controller
│   ├── map/                     # Map surface contract + MapLibre Compose adapter,
│   │                            #   PMTiles/offline country source, route renderers
│   ├── wearable/                # Play services boundary for WearableMessageLink
│   │                            #   and the phone’s PlayDriveAuthorization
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
├── baselineprofile/             # Test-only module: records the Baseline Profile
│                                #   the release build ships and measures it, with
│                                #   :releasetest's steps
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
Changes reach active collectors without a restart. Hike data keeps its original
measurements.

## Storage, backup & device-transfer layout

The backup rules are in [AGENTS.md](../AGENTS.md#storage--backup-policy). Both
apps exclude everything they store from Android Auto Backup and device transfer
(`res/xml/data_extraction_rules.xml`). The phone offers two independent choices
in Settings → Backup.

- **No-backup directory:** Store non-transferable files (the device-local
  database `openhikes_local.db`, offline country PMTiles archives, atomic
  offline index, `TrackJournal` files, tile/routing caches, map tiles kept with
  hikes, first-run tip retirement, the map's last viewpoint, which says roughly
  where the hiker has been, saved hikes' thinned map lines, the trail Background
  Trail Tracking is armed for, `datastore/armed_trail.pb`, and the last weather
  reading and the last severe-weather warning a notification was posted for,
  `weather_last_reading*.json`, and the library backup or restore under way,
  `library_transfer.json`) in `Context.noBackupFilesDir` (or cache dir where
  appropriate) as defense in depth alongside `dataExtractionRules`.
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
  missing and sweeps tiles no claim holds, or sweeps nothing while a claim file
  or their folder cannot be read. The rules (`KeptTileRules`,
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
  set; a style added later keeps nothing unless its entry says so.
- **Saved hikes' map lines:** the map, the list rows and the search draw each
  hike as a thinned line of at most 256 points (`LibraryLineOutline`).
  Only the selected hike is drawn from its full route, which is read and decoded
  for that hike alone (`HikeRepository.observeMapRoute`); until it is there, the
  thinned line stands in for it in the look of the selected route.
  `LibraryLineStore` (`:core:data`) reads the library once for all of them,
  never holding more than 2 MB of stored routes, or one route that is longer,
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
  as well. After both files open on disk, a marker beside the device-local
  database records that this installation has a library. A missing or zero-byte
  portable file then counts as corruption. Before that marker existed, a local
  database, saved photos, kept map lines or SQLite logs can also establish
  prior use. An empty first-creation journal alone does not. When the portable
  file is lost, only a staged copy of the local database is opened to check
  compatibility. If neither file failed to open for another reason, the
  corruption notice offers backup recovery. The existing
  importer builds a replacement pair and photo directory in isolation. If
  only the device-local database was damaged, the replacement starts with a
  copy of the healthy portable library and its photos. If only the portable
  database was damaged, recovery keeps the device’s Trail Maker drawing, recent
  stops, Health Connect links, and the keys of hikes shared by link. Hike-local
  state is rebuilt from the restored trails, and queued Health Connect changes
  from the damaged library are cleared.
  OpenHikes opens and checks the replacements before a journaled swap. An
  interrupted swap rolls back before the next Room open, and a committed swap
  opens the replacement on the next process launch. Both original databases,
  their sidecars, and the original photo directory stay together in
  `noBackupFilesDir/library-recovery/`.
  Settings offers explicit removal of these files in *Backup*.
- **A launch without the library:** `LibraryStorage` (`:core:common`) answers
  `TEMPORARY`, and the map shell shows *Saved Hikes Unavailable*.
  `LibraryStorage`'s KDoc lists the parts of the app that must not take the
  empty stand-in for a library whose hikes are gone. A recording goes on in its
  journal alone: the KDoc of `DefaultRecordingController` says how a stopped one
  is kept (`KeptRecording`) and saved later, and `RecordingJournalPlaces` holds
  the places shared with it.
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
  the space first: started by itself it could take what the hiker just freed.
  While its rest does not fit, it says that the space is missing, also where
  WorkManager's database cannot be opened to ask about it. A placed trail
  widget with no redraw queued is drawn again at the next start
  (`TrailWidgetLostRedraws`) or by Android's own update every six hours, and
  every round that sends a watch hike arms its retry afresh. The library's own
  databases open on some such launches and not on others, by the space their
  logs find to reuse, so `LibraryStorage.isPhoneFull()` has the map shell name
  the storage on either. The watch's home screen asks `WatchStorage` each time
  it shows.
- **Optional Google Drive sync.** Only *Connect Google Drive* can start account
  selection. The phone remembers the Drive permission ID, account email, a random
  writer ID and last successful sync time in its excluded Proto DataStore. On
  foreground launch, `DriveSync` checks durable storage and network policy, obtains
  a short-lived grant silently and checks the account ID before listing or
  transferring anything. A missing grant needs another tap in Backup. Opening the app while
  a pass still runs owes one more pass after it, because Android may have frozen the first.
  That one is dropped when the app is left, on Disconnect, or without access. See
  [Google Drive setup](releasing.md#google-drive-sync).
  - `RoomDriveReconciler` lists the private app folder once per pass. If another
    phone replaced a listed file before it was read, the other hikes still sync, and
    the pass ends with one more listing for the hikes it missed.
  - A Google account with no storage left answers an upload with 403 and the reason
    `storageQuotaExceeded`. Only that reason counts, because rate limits are a 403 too.
    The pass goes on with what needs only a download, and with uploads smaller than any
    that was refused, so one long hike never holds back the others. Most deletions are
    that small, and the files they retire make room. A merge waits with its upload, so a hike changed on both sides
    stays as it is here. Settings says that Drive is full, and the next pass tries again.
  - The portable
    database tracks each participating hike’s changes and explicit deletion in
    `hike_revisions` in the same transaction. The local database remembers the
    last joined version and Drive file ID per account and hike. Before a pull it
    stages that checkpoint in the local database. The portable transaction writes
    a matching random token alongside the hike. On restart only a matching token
    completes the checkpoint, even if the hiker made another edit in the meantime.
    Each hike keeps portable receipts for up to eight accounts, newest first.
    Before the first upload, a provisional receipt identifies the attempted
    local version. If the reply and the local database are lost, only a matching
    validated Drive file establishes that base. On an empty listing, sync can
    replay the first upload with the current writer only if the resulting
    version matches the receipt’s digest. For an already tracked hike the
    first writer’s suffix is a digest of the replica and random revision token,
    so the receipt needs no writer ID. A changed writer or changed content
    must wait for verification, as must a conflicting successor without the base.
    `StoredReceipt` owns the text of a receipt and describes every form of it, and
    `ReceiptLine` the marks between receipts. A receipt names no account and no writer, only
    hashes of them. The counters of a live one let a phone that lost its local
    database verify a strict successor after the original file was retired.
    Older receipts without counters need the matching file or a validated
    branch. Reconnecting the same account can replace its writer ID without
    losing that evidence. A reverted edit can change the SQLite token while
    leaving the content unchanged.
    Before each live upload the receipt identifies the attempted local version,
    its content digest and the revision token of that send. An edit after a
    lost first reply keeps the original version digest and counters separately.
    If another phone has replaced the latest upload, a single validated strict
    successor can settle it after checkpoint loss when both the local token
    and content still match. An identical reimport changes the token.
    A listing of the parent alone can
    hide a successful upload followed by another phone’s deletion. For the
    same content, sync replays only the exact attempted version or waits for
    verification. Recovery writers derive from the replica and revision token
    so another lost checkpoint need not change the writer. A later offline
    edit keeps the attempt’s stamps on untouched fields and places. After
    checkpoint loss, sync can recognize the attempt on Drive or reconstruct
    its exact version from the agreement and the current field digests.
    If neither works, the edit waits. Competing place notes can still fork
    from the agreement when the fork repeats no attempted changes.
    A later local deletion can retire the attempted write if Drive still lists
    it, even inside a join. The receipt keeps the attempted writer counters
    under hashed identifiers. A tombstone or a live join can settle the deletion
    only if its retired clock covers the attempt. A sibling that deleted just
    the earlier agreement leaves it pending. For edits to a live hike the
    receipt also keeps a digest of the attempted clock. If only the agreement
    remains, sync can verify its next tick against that digest and retire the
    attempt even after checkpoint loss. A different live version without proof
    of the attempted write leaves the deletion pending. So does an empty listing
    after checkpoint loss if the account had a live agreement or an unconfirmed
    first upload.
    Before sending a deletion, sync adds its digest to the account’s portable
    receipt alongside the live agreement and attempted edit. A retry can join
    another phone’s deletion. Either proposal may have landed, so sync keeps
    up to eight distinct proposals and defers a ninth send until a pass can
    resolve the earlier proposals. For a join it also keeps the digest of
    the local deletion. After checkpoint loss that digest permits an exact
    replay alongside new edits and deletions. Older receipts can verify the
    join from the original hike and listed deletions, leaving live edits for
    the merge. If the proposed join is live, the receipt keeps its digest
    and both clocks, hashing each writer once. While the hike is absent, a
    single validated file matching that join or strictly succeeding it settles
    the deletion. Otherwise sync can replay the exact local tombstone if one
    head and the phone’s own writers supply its identifiers and the reconstructed
    digest matches. If the hike was restored meanwhile, a file that confirms the join as
    the sole head authorizes the restore too. Sync rebuilds the local tombstone from it
    and publishes the restored copy over that tombstone, beside the live version, as
    described below.
    Only a matching deletion or its complete retired clock in a single validated
    file can confirm a tombstone proposal. While the hike is absent,
    another phone’s independent deletion can also settle the local deletion
    if a single validated record retires the latest attempted live write, or
    the live agreement when no later send is outstanding. A deliberate reimport
    still requires proof of that deletion and binds any subsequent restore retry
    to that parent alone. The proof is one matching deletion as the sole head,
    or a live version as the sole head that retired exactly that deletion or covers
    the saved checkpoint of it: another phone restored the hike too, or an edit the
    deletion never saw brought it back. The copy is published over the deletion, beside
    the live version, even if that version holds all that the copy does. Otherwise a
    deletion that saw only the live version would undo this restore as well. Each restore
    costs one upload, and the other phones only pull it. A backup does not say when its values were chosen, so
    `restoredBeside` lets a name, style, Follow choice or route edit that only one
    side has win, whichever side it is, and keeps the walks and places of both. If
    both sides set the same thing differently, both copies stay and sync reports it
    until the hiker makes them agree. If the live version holds all of the copy and the copy
    still cannot be published beside it, the phone takes that version and publishes nothing.
    This happens if the name there dates from the first upload and its stamp is too low to be
    sure to win over a copy without one, or if the phone lost the checkpoint of an earlier
    attempt, which then cannot be repeated exactly. Sync writes the receipt of a restore first, then its
    checkpoint, and only then sends it. So while the checkpoint still names the file of the deletion,
    the restore was never sent, and sync starts again from the deletion, also if the hiker has edited
    the copy since. A newer deletion as the sole head still waits.
    The same deletion, published again only to cover derived values, is not newer.
    If recovery replaces the portable database, the staged local copy keeps
    each account’s last known version, including a prepared pull, and clears
    the pending table. Recovery strips the revision token and file ID to force
    verification, except for an unconfirmed first live send. That checkpoint
    keeps its token and original writer, with an empty file ID. Even after
    reconnecting, sync can replay that initial tick on an empty listing if
    rebuilding the version from the backup reproduces it exactly. A new writer
    could bring back a hike or place another phone has already deleted.
    The backup has no sync history. The importer marks each newly recovered
    hike with its revision token, even when only the local database failed
    and the portable library still has receipts. A live checkpoint or receipt
    from before recovery requires the known version or a causal successor.
    Until then an empty listing or an older file, even one that exactly
    matches the backup, leaves both copies untouched. Only a receipt written
    after the recovery marker can establish a base for edits to a recovered
    hike on its account. If the hiker deletes the recovered copy and
    deliberately restores it again,
    an earlier deletion receipt can authorize that restore only when the exact
    deletion that account saw is the sole head after discarding superseded
    files. The provisional receipt keeps that deletion’s digest alongside
    the attempted version until Drive answers. The checkpoint alone is no
    proof that an upload landed.
    A retry checks Drive for the attempted version or the exact deletion
    this account saw, including on upgrade. If the checkpoint still matches
    the attempted version, a validated successor covering that version can
    also settle the restore. A further edit or deletion builds on the attempted
    version. Before replacing that checkpoint with a follow-up edit, sync
    keeps the original restore’s fingerprint and counters in the pending
    receipt, hashing the writer IDs. A peer can then prove it saw the original
    restore even if the follow-up upload never reached Drive. Without proof,
    the old deletion alone cannot settle a new local deletion or authorize
    a changed copy.
    Sync also recognizes a checkpoint left by an earlier recovery when the
    portable history is missing. A deletion checkpoint or an earlier deletion
    receipt for that account blocks publication when Drive lists no files,
    even if the phone sent the deletion and lost the reply. A listing of the
    original hike alone cannot replace that evidence, even when the hike is
    absent locally or matches a recovered copy. Sync needs the deletion or
    a verified successor before accepting a live hike.
    A phone seeing a deletion before it ever had the hike keeps a portable receipt
    so an intentional later restore in that library can sync. On upgrade, sync
    fills in that receipt if the hike is still absent. An ordinary backup import
    marks its new rows separately so even before that first sync they can
    advance the same deletion file the account already saw. If the phone sent
    a deletion and lost the reply, an ordinary restore must first find that
    exact deletion on Drive. The earlier live receipt cannot establish a base
    even when the imported content matches it.
    The hiker may also delete a hike and put it back with no sync in between. Nothing in
    the hike has to change for that, so the import adds a line to the receipts, with
    the revisions they knew until then. An account whose receipt still has one of those
    revisions has not seen the restore. Its next sync publishes the hike with a new
    tick of this phone’s writer, and all values keep their stamps. So another phone’s deletion
    that never saw the restore loses, its edits still win, and a deletion made after
    seeing that version wins as always. If the checkpoint was lost and Drive
    lists only such a deletion, the copy is published over it, unless an earlier send might
    have arrived and been deleted there. If Drive then lists another phone’s live version
    instead, an unchanged copy takes that one without a tick, and a deletion that never saw
    the restore can still remove it. An agreement has a new revision, which ends
    the line’s meaning for that account. It is removed with the last of them. Builds up
    to 0.1.3 skip and keep it. Opening a hike, or importing a backup over one that is
    still there, adds no such line.
    The deletion may also never have reached Drive. To tell the two apart, a pass with
    deletions to send first asks Drive for that many file IDs (`files.generateIds`, one
    request), and the portable receipt keeps the ID of every send next to the proposal.
    If the one listed version is the one the deletion was about to retire, or a later edit
    of it, sync reads those IDs directly. Earlier writes of this phone may be missing
    from it too, because the deletion covers them. A file it finds did land, so the listing is
    stale and the restore waits. If Drive has none of them, sync rebuilds the deletion and
    publishes the restored copy as its successor, as if it had landed. That also holds if
    another phone’s copy of the deletion turns up later. The receipt keeps the IDs until
    the restore is confirmed. Builds up to 0.1.3 kept no ID for a send.
    Nothing can settle such a deletion later, so the restore goes ahead on that listing
    alone.
    In a replacement library an
    unmarked copy can agree with an exact match only. Sync reads the
    listed files first. A single live version can supply additional walks, places or a
    missing custom name if it preserves every local value and the marker shows
    no subsequent edit. Otherwise both copies stay in place until they agree.
    If recovery replaces the local database, an unchanged copy can follow Drive’s
    deletion. An offline edit uses the matching ancestor if it is still listed
    and a fresh writer so no lost counter is reused. If that ancestor is gone
    and the copies differ, sync leaves both in place and reports a retry. The
    same applies to a remote deletion without evidence tying the local copy
    to the account, or to conflicting copies when an older account’s receipt
    may have been evicted. Other hikes still sync. A later pass can proceed if the
    ancestor reappears, the copies agree or the hiker reverts the local edit
    to the last agreed content. Retrying alone cannot resolve a persistent
    disagreement. Except for the file IDs of an unconfirmed deletion,
    account and Drive file IDs stay in the local
    database. Unchanged hikes cost no route reads or file transfers. No file
    contains credentials, account
    details, device state, images, photo metadata or pending photo requests.
  - Each new revision is a bounded gzip JSON record for one saved hike, including
    its route lines, places and walks. A deletion keeps only the hike ID and
    version information. Writers publish an immutable revision before retiring
    the superseded files they saw. A missing file or an empty library never
    implies deletion. Readers use version vectors, merge independent edits and
    combine walks and places by ID. Each place value carries the writers and
    counters of all surviving edits, even when two phones chose the same value.
    A removal supersedes only edits the deleting phone had seen. The version
    keeps concurrent alternatives for the same ID until a later edit or removal
    observes them. They pass the same place checks and the entire checkpoint
    version is bounded to 1,800,000 UTF-8 bytes.
    A restore gives a place new marks, and undoing the deletion under it can bring the
    old ones back. Two versions can then hold the same place under different marks and
    each have seen the other’s, which the merge takes for a removal. All builds have to
    merge alike, so sync puts such a place back in a write of its own on top of the
    join (`withPlacesNobodyRemoved`). A mark counts as removed only if a merged version
    has seen it and lacks the place. The place returns under its old marks, so a removal
    on another phone that had seen them still wins. If the versions disagree on what it says,
    the one that last changed its places decides. The write follows from the join alone,
    so every phone and every retry sends the same file, under a `derived.` writer named
    after the join. A deletion that saw the join therefore wins over it. Each repair takes one of
    the 256 writers a version can have, and a full version stays as it was merged. If an
    older build published the join, it can be repaired until somebody edits the hike, which drops
    the versions it was made from.
    Readers keep two full records’ worth of concurrent data and examine the
    entire bounded listing before enforcing that limit. Only a discarded record
    still needed after the last file is read needs another download. Concurrent
    changes to the same scalar field use logical order and a stable digest to
    break ties. Filled heights and surface or difficulty breakdowns that the app
    adds to an unchanged line keep that line’s order, so an unseen route edit
    outranks them. They travel with that exact line, never onto another. Against
    an unseen change elsewhere in the hike they can lose the tie, and the phone
    works them out again. Older builds gave them an edit’s order, which still
    reads and replays. An edit concurrent with a deletion survives.
    Derived values alone do not. A write of nothing else takes a tick of its own
    writer ID, `derived.` before the phone’s, so the version vector itself shows that
    a deletion saw every edit. The merge rule is the same in every build and still
    brings such a hike back, so the phone that notices publishes the deletion again
    with a clock that covers those values. An older build reads that as any newer
    deletion. Values an older build published carry no such mark. A phone deletes
    them only together with its own deletion, when they are the single next write
    over the version it last agreed on. Otherwise the hike survives. Values stored
    after that agreement never make a phone wait for lost evidence, and opening a copy
    kept for its photos does not publish it again.
    An edit of such a copy can meet a version that another phone restored or kept. It
    joins that version, with a stamp above the live one for each edited field and the
    lowest stamp for all others. Only the digest of the old values is left, so this takes
    one combination of both sides that gives that digest. If both changed the same field,
    there is none and the copy waits. It also waits if places or the line differ. A line
    that differs only in values the app worked out counts as the same, and the live one stays.
    A live version lists retired writer ticks by writer ID in `retired`. A
    merged record keeps its surviving concurrent writes in `branches`, each
    relative to the displayed hike, within the same record limit. The first
    writer with a different line stores that line and its own recording walk.
    Others with that same line reference it by digest. Each keeps its own
    clock so a late deletion removes only the content it observed.
    A new local edit or deletion replaces the branches. Place conflicts
    still follow the rule above. The checkpoint retains just `branchDigest`
    for this history. If an unchanged join needs to merge again, the reader
    requires the immutable file or a successor. Without either, the hike
    waits and sync reports it incomplete, unless Drive answers that the file is
    gone (next point). Then the phone publishes the join again without its
    branches, as one live version with the same clock. Older strict readers also
    report incomplete sync until upgraded or the added fields disappear.
    Older files and checkpoints keep their encoding and fingerprints. A
    previously merged hike whose individual writes are unknown counts as
    one live version.
  - **If the hiker deletes the app’s hidden data in Google Drive**, every hike goes
    back to Drive from the phones. Their checkpoints and receipts are kept, because the
    clocks in them are what keeps a deleted hike deleted when a phone that still has
    it syncs first. A hike with a version of its own is published again with the same
    clock, and so is a deletion made on this phone. Three kinds depend on what the old file
    said: an unedited join, a deletion another phone made, and a restore
    (or a copy kept for its photos) over a deletion. For those, if no listed file covers
    the version in the checkpoint, sync reads the checkpoint’s file by ID. Only a 404
    counts. It then publishes that same version again, once per pass, and the pass’s second
    listing decides the rest, such as the restore over the deletion. Any other
    answer, or a file that is still there, changes nothing, so a stale listing alone
    still waits. This judges each hike by itself and never the folder as a whole. So it
    also works after another phone has begun to fill the folder, or a pass was cut off. It would be
    harmless after a wrong guess too, because whatever replaced the file has seen that version
    and supersedes it. What goes back follows the rules for a full Drive like any other
    upload. If Drive refuses an upload because it is full, nothing arrived. `HttpDriveFiles`
    keeps OkHttp from sending a file again by itself after a lost reply, or the refusal could
    be about the second copy. So sync returns to the receipts and the checkpoint from before
    that send, and a refused restore still has the file ID of the deletion under it. A restore or its deletion that lost its
    reply before the data went has no such file ID in the checkpoint. Its file could just as
    well have arrived and been replaced. It keeps waiting, as does a hike whose
    checkpoint was lost.
  - A commit rechecks the local revision after network I/O. Open editors, active
    walks and recording drafts are left alone. A downloaded Follow change uses
    the walk controller’s lock and updates its remembered choice before the next
    local change. Photos stay attached to their hike. A remote deletion leaves a
    copy on a phone with local photos until the hiker deletes it there. Editing
    that copy can publish it again. Disconnecting
    stops transfers while preserving both libraries and the per-account history.
- **Hiker-driven file backup.** *Settings → Backup → Back Up Library* writes
  one zip to a document the hiker picks (`CreateDocument`); *Restore Library*
  reads one back (`OpenDocument`). No account, no server. The format
  (`LibraryArchiveLayout`, version 1) is:
  - `library.json`: `{"format":"openhikes-library","version":1,…}`. A reader
    refuses a file without one and stops at a newer `version`.
  - `hikes/<n>/hike.json`: one `ArchivedHike` per finished hike, holding the
    `hikes` row (titles, route style, `RouteEdit`, surface and difficulty
    breakdowns), the current, original, and raw routes as point lists with
    `RouteBoundary`, provenance, and motion kept, places, finished walks,
    photo metadata, and the community photos the hike is still owed
    (`pendingCommunityPhotos`). `rawRoutePointCount` tells a recording that never kept a raw
    trace (`0`) from one whose trace was lost; backups from before it was written
    leave it out, and `RouteAssembly.isWholeWith` reads the answer from the
    Check Route state. A restore counts a record whose raw trace is not that
    many points as unreadable and adds nothing of it.
  - `hikes/<n>/photos/<k>.<ext>`: photo originals, named by
    `ArchivedPhoto.file`. Folder and file names are counters, never ids or
    titles.
  - `library-complete.json`: how many hikes and photos the backup holds, always
    the last entry. A restore refuses a file without it as cut short.
  - Never written: `HikeLocalState`, recording and Trail Maker drafts, track
    journals, offline archives, and a photo's photo-library asset id.
  - Restore merges by hike id. A hike already in the library stays exactly as
    it is, so restoring twice adds nothing. Child ids another hike owns get
    fresh ids. Each hike commits in its own transaction after its photos are
    written. The archive is staged under `cacheDir` by a bounded single-pass
    reader (`LibraryArchiveReader`). It caps entries, hikes, photos, per-entry
    bytes, and total decompressed bytes, including skipped entries. Free space
    limits only the records and photos staged on disk. Records go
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
    While the app runs, only a write that opened the document with truncation
    can delete a partial file after a failure, once it is closed. A refusal
    before opening leaves the document alone, even if it appears empty.
  - Opening a picked document for replacement empties it, so a backup that replaces a file is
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
    not answered the sync after ten minutes counts as failed. Its document is
    kept even if the answer comes a moment later: it may be whole, and the
    deletion could wait just as long.
  - When a provider refuses truncation, only a library backup to a verified
    empty file may use plain write mode. If opening for writing fails, the
    document stays in place. A listing and a read can both show an empty
    cached copy of an older backup. The app checks the same descriptor’s
    position and size before writing and after sync. After close it reads the
    picked URI again and compares the byte count and SHA-256 digest with what it
    wrote, within the same timeout. A failed or cancelled plain write always
    leaves the document in place. A cached read can match what was written
    even after another device has replaced the file. The check can detect a
    mismatch but can never authorize deletion.
  - A timed-out document is held until it is closed and checked, which the app no longer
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
- The filing tracks exercise (including its route), distance and elevation
  gained separately. A refused first export leaves nothing owed. For records
  already sent, `MainActivity.onStart` retries outstanding replacements and
  removals as their write permissions return. The rationale `activity-alias` Health Connect requires
  opens the privacy policy (see *Privacy policy, terms & support page*), which
  lists exactly what a session carries.

---

## Shared domain & server formats (aligned with iOS OpenHikes)

Keep core hiking semantics aligned across iOS and Android unless an explicit
decision diverges them:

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
    `<trkseg>` preserved as `RouteBoundary`). GPX 1.0 files are imported too,
    and so is either in another encoding than UTF-8 (`GpxEncoding`).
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
    included) refuse the whole archive. The photos are staged in
    `cacheDir/hike_archive_import/`. What an import that Android ended left
    there is deleted at the next launch, or by the next import if that comes
    first, before any archive is staged (`PhotoStagingManager`). A save to a
    file is staged whole in `cacheDir/hike_archive_staging/` before the file is
    opened, and what an ended one left goes the same way.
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
- **Map engine requests:** MapLibre's own HTTP loader cannot name the app, so
  `OpenHikesMapResourceProvider` takes every request that the engine makes. It
  answers `openhikes-relief://`, `openhikes-glyphs://` and
  `openhikes-sprites://` in process. `MapHttpResources` fetches the rest on the
  app's own client, with MapLibre's timeouts, limits and retries. Its KDoc says
  when it can go, and what to keep then.
- **Refused maps:** a map whose server refuses it draws nothing new, which looks
  the same as no signal. `MapTileRefusalWatch` hears the answers and decides
  when the map counts as refused, `MapRefusalTelling` how often the hiker is
  told, and `RefusedMapPolicy` (`:core:model`) whether the notice shows.
- **Map Cache:** Settings’ *Storage* page sums every `RefetchableCache`
  (`:core:common`) bound into the graph: MapLibre’s ambient cache
  (`MapLibreAmbientCache`, in the database file `MapRuntimeConfigurator` hands
  MapLibre, cleared through MapLibre’s offline storage rather than by deleting
  the open file) and the browsed-tile, square, trail, Overpass, Commons, and
  map-style preview caches (`NetworkCacheModule`). *Clear Map Cache* empties
  only those. Never bind a store holding anything that cannot be fetched again
  (downloaded countries, hikes, photos, journals, drafts, map tiles kept with
  hikes) as one.
- **MapLibre's ambient cache** keeps what the engine fetched, up to 50 MiB, and
  evicts the least recently drawn first (`useAmbientCache`). What each provider
  allows decides whether an expired copy may be drawn from it:
  - **OpenStreetMap** (`tile.openstreetmap.org`) permits re-visits from a cache
    that honors the response headers and prohibits offline downloads. The app
    marks its tiles `must-revalidate` (`MapHttpResources`), so an expired one is
    not drawn until the server has confirmed it, and so not at all without a
    connection.
    [OSMF tile policy](https://operations.osmfoundation.org/policies/tiles/)
  - **OpenFreeMap** (`tiles.openfreemap.org`) limits offline downloads. The
    cache follows its server's expiry and revalidation flag, so a stale copy
    without that flag can be read offline.
    [OpenFreeMap terms](https://openfreemap.org/tos/)
  - **OpenHikes** (`tiles.openhikes.app`): the vector map and downloaded country
    archives load through the app's own providers and use their own offline
    policy (*The OpenHikes map without a signal*, below).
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
  is invalidated by itself instead (`ExtrasTileRetryTracker`). These sources wait
  the same way, 61 seconds and then twice as long each time up to five minutes, or
  until a server's `Retry-After` has passed, and nothing is asked for while the
  tile is out of view, the hiker can see no map (the app is in the background, or
  a full-window screen or the full-screen search covers it), or Data Saver says
  no (`TileBackoff`). A tile whose answer was too long to read is not asked of
  the server again for six hours, unless a newer archive has it. The geometry
  sources, *Hiking Routes* and the contour lines, answer a tile without what they could not read and invalidate it
  (`MissingSquareTileRetries`): as soon as the square arrives, 61 seconds later
  each time (the contours once after 2 seconds first), or when a pause the source
  tells of is over, and only while the map is seen. A tile that has scrolled away
  is invalidated too, or MapLibre would show its kept answer again. Ground with
  no tile at all shows
  the palette's `empty` gray, never the water color; the sea is a water polygon
  at every zoom.
- **Auto-Save Tiles:** `BrowsedTileKeeper` keeps the tiles that the map fetches
  anyway near the selected hike, never one more request. Only maps whose terms
  allow it do so (`MapStyle.keepsBrowsedTiles`, each answer cited next to its
  `MapStyleCatalog` entry): the OpenHikes maps, not OpenStreetMap or
  OpenFreeMap.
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
    the background. After process death a wait needs the hiker’s Resume. A walk
    that waited for Location keeps its six-hour abandonment cutoff at launch in
    case the first attempt to store its ending failed. Pausing by hand during
    that wait gives it the usual full day.
- **Heights above sea level (`SeaLevelHeights`, `:core:common`):** A fix on the
  phone or the watch carries its height above sea level, or none. Android's own
  `Location` altitude is above the WGS84 ellipsoid and is converted with the map
  of sea level Android keeps on the device (`AltitudeConverter`, behind
  `GeoidModel`, one in each app). A hike never holds both kinds: a journal left by
  a version that recorded ellipsoid heights is converted as it is read.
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
    Location is off, the way to Android’s Location page instead; while an
    arrival is being confirmed, *Not Now*) — never a one-tap destructive Stop
    from the lock screen.
- **Motion sensors:** while a recording with Auto-Pause on captures fixes, and
  the hiker allows it, `SensorMotionFeed` reads the step counter and the
  significant-motion trigger, and `MotionEvidence` (`:core:model`) tells
  `AutoPauseWatch` whether the hiker is on foot, moving, or still.
  `StepCounterDistanceEvidenceSource` reads the same counter, and at Stop
  `StepDistanceEvidence` (`:core:model`) uses its count to tell which path was
  walked across a GPS gap. Play services activity recognition is not used,
  keeping `com.google.android.gms.*` inside `:core:wearable`.
- **Background Trail Tracking (`BackgroundTrailTracker`, `:core:location`):**
  off by default. The trail last opened with *Follow This Trail* on is armed,
  and the platform `LocationManager`, never Play services, delivers fixes while
  the app is closed. `TrailArming`, `TrailArrivalDecision`, and
  `ArrivalConfirmation` (`:core:model`) hold the rules: a delivery at the line
  only begins a bounded confirmation on GPS, and the walk starts once the hiker
  sets off. Starting the service from a closed app rests on behavior that
  Android does not document for apps; `BackgroundTrailTracker`'s KDoc says
  which, and what happens when Android refuses. `LocationsKeptOnPhone` holds the
  locations it checks back from whatever would send them on.
- **Energy discipline:** Stop GPS updates completely when paused with movement
  reminders off. Keep high accuracy and no minimum distance while recording.
  Space fixes one second apart, three under Battery Saver or severe heat,
  and five when stationary. Do not tick UI timers or redraw map overlays while backgrounded.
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
  `url-template`s, so they need no package name. For static shortcuts, AAPT
  expands the per-variant `shortcut_target_package` macro to the literal
  application ID so Android never treats a resource ID as the package name.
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
  `previewRoute` and its places through a `TrailPlacesOverlayState` claim, and saves
  nothing until the hiker taps *Add to My Hikes*.
- **Sharing a hike by link:** `HikeLinkDocument` (`:core:common`) writes the
  "openhikes.share" document whose specification OpenHikesWeb owns
  (`src/lib/hikes/share-document.ts` there), held to its golden documents.
  `HikeLinkKey` (`:core:model`) makes a link's key and works its id out from it.
  `HttpHikeLinkPublisher` (`:core:network`) saves with `PUT` and stops with
  `DELETE` at `/api/hikes/<id>`, the key as the bearer token.
  `HikeLinkRepository` (`:core:data`) decides what is sent and stopped, and when
  (its KDoc has the argument), over the device-local `hike_links` table.
  `LinkAwareHikeRepository` stops a deleted hike's links, and `MainActivity`'s
  `onStart` finishes the stops that could not reach the site.
- **Google Play rating prompt:** `AppReviewPolicy` (`:core:model`) decides the
  two moments, callers ask through `AppReviewPrompt` (`:core:common`), and
  `PlayAppReviewPrompt` (`:app`) asks Play. The library is
  `com.google.android.play:review`, not `review-ktx`, which would bring
  Fragments. It declares no permission and no keep rules, and merges Play Core's
  `PlayCoreDialogWrapperActivity`, which is not exported.

---

## Wear OS companion (`:wear`)

The watch is a second application module (`openhikes.android.wear.application`)
with the phone's SDK floor (`minSdk 35`, Wear OS 5.1+) and the same package
name: the Data Layer only connects apps that share one and a signing key. The
rules it keeps to are in [AGENTS.md](../AGENTS.md); how and why each part works
is in the KDoc of the types named here.

- **Transport:** `WearableMessageLink` (`:core:common`) over `MessageClient`
  (`:core:wearable`), to nearby peers found by capability
  (`res/values/wear.xml` in each app). Without Play services the link has no
  peers and the phone app is unaffected; it works once they are back. `DataLayerListenerService`
  (`:core:wearable`) hands each app's `WearableLinkReceiver`s what must reach
  it while it is not running.
- **Paths:** `WatchLinkPaths` says what each one carries and which start a phone
  app that is not running. `WatchLinkCodec` encodes the messages, except those
  of a trail's map (`WatchTrailMapCodec`) and of a walk handed over
  (`WatchWalkTransferCodec`).
- **Settings:** the watch has none of its own. `WatchSettingsLink` (`:app`)
  tells it the phone's Auto-Pause and Junction Warnings switches and distance
  unit, and `KeptPhoneSetting` keeps each as last heard. Every figure on the
  watch is drawn in the one unit of `WatchDistanceUnitSource`.
- **The phone's recording:** `WatchRecordingMirror` (`:app`) sends readings of
  it when `WatchMirrorPublication` says so, and takes the watch's presses to the
  recorder. On the watch, `PhoneRecordingRepository` holds the one
  `WatchPhoneLinkState` that every surface draws from.
- **Tile, watch face, and notifications:** `WatchGlanceOrder` decides which of
  the things under way the tile (`PhoneRecordingTileService`) and the watch face
  complication (`HikeComplicationService`) show. `WatchSurfacesSync` keeps the
  tile, the ongoing activity of the phone's hike, and the notification of a hike
  that waits on the hiker current; `WatchComplicationSync` does so for the
  complication.
- **Sent trails:** `WatchTrailLink` (`:app`) sends a hike's line, simplified by
  `WatchTrailPackaging` to fit one message. `WatchTrailShelf` decides which
  copies the watch keeps, and `FileWatchTrailStore` keeps them on disk. After a
  hike is edited, renamed or deleted, `WatchTrailCheckAsk` (`:app`) asks the
  watch to check its copies, going by `HikeRepository.trailVersions`, which sees
  every writer of the library. A change from the phone never reaches a follow
  under way (`WatchTrailRepository`).
- **A trail's map:** the watch cannot draw one, so the phone sends it pictures.
  `WatchTrailMap` works out which ones a trail needs, `WatchTrailMapRepository`
  asks for those the watch lacks, and `WatchTrailMapDrawer` (`:app`) draws them.
- **Following a trail:** `TrailFollowController` feeds the watch's own fixes to
  `WatchTrailFollower`, which goes by the phone's rules, while
  `TrailFollowService` keeps them coming. `TrailMapScreen` shows the hiker on
  the trail's map. Nothing of a follow is stored, so one whose process Android
  ends is only told of.
- **Recording on the watch:** `WatchRecorder` owns the walk from Start to Stop,
  with `WatchRecordingService` in the foreground. `WatchRecordingSession`
  applies the phone's recording rules and `WatchAutoPause` its auto-pause.
  `FileWatchJournalStore` is the crash-safe journal, and a stopped walk waits in
  `FileWatchWalkOutbox`. After Android ends the process, the sticky service has
  the walk go on by the phone's rule (`RecordingRecoveryPolicy`), or the hiker is
  told (`WatchRecordingService`'s KDoc).
- **Hand-over:** `WatchWalkSender` decides when the waiting walks go and sends
  them in chunks (`WatchWalkTransfer`); `WatchWalkReceiver` (`:app`) makes each
  one hike, however often it arrives. The phone writes a receipt in
  `watch_walk_receipts` in the same transaction as the hike. It survives deletion
  so the phone can finish the inbox note after an interruption. Neither Drive
  nor a library export includes these receipts.
  `WatchQueueHold` keeps back a walk the
  recorder may still change, and `WatchWalkBackgroundRetry` bounds the retries
  that outlive the watch app's process.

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
    `MapFloatingActionButton` gives Junction Warnings, My Location and Record
    the same shape, size and elevation. The shell saves the warnings switch
    through `TrailWalkController` so it works away from the hike’s page. That
    page keeps the speech and trail data notices and the voice retry action.
    The compass (`MapCompassButton`) is a drawn red-north
    needle turned against the camera bearing in the draw phase, so rotating the
    map never recomposes it; TalkBack hears which of eight points the map faces.
    In heading-up, My Location shows a heading arrow rather than a compass, so
    the two never look alike.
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
  - Every sheet screen uses `SheetHeader` (`:core:ui`) for its title, optional
    subtitle, actions, and `SheetContextActionRow`. By default the title wraps
    beside the actions. If the title would wrap at large text sizes or take
    more than two lines, the actions move below it. On the hike details screen,
    the pinned name takes one line so the elevation chart stays in reach with
    the map in view. The full name appears below the chart. The header uses at
    most 45% of the window’s height. Shortened titles end in an ellipsis and
    open in full in a dialog when tapped. Photo viewers and the walk share
    editor keep their own bars because they draw over a photo.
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
    opaque 48dp pills.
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
- **Copy:** Keep it to one or two sentences. The other rules are under *Design
  system* in [AGENTS.md](../AGENTS.md).
