# Google Play — Store Listing and Play Console Declarations

> This file records what the Play Console is told about OpenHikes for Android: each answer, ready to
> paste, and the reasons behind the answers that needed judgment. A change that alters what the app
> declares updates this file in the same pull request, as it does `docs/privacy-policy.md` (see
> *Documentation ownership* in [AGENTS.md](../AGENTS.md#documentation-ownership)). That covers a
> permission, a foreground service type, an exported component, a network host, or data sent
> anywhere. The store listing in [section 9](#9-store-listing-proposal) is a **proposal** until the
> owner approves it.

*This record describes `main`. Google’s pages, and the terms of the data sources, were read on the
day [section 11](#11-google-pages-read) gives.*

## Contents

1. [How this record is kept](#1-how-this-record-is-kept)
2. [Checklist before the first release](#2-checklist-before-the-first-release)
3. [Manifest inventory](#3-manifest-inventory)
4. [Network hosts](#4-network-hosts)
5. [App content forms](#5-app-content-forms)
6. [Price, monetization and the data sources’ terms](#6-price-monetization-and-the-data-sources-terms)
7. [Find Photos of This Hike and the photo permissions policy](#7-find-photos-of-this-hike-and-the-photo-permissions-policy)
8. [Wear OS](#8-wear-os)
9. [Store listing (proposal)](#9-store-listing-proposal)
10. [Screenshot plan](#10-screenshot-plan)
11. [Google pages read](#11-google-pages-read)

## 1. How this record is kept

- **Checked by a test.** `GooglePlayRecordTest` in `:app` and in `:wear` reads the release build’s
  merged manifest, which is the manifest Google Play reads, with every library’s entries included.
  It compares that manifest with the matching table in section 3. A permission, a foreground service
  type or an exported component with no row fails the test, and so does a row with nothing behind it
  any more. It runs in a test task of its own, `testGooglePlayRecord`, the only task that has this
  file and the release manifest as inputs (`configureGooglePlayRecordTests` in `build-logic`). Each
  unit-test task depends on it, so `./gradlew test testDebugUnitTest` still runs it, but an edit
  here reruns only this check and leaves the other unit tests’ cached results alone. Debug builds
  add their own exported test activities, so the release manifest is the one that counts. Run it
  with:

  ```sh
  ./gradlew :app:testGooglePlayRecord :wear:testGooglePlayRecord
  ```

- **Checked by review.** No test catches a new network host or new data sent to a known host. The
  pull request that adds one updates section 4, the Data safety answers in section 5.7, and the
  privacy policy together.
- **The privacy policy agrees.** Each Data safety answer in section 5.7 names the privacy policy
  section that says the same thing. If they ever disagree, fix whichever one is wrong, and say which
  in the pull request. In this file, “§N” is section N of `docs/privacy-policy.md`, which runs from
  §1 to §18: §12 is the Wear OS link, §17 recording a hike on the watch, and §18 Contact.
- **Policy pages change.** Section 11 lists each Google page these answers rest on and the day it
  was read. Before each submission, check the forms again against the current pages.

## 2. Checklist before the first release

### 2.1 Owner decisions

Each decision is sorted by the first release it can hold up. Each carries a recommendation except
trader status, which this record leaves to the owner and only sets out the facts for. The record is
written so that any of them can change without rewriting it.

**Before the first internal-testing release.** Google says internal tests “might not be subject to
standard Play policy or security reviews”, but the Console can still refuse a release whose
sensitive-permission declarations are missing.

1. **Trader status (EEA and UK)** (step 2 below). The declaration is the owner’s: Google says it
   “cannot evaluate your business activities or provide legal determinations of your trader
   status”, and recommends “consulting with a legal professional” when unsure. Step 2 sets out
   what Google’s page says, including its hobby and non-commercial sentence and the non-EEA/UK
   option, and what each answer means. The fact on the app’s side: since #398 it is free, with no
   paid app, in-app purchase or ads, the examples Google gives of its profit-seeking sign. No
   recommendation either way.
2. **Precise location declaration** (section 5.12.1). Mandatory from January 27, 2027.
   Recommendation: complete it with the first upload, covering recording on the phone and on the
   watch.
3. **Background location** (section 5.12.2). Recommendation: declare Background Trail Tracking with
   its safety benefit. If Play refuses it, the fallback is a Play build without
   `ACCESS_BACKGROUND_LOCATION`.
4. **The foreground service started from the background** (section 5.12.4, the arrival check).
   Recommendation: declare it as Geofencing, as written. It is an approval risk.
5. **Photo access** (sections 5.12.3 and 7). The phone uses Android’s Photo Picker for
   *Find Photos of This Hike*. The release does not need a photo permission declaration.
6. **Recording on the watch** (sections 5.12.1, 5.12.4, 8 and 9). Recommendation: declare it as a
   task of the `location` foreground service, as written, with a video recorded on a watch, and
   name it in the listing.

**Before closed testing.**

7. **Data safety readings** (section 5.7). Google exempts internal testing from the Data safety
   section, so the form first matters for closed testing. Recommendation: the answers as written:
   - count Health Connect writes (judgment 4) and optional Google Drive sync (judgment 8)
     as shared. Both can send data automatically after the first permission grant.
   - search text for the device’s geocoder **not declared**, on the user-initiated exemption, since
     the hiker types it into a search box that shows its results (judgment 5);
   - precise and approximate location **shared**, because of the automatic forecast, the Commons
     search along a hike’s line, and the OpenFreeMap and OpenStreetMap cards of Map Modes, drawn
     around the hiker; section 4 names what the app would have to change for that to become not
     shared;
   - deletion, decided by how long the OpenHikes servers keep request logs (section 5.7, *Security
     practices*): both answers are written out.
8. **Content rating and audience** (sections 5.4 and 5.5). Recommendation: *Users interact* **Yes**,
   and ages 13–15, 16–17 and 18+.
9. **Listing name, texts, category and screenshots** (sections 9 and 10). Recommendation: as
   proposed, in Maps & Navigation.

**Before production.**

10. **Listing translation** (section 9). Recommendation: English (United States) only for testing,
    and every language the app ships before production.

### 2.2 Steps

The steps are in the order they come up in the Play Console. **Owner** marks a step that only the
account owner can take. None of what those steps produce belongs in this repository: no account
IDs, keys, tester addresses, or personal contact details. Nothing is sold, so no step sets up a
payments profile or anything under *Monetize* (section 6).

1. **Owner — developer account.** Create the account and complete Google’s identity verification.
   A personal account created after November 13, 2023 has an extra step before production: a closed
   test that at least 12 testers stay opted in to for 14 days in a row, then *Apply for production*.
2. **Owner — trader status (EEA and UK).** New accounts declare this when they are created, and
   existing accounts must declare it by February 1, 2027, “regardless of where apps are targeted or
   distributed”; a developer that does not distribute in the EEA or the UK “can declare as a
   non-trader”. Google’s page defines a trader as “any natural or legal person acting for purposes
   relating to their trade, business, craft or profession”, and says: “If you are acting outside
   of these purposes (such as a personal hobby or other non-commercial activity), you are unlikely
   to be a trader.” It gives a “non-exhaustive list of criteria”:
   remuneration on a regular or commercial basis (“paid apps, in-app purchases, ad-sponsored
   apps”), a high or consistent number, amount or frequency of transactions, managing app
   development and publishing as a business, and a legal status such as a D-U-N-S number. Google
   “cannot evaluate your business activities or provide legal determinations of your trader
   status”, and the developer is “solely legally responsible” for the declaration being accurate.
   - **Trader.** The developer self-certifies that it offers only products or services that comply
     with applicable laws, and gives each app’s terms of service link
     (`https://openhikes.app/terms/`). A personal account must give a contact phone number to be
     shown on Google Play, and “your address will also be publicly displayed”. From March 1, 2027,
     users everywhere see the developer’s contact details (for an individual account, “a phone
     number and address”), its D-U-N-S number in the *App support* section, and the terms link;
     users in the EEA and UK also see the developer’s name in place of Google in *Offered by*, and
     the self-certification.
   - **Non-trader.** Google tells users in the EEA and UK that consumer-protection rights do not
     apply to contracts with the developer. If Google detects activity that suggests trading, it may
     ask the developer to confirm or update the status, and apps may be removed if there is no
     answer in time. Falsely claiming or creating the impression of not being a trader “may result
     in global removal”.

   The declaration can be changed at any time in Play Console, for example if the app begins or
   stops commercial activity. Not declaring by February 1, 2027 “may trigger enforcement including
   app update blocks and removal from the Play Store globally”, and misrepresenting the status (for
   example, declaring non-trader to bypass verification or self-certification) “may result in
   account suspension or termination globally”.
3. **Owner — create the app, the upload key, and the first internal-testing releases of both
   bundles,** as [`docs/releasing.md`](releasing.md#one-time-setup) (*One-time setup*) says; it
   owns signing, version codes, the Wear OS form factor and every upload. What this record adds:
   choose English (United States) as the default language and *App* as the type, and remember that
   an internal test takes up to 100 testers. Register the Play app signing certificate for
   [Google Drive sync](releasing.md#google-drive-sync), check the OAuth audience and allow
   reviewers access. Check section 11 of the published privacy policy in every app language.
4. **App content — the forms in section 5**, in the order the Console lists them. **Owner:** record
   the declaration videos (sections 5.12.2 and 5.12.4) and put them on YouTube, unlisted.
5. **Store presence — main store listing and store settings** (sections 9 and 10). **Owner:** the
   contact email, and the screenshots captured on devices.
6. **Wear OS** (section 8): the form factor and its track are set up in step 3; Google asks for a
   closed-testing release of the watch before its review.
7. **Closed testing.** Before opening the beta, run
   `gh workflow run release-boundary-check.yml` (API 35, 36, and 37 minified
   release journeys) and a `release.yml` dry run (16 KB ELF and `arm64-v8a` APK
   split alignment checks), as [`docs/releasing.md`](releasing.md#cutting-a-release)
   describes. **Owner:** the tester list (12 or more for a new personal account,
   for 14 days).
8. **Open testing.** Follow the [owner’s checklist](releasing.md#opening-a-test-to-the-public)
   for eligibility, approval, scope, promotion of the tested builds and verification.
9. **Production.** Countries, then a staged rollout.

## 3. Manifest inventory

Each row explains why one entry of a release build’s merged manifest is there, and which Play
Console form, if any, asks about it. `GooglePlayRecordTest` reads only the rows between the
`inventory` markers.

### 3.1 Phone app (`:app`, release)

<!-- inventory:phone -->

| Kind | Name | What it is for, and what Play asks |
|---|---|---|
| Permission | `android.permission.INTERNET` | Maps, weather, places, photos, shared links and optional Drive sync (section 4). No form. |
| Permission | `android.permission.ACCESS_NETWORK_STATE` | Checks for offline and Data Saver before any request. No form. |
| Permission | `android.permission.health.WRITE_EXERCISE` | *Save Hikes to Health Connect*: the hiking session. Health apps declaration (section 5.10). |
| Permission | `android.permission.health.WRITE_EXERCISE_ROUTE` | The session’s route. Health apps declaration. |
| Permission | `android.permission.health.WRITE_DISTANCE` | The hike’s distance. Health apps declaration. |
| Permission | `android.permission.health.WRITE_ELEVATION_GAINED` | The hike’s elevation gain. Health apps declaration. |
| Permission | `android.permission.ACCESS_FINE_LOCATION` | My Location, recording, following, Background Trail Tracking. Precise location declaration (section 5.12.1). |
| Permission | `android.permission.ACCESS_COARSE_LOCATION` | Requested together with precise location, as Android requires. Location permissions. |
| Permission | `android.permission.ACCESS_BACKGROUND_LOCATION` | Background Trail Tracking alone. Background location declaration (section 5.12.2). |
| Permission | `android.permission.RECEIVE_BOOT_COMPLETED` | After a restart: asks again for Background Trail Tracking’s location updates, and tells the hiker of a hike the restart cut off. WorkManager declares it too. No form. |
| Permission | `android.permission.FOREGROUND_SERVICE` | The recording and following service. Foreground service declaration (section 5.12.4). |
| Permission | `android.permission.FOREGROUND_SERVICE_LOCATION` | Its `location` type. Foreground service declaration. |
| Permission | `android.permission.POST_NOTIFICATIONS` | The recording and following notification, the notice of a hike that stopped by itself, hike reminders, weather warnings. No form. |
| Permission | `android.permission.POST_PROMOTED_NOTIFICATIONS` | Live Updates on Android 16 and later. None of the permission pages read lists a form for it. |
| Permission | `android.permission.ACTIVITY_RECOGNITION` | *Motion Sensors* while recording: the step counter, for Auto-Pause and for telling which of two paths a recording took across a GPS gap. Health apps declaration (section 5.10). |
| Permission | `android.permission.WAKE_LOCK` | Added by WorkManager. No form. |
| Permission | `app.openhikes.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX Core’s own signature permission, which keeps runtime receivers private. No form. |
| Foreground service | `app.openhikes.core.location.RecordingForegroundService` (`location`) | Recording, following a trail, and Background Trail Tracking’s 15-minute arrival check. Foreground service declaration. |
| Exported | `app.openhikes.MainActivity` | The launcher, `openhikes://` links, `https://openhikes.app/<id>` shared links, opening and receiving GPX files, and launcher shortcuts. Exported links only show or ask (AGENTS.md). |
| Exported | `app.openhikes.health.ViewPermissionUsageActivity` | Health Connect’s link to the privacy policy. Only callers with `START_VIEW_PERMISSION_USAGE`, held by the system, can open it. |
| Exported | `app.openhikes.widget.TrailWidgetConfigActivity` | Widget setup, opened by the launcher (`APPWIDGET_CONFIGURE`). |
| Exported | `app.openhikes.widget.TrailGlanceWidgetReceiver` | The Trail widget (`APPWIDGET_UPDATE`). |
| Exported | `app.openhikes.widget.TrailStatsWidgetReceiver` | The Trail Stats widget (`APPWIDGET_UPDATE`). |
| Exported | `app.openhikes.quicksettings.HikeRecordingTileService` | The Quick Settings tile. Only the system binds it (`BIND_QUICK_SETTINGS_TILE`). |
| Exported | `androidx.glance.appwidget.GlanceRemoteViewsService` | Glance widget lists. Only the system binds it (`BIND_REMOTEVIEWS`). |
| Exported | `androidx.health.platform.client.impl.sdkservice.HealthDataSdkService` | The Health Connect client library’s service, which Health Connect binds to. |
| Exported | `androidx.work.impl.background.systemjob.SystemJobService` | WorkManager. Only the system binds it (`BIND_JOB_SERVICE`). |
| Exported | `androidx.work.impl.diagnostics.DiagnosticsReceiver` | WorkManager diagnostics, reachable only through `adb` (`DUMP`). |
| Exported | `androidx.profileinstaller.ProfileInstallReceiver` | Installs the Baseline Profile, reachable only through `adb` (`DUMP`). |
| Exported | `app.openhikes.core.wearable.DataLayerListenerService` | Hikes the watch recorded on its own, and its asks for map pictures of a trail sent to it, over the Wearable Data Layer (`/openhikes/watch/v1/walk/offer`, `/walk/chunk`, and `/trail/map/request` only). Only Google Play services can deliver to it. Data safety (section 5.7, judgment 3). |

<!-- /inventory:phone -->

### 3.2 Watch app (`:wear`, release)

<!-- inventory:watch -->

| Kind | Name | What it is for, and what Play asks |
|---|---|---|
| Permission | `android.permission.ACCESS_FINE_LOCATION` | Recording a hike on the watch, and following a trail there. Precise location declaration (section 5.12.1). |
| Permission | `android.permission.ACCESS_COARSE_LOCATION` | Requested together with precise location. Location permissions. |
| Permission | `android.permission.FOREGROUND_SERVICE` | The watch’s recording and following services. Foreground service declaration. |
| Permission | `android.permission.FOREGROUND_SERVICE_LOCATION` | Their `location` type. Foreground service declaration. |
| Permission | `android.permission.POST_NOTIFICATIONS` | The recording and following notifications behind the ongoing activity, the one that says a hike on the watch was interrupted, and the one that says following a trail stopped. No form. |
| Permission | `android.permission.VIBRATE` | The taps on the wrist before a junction, and when a hike recorded on the watch starts, pauses, resumes, or stops. No form. |
| Permission | `android.permission.WAKE_LOCK` | Added by WorkManager, which tries again in the background to hand the phone a hike the watch recorded (privacy policy §17, *Trying again in the background*). No form. |
| Permission | `android.permission.ACCESS_NETWORK_STATE` | Added by WorkManager, for work that waits on a network. The watch’s retry asks for none: it reaches the phone only over the Wearable Data Layer. No form. |
| Permission | `android.permission.RECEIVE_BOOT_COMPLETED` | After a restart (`BOOT_COMPLETED`), `InterruptedHikeCheckReceiver` (not exported) looks for a hike on the watch that the restart interrupted, as it does after an app update (`MY_PACKAGE_REPLACED`), and says so in a notification. It starts no service and uses no location. WorkManager declares it too, to keep a retry that is due across a restart. No form. |
| Permission | `app.openhikes.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX Core’s own signature permission. No form. |
| Foreground service | `app.openhikes.wear.follow.TrailFollowService` (`location`) | Following a trail sent from the phone. Foreground service declaration. |
| Foreground service | `app.openhikes.wear.record.WatchRecordingService` (`location`) | Recording a hike on the watch, started by the hiker’s tap on **Start hike**, and again by Android when it ended the app’s process during the hike. Foreground service declaration. |
| Exported | `app.openhikes.wear.ui.MainActivity` | The watch app’s launcher. |
| Exported | `app.openhikes.core.wearable.DataLayerListenerService` | Messages from the phone app over the Wearable Data Layer, under `/openhikes/watch/v1`, including the phone’s answers about hikes the watch recorded. Only Google Play services can deliver to it. |
| Exported | `app.openhikes.wear.tile.PhoneRecordingTileService` | The tile. Only the system binds it (`BIND_TILE_PROVIDER`). |
| Exported | `app.openhikes.wear.complication.HikeComplicationService` | The hike under way on a watch face the hiker adds it to: state, distance, time, and what is left of a followed trail, with no position or name (privacy policy §12). Only the system binds it (`BIND_COMPLICATION_PROVIDER`), and a tap opens the app. |
| Exported | `androidx.work.impl.background.systemjob.SystemJobService` | WorkManager, for the retry above. Only the system binds it (`BIND_JOB_SERVICE`). |
| Exported | `androidx.work.impl.diagnostics.DiagnosticsReceiver` | WorkManager diagnostics, reachable only through `adb` (`DUMP`). |
| Exported | `androidx.profileinstaller.ProfileInstallReceiver` | Installs the Baseline Profile, reachable only through `adb` (`DUMP`). |

<!-- /inventory:watch -->

The watch app has no `INTERNET` permission. It reaches nothing but the phone.

## 4. Network hosts

These are every host OpenHikes’s own code sends requests to. Every request uses HTTPS: there is no
cleartext traffic and no network security configuration. Every request, the map engine’s
included (tiles, styles, sprites and fonts), carries the `User-Agent`
`OpenHikes/<version> (Android; +https://github.com/ZsomborRajki/OpenHikesAndroid)`
(`OpenHikesUserAgent`), with no device details, as OpenStreetMap’s tile usage policy asks. The
watch app sends nothing to the internet. What each request carries, and when, is the
privacy policy’s to say: the last column names its section.

The table also sorts each host by Google’s Data safety tests (section 5.7), which decide whether
the location a host receives is **shared**: the developer is the first party; a *service provider*
processes data “on behalf of the developer and based on the developer’s instructions”; and a
transfer “based on a specific user-initiated action, where the user reasonably expects the data to
be shared” is not sharing either.

| Host | Run by | What can place the hiker | When | Data safety reading | Privacy policy |
|---|---|---|---|---|---|
| `www.googleapis.com` | Google Drive | Saved hikes and walks including routes, times, saved places, notes and the per-hike Follow choice | After connecting Google Drive, on phone app launches and on *Sync Now* | Optional collection and sharing (section 5.7, judgment 8) | §11 |
| `tiles.openhikes.app` | The developer | Tile and grid-square coordinates of the area shown or analyzed, including routing and place squares along a line drawn in Trail Maker, the map tiles and elevation squares **around the hiker** for the cards of Map Modes, and **the path (routing) squares the hiker is in or next to** while recording | When the map or an analysis needs them. The Trail widget can fetch missing tiles around the selected trail or recording when it refreshes, even with the app closed. It stays offline during background arrival confirmation. After a background walk starts or Android restarts the app in the background, it stays offline until the app opens, even if the walk ends first. The map’s tiles along a trail sent to the watch are fetched when the watch asks for its map. Path squares are fetched **automatically** while recording, on unmetered connections and only when Battery Saver is off and Android reports no severe heat. Other path-square fetches can use metered connections when Data Saver allows them. These cover GPS gaps at Stop, when a later launch or *Try again* saves a stopped recording, or when sharing a kept recording as GPX (before Android’s share sheet opens). They also cover following with *Junction Warnings* on (only after the app comes to the front for walks started in the background), sending a trail to the watch or checking it for updates, opening a community trail or a hike not analyzed yet, difficulty coloring, Edit Route, and Trail Maker. | First party: collected, not shared | §2, §5, §12 |
| `openhikes.app` | The developer | Opening a shared link: nothing, only the link’s id. Sharing a hike by link: **the hike’s line and places** | When a shared link is opened; when the hiker taps *Share Link*. *Stop Sharing Link*, deleting a shared hike, and a later opening of the app that finishes either send a link’s id and key alone | First party: collected, not shared. Whoever the hiker sends the link to sees the hike by the hiker’s own action | §8 |
| `tiles.openfreemap.org`, `tile.openstreetmap.org` | OpenFreeMap, OpenStreetMap Foundation | Tile coordinates of the area shown, and **of the tiles around the hiker** for the cards of Map Modes | The map: only after the hiker picks the Liberty or OpenStreetMap style. The cards: **automatically**, when the hiker opens Map Modes with location allowed and the phone knows a position, whichever style is picked. OpenFreeMap is also asked for that style’s own files (style, symbols, lettering), which name no place. Without location or a position, OpenStreetMap’s card shows a fixed valley and OpenFreeMap is asked for nothing | The map is user-initiated: the hiker chose a style named for its provider. The cards: **shared**: opening Map Modes does not ask for the hiker’s area to be sent to a provider they have not picked | §2 |
| `api.open-meteo.com` | Open-Meteo | **The hiker’s own position**, and places and trails the hiker opens | The hiker’s position **automatically**, at launch, as they move and when they tap *My Location*, once location is allowed, and during a recording or a followed trail also with the app closed, and beside the forecast of a place looked up while following (not for following that Background Trail Tracking started, or that Android’s restart of the service brought back, until the app is opened); a place or trail when the hiker opens it | **Shared**: no action of the hiker asks for the automatic forecast, and no processing terms bind the provider to the developer | §3 |
| `api.weather.gov` | U.S. National Weather Service | The same positions, in and near the United States | With each of those forecasts, and again without one soon after a request that failed | **Shared**, for the same reason; a public government service is not the developer’s processor | §3 |
| `overpass-api.de` | The public Overpass API | The searched map area; a saved trail’s corridor; the area around the hiker’s recording position (*Places Nearby*, and 150 m for *Add Place*) | Only where the device and `tiles.openhikes.app` cannot answer: when the hiker browses community trails, taps *Search This Area* or *Trails nearby*, opens a trail preview, or opens *Places Around Trail*, *Places Nearby* or *Add Place* | User-initiated. Not shared | §5 |
| `commons.wikimedia.org`, `upload.wikimedia.org`, `thumb.wikimedia.org` | Wikimedia Foundation | An area the hiker browses; **stretches of a saved hike’s line** | Area photos when the hiker browses community trails, opens a preview, or taps *Search This Area* in Trail Maker; one saved photo’s file name when the hiker taps *Try Again* on it; the hike’s line **automatically**, the first time a hike without photos is opened, while a setting that starts on is on | Area photos and *Try Again* user-initiated. The line: **shared**, conservatively: opening a hike does not ask for its line to be sent | §6, §10 |
| `www.wikidata.org`, `<lang>.wikipedia.org` (and Commons for the place’s image) | Wikimedia Foundation | Nothing: Wikidata ids, up to two of the phone’s language codes (without the region) and English, article titles and Commons file titles | When a place’s description is shown | Not location | §6 |

**Location is shared**, precise and approximate. Automatic transfers include the forecast
for the hiker’s own position (Open-Meteo, and the National Weather Service in the United States),
Commons searched along a saved hike’s line, and the tiles around the hiker that OpenFreeMap and
OpenStreetMap serve for their cards in Map Modes. Optional Google Drive sync sends precise
locations on subsequent launches. Every other host is the developer, its processor,
or reached on the hiker’s own action. If the owner wanted the answer to become **not shared**, the
app would have to change, not the form:

- address the standing permission for Drive transfers (judgment 8),
- fetch the forecast and warnings for the hiker’s own position only when the hiker asks for weather
  (opens the weather sheet), or after a prominent in-app disclosure the hiker accepts, as the User
  Data policy describes it. Taking forecasts from a provider bound by data processing terms to act
  on the developer’s instructions would also do for the forecast, but not for the National Weather
  Service’s warnings;
- search Commons along a hike’s line only when the hiker asks, or after such a disclosure;
- draw the OpenFreeMap and OpenStreetMap cards of Map Modes over a fixed place, or only once the
  hiker has picked that map. This alone would make *approximate* location not shared.

Rounding the position sent would not do it: rounded to an area of 3 km² or more, it becomes
*approximate* location, still shared. These are options for the owner, not changes this record
asks for.

Other data goes out through Android or Google services, not through OpenHikes’s own requests:

- **The device’s geocoder** (`android.location.Geocoder`) gets search text, with the bounds of the map on
  screen, and coordinates. It is a platform service, provided by Google Play services on phones that
  have them, and it passes them to its own provider (§4). Each lookup follows an action of the hiker (section 5.7, judgment 5).
- **The Play In-App Review library** asks the Play Store app (§14).
- **Google Play services** handles the Google account choice and authorization for the
  private Drive folder on the phone (§11). The watch has no Drive client.
- **The Wearable Data Layer** carries messages between the phone and a nearby watch only, through
  Google Play services (§12, §17).
- **Health Connect** stays on the device (§9).

Links the hiker taps open in the browser. OpenHikes itself requests nothing from those sites
(OpenStreetMap, Waymarked Trails, Copernicus, ESA WorldCover, Open-Meteo, the National Weather
Service forecast page, GitHub, the map providers’ sites, Creative
Commons).

## 5. App content forms

These answers are in the order of *Policy and programs → App content*. Where an answer rests on a
judgment, the answer is followed by the policy sentence it rests on, the reasoning, and what the
other answer would mean.

### 5.1 Privacy policy

`https://openhikes.app/privacy/`. The app links to that page, in each app language, from Settings,
and Health Connect’s permission screen (`LegalLinks`). The page must stay public,
active, not a PDF, and not geofenced.

### 5.2 App access

Answer **some functionality is restricted**. Check that the OAuth audience allows the reviewer
to connect a Google account. Supply any required review access through Play Console only.

> OpenHikes is free. Only optional Google Drive sync needs a Google account. On the phone, open Settings → Backup → Connect Google Drive and allow access to the private app folder. The Wear OS app needs a phone with OpenHikes installed. It records a hike on its own (Record a hike, then Start hike) and hands it to the phone when the phone is in reach, shows the phone’s recording, and follows trails sent from the phone. Background Trail Tracking acts only when the user physically arrives at a trail. The background location video shows it working.

### 5.3 Ads

**No, the app does not contain ads.**

### 5.4 Content rating

The IARC questionnaire. Choose the category for apps that are neither games nor social or
communication apps. Google’s help pages do not quote the questionnaire’s wording, so match these
answers to the questions as they appear.

| Topic | Answer | Why |
|---|---|---|
| Violence, sexuality, language, controlled substances, crude humor, gambling | No | None in the app. |
| Users interact or exchange content | **Yes** | A hiker can share a hike as a link, and a hike someone shared as a link shows its title, place names and notes as the sender wrote them, without moderation. Community trails show OpenStreetMap names and Wikimedia Commons photos from their contributors. ESRB defines *Users Interact* as “possible exposure to unfiltered/uncensored user-generated content”. |
| Shares the user’s location with other users | **Yes** (conservative) | *Share Link* shows a saved hike’s line, places and day to anyone the hiker gives the link to. It never shows where the hiker is now, and nothing is shared until the hiker taps it. |
| Digital purchases | No | The app sells nothing. |
| Unrestricted internet access (a browser or search engine) | No | Links open in the device’s browser. The app’s own requests go only to the hosts in section 4. |

Expected outcome: Everyone / PEGI 3, with *Users Interact* and *Shares Location*.

### 5.5 Target audience and content

Age groups: **13–15, 16–17, and 18 and over**. The app is not for children: it has location
tracking and notifications, and offers nothing designed for under-13s. Including
any group under 13 would bring in the Families policy. *Appeals to children*: **No**. Nothing in the
listing or the screenshots is aimed at children.

### 5.6 News apps

**No.**

### 5.7 Data safety

Google’s definitions decide each answer (section 11, *Data safety section*):

- “‘Collect’ means transmitting data from your app off a user’s device.”
- Data “only processed locally on the user’s device and not sent off device does not need to be
  disclosed.”
- “‘Sharing’ refers to transferring user data collected from your app to a third party”, including
  an “on-device transfer to another app”.
- Not sharing: a transfer to a “service provider”, “an entity that processes user data on behalf of
  the developer and based on the developer’s instructions”; and a transfer “to a third party based
  on a specific user-initiated action, where the user reasonably expects the data to be shared, or
  based on a prominent in-app disclosure and consent that meets the requirements described in our
  User Data policy”.
- Data an SDK in the app sends counts as the app’s.

**Does the app collect or share any of the required user data types?** Yes.

| Data type | Collected | Shared | Processed ephemerally | Required or optional | Purposes | What, in short | Privacy policy |
|---|---|---|---|---|---|---|---|
| Location → Approximate location | Yes | Yes | No | Optional | App functionality | Shared: the map tiles around the hiker, asked of OpenFreeMap and OpenStreetMap for their cards when Map Modes opens (section 4). Collected, not shared: map tile and grid-square coordinates sent to the developer, its processors, and the map providers the hiker picked. They include map tiles for the Trail widget and the path squares around the hiker, fetched automatically while recording, except at very high latitudes (judgment 1). | §2, §5 |
| Location → Precise location | Yes | Yes | No | Optional | App functionality | Shared: synced routes and places on Google Drive (judgment 8), the automatic forecast for the hiker’s position, Commons searched along a saved hike’s line, and Map Modes’ card tiles where one covers less than 3 km² (section 4, judgment 1). Also shared: the route of each hike written to Health Connect (judgment 4). Collected, not shared: positions sent on the hiker’s own action, the line and places of a hike shared by link (judgment 7), the route of a trail sent to the watch, a hike the watch recorded and sent to the phone (judgment 3), Trail widget tiles smaller than 3 km², and path squares smaller than 3 km² at very high latitudes (judgment 1). | §2, §3, §4, §5, §6, §8, §9, §10, §11, §12, §17 |
| Health and fitness → Fitness info | Yes | Yes | No | Optional | App functionality | Collected: a phone recording’s time and distance, sent to the hiker’s watch, and a hike the watch recorded, sent to the phone (judgment 3); and the distance, climb and times of a hike shared by link (judgment 7). Shared: hikes and walks synced to Google Drive (judgment 8), hiking sessions written to Health Connect once the hiker turns on *Save Hikes to Health Connect* (judgment 4), and what the watch face the hiker adds OpenHikes to is handed, which can be another developer’s app: a hike’s distance and time, or, while a trail is followed on the watch, the distance left and the share of it walked. | §8, §9, §11, §12, §17 |
| App activity → Other user-generated content | Yes | Yes | No | Optional | App functionality | Drive sync includes titles, descriptions and notes (judgment 8). Also collected are the title, place names and place notes of a hike shared by link (judgment 7), a hike’s title sent to the watch, a trail’s name sent back with a watch hike, and a rating or review written in Google Play’s review card (judgment 6). | §8, §11, §12, §14, §17 |
| Personal info → Email address and User IDs | Yes | Yes | No | Optional | App functionality | Google account used for Drive authorization and to check which Drive to sync (judgment 8). | §11 |
| Device or other IDs | Yes | Yes | No | Optional | App functionality | Random ID for each Drive connection used to merge offline edits (judgment 8). | §11 |

The conservative reading includes location, health and fitness, app activity, personal info
and device or other IDs under both collection and sharing. Confirm the SDK disclosures and
judgment 8 with the owner before filing.

**Security practices**

- *Is all of the user data collected by your app encrypted in transit?* **Yes.** Everything goes
  over HTTPS, and the watch link uses Google Play services’ encrypted Data Layer.
- *Do you provide a way for users to request that their data is deleted?* The answer turns on one
  fact only the owner knows: **are the request logs of `tiles.openhikes.app` and `openhikes.app`
  (the servers’ own, and any CDN’s in front of them) deleted or anonymized within 90 days?**
  Google lets an app select the deletion badge if it provides a way to ask, or if it “automatically
  initiate[s] deletion or anonymization of collected data within 90 days of collection”. Besides
  those logs the developer holds only the hikes shared by link, with no account and no identifier:
  *Stop Sharing Link* deletes one from the app, and the support address takes one down on request.
  The rest of what is collected reaches the hiker’s own devices,
  where the hiker deletes it, or the third parties in section 4.
  Kept map tiles (#338’s *Auto-Save Tiles*, and the recently viewed ones) are not collected data:
  they are what the app downloaded, kept on the phone, where the hiker deletes them in Settings or,
  for Auto-Save Tiles, with the hike.
  Google’s help pages do not quote what the listing shows for each answer; Google Play’s own data
  safety pages for published apps (section 11) show “You can request that data be
  deleted” for Yes and “Data can’t be deleted” for No.
  - **If the logs go within 90 days, answer Yes.** The listing then shows “You can request that
    data be deleted”. Add the retention to the privacy policy in the same pull request, for
    example in §1: “The OpenHikes servers (`tiles.openhikes.app`, `openhikes.app`) keep request
    logs, with IP addresses, for at most [N] days, then delete them.” A link for deletion requests
    is optional for an app without accounts; if the Console asks, give the privacy policy’s contact
    section (§18).
  - **If they are kept longer, or the owner does not know, answer No.** The listing then shows
    “Data can’t be deleted”, on an app whose promise is that it keeps nothing. Setting the logs to
    rotate within 90 days, and then answering Yes, removes that line.
- *Account creation:* **My app does not allow users to create an account.**
- *Independent security review:* No.

**Judgments behind the table**

1. **Precise and approximate location are both shared.** Section 4 sorts every host. The
   developer’s own server is the first party. The OpenFreeMap and OpenStreetMap maps, Overpass,
   Wikimedia’s area photos and every geocoder lookup follow an action of the hiker. What is left is
   automatic. The forecast for the hiker’s own position
   (Open-Meteo, and the National Weather Service) and Commons searched along a saved hike’s line are
   precise. The third flow is Map Modes’ cards: opening Map Modes with location allowed and a
   position known asks OpenFreeMap for zoom 13 tiles and OpenStreetMap for zoom 14 tiles around the
   hiker, whichever map is picked. Google draws the line at 3 km². A zoom 13 tile covers more below about 69° latitude,
   which is approximate location; a zoom 14 tile covers more only below about 45°, and is precise
   location beyond. (A tile at the zoom of a trail map covers less than 3 km², so a map following the
   hiker also tells the tile hosts a precise position. That changes no answer: precise location is
   already collected and shared.) The Trail widget asks only the developer’s server for missing
   tiles around the selected trail or recording. The same area threshold applies to those tiles.
   The path squares fetched
   around the hiker while recording are zoom 12 tiles. At 45° latitude a square covers about 48 km²
   and is approximate location under Google’s definition. Near the poles, beyond about 80°
   latitude, a square can cover less than 3 km² and count as precise location. Each request names
   the square by its grid coordinates and goes only to the developer’s server. The fetch is
   automatic and counts as collection. Location is *not* ephemeral:
   Google defines ephemeral as data “only stored in memory and retained for no longer than
   necessary to service the specific request in real-time”, and the developer cannot vouch for
   those providers’ logs or, until the deletion question is answered, its own. The privacy policy
   names each of these hosts and when it is asked, in the sections the table cites, and says
   nothing that contradicts this sorting.
2. **Location is optional.** Location permission is asked for only when the hiker taps My Location,
   starts or resumes recording or following on the phone or the watch, or turns on Background Trail
   Tracking.
   Commons photos for hikes can be turned off in Settings. OpenHikes skips path-square requests
   when offline or when Data Saver restricts a metered connection. Path squares around a recording
   have no switch of their own. An installed offline download that covers the area can supply those
   squares without a request. Google calls data optional
   “where a user has control over its collection and can use the app without providing it”.
3. **The watch link counts as collection, not sharing.** Messages leave the device they start on,
   in both directions. The phone sends the watch (§12):
   - a recording’s figures and state, including when it ends, and the name of the trail it is on;
   - trails: each one’s title, simplified route, pause breaks, length and junction turns;
   - pictures of the map along a trail it sent, which show the map alone;
   - whether its Auto-Pause and Junction Warnings switches are on, and the hiker’s distance unit.

   The watch sends the phone:
   - its asks for the phone’s reading, and presses of **Pause**, **Resume** and **Stop** (§12);
   - which trails it keeps, and which map squares along them it still lacks (§12);
   - a hike it recorded on its own, with every kept position, its times, its pause marks and the
     name of the trail followed (§17).

   The rest are receipts, requests and answers with identifiers, fingerprints and the phone app’s
   version number, and nothing more of the hiker’s. All of it goes only to the hiker’s own nearby
   device, never to the developer or a server. Google defines collection as transmitting data off
   the device, and its only exemption for data that leaves it is end-to-end encryption, where “the
   encrypted data must not be readable by any intermediary entity”, which a link relayed by Google
   Play services is not. So the conservative answer counts it as collected. It is not shared: it
   reaches only another install of OpenHikes, on the hiker’s own device. Counting it is what puts
   health and fitness among the data collected on the listing; location and app activity are
   collected anyway. Not counting it would rest on no sentence in Google’s pages.
4. **Health Connect is shared (the safe answer).** Google counts an “on-device transfer to another
   app” as sharing “even if your app does not transmit the data off the user’s device”, unless it
   is made “based on a specific user-initiated action, where the user reasonably expects the data
   to be shared, or based on a prominent in-app disclosure and consent that meets the requirements
   described in our User Data policy”. Nothing reaches Health Connect until the hiker turns on
   *Save Hikes to Health Connect*, which is off by default and whose summary under the switch says
   what it does: “Saves each hike you record as a hiking session with its route, distance, climb,
   and pauses. Editing the hike updates the session, and deleting the hike removes it.” Health
   Connect’s own permission screen then asks the hiker to allow each kind of data, linking the
   privacy policy (§9).
   - *The favorable reading*, not shared, treats turning the switch on as the “specific
     user-initiated action” for every later write. It is doubtful. After that one tap, each hike is
     written when it is saved, and rewritten when its route is edited, with no further action. The
     User Data policy’s own example of a user-initiated transfer (where it says what is not a sale)
     is a single act, “when the user is using a feature of the app to transfer a file to a third
     party”. Standing permission for
     transfers to come is what Google’s second half, disclosure and consent, is for. That half does
     not hold here, because the policy wants the disclosure “displayed in the normal usage of the
     app and not require the user to navigate into a menu or settings”, and this switch lives in
     Settings.
   - The watch face and Google Drive flows also contribute to the health and fitness category.
   - **Recommendation: shared.** Google’s Health Connect pages (section 11) say nothing on how a
     write is declared in Data safety. Asking the hiker in the app at the end of each recording, or
     a disclosure shown in normal use before the first write, would support not shared; neither
     exists today. Hikes recorded on the watch alone are never written (§9, §17).
5. **Search text for the geocoder is not declared.** OpenHikes itself sends typed text nowhere: it
   hands it to Android’s geocoder, a platform service that passes it to its provider (§4). Search
   Maps and Trail Maker’s stop search hand it over as the hiker types, after a pause of a fifth or a
   quarter of a second (`HomeSearchViewModel`, `TrailStopSearchController`), to show the places found, and
   Search Maps hands it over again when the hiker submits. Both also hand over the bounds of the map
   on screen to favor places there, and ask again without them when no place found is there. If
   the geocoder recognizes a town the hiker typed but misses the place in it, either search can
   ask once more without bounds, moving the typed town name to the other end of the search text.
   Typing into a field that searches for places, and shows the places it finds as the hiker
   types, is a specific action of the hiker, and looking up what they type is what they expect it to
   do, so the user-initiated exemption holds for the text and the bounds
   alike, whether or not the geocoder counts as another app. Coordinates handed to it (a forecast sheet’s place name, a stop’s label,
   a community area’s heading) follow the hiker opening that sheet, adding that stop or browsing
   that area, and are covered the same way. This is the recommended answer, and the record would
   sign it: unlike the Health Connect switch, each lookup answers something the hiker is doing at
   that moment. The safe answer, if the owner reads “specific user-initiated action” strictly as
   the press of the search key, is In-app search history, shared; sending text only on submit
   would remove the doubt.
6. **The review card is declared.** Google’s Play Core data safety note says the In-App Review
   library collects the rating and review the user enters, and Google publishes the review. Under
   Other user-generated content, that costs nothing more on the label.
7. **A hike shared by link is collected, not shared.** *Share Link* sends the hike to
   `openhikes.app`, the developer’s own server, and Cloudflare, which stores it, processes it on the
   developer’s behalf. It is not ephemeral: it stays until the hiker stops the link. Whoever opens
   the link sees the hike because the hiker sent it to them, a “specific user-initiated action,
   where the user reasonably expects the data to be shared”, and the menu says beforehand that
   anyone with the link can see it. The line is precise location, the figures and times are fitness
   info, and the title, place names and notes are user-generated content. All three are declared as
   collected already, so the label does not change.
8. **Google Drive sync is optional collection and sharing under the conservative reading.**
   [Google’s form guidance](https://support.google.com/googleplay/android-developer/answer/10787469)
   covers off-device transfers including SDKs. The hiker chooses Google Drive and grants
   [app folder access](https://developers.google.com/workspace/drive/api/guides/appdata)
   in Backup. Later launches send new hikes, walks and changes without another tap. Count
   those transfers even though the developer never receives a copy. Account details identify
   the Drive to use. Treat the random per-connection writer ID as an app identifier for this
   declaration. Google stores the synced records until replaced or deleted. Disconnecting
   leaves the Drive copy in place. The privacy policy (§11) explains how to delete it.
   There is no OpenHikes account to create or delete. Drive sync excludes photos and their
   metadata. It reads nothing from Health Connect.

**Not declared, and why**

- **Step counts** (*Motion Sensors*) never leave the phone (§15): they stay in memory until the
  recording ends, for Auto-Pause and for telling which of two mapped paths a recording took where
  GPS dropped out. Google says data “only processed locally on the user’s device and not sent off
  device does not need to be disclosed”. *Processed ephemerally* is an answer about data that is
  collected, which Google defines as “transmitting data from your app off a user’s device”, so it
  does not apply, and how long the counts stay in memory changes nothing: nothing is declared,
  which is also the conservative answer.
- **Photos.** *Find Photos of This Hike* matches photos on the phone, and nothing is uploaded (§7).
  Photos the hiker shares, exports or backs up go only where the hiker sends them, by a
  user-initiated action (§8, §11).
- **Files and docs.** GPX files, archives and library backups also go out only by a user-initiated
  action (§8, §11). That includes *Share GPX File* on a hike kept unsaved because the saved hikes
  could not be opened: its file goes to the app the hiker picks, as a saved hike's does (§1, §8).
  A recording's crash-recovery file never leaves the phone: it sits in no-backup storage, excluded
  from cloud backup and device transfer, and is deleted once the hike is saved or the hiker
  discards it (§1).
- **Search text** handed to the device’s geocoder (judgment 5).
- **Purchase history.** The app sells nothing and has no billing library (section 6).
- **Contacts, messages, calendar, audio, web browsing and crash logs.** None of these is sent.
  OpenHikes has no crash reporting.
- **IP address.** It reaches each host as part of any request, and OpenHikes does not use it to
  find a location. Google asks for it to be declared “where developers use IP addresses as a means
  to determine location”.
- **Spoken junction cues** go to the device’s text-to-speech engine. They are generic directions
  such as “Keep left at the fork in 50 m” and carry no user data.
- **Widget contents, launcher shortcuts and notifications** stay on the device (§13). The Trail
  widget can request the map tiles listed in section 4.
- **The id of a link the hiker opens** names a hike someone else shared, not data of the person
  opening it. **The key of a link the hiker makes** is random, made for that link alone, and names
  neither the hiker nor the phone.

### 5.8 Government apps

**No.**

### 5.9 Financial features

**My app doesn’t provide any financial features.**

### 5.10 Health apps

Every app on a closed, open or production track completes this form. Google lists
`ACTIVITY_RECOGNITION` and the location permissions among health-related sensitive permissions, and
Health Connect access is declared here.

- **Category:** Activity and fitness.
- **Health features:**
  - recording hikes, on the phone or on a Wear OS watch, with time, distance and elevation;
  - following trails, on the phone or on the watch;
  - Auto-Pause, and telling which of two paths a recording took across a GPS gap, which can use
    the phone’s step counter;
  - saving hikes recorded on the phone to Health Connect.
- **Health-related permissions:**
  - `ACTIVITY_RECOGNITION`. The prominent disclosure before Android’s prompt is the *Motion
    Sensors* dialog (`motion_sensors_disclosure_title` and `_body` in `:core:ui`): “Use Motion
    Sensors While Recording?” It names both uses, “to tell a rest from a walk where GPS can’t […]
    and to tell which of two paths you took where GPS dropped out”, says step counts “stay on this
    phone: they’re kept only until the recording ends, never saved with a hike, and never sent
    anywhere”, and offers **Continue** or **Not Now**. It appears only after the hiker taps
    **Motion Sensors** on a recording with Auto-Pause on or in Settings (§15). Justification, if
    the form asks for one:

    > OpenHikes reads the phone’s step counter only while the user records a hike with Auto-Pause on. Auto-Pause uses it to tell a rest from a walk where GPS can’t, such as indoors or in a gorge, and when the user stops the recording, OpenHikes uses the steps counted across a stretch where GPS dropped out to tell which of two mapped paths they took. The permission is asked for only after the user taps Motion Sensors on a recording or in Settings, and after an in-app explanation of both uses, never at launch. Step counts stay in memory on the phone only until the recording ends: they are never saved, added to a hike, written to Health Connect, or sent anywhere. The saved route is made only of GPS positions and mapped paths.
  - The location permissions, on the phone and on the watch, declared in section 5.12.
- **Health Connect: write only.** Use: fitness, wellness and coaching. Nothing is read, sold, or
  used for ads. Health Connect’s permission screen links to the same privacy policy as the store
  listing. Justification for each permission:

  | Permission | Justification |
  |---|---|
  | Exercise (write) | When the user turns on *Save Hikes to Health Connect*, each hike they record on this phone is saved as a hiking session with its start, end and pauses. Hikes recorded on a watch alone are not saved there. |
  | Exercise route (write) | The session carries the hike’s route: the timed points of its GPS line, with altitude, so it shows on a map in the user’s fitness apps. |
  | Distance (write) | The session carries the hike’s distance. |
  | Elevation gained (write) | The session carries the hike’s elevation gain. |

### 5.11 Advertising ID

**No.** The merged release manifest has no `com.google.android.gms.permission.AD_ID`, so on
Android 13 and later the advertising ID is unavailable to the app and to every library in it.

### 5.12 Sensitive app permissions

#### 5.12.1 Precise location (minimum scope)

Every app that requests `ACCESS_FINE_LOCATION` completes this declaration. It is available from
December 2026 and **mandatory from January 27, 2027** (Google allows 60-day self-extensions). Google
expects enforcement for apps targeting API 37 to start in late January 2027. Complete it with the
first upload.

**Features that need precise location**, from Google’s list of use cases:

- **Live tracking.** Recording a hike, on the phone or on a Wear OS watch by itself: a GPS track
  accurate to a few meters, which gives its distance, elevation and pauses. A hike recorded on the
  watch goes to the phone app when the phone is in reach.
- **Navigation.** Following a saved trail, on the phone or on a Wear OS watch: progress along it,
  the phone’s warning when the hiker is about 150 m off it, and, with Junction Warnings on, the
  spoken cue or wrist tap before the trail’s known junctions. Also My Location, which follows the
  hiker and turns the map to their heading.
- **Area specific actions** (Google’s “triggering an action when a user enters or leaves a
  specific area (geofencing)”). Background Trail Tracking: noticing the hiker is within about
  150 m of the trail they last opened with *Follow This Trail* on.

Do not tick *Search nearby* or *Location tagging by user*. Google names both among the one-time
uses for which an app targeting Android 17, as OpenHikes does, must use the location button
instead. In OpenHikes they are not features of their own: Places Nearby, *Add Place* (within
150 m of the hiker) and photos taken in the app use the positions a recording already has, and
the explanation below can say so.

**Why approximate location is not enough:** Android’s approximate location is accurate only to a
few square kilometers. A hike’s track, its distance, a 150 m off-trail warning and a cue before a
fork all need meters.

**Why the location button is not enough:** the location button gives location for one session in
the app. A recording or a followed trail runs for hours with the screen off, in a `location`
foreground service the hiker started, on the phone or on the watch, where an ongoing activity shows
it. Background Trail Tracking works while OpenHikes is closed. OpenHikes asks for location only when
the hiker taps My Location, starts recording or following (on the watch: **Start hike** or
**Follow**), or turns on Background Trail Tracking, never at launch.

#### 5.12.2 Background location

Google allows one declared background feature: **Background Trail Tracking.** It is the only feature
that asks for “Allow all the time” (§16).

**Description:**

> When the user turns on Background Trail Tracking in Settings (off by default), OpenHikes collects location data to notice when they reach the hiking trail they last opened with Follow This Trail on, and to start following it once they set off along it, even when the app is closed or not in use. Android sends occasional low-power location updates. When one is within about 150 m of the trail, after the user was well away, a location foreground service shows “Near the trail” and uses GPS for up to 15 minutes to see whether they set off on foot. It stops if they are well away again or tap Not Now. The check compares these locations with the trail on the device, and does not store them or add them to a hike. Following uses GPS in the same service, shows progress in its notification, and alerts the user after two minutes about 150 m off the trail. With Junction Warnings turned on (off by default), it speaks directions before junctions the phone has trail data for. No location leaves the device until the user opens the app. From then on, even if they close it again during the walk, OpenHikes requests the forecast for the phone’s latest location and keeps the last one, with that location, on the device. Following also warns the user when they may finish after dark, by a time of dusk the phone can work out itself. Both alerts work with the app closed and are on by default. The user can turn this off in Settings or take back the permission at any time. It needs notifications allowed.

**The app’s main purpose**, if the form asks: OpenHikes records hikes and guides hikers along the
trails they saved, with maps that work offline.

**Why it cannot wait until the app is open:** the feature exists to start trail guidance when the
hiker reaches the trailhead, without their having to open the app or remember to start it.

**The benefit to declare:** Google counts physical safety, perceived safety and health or fitness
as significant benefits, and convenience as minimal. The benefit here is physical safety, and it
rests on the off-trail and after-dark alerts, which *Hike Reminders* sends and which are on by
default. Both work with the app closed, from the moment following starts, and need no forecast:
without one, the phone works out dusk from the date and the position on the trail. The benefit does
not rest on the spoken junction directions, because *Junction Warnings* is off by default.
**Approval risk:** a reviewer may still read the feature as convenience. If Play refuses it, the
fallback is a Play build without `ACCESS_BACKGROUND_LOCATION`, which the owner would decide.

**The in-app disclosure** comes before any permission prompt, and only after the hiker turns the
switch on. Its strings are `settings_background_tracking_disclosure_*` in `:feature:settings`.

- Title: “Use Your Location When the App Is Closed?”
- First paragraph: “OpenHikes collects location data to notice when you reach the trail you last
  opened and to start following it once you set off, even when the app is closed or not in use.
  The locations it checks stay on this phone: they’re never saved with a hike and never sent
  anywhere.” This follows Google’s template, “[This app] collects location data to enable ___ even
  when the app is closed or not in use.”
- A sentence on the steps: allow location and notifications when Android asks, then choose “Allow
  all the time” in the settings page that opens.
- Buttons: **Continue** and **Not Now**.

**Prompt order after Continue.** Each prompt appears only if the permission is still missing:
Android’s location dialog (precise, “While using the app”), then Android’s notifications dialog,
then the app’s location page in Android’s settings, where the user picks “Allow all the time”.

**Store listing:** Google requires the feature to be “prominently documented” in the app’s
description. The proposed full description in section 9 carries the disclosure’s own sentence.

**Video (Owner),** 30 seconds or less, on YouTube:

1. Settings → *Notifications & Tracking* → turn on **Background Trail Tracking**.
2. The in-app disclosure appears. Tap **Continue**.
3. Android’s while-in-use location prompt.
4. Android’s notifications prompt.
5. Android’s settings: choose **Allow all the time**.
6. Back in Settings, the row reads “Watching for <trail>”.
7. Open a trail with **Follow This Trail** on, then press Home.
8. Arrive at the trail, with a mock location or on a real walk. The “Near the trail” notification
   appears with the app closed: “Following starts when you set off.”
9. Walk along the trail. The notification becomes the ongoing following notification.

#### 5.12.3 Photo and video permissions

No declaration is needed. The phone accesses user-selected images through Android’s Photo Picker
(§7). Both release bundles are checked for storage, broad and selected media, and media-location
permissions before upload.

#### 5.12.4 Foreground service: `location`

One type covers both apps. Fill in one entry for each task:

| Task | Use case | Description | Impact if deferred or interrupted |
|---|---|---|---|
| Recording a hike (phone) | Background Location Updates: Navigation (Google’s text is “active navigation or ride tracking”) | The user starts a recording. The service records the GPS track with the screen off until the user pauses or stops it, and shows elapsed time and distance in its notification. If Android ends the app’s process meanwhile and starts the service again shortly after, a recording that was running goes on under the same notification, and one that cannot go on is told of in a notification. | The hike’s track, distance and elevation would have gaps or be lost. A hike happens in real time, so it cannot be recorded later. |
| Recording a hike (watch) | Background Location Updates: Navigation | The user taps **Start hike** on the Wear OS watch, with or without the phone nearby. The service records the watch’s GPS track with the screen off, under an ongoing activity and its notification, until the user pauses or stops it, or switches off Location on the watch, which pauses it. With Auto-Pause on in the phone app’s settings, as it is by default, the hike pauses itself when the user stands still for five minutes, and the service goes on reading the position under the same notification, which says so, to resume the hike when they walk on. A pause by the user ends the service’s use of location until they resume. If Android ends the app’s process meanwhile and starts the service again shortly after, a hike that was recording goes on under the same notification, and one that cannot go on is told of in a notification. The hike is kept on the watch and handed to the phone app when the phone is in reach. | The hike’s track, distance and elevation would have gaps or be lost, as on the phone. |
| Following a trail (phone and watch) | Background Location Updates: Navigation | The user starts following a saved trail, on the phone or on a Wear OS watch. On the phone, Background Trail Tracking can also start it, as the user sets off along the trail they arrived at. The service shows progress and, on the phone, warns when the user leaves the trail or may finish after dark. With Junction Warnings on in the phone app’s settings (it is off by default), it gives a cue before the trail’s known junctions, spoken on the phone and a tap on the wrist on the watch. On the phone, if Android ends the app’s process and starts the service again, following goes on under the same notification, or a notification says that it stopped. On the watch it does not go on, and a notification says so. | The user would lose live progress, the phone’s off-trail warning and, with Junction Warnings on, the junction cues mid-hike. |
| Background Trail Tracking’s arrival check (phone) | Geofencing | After the user turned on Background Trail Tracking and arrived at their trail, GPS runs for at most 15 minutes, under a “Near the trail” notification with Not Now, to see whether they set off along it. | Following would not start, and the user would have to start it themselves. |

**Approval risk:** Google allows a location foreground service as the continuation of a
user-initiated action. The arrival check starts from a background location delivery the user turned
on in Settings, not from a tap at that moment. The description therefore says that the user turned
it on, and that a notification with Not Now shows for the whole time it runs.

**Videos (Owner):**

- Phone: start a recording and lock the screen, then show the notification. Start following a
  trail.
- Watch, recorded from the watch’s screen (a Wear OS emulator records with `adb shell
  screenrecord`): open OpenHikes, tap **Record a hike**, then **Start hike**, allow location when
  Android asks, and show the recording screen. Let the screen go dim, show the ongoing activity
  and its notification, then pause and stop the hike and show *Hike kept*. Then send a trail from
  the phone and tap **Follow** on the watch.
- The arrival check: reuse the background location video.

## 6. Price, monetization and the data sources’ terms

OpenHikes for Android is free: no subscription, no in-app purchase, no paid feature, and no ads,
by the owner’s decision in #398, and its terms say so (`docs/terms.md` §3). The Console needs no
product and no payments profile, and the release manifest holds no billing permission.

Open-Meteo’s terms allow its free API only “for non-commercial purposes”, and list “Websites or
apps that have subscriptions or display advertisements” as commercial (section 11). The app has
neither; adding one would make its use commercial.

## 7. Find Photos of This Hike and the photo permissions policy

The hiker chooses candidate images in Android’s Photo Picker. OpenHikes matches those images to
the saved hike or its finished walks on the device, using the embedded capture time and camera
location when Android provides it. The hiker reviews the matches and taps **Add** to attach the
selected ones. **Add Photos** on the hike offers manual attachment.

The picker grants access to the chosen images without a photo or media-location permission. This
follows Google Play’s approach for occasional access to photos. See [Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker)
and [Google Play’s photo and video permissions policy](https://support.google.com/googleplay/android-developer/answer/16935362).

## 8. Wear OS

- **Packaging:** the watch app ships under the same package, `app.openhikes`, as the phone app
  (WO-G7). With `com.google.android.wearable.standalone` set to `false`, Play lists it as needing
  the phone app, even though the watch records a hike without the phone nearby. Its signing,
  version codes, form factor and track are [`docs/releasing.md`](releasing.md)’s.
- **Review:** Google asks for a closed-testing release of the watch before it reviews it.
- **Listing (WO-G2):**
  - list the watch’s main features (recording a hike by itself, showing and controlling the
    phone’s recording, following a trail on its map) and mention the tile and the watch face
    complication;
  - do not say “Android Wear”;
  - Google’s packaging page still lists not mentioning “Wear OS” as a common rejection, so the
    description names it.
- **Screenshots (WO-G5):** at least one, square (1:1), at least 384 × 384, with no device frame
  (section 10).
- **Quality checks before review:**
  - an ongoing activity while recording and while following (WO-V4): present;
  - a tile preview (WO-V10): `androidx.wear.tiles.PREVIEW` is declared;
  - black backgrounds (WO-V13), round-screen layout and 48 dp targets (WO-V1/V2/V16): check them
    on a device before submitting.
  - The watch app has no paid features, so WO-G8 does not apply.
- **What is declared:** the watch’s location permissions and its two `location` foreground
  services, recording and following, are in sections 5.12.1 and 5.12.4; its recording in the
  Health apps form (section 5.10); and its link with the phone, including the hikes it hands over
  (judgment 3), and what its complication hands a watch face, in Data safety (section 5.7).

## 9. Store listing (proposal)

**This section is a proposal awaiting the owner’s decision.** It claims only what the Android app
does today. In particular:

- there is no satellite map;
- the app cannot publish a hike to community trails: a hike is shared as a file or by link;
- optional Google Drive sync covers the Android phone library and excludes photos,
- a hike recorded on the watch goes to the phone app, not to Health Connect.

Its tone follows the iOS app and its site: private, local-first, offline maps of any country.

- **App name (30 characters at most):** `OpenHikes: Offline Hiking Maps` (30). Alternative:
  `OpenHikes` (9), which matches the launcher label.
- **Short description (80 at most):** `Record hikes, follow trails and download free offline maps. No account needed.` (78)
- **Category:** Maps & Navigation, because the app is map-first. Alternative: Health & Fitness.
- **Tags (up to five, from the Console’s list):** the ones closest to hiking, trail maps, offline
  maps, GPS tracker and outdoor navigation.
- **Contact details:**
  - Email (required, shown publicly): `[owner: a project support address]`.
  - Website: `[owner: the project website, such as https://openhikes.app/]`.
  - Phone: `[owner: optional; leave empty]`.
- **Privacy policy:** `https://openhikes.app/privacy/`.
- **App icon:** 512 × 512, 32-bit PNG, at most 1024 KB, made from the launcher icon.
- **Feature graphic:** 1024 × 500. The OpenHikes map of an Alpine valley with a followed trail, and
  no added text.
- **Translation:** for internal and closed testing, write the listing in English (United States)
  only. Play shows other languages a machine translation. Before production, translate it into every
  language the app and the privacy policy are translated into. Keep the screenshots in English.
  The limits hold in every language: the full description is kept near 3,000 characters so a
  German or Hungarian translation, often a quarter longer, still fits in 4,000, and each
  language’s name and short description need their own wording within 30 and 80.

**Full description** (3,059 of 4,000 characters, leaving room for languages that run longer
than English, such as German and Hungarian):

```text
OpenHikes is a private hiking app with free offline maps of any country. Record a hike, open a GPX file or draw a trail, then walk it with its elevation profile in hand. Hikes stay on your phone by default.

Offline maps
• Download the OpenHikes map of any country, or of a US state, Canadian province or Russian region, free over Wi-Fi. Every path and summit is there with no signal.
• Add Extra Detail for small places such as water taps, and Elevation Data for profiles offline.
• Auto-Save Tiles keeps the OpenHikes map around the hikes you open.

Record and follow
• Record with the screen off, with Auto-Pause and crash recovery, and see it in a notification, a Live Update on Android 16 and later, and your widgets.
• Follow any saved hike with your progress, the time left, and a reminder when you leave the trail or may finish after dark. Turn on Junction Warnings to hear which way to go.
• Background Trail Tracking, off until you turn it on in Settings: OpenHikes collects location data to notice when you reach the trail you last opened and to start following it once you set off, even when the app is closed or not in use. The locations it checks stay on your phone and are never sent anywhere.

Plan and edit
• Draw a trail stop by stop along OpenStreetMap’s paths.
• Trim a recording, pull a stretch onto another path, or reverse a route.
• Import GPX files, and share any hike as GPX or as an archive with its photos.

Know the trail
• Elevation profile, surface and difficulty, totals and a history of your hikes.
• Summits, water and shelters along the way, your photos pinned where you took them, and openly licensed photos from Wikimedia Commons.
• Community trails: OpenStreetMap’s waymarked routes near you.
• The weather for the next hours and the week, with official warnings in the United States.

Maps
• The OpenHikes map and OpenHikes Terrain, with shaded relief and contour lines, each also in dark, OpenFreeMap’s Liberty, openstreetmap.org’s map, and a hiking routes layer.

Wear OS
• Record a hike on your watch, with or without your phone; it goes to your phone when it’s in reach.
• See and control your phone’s recording from a tile, and add the OpenHikes complication to your watch face to see how far you’ve hiked.
• Send a trail to your watch and follow it on its map, with a tap on the wrist before junctions if you turn on Junction Warnings.

And more
• Save hikes you record on your phone to Health Connect, behind a switch that starts off. OpenHikes only writes there.
• Sync hikes and walks with Google Drive when you open the app. It’s optional. Deletions sync, too. Photos stay on your phone.
• Back up your library with photos to one file and restore it on a new phone.
• Widgets, a Quick Settings tile, and translations into eighteen languages.

Private by design
Free, with nothing to buy. No account required, no ads, no tracking. Android’s automatic cloud backup stays off. See what each feature sends and to whom at https://openhikes.app/privacy/

Open source: https://github.com/ZsomborRajki/OpenHikesAndroid
```

## 10. Screenshot plan

The screenshot goldens are renders of single components. Use them as references for what each
frame should look like, but capture the store screenshots from the running app. The launch extras
that seed fixtures are read only by debug builds (`LaunchConfigReader` in `app/src/debug`), whose
screens match the release build’s. Before capturing:

- turn on Android’s demo mode for a clean status bar;
- show the map credits as the app does;
- add no captions, frames or stock photos, like the iOS set.

**Sizes.** Play takes 2 to 8 phone screenshots with each side between 320 and 3,840 px, the long
side at most 2.3 times the short one. To be eligible for Google Play’s recommendations, an app needs
“at least four screenshots with minimum 1080px resolution … 9:16 for portrait screenshots (minimum
1080x1920px)” or 16:9 for landscape (minimum 1920 × 1080). For tablets the page says “Use a 16:9
aspect ratio for landscape and a 9:16 aspect ratio for portrait”, with at least four. The managed
devices do not have those shapes: the Pixel phone is 20:9 (1080 × 2400) and the Pixel Tablet 16:10
(2560 × 1600). Capture on emulators of the right shape instead.

**Phone:** eight portrait frames at **1080 × 1920 (9:16)**, on an emulator with the Pixel 2 hardware
profile (1080 × 1920), which keeps the compact bottom-sheet layout. The order follows the iOS App
Store set, without what Android does not have.

| # | Frame | Screen | Fixture (debug launch extras) | Reference golden |
|---|---|---|---|---|
| 1 | Following a trail | A hike’s screen while following, map behind | `ui_test_import_gpx=ThumseeLoopPlaces`; play `ThumseeLoopFast.gpx` as the emulator’s location | `HikeDetailScreenScreenshotTestKt` |
| 2 | Recording a hike | Recording, active | Emulator location playback | `RecordingScreenScreenshotTestKt` (Active Light) |
| 3 | Trails nearby | Community trails | `ui_test_community=curated` | `CommunityScreensScreenshotTestKt` |
| 4 | Choose your map | Map Modes | None | `MapModesScreenScreenshotTestKt` |
| 5 | Draw your own trail | Trail Maker | `ui_test_trail_graph=ThumseeLoopTrails` | `TrailMakerScreenScreenshotTestKt` |
| 6 | Download a country | Offline Maps | `ui_test_offline_countries=seeded` | `OfflineMapsScreenScreenshotTestKt` |
| 7 | A hike and its photos | A hike with photos | `ui_test_import_gpx=ThumseeLoopPlaces`, `ui_test_seed_photo_count` | `PhotoScreensScreenshotTestKt` |
| 8 | Weather | The weather sheet | `ui_test_weather=seeded` | `WeatherScreensScreenshotTestKt` |

**Tablet:** frames 1, 3, 5 and 6 again, in the docked side-panel layout, as landscape frames at
**2560 × 1440 (16:9)**, on a tablet emulator with a custom 2560 × 1440 hardware profile at 320 dpi.

**Foldables:** Play’s separate foldable set (3 to 8 frames, including a 1:1 inner screen) is
optional. None is planned.

**Wear OS:** five square frames at **454 × 454 (1:1)**, at least the 384 × 384 Play asks for, on a
large round Wear OS emulator, with no device mask:

| # | Frame | Reference golden |
|---|---|---|
| 1 | Recording a hike on the watch | `WatchRecordingScreenScreenshotTestKt` (`WatchRecordingRecordingPreview`) |
| 2 | Following a trail on the watch | `TrailScreensScreenshotTestKt` (`WatchHomeFollowingPreview`) |
| 3 | The cue before a junction | `TrailScreensScreenshotTestKt` (`TrailFollowJunctionCuePreview`) |
| 4 | The phone’s recording, on the watch | `PhoneRecordingScreenScreenshotTestKt` |
| 5 | The tile | `PhoneRecordingTileScreenshotTestKt` |

## 11. Google pages read

All pages were read on **December 19, 2026**.

| Page | Used for |
|---|---|
| [Data safety section](https://support.google.com/googleplay/android-developer/answer/10787469) | Collection, sharing, exemptions, ephemeral, optional, data types, purposes |
| Google Play’s data safety pages of published apps (`play.google.com/store/apps/datasafety`) | The words the listing shows for each deletion answer (section 5.7) |
| [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311) | Prominent disclosure and consent; the privacy policy |
| [Precise location: minimum scope and the location button](https://support.google.com/googleplay/android-developer/answer/17033915) | The precise location declaration and its dates |
| [Background location](https://support.google.com/googleplay/android-developer/answer/9799150) | One feature, the disclosure template, the benefits, the video |
| [Foreground service types](https://support.google.com/googleplay/android-developer/answer/13392821) | The declaration fields and use cases |
| [Photo and video permissions](https://support.google.com/googleplay/android-developer/answer/16935362) and [the policy](https://support.google.com/googleplay/android-developer/answer/13986130) | Section 7 |
| [Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker) | Section 7 |
| [Health apps declaration](https://support.google.com/googleplay/android-developer/answer/14738291), [health-related permissions](https://support.google.com/googleplay/android-developer/answer/13996367), [Health Connect uses](https://support.google.com/googleplay/android-developer/answer/12991134) | Section 5.10 |
| [Declare Health Connect access](https://developer.android.com/health-and-fitness/guides/health-connect/publish/declare-access) | Section 5.10 |
| [In-App Review: data safety](https://developer.android.com/guide/playcore/in-app-review) | Data safety judgment 6 |
| [Content ratings](https://support.google.com/googleplay/android-developer/answer/9898843), [rating questionnaire](https://support.google.com/googleplay/android-developer/answer/188189), [ESRB ratings guide](https://www.esrb.org/ratings-guide/) | Section 5.4 |
| [Target audience and content](https://support.google.com/googleplay/android-developer/answer/9867159) | Section 5.5 |
| [Prepare your app for review](https://support.google.com/googleplay/android-developer/answer/9859455) | The App content forms and their order |
| [Advertising ID](https://support.google.com/googleplay/android-developer/answer/6048248) | Section 5.11 |
| [Testing tracks](https://support.google.com/googleplay/android-developer/answer/9845334), [testing for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465) | Section 2, and internal testing’s exemption from the Data safety section |
| [Trader status declaration](https://support.google.com/googleplay/android-developer/answer/17594752) | Section 2 |
| [Store listing](https://support.google.com/googleplay/android-developer/answer/9859152), [preview assets](https://support.google.com/googleplay/android-developer/answer/9866151) | Sections 9 and 10 |
| [Wear OS app quality](https://developer.android.com/docs/quality-guidelines/wear-app-quality), [packaging Wear OS apps](https://developer.android.com/training/wearables/packaging) | Section 8 |

The providers’ terms, read on the same day: whether the map providers are the developer’s service
providers (sections 4 and 5.7), and what their free services allow (section 6):

| Page | What it says |
|---|---|
| [OpenStreetMap tile usage policy](https://operations.osmfoundation.org/policies/tiles/) | “Do not use a library default User-Agent”; “Traffic that uses these defaults will be blocked because we cannot identify or contact the actual application” (section 4). |
| [Open-Meteo terms](https://open-meteo.com/en/terms) and [pricing](https://open-meteo.com/en/pricing) | “You may only use the free API services for non-commercial purposes”, and “Websites or apps that have subscriptions or display advertisements” are listed as commercial use. The app calls only the free forecast endpoint (`HttpOpenMeteoWeatherDataSource`, `api.open-meteo.com/v1/forecast`), and has no subscription or advertising (section 6). |
