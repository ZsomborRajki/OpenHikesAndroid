# Google Play — Store Listing and Play Console Declarations

> This file records what the Play Console is told about OpenHikes for Android: each answer, ready to
> paste, and the reasons behind the answers that needed judgment. A change that alters what the app
> declares updates this file in the same pull request, as it does `docs/privacy-policy.md` (see
> *Documentation ownership* in [AGENTS.md](../AGENTS.md#documentation-ownership)). That covers a
> permission, a foreground service type, an exported component, a network host, or data sent
> anywhere. The store listing in [section 9](#9-store-listing-proposal) is a **proposal** until the
> owner approves it.

*Written for `main` as of December 19, 2026, with #350’s recording on the watch and #338’s kept map
tiles. Google’s pages, and the map providers’ data processing terms, were read on that date
(section 12).*

## Contents

1. [How this record is kept](#1-how-this-record-is-kept)
2. [Checklist before the first release](#2-checklist-before-the-first-release)
3. [Manifest inventory](#3-manifest-inventory)
4. [Network hosts](#4-network-hosts)
5. [App content forms](#5-app-content-forms)
6. [OpenHikes Pro on Google Play](#6-openhikes-pro-on-google-play)
7. [Find Photos of This Hike and the photo permissions policy](#7-find-photos-of-this-hike-and-the-photo-permissions-policy)
8. [Wear OS](#8-wear-os)
9. [Store listing (proposal)](#9-store-listing-proposal)
10. [Screenshot plan](#10-screenshot-plan)
11. [Changes waiting in open pull requests](#11-changes-waiting-in-open-pull-requests)
12. [Google pages read](#12-google-pages-read)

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
  §1 to §19: §12 is the Wear OS link, §18 recording a hike on the watch, and §19 Contact.
- **Policy pages change.** Section 12 lists each Google page these answers rest on and the day it
  was read. Before each submission, check the forms again against the current pages.

## 2. Checklist before the first release

### 2.1 Owner decisions

Each decision is sorted by the first release it can hold up, and carries a recommendation. The
record is written so that any of them can change without rewriting it.

**Before the first internal-testing release.** Google says internal tests “might not be subject to
standard Play policy or security reviews”, but the Console can still refuse a release whose
sensitive-permission declarations are missing.

1. **Trader status (EEA and UK)** (step 2 below). Recommendation: trader, because Pro is sold
   there, and weigh an organization account first, since a personal trader account shows its phone
   number and address on the listing, to users everywhere, from March 1, 2027.
2. **Precise location declaration** (section 5.12.1). Mandatory from January 27, 2027.
   Recommendation: complete it with the first upload, covering recording on the phone and on the
   watch.
3. **Background location** (section 5.12.2). Recommendation: declare Background Trail Tracking with
   its safety benefit. If Play refuses it, the fallback is a Play build without
   `ACCESS_BACKGROUND_LOCATION`.
4. **The foreground service started from the background** (section 5.12.4, the arrival check).
   Recommendation: declare it as Geofencing, as written. It is an approval risk.
5. **Photo access** (sections 5.12.3 and 7). Recommendation: move *Find Photos of This Hike* to the
   Photo Picker before the first closed test. The record holds the strongest honest declaration
   for the app as it is.
6. **Recording on the watch** (sections 5.12.1, 5.12.4, 8 and 9). Recommendation: declare it as a
   task of the `location` foreground service, as written, with a video recorded on a watch, and
   name it in the listing.

**Before closed testing.**

7. **Data safety readings** (section 5.7). Google exempts internal testing from the Data safety
   section, so the form first matters for closed testing. Recommendation: the answers as written:
   - Health Connect writes **shared** (judgment 6). This is the safe answer: one switch turned on
     in Settings is a weak fit for the “specific user-initiated action” Google exempts. The
     favorable answer, not shared, removes health and fitness from the listing’s *data shared*;
   - search text for the device’s geocoder **not declared**, on the user-initiated exemption, since
     the hiker types it into a search box that shows its results (judgment 7);
   - precise location **shared**, because of the automatic forecast and the Commons search along a
     hike’s line; section 4 names what the app would have to change for that to become not shared;
   - deletion, decided by how long the OpenHikes servers keep request logs (section 5.7, *Security
     practices*): both answers are written out.
8. **Content rating and audience** (sections 5.4 and 5.5). Recommendation: *Users interact* **Yes**,
   and ages 13–15, 16–17 and 18+.
9. **OpenHikes Pro’s price in each country, and whether to offer a free trial** (section 6).
   Before a release that sells Pro, also settle
   [#368](https://github.com/ZsomborRajki/OpenHikesAndroid/issues/368): Open-Meteo’s free API is
   for non-commercial use only, and its terms count apps that have subscriptions as commercial.
   The choice made there (a paid plan behind a first-party proxy, another source, self-hosting, or
   the forecast only where a licensed source exists) changes section 4’s Open-Meteo row and may
   change the precise location answer in section 5.7: a first-party proxy makes the forecast a
   first-party request. Stadia Maps’ free plan forbids commercial use too, so a build that sells
   Stadia Outdoors and Stamen Terrain in Pro needs a Stadia Maps plan that covers them; section 6 also keeps #373’s open questions on
   Stadia Maps’ caching terms.
10. **Reviewer access to Pro** (section 5.2). Recommendation: a subscription promo code if the
    Console offers one, kept only in the Console.
11. **Listing name, texts, category and screenshots** (sections 9 and 10). Recommendation: as
    proposed, in Maps & Navigation.

**Before production.**

12. **Listing translation** (section 9). Recommendation: English (United States) only for testing,
    and the sixteen app languages before production.

### 2.2 Steps

The steps are in the order they come up in the Play Console. **Owner** marks a step that only the
account owner can take. None of what those steps produce belongs in this repository: no account
IDs, keys, tester addresses, or personal contact details.

1. **Owner — developer account.** Create the account and complete Google’s identity verification.
   A personal account created after November 13, 2023 has an extra step before production: a closed
   test that at least 12 testers stay opted in to for 14 days in a row, then *Apply for production*.
2. **Owner — trader status (EEA and UK).** New accounts declare this when they are created, and
   existing accounts must declare it by February 1, 2027. Google lists “remuneration for your apps
   (for example, paid apps, in-app purchases …)” as a sign of a profit-seeking motive, so selling
   OpenHikes Pro points to **trader**. A trader self-certifies that what it offers complies with
   the law, and gives each app’s terms of service link (`https://openhikes.app/terms/`). From March
   1, 2027, Google shows a trader’s contact details to users everywhere: for a personal account
   that is a trader, “a phone number and address will now be displayed”, and for an organization,
   its D-U-N-S number. Declaring non-trader means Google tells EEA and UK buyers that
   consumer-protection rights do not apply, and Google warns that falsely claiming to be a
   non-trader “may result in global removal”.
3. **Owner — payments profile.** A merchant payments profile is needed before the subscription can
   be sold (section 6).
4. **Owner — create the app, the upload key, and the first internal-testing releases of both
   bundles,** as [`docs/releasing.md`](releasing.md#one-time-setup) (*One-time setup*) says; it
   owns signing, version codes, the Wear OS form factor and every upload. What this record adds:
   choose English (United States) as the default language and *App* as the type, and remember that
   an internal test takes up to 100 testers.
5. **Monetize — the subscription** (section 6). It can be created once a bundle that holds the
   billing permission is uploaded. Before a release that sells it, settle #368 (owner decision 9).
6. **App content — the forms in section 5**, in the order the Console lists them. **Owner:** record
   the declaration videos (sections 5.12.2 and 5.12.4) and put them on YouTube, unlisted.
7. **Store presence — main store listing and store settings** (sections 9 and 10). **Owner:** the
   contact email, and the screenshots captured on devices.
8. **Wear OS** (section 8): the form factor and its track are set up in step 4; Google asks for a
   closed-testing release of the watch before its review.
9. **Closed testing.** Before opening the beta, run
   `gh workflow run release-boundary-check.yml` (API 35, 36, and 37 minified
   release journeys) and a `release.yml` dry run (16 KB ELF and `arm64-v8a` APK
   split alignment checks), as [`docs/releasing.md`](releasing.md#cutting-a-release)
   describes. **Owner:** the tester list (12 or more for a new personal account,
   for 14 days).
10. **Production.** Countries, then a staged rollout.

## 3. Manifest inventory

Each row explains why one entry of a release build’s merged manifest is there, and which Play
Console form, if any, asks about it. `GooglePlayRecordTest` reads only the rows between the
`inventory` markers.

### 3.1 Phone app (`:app`, release)

<!-- inventory:phone -->

| Kind | Name | What it is for, and what Play asks |
|---|---|---|
| Permission | `android.permission.INTERNET` | Maps, weather, places, photos and shared links (section 4). No form. |
| Permission | `android.permission.ACCESS_NETWORK_STATE` | Checks for offline and Data Saver before any request. No form. |
| Permission | `android.permission.READ_MEDIA_IMAGES` | *Find Photos of This Hike*. Photo and video permissions declaration (sections 5.12.3 and 7). |
| Permission | `android.permission.READ_MEDIA_VISUAL_USER_SELECTED` | Android’s *Select photos* (partial access) for the same screen. Covered by the same declaration. |
| Permission | `android.permission.ACCESS_MEDIA_LOCATION` | Reads the EXIF location of photos that screen finds, on the phone. Covered by the same declaration. |
| Permission | `android.permission.health.WRITE_EXERCISE` | *Save Hikes to Health Connect*: the hiking session. Health apps declaration (section 5.10). |
| Permission | `android.permission.health.WRITE_EXERCISE_ROUTE` | The session’s route. Health apps declaration. |
| Permission | `android.permission.health.WRITE_DISTANCE` | The hike’s distance. Health apps declaration. |
| Permission | `android.permission.health.WRITE_ELEVATION_GAINED` | The hike’s elevation gain. Health apps declaration. |
| Permission | `android.permission.ACCESS_FINE_LOCATION` | My Location, recording, following, Background Trail Tracking. Precise location declaration (section 5.12.1). |
| Permission | `android.permission.ACCESS_COARSE_LOCATION` | Requested together with precise location, as Android requires. Location permissions. |
| Permission | `android.permission.ACCESS_BACKGROUND_LOCATION` | Background Trail Tracking alone. Background location declaration (section 5.12.2). |
| Permission | `android.permission.RECEIVE_BOOT_COMPLETED` | Asks again for Background Trail Tracking’s location updates after a restart. WorkManager declares it too. No form. |
| Permission | `android.permission.FOREGROUND_SERVICE` | The recording and following service. Foreground service declaration (section 5.12.4). |
| Permission | `android.permission.FOREGROUND_SERVICE_LOCATION` | Its `location` type. Foreground service declaration. |
| Permission | `android.permission.POST_NOTIFICATIONS` | The recording and following notification, hike reminders, weather warnings. No form. |
| Permission | `android.permission.POST_PROMOTED_NOTIFICATIONS` | Live Updates on Android 16 and later. None of the permission pages read lists a form for it. |
| Permission | `android.permission.ACTIVITY_RECOGNITION` | *Motion Sensors* while recording: the step counter, for Auto-Pause and for telling which of two paths a recording took across a GPS gap. Health apps declaration (section 5.10). |
| Permission | `android.permission.WAKE_LOCK` | Added by WorkManager. No form. |
| Permission | `com.android.vending.BILLING` | Added by the Play Billing Library for OpenHikes Pro (section 6). No form. |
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
| Exported | `app.openhikes.core.wearable.DataLayerListenerService` | Hikes the watch recorded on its own, offered to the phone over the Wearable Data Layer (`/openhikes/watch/v1/walk/offer` and `/walk/chunk` only). Only Google Play services can deliver to it. Data safety (section 5.7, judgment 5). |

<!-- /inventory:phone -->

### 3.2 Watch app (`:wear`, release)

<!-- inventory:watch -->

| Kind | Name | What it is for, and what Play asks |
|---|---|---|
| Permission | `android.permission.ACCESS_FINE_LOCATION` | Recording a hike on the watch, and following a trail there. Precise location declaration (section 5.12.1). |
| Permission | `android.permission.ACCESS_COARSE_LOCATION` | Requested together with precise location. Location permissions. |
| Permission | `android.permission.FOREGROUND_SERVICE` | The watch’s recording and following services. Foreground service declaration. |
| Permission | `android.permission.FOREGROUND_SERVICE_LOCATION` | Their `location` type. Foreground service declaration. |
| Permission | `android.permission.POST_NOTIFICATIONS` | The recording and following notifications behind the ongoing activity. No form. |
| Permission | `android.permission.VIBRATE` | The tap on the wrist before a junction. No form. |
| Permission | `android.permission.WAKE_LOCK` | Added by WorkManager, which tries again in the background to hand the phone a hike the watch recorded (privacy policy §18, *Trying again in the background*). No form. |
| Permission | `android.permission.ACCESS_NETWORK_STATE` | Added by WorkManager, for work that waits on a network. The watch’s retry asks for none: it reaches the phone only over the Wearable Data Layer. No form. |
| Permission | `android.permission.RECEIVE_BOOT_COMPLETED` | Added by WorkManager, to keep a retry that is due across a restart. No form. |
| Permission | `app.openhikes.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX Core’s own signature permission. No form. |
| Foreground service | `app.openhikes.wear.follow.TrailFollowService` (`location`) | Following a trail sent from the phone. Foreground service declaration. |
| Foreground service | `app.openhikes.wear.record.WatchRecordingService` (`location`) | Recording a hike on the watch, started by the hiker’s tap on **Start hike**. Foreground service declaration. |
| Exported | `app.openhikes.wear.ui.MainActivity` | The watch app’s launcher. |
| Exported | `app.openhikes.core.wearable.DataLayerListenerService` | Messages from the phone app over the Wearable Data Layer, under `/openhikes/watch/v1`, including the phone’s answers about hikes the watch recorded. Only Google Play services can deliver to it. |
| Exported | `app.openhikes.wear.tile.PhoneRecordingTileService` | The tile. Only the system binds it (`BIND_TILE_PROVIDER`). |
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
| `tiles.openhikes.app` | The developer | Tile and grid-square coordinates of the area shown or analyzed | Whenever the map or an analysis needs them | First party: collected, not shared | §2, §5 |
| `openhikes.app` | The developer | Nothing: a shared link’s id | When a shared link is opened | Not location | §8 |
| `tiles.stadiamaps.com`, `tile.thunderforest.com` | Stadia Maps, Thunderforest | Tile coordinates | Only after the hiker picks one of their OpenHikes Pro styles in Map Modes; previews show a fixed valley | Service providers: each one’s data processing terms, part of its terms of service, make it the developer’s processor (section 12). Also user-initiated. Not shared | §2, §16 |
| `tiles.openfreemap.org`, `tile.openstreetmap.org` | OpenFreeMap, OpenStreetMap Foundation | Tile coordinates | Only after the hiker picks the Liberty or OpenStreetMap style; OpenStreetMap’s Map Modes previews show a fixed valley | User-initiated: the hiker chose a style named for its provider. Not shared | §2 |
| `api.open-meteo.com` | Open-Meteo | **The hiker’s own position**, and places and trails the hiker opens | The hiker’s position **automatically**, at launch and as they move, once location is allowed; a place or trail when the hiker opens it | **Shared**: no action of the hiker asks for the automatic forecast, and no processing terms bind the provider to the developer | §3 |
| `api.weather.gov` | U.S. National Weather Service | The same positions, in and near the United States | With each of those forecasts | **Shared**, for the same reason; a public government service is not the developer’s processor | §3 |
| `overpass-api.de` | The public Overpass API | The searched map area; a saved trail’s corridor; the area around the hiker’s recording position (*Places Nearby*, and 150 m for *Add Place*) | Only where the device and `tiles.openhikes.app` cannot answer: when the hiker browses community trails, taps *Search This Area* or *Trails nearby*, opens a trail preview, or opens *Places Around Trail*, *Places Nearby* or *Add Place* | User-initiated. Not shared | §5 |
| `commons.wikimedia.org`, `upload.wikimedia.org`, `thumb.wikimedia.org` | Wikimedia Foundation | An area the hiker browses; **stretches of a saved hike’s line** | Area photos when the hiker browses community trails, opens a preview, or taps *Search This Area* in Trail Maker; one saved photo’s file name when the hiker taps *Try Again* on it; the hike’s line **automatically**, the first time a hike without photos is opened, while a setting that starts on is on | Area photos and *Try Again* user-initiated. The line: **shared**, conservatively: opening a hike does not ask for its line to be sent | §6, §10 |
| `www.wikidata.org`, `<lang>.wikipedia.org` (and Commons for the place’s image) | Wikimedia Foundation | Nothing: Wikidata ids, article titles and Commons file titles | When a place’s description is shown | Not location | §6 |

**So precise location is shared** because of two automatic flows: the forecast for the hiker’s own
position (Open-Meteo, and the National Weather Service in the United States) and Commons searched
along a saved hike’s line. Every other host is the developer, its processor, or reached on the
hiker’s own action. If the owner wanted the answer to become **not shared**, the app would have to
change, not the form:

- fetch the forecast and warnings for the hiker’s own position only when the hiker asks for weather
  (opens the weather sheet), or after a prominent in-app disclosure the hiker accepts, as the User
  Data policy describes it. Taking forecasts from a provider bound by data processing terms to act
  on the developer’s instructions would also do for the forecast, but not for the National Weather
  Service’s warnings;
- search Commons along a hike’s line only when the hiker asks, or after such a disclosure.

Rounding the position sent would not do it: rounded to an area of 3 km² or more, it becomes
*approximate* location, still shared. These are options for the owner, not changes this record
asks for. Whatever #368 settles for Open-Meteo (owner decision 9) changes its row: a paid plan
reached through a first-party proxy would make the forecast a first-party request.

Other data goes out through Android or Google services, not through OpenHikes’s own requests:

- **The device’s geocoder** (`android.location.Geocoder`) gets search text and coordinates. It is a
  platform service, provided by Google Play services on phones that have them, and it passes them to its own
  provider (§4). Each lookup follows an action of the hiker (section 5.7, judgment 7).
- **The Play Billing Library** runs inside OpenHikes and uploads its own logs to a Google logging
  service from OpenHikes’s own process, through Google’s data transport library
  (`com.google.android.datatransport`, which it brings into the release manifest), not through the
  Play Store app (§16; section 5.7, judgment 4). Purchases and checks go through the Play Store app.
- **The Play In-App Review library** asks the Play Store app (§14).
- **The Wearable Data Layer** carries messages between the phone and a nearby watch only, through
  Google Play services (§12, §18).
- **Health Connect** stays on the device (§9).

Links the hiker taps open in the browser. OpenHikes itself requests nothing from those sites
(OpenStreetMap, Waymarked Trails, Copernicus, ESA WorldCover, Open-Meteo, the National Weather
Service forecast page, GitHub, the Play subscription page, the map providers’ sites, Creative
Commons).

## 5. App content forms

These answers are in the order of *Policy and programs → App content*. Where an answer rests on a
judgment, the answer is followed by the policy sentence it rests on, the reasoning, and what the
other answer would mean.

### 5.1 Privacy policy

`https://openhikes.app/privacy/`. The app links to that page, in each app language, from Settings,
the Pro screen, and Health Connect’s permission screen (`LegalLinks`). The page must stay public,
active, not a PDF, and not geofenced.

### 5.2 App access

Answer: **some functionality is restricted**. There is no sign-in. The Console’s instructions field
should explain these restrictions:

> OpenHikes has no account or login. Everything works without one. OpenHikes Pro is a monthly subscription that unlocks five extra map styles in Map Modes (the button at the map’s top corner); Settings also offers it. [Owner: a way for reviewers to reach it, such as a promo code if the Console offers one for subscriptions. Put it only in the Console.] The Wear OS app needs a phone with OpenHikes installed. It records a hike on its own (Record a hike, then Start hike) and hands it to the phone when the phone is in reach, shows the phone’s recording, and follows trails sent from the phone. Background Trail Tracking acts only when the user physically arrives at a trail. The background location video shows it working.

Judgment: Pro is behind a purchase, not a login. Saying so gives reviewers a way in, so they do not
mark the Pro screens as broken.

### 5.3 Ads

**No, the app does not contain ads.** The OpenHikes Pro screen is a purchase screen, not an ad.

### 5.4 Content rating

The IARC questionnaire. Choose the category for apps that are neither games nor social or
communication apps. Google’s help pages do not quote the questionnaire’s wording, so match these
answers to the questions as they appear.

| Topic | Answer | Why |
|---|---|---|
| Violence, sexuality, language, controlled substances, crude humor, gambling | No | None in the app. |
| Users interact or exchange content | **Yes** (conservative) | A hike someone shared as a link shows its title, place names and notes as the sender wrote them, without moderation. Community trails show OpenStreetMap names and Wikimedia Commons photos from their contributors. ESRB defines *Users Interact* as “possible exposure to unfiltered/uncensored user-generated content”. |
| Shares the user’s location with other users | No | Nothing shows a hiker’s location to anyone else. The Android app cannot create a shared link. |
| Digital purchases | Yes | OpenHikes Pro. |
| Unrestricted internet access (a browser or search engine) | No | Links open in the device’s browser. The app’s own requests go only to the hosts in section 4. |

Expected outcome: Everyone / PEGI 3, with *Users Interact* and *In-App Purchases*.

### 5.5 Target audience and content

Age groups: **13–15, 16–17, and 18 and over**. The app is not for children: it has location
tracking, notifications and in-app purchases, and offers nothing designed for under-13s. Including
any group under 13 would bring in the Families policy. *Appeals to children*: **No**. Nothing in the
listing or the screenshots is aimed at children.

### 5.6 News apps

**No.**

### 5.7 Data safety

Google’s definitions decide each answer (section 12, *Data safety section*):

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
| Location → Approximate location | Yes | No | No | Optional | App functionality | Map tile and grid-square coordinates, sent to the developer, its processors, and the map providers the hiker picked (section 4). | §2, §5 |
| Location → Precise location | Yes | Yes | No | Optional | App functionality | Shared: the automatic forecast for the hiker’s position, and Commons searched along a saved hike’s line (section 4). Also shared: the route of each hike written to Health Connect (judgment 6). Collected, not shared: positions sent on the hiker’s own action, and a hike the watch recorded, sent to the phone (judgment 5). | §3, §4, §5, §6, §9, §10, §18 |
| Financial info → Purchase history | Yes | No | No | Optional | App functionality | Which subscriptions the Google Account holds, and the acknowledgement of a new purchase (judgment 3). | §16 |
| Health and fitness → Fitness info | Yes | Yes | No | Optional | App functionality | Collected: a phone recording’s time and distance, sent to the hiker’s watch, and a hike the watch recorded, sent to the phone (judgment 5). Shared: hiking sessions written to Health Connect once the hiker turns on *Save Hikes to Health Connect* (judgment 6). | §9, §12, §18 |
| App activity → Other user-generated content | Yes | No | No | Optional | App functionality | A hike’s title sent to the watch, a trail’s name sent back with a watch hike, and a rating or review written in Google Play’s review card (judgment 8). | §12, §14, §18 |
| App info and performance → Diagnostics | Yes | Yes | No | Required | Analytics | The Play Billing Library’s own logs (judgment 4). | §1, §16 |

On the listing this reads: **data shared** — location, health and fitness, and app info and
performance; **data collected** — location, financial info, health and fitness, app activity, and
app info and performance. With the favorable Health Connect answer (judgment 6), health and fitness
leaves *data shared*.

**Security practices**

- *Is all of the user data collected by your app encrypted in transit?* **Yes.** Everything goes
  over HTTPS, the watch link uses Google Play services’ encrypted Data Layer, and billing goes
  through Google Play.
- *Do you provide a way for users to request that their data is deleted?* The answer turns on one
  fact only the owner knows: **are the request logs of `tiles.openhikes.app` and `openhikes.app`
  (the servers’ own, and any CDN’s in front of them) deleted or anonymized within 90 days?**
  Google lets an app select the deletion badge if it provides a way to ask, or if it “automatically
  initiate[s] deletion or anonymization of collected data within 90 days of collection”. Those logs
  are all the developer holds: no account, no identifiers, and no hike ever reaches the developer.
  Its processors delete theirs within 90 days: Stadia Maps keeps request logs about 7 to 14 days,
  and Thunderforest 45 days (section 12). The rest of what is collected reaches the hiker’s own devices,
  where the hiker deletes it, or the third parties in section 4.
  Kept map tiles (#338’s *Auto-Save Tiles*) are not collected data: they are what the app
  downloaded, kept on the phone, where the hiker deletes them in Settings or with the hike.
  Google’s help pages do not quote what the listing shows for each answer; Google Play’s own data
  safety pages for published apps, read on the same date, show “You can request that data be
  deleted” for Yes and “Data can’t be deleted” for No.
  - **If the logs go within 90 days, answer Yes.** The listing then shows “You can request that
    data be deleted”. Add the retention to the privacy policy in the same pull request, for
    example in §1: “The OpenHikes servers (`tiles.openhikes.app`, `openhikes.app`) keep request
    logs, with IP addresses, for at most [N] days, then delete them.” A link for deletion requests
    is optional for an app without accounts; if the Console asks, give the privacy policy’s contact
    section (§19).
  - **If they are kept longer, or the owner does not know, answer No.** The listing then shows
    “Data can’t be deleted”, on an app whose promise is that it keeps nothing. Setting the logs to
    rotate within 90 days, and then answering Yes, removes that line.
- *Account creation:* **My app does not allow users to create an account.**
- *Independent security review:* No.

**Judgments behind the table**

1. **Precise location is shared; approximate location is not.** Section 4 sorts every host. The
   developer’s own server is the first party. Stadia Maps and Thunderforest are service providers:
   Thunderforest’s data processing agreement says “In respect of Service Data we act as your
   processor for the purpose of delivering the Services in response to requests originating from
   your website or application”, and Stadia Maps’ says it will “Process Customer Data only in
   accordance with Customer’s documented instructions”; both are part of their terms of service.
   OpenFreeMap, OpenStreetMap, Overpass, Wikimedia’s area photos and every geocoder lookup follow
   an action of the hiker. What is left is automatic and precise: the forecast for the hiker’s own
   position (Open-Meteo, and the National Weather Service) and Commons searched along a saved
   hike’s line. That makes precise location shared. Tile coordinates alone never reach a third
   party without the hiker’s choice, so approximate location is not. (A tile at the zoom of a
   trail map covers less than Google’s 3 km², so a map following the hiker also tells the tile
   hosts a precise position. That changes no answer: precise location is already collected and
   shared, and every tile host is the developer, its processor, or the hiker’s choice.) Location is *not* ephemeral:
   Google defines ephemeral as data “only stored in memory and retained for no longer than
   necessary to service the specific request in real-time”, and the developer cannot vouch for
   those providers’ logs or, until the deletion question is answered, its own. The privacy policy
   names each of these hosts and when it is asked, in the sections the table cites, and says
   nothing that contradicts this sorting.
2. **Location is optional.** Location permission is asked for only when the hiker taps My Location,
   starts recording or following on the phone or the watch, or turns on Background Trail Tracking.
   Commons photos for hikes can be turned off in Settings, and Data Saver or no signal stops every
   request. Google calls data optional “where a user has control over its collection and can use the
   app without providing it”.
3. **Purchase history is collected.** Google exempts payment data only if “your app never accesses
   this information” and the payment service collects it directly. OpenHikes queries purchases and
   acknowledges them, so the exemption does not hold. It is not shared, because it goes only back
   to Google Play, which sold the subscription.
4. **The Play Billing Library’s logging is declared.** Google’s release notes say Play Billing
   Library 6 and later “includes additional logging, which provides insight into API usage (such as
   success and failure) and service connection issues”, used “to improve the performance of the
   Play Billing Library”. That is Google’s purpose, not the developer’s instructions, so the logs
   count as shared, for Analytics. The library uploads them from inside OpenHikes (section 4). They
   are required, because the library runs whenever OpenHikes comes to the screen on a device with
   Google Play. Google publishes no Data safety guidance for the Billing library, so whether it also
   sends device identifiers is unknown. If Google publishes guidance, follow it.
5. **The watch link counts as collection, not sharing.** Messages leave the device they start on,
   in both directions: the phone sends a recording’s figures and trails to the watch (§12), and the
   watch sends a hike it recorded on its own, with every kept position, its times and its pause
   marks, to the phone (§18). They go only to the hiker’s own nearby device, never to the developer
   or a server. Google defines collection as transmitting data off the device, and its only
   exemption for data that leaves it is end-to-end encryption, where “the encrypted data must not be
   readable by any intermediary entity”, which a link relayed by Google Play services is not. So
   the conservative answer counts it as collected. It is not shared: it reaches only another
   install of OpenHikes, on the hiker’s own device. Counting it is what puts health and fitness
   among the data collected on the listing; location and app activity are collected anyway. Not
   counting it would rest on no sentence in Google’s pages.
6. **Health Connect is shared (the safe answer).** Google counts an “on-device transfer to another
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
   - *The safe reading*, shared, costs one more category, health and fitness, in the listing’s
     *data shared* (location is there anyway, so the route adds nothing). Declaring a sharing that
     a reviewer might call exempt breaks no rule; leaving out one a reviewer calls sharing does.
   - **Recommendation: shared.** Google’s Health Connect pages (section 12) say nothing on how a
     write is declared in Data safety. Asking the hiker in the app at the end of each recording, or
     a disclosure shown in normal use before the first write, would support not shared; neither
     exists today. Hikes recorded on the watch alone are never written (§9, §18).
7. **Search text for the geocoder is not declared.** OpenHikes itself sends typed text nowhere: it
   hands it to Android’s geocoder, a platform service that passes it to its provider (§4). Search
   Maps and Trail Maker’s stop search hand it over as the hiker types, after a pause of a fifth or a
   quarter of a second (`HomeSearchViewModel`, `TrailMakerViewModel`), to show suggestions, and
   again when the hiker submits. Search Maps also hands over the bounds of the map on screen, to
   rank places near it first. Typing into a field that searches for places, and shows the places
   it finds as the hiker types, is a specific action of the hiker, and looking up what they type
   is what they expect it to do, so the user-initiated exemption holds for the text and the bounds
   alike, whether or not the geocoder counts as another app. Coordinates handed to it (a forecast sheet’s place name, a stop’s label,
   a community area’s heading) follow the hiker opening that sheet, adding that stop or browsing
   that area, and are covered the same way. This is the recommended answer, and the record would
   sign it: unlike the Health Connect switch, each lookup answers something the hiker is doing at
   that moment. The safe answer, if the owner reads “specific user-initiated action” strictly as
   the press of the search key, is In-app search history, shared; sending text only on submit
   would remove the doubt.
8. **The review card is declared.** Google’s Play Core data safety note says the In-App Review
   library collects the rating and review the user enters, and Google publishes the review. Under
   Other user-generated content, that costs nothing more on the label.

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
- **Search text** handed to the device’s geocoder (judgment 7).
- **Personal info, contacts, messages, calendar, audio, web browsing, device or other ids, crash
  logs.** Nothing of these is sent. OpenHikes has no crash reporting.
- **IP address.** It reaches each host as part of any request, and OpenHikes does not use it to
  find a location. Google asks for it to be declared “where developers use IP addresses as a means
  to determine location”.
- **Spoken junction cues** go to the device’s text-to-speech engine. They are generic directions
  such as “Keep left at the fork in 50 m” and carry no user data.
- **Widgets, launcher shortcuts and notifications** stay on the device (§13).
- **The shared-link id** names a hike someone else shared, not data of the person opening it.

**Agreement with the privacy policy.** Each row above matches the privacy policy sections it names,
and the policy names every host in section 4 with what it is sent and when. Checking it for this
record found no sentence that contradicts these answers, so the policy is unchanged. Answering Yes
to the deletion question adds one sentence to it (above).

### 5.8 Government apps

**No.**

### 5.9 Financial features

**My app doesn’t provide any financial features.** Selling a subscription through Google Play is
not a financial feature.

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
  the warning when the hiker is about 150 m off it, and the spoken cue or wrist tap before each
  junction. Also My Location, which follows the hiker and turns the map to their heading.
- **Area specific actions** (Google’s “triggering an action when a user enters or leaves a
  specific area (geofencing)”). Background Trail Tracking: noticing the hiker is within about
  150 m of the trail they last opened.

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
that asks for “Allow all the time” (§17).

**Description:**

> When the user turns on Background Trail Tracking in Settings (it is off by default), OpenHikes collects location data to notice when the user reaches the hiking trail they last opened, and to start following it once they set off along it, even when the app is closed or not in use. OpenHikes asks Android for occasional low-power location updates, and compares each one with that trail’s line on the device. If the user arrives within about 150 m of the trail after being seen well away from it, OpenHikes shows an ongoing “Near the trail” notification. It then uses GPS in a location foreground service for at most 15 minutes, and starts following the trail only if the user sets off along it on foot in that time. It stops at once if GPS places the user well away from the trail, or if the user taps Not Now on the notification. Following gives the user their progress, an alert when they leave the trail, a warning when they may finish after dark, and spoken directions before each junction. The locations used for this are not stored, not added to any hike, and never leave the device. There is no account or analytics, and no server receives these locations. The user can turn the feature off in Settings, or take back the permission, at any time. It needs notifications allowed, and does nothing without them.

**Why it cannot wait until the app is open:** the feature exists to start trail guidance when the
hiker reaches the trailhead, without their having to open the app or remember to start it.

**The benefit to declare:** Google counts physical safety, perceived safety and health or fitness
as significant benefits, and convenience as minimal. Following gives the hiker the off-trail and
after-dark alerts and the junction cues from the first step, so the description names them.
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

1. Settings → *Recording & Trail* → turn on **Background Trail Tracking**.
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

This is written for the app as it is. Section 7 covers whether Play is likely to accept it, and the
alternative.

- **Core feature that needs the permission:** *Find Photos of This Hike*, on a hike’s screen and on
  a finished walk.
- **Why the Photo Picker is not enough:**

  > OpenHikes pins a hiker’s photos to where on the trail they were taken. Find Photos of This Hike looks through the device’s photo library for the photos taken during a recorded hike’s hours. It places each photo on the route by its capture time, and checks it against its EXIF location when there is one. The Android Photo Picker cannot do this. An app cannot ask it for photos taken in a time window, it removes the EXIF location unless the user opts in (and only on newer Android versions), and the hiker would have to find a six-hour hike’s photos among thousands by hand, which is the work this feature saves. Access is read-only, on the device, and happens only when the hiker opens the screen. Nothing is uploaded or added until the hiker taps Add. Partial access (“Select photos”) works, and the screen offers “Select More Photos…”. A hiker who declines can still add photos with the Photo Picker from the hike’s Add Photos action.

#### 5.12.4 Foreground service: `location`

One type covers both apps. Fill in one entry for each task:

| Task | Use case | Description | Impact if deferred or interrupted |
|---|---|---|---|
| Recording a hike (phone) | Background Location Updates: Navigation (Google’s text is “active navigation or ride tracking”) | The user starts a recording. The service records the GPS track with the screen off until the user pauses or stops it, and shows elapsed time and distance in its notification. | The hike’s track, distance and elevation would have gaps or be lost. A hike happens in real time, so it cannot be recorded later. |
| Recording a hike (watch) | Background Location Updates: Navigation | The user taps **Start hike** on the Wear OS watch, with or without the phone nearby. The service records the watch’s GPS track with the screen off, under an ongoing activity and its notification, until the user pauses or stops it. The hike is kept on the watch and handed to the phone app when the phone is in reach. | The hike’s track, distance and elevation would have gaps or be lost, as on the phone. |
| Following a trail (phone and watch) | Background Location Updates: Navigation | The user starts following a saved trail, on the phone or on a Wear OS watch. The service shows progress, warns when the user leaves the trail or may finish after dark, and gives a cue before each junction. | The user would lose their progress and the off-trail and junction guidance mid-hike. |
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

## 6. OpenHikes Pro on Google Play

What Pro unlocks and how the app gates it is AGENTS.md’s contract (*One gate for OpenHikes Pro*),
and what the paywall sells is `ProOfferSelection`’s KDoc. The Console needs:

- **Product:** a subscription whose product ID is `ProSubscription.PRODUCT_ID`
  (`app.openhikes.pro.maps.monthly`). It is permanent: Play never lets a product ID be changed or
  reused.
- **Base plan:** `ProSubscription.BASE_PLAN_ID` (`monthly`), auto-renewing every month (`P1M`).
- **Owner:** the price in each country, and whether to add a free trial on the base plan. Play
  allows free trials of 3 days to 3 years. The app sells only the base plan or such a trial, and
  ignores any other offer, so do not create one without changing the app.
- **Policy:** Google’s subscriptions policy wants the offer to disclose “the cost of your
  subscription, the frequency of your billing cycle, the automatic renewal terms, whether a
  subscription is required to use the app”, visible without extra steps. A reviewer sees all of it
  beside the paywall’s Subscribe button (`ProPaywallScreen`): the price a month (or the free trial
  and the price after it), the renewal and cancellation line, and “Everything else in OpenHikes
  stays free.” The store listing’s full description (section 9) names the subscription, says it
  renews monthly, and that everything else is free.
- **The map keys** for Stadia Maps and Thunderforest: no Console form asks about them. How they
  reach the Play bundle alone is AGENTS.md’s rule (*Secrets & distributed APK hygiene*).
- **Owner: the map providers’ plans.** Stadia Maps’ free plan forbids commercial use, so the key
  in a build that sells Stadia Outdoors and Stamen Terrain needs a paid plan that covers them;
  check Thunderforest’s plan the same way. Open-Meteo is #368.
- **Owner: Stadia Maps’ caching terms.** What the app keeps of each map is privacy policy §2’s
  (*Auto-Save Tiles*): Stadia Outdoors and Stamen Terrain “together up to 45 MB, so that with the
  map cache they stay within the 100 MB a device Stadia Maps’ terms allow”. Pull request #373
  built that on the strictest reading and left four questions for the owner, kept here unanswered:
  whether Stadia’s “100MB cached at a time per device” counts the map engine’s ordinary cache or
  only tiles kept for offline use; whether its item 5 (“not retained for longer than the HTTP
  caching headers, or 7 days”) applies to the map cache keeping an expired tile until it is
  evicted; what cache headers Stadia Maps and Thunderforest send on a keyed tile (no one has
  looked); and which Stadia Maps plan the Play key runs on.

## 7. Find Photos of This Hike and the photo permissions policy

**What the feature does today:**

- It asks for `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED` and `ACCESS_MEDIA_LOCATION`
  (`PhotoDiscoveryScreen`).
- It queries `MediaStore` for photos taken in the hike’s time window and reads their EXIF location
  (`AndroidPhotoLibrarySource`).
- It matches them to the route by time and place on the phone (`LibraryPhotoMatcher`).
- It adds only the photos the hiker selects.
- With *Select photos* it searches only what the hiker shared, and offers “Select More Photos…”.
- If access is denied, the screen points to Settings. The picker stays available elsewhere on the
  hike (*Add Photos*).

**Policy:** Google allows `READ_MEDIA_IMAGES` only when system pickers cannot provide the app’s core
functionality, for “apps whose core functionality revolves around broad access to Photos and
Videos”. One-time or infrequent access should use the picker. The declaration has to explain why the
picker won’t do.

**Assessment: Play is unlikely to accept this.** OpenHikes’s core functionality is maps, recording
and trails. Finding a hike’s photos is a secondary feature, used once per hike, which is the kind of
infrequent use the policy sends to the picker. The declaration in section 5.12.3 makes the strongest
honest case: matching by time and place is something the picker cannot do. But a rejection is the
likely outcome. Internal testing may skip review, so the first internal build could go out with the
feature as it is, but closed testing and production will be reviewed.

**What a picker-only version would cost:**

- No automatic search: the hiker picks the hike’s photos themselves in the picker.
- The picker can highlight a day’s photos (`setHighlightSearchResultsParams`), but only on API
  36.1, or with SDK extension 19, and later. Dates and places are searchable only through a cloud media
  provider such as Google Photos, and there is no date-range filter.
- Photo location reaches the app only if the hiker allows it in the picker, and only on API 37.1,
  or with SDK extension 23, and later.
- Picked photos could still be placed on the route by their capture time (the picker removes only
  the location), but the app does not do that today.
- Removing the permission would drop all three photo permissions from the manifest, the photo
  declaration, and the *Photo Access Off* states.

**Recommendation:** move *Find Photos of This Hike* to the picker before the first closed test, and
place picked photos by capture time. The choice is the owner’s. This pull request does not change
the feature.

## 8. Wear OS

- **Packaging:** the watch app ships under the same package, `app.openhikes`, as the phone app
  (WO-G7). With `com.google.android.wearable.standalone` set to `false`, Play lists it as needing
  the phone app, even though the watch records a hike without the phone nearby. Its signing,
  version codes, form factor and track are [`docs/releasing.md`](releasing.md)’s.
- **Review:** Google asks for a closed-testing release of the watch before it reviews it.
- **Listing (WO-G2):**
  - list the watch’s main features (recording a hike by itself, showing and controlling the
    phone’s recording, following a trail) and mention the tile;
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
  Health apps form (section 5.10); and its link with the phone, including the hikes it hands over,
  in Data safety (section 5.7, judgment 5).

## 9. Store listing (proposal)

**This section is a proposal awaiting the owner’s decision.** It claims only what the Android app
does today. In particular:

- there is no satellite map;
- the app cannot publish a hike to community trails from the hiker’s account;
- there is no sync;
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
  only. Play shows other languages a machine translation. Before production, translate it into the
  sixteen languages the app and the privacy policy are translated into. Keep the screenshots in English.
  The limits hold in every language: the full description is kept near 3,000 characters so a
  German or Hungarian translation, often a quarter longer, still fits in 4,000, and each
  language’s name and short description need their own wording within 30 and 80.

**Full description** (3,023 of 4,000 characters, leaving room for languages that run longer
than English, such as German and Hungarian):

```text
OpenHikes is a private hiking app with free offline maps of any country. Record a hike, open a GPX file or draw a trail, then walk it with its elevation profile in hand. There is no account, and your hikes stay on your phone.

Offline maps
• Download the OpenHikes map of any country, or of a US state, Canadian province or Russian region, free over Wi-Fi. Every path and summit is there with no signal.
• Add Extra Detail for small places such as water taps, and Elevation Data for profiles offline.
• Auto-Save Tiles keeps the OpenHikes map around the hikes you open.

Record and follow
• Record with the screen off, with Auto-Pause and crash recovery, and see it in a notification, a Live Update on Android 16 and later, and your widgets.
• Follow any saved hike with your progress, the time left, and a reminder when you leave the trail or may finish after dark. Spoken junction warnings say which way to go.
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
• The OpenHikes map and OpenHikes Terrain, with shaded relief and contour lines, OpenFreeMap’s Liberty, openstreetmap.org’s map, and a hiking routes layer.

Wear OS
• Record a hike on your watch, with or without your phone; it goes to your phone when it’s in reach.
• See and control your phone’s recording from a tile, and follow a trail with a tap on your wrist before each junction.

And more
• Save hikes you record on your phone to Health Connect, behind a switch that starts off. OpenHikes only writes there.
• Back up your library to one file and restore it on a new phone.
• Widgets, a Quick Settings tile, and translations into sixteen languages.

OpenHikes Pro
An optional monthly subscription that unlocks five more map styles: OpenHikes Dark, OpenHikes Terrain Dark, Stadia Outdoors, Stamen Terrain and Thunderforest Outdoors. It renews every month until you cancel it in Google Play. Everything else is free.

Private by design
No account, no ads, no tracking. Your hikes are left out of Android’s cloud backup. The privacy policy says what each feature sends, and to whom: https://openhikes.app/privacy/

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
| 4 | Choose your map | Map Modes | `ui_test_grants_pro` to show Pro styles unlocked, or without it for the free set | `MapModesScreenScreenshotTestKt` |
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

## 11. Changes waiting in open pull requests

This record describes `main`. No sentence in it waits on an open pull request; a pull request that
changes what it states updates it.

## 12. Google pages read

All pages were read on **December 19, 2026**.

| Page | Used for |
|---|---|
| [Data safety section](https://support.google.com/googleplay/android-developer/answer/10787469) | Collection, sharing, exemptions, ephemeral, optional, data types, purposes |
| Google Play’s data safety pages of published apps (`play.google.com/store/apps/datasafety`) | The words the listing shows for each deletion answer (section 5.7) |
| [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311) | Prominent disclosure and consent; the privacy policy |
| [Precise location: minimum scope and the location button](https://support.google.com/googleplay/android-developer/answer/17033915) | The precise location declaration and its dates |
| [Background location](https://support.google.com/googleplay/android-developer/answer/9799150) | One feature, the disclosure template, the benefits, the video |
| [Foreground service types](https://support.google.com/googleplay/android-developer/answer/13392821) | The declaration fields and use cases |
| [Photo and video permissions](https://support.google.com/googleplay/android-developer/answer/14115180) and [the policy](https://support.google.com/googleplay/android-developer/answer/13986130) | Section 7 and the declaration |
| [Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker) | What a picker-only version could do |
| [Health apps declaration](https://support.google.com/googleplay/android-developer/answer/14738291), [health-related permissions](https://support.google.com/googleplay/android-developer/answer/13996367), [Health Connect uses](https://support.google.com/googleplay/android-developer/answer/12991134) | Section 5.10 |
| [Declare Health Connect access](https://developer.android.com/health-and-fitness/guides/health-connect/publish/declare-access) | Section 5.10 |
| [Subscriptions policy](https://support.google.com/googleplay/android-developer/answer/9900533), [creating subscriptions](https://support.google.com/googleplay/android-developer/answer/140504) | Section 6 |
| [Play Billing Library release notes](https://developer.android.com/google/play/billing/release-notes) | Its logging (Data safety judgment 4) |
| [In-App Review: data safety](https://developer.android.com/guide/playcore/in-app-review) | Data safety judgment 8 |
| [Content ratings](https://support.google.com/googleplay/android-developer/answer/9898843), [rating questionnaire](https://support.google.com/googleplay/android-developer/answer/188189), [ESRB ratings guide](https://www.esrb.org/ratings-guide/) | Section 5.4 |
| [Target audience and content](https://support.google.com/googleplay/android-developer/answer/9867159) | Section 5.5 |
| [Prepare your app for review](https://support.google.com/googleplay/android-developer/answer/9859455) | The App content forms and their order |
| [Advertising ID](https://support.google.com/googleplay/android-developer/answer/6048248) | Section 5.11 |
| [Testing tracks](https://support.google.com/googleplay/android-developer/answer/9845334), [testing for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465) | Section 2, and internal testing’s exemption from the Data safety section |
| [Trader status declaration](https://support.google.com/googleplay/android-developer/answer/17594752) | Section 2 |
| [Store listing](https://support.google.com/googleplay/android-developer/answer/9859152), [preview assets](https://support.google.com/googleplay/android-developer/answer/9866151) | Sections 9 and 10 |
| [Wear OS app quality](https://developer.android.com/docs/quality-guidelines/wear-app-quality), [packaging Wear OS apps](https://developer.android.com/training/wearables/packaging) | Section 8 |

The providers’ terms, read on the same day: whether the map providers are the developer’s service
providers (sections 4 and 5.7), and what their free services allow (sections 2.1 and 6):

| Page | What it says |
|---|---|
| [Stadia Maps Data Processing Addendum](https://stadiamaps.com/legal/data-processing-addendum/) (last updated March 18, 2026) | Part of Stadia Maps’ terms of service and accepted by using the service; Stadia Maps will “Process Customer Data only in accordance with Customer’s documented instructions”; API request and access logs are kept “approximately 7-14 days”. It is a controller only for its own “account administration, billing, fraud prevention, security monitoring, and legal compliance”. |
| [Thunderforest Data Processing Agreement](https://www.thunderforest.com/dpa/) (last updated August 18, 2026) | “This Agreement forms part of, and is incorporated into, our Terms of Service”; “In respect of Service Data we act as your processor for the purpose of delivering the Services in response to requests originating from your website or application”, and a controller of the same data only for preventing fraud and abuse, security, and aggregated usage statistics; “We retain request logs, including IP addresses, for 45 days, after which they are deleted.” |
| [OpenStreetMap tile usage policy](https://operations.osmfoundation.org/policies/tiles/) | “Do not use a library default User-Agent”; “Traffic that uses these defaults will be blocked because we cannot identify or contact the actual application” (section 4). |
| [Stadia Maps pricing](https://stadiamaps.com/pricing/) | The free plan: “Commercial use not allowed” (section 6). |
| [Open-Meteo terms](https://open-meteo.com/en/terms) and [pricing](https://open-meteo.com/en/pricing) | “You may only use the free API services for non-commercial purposes”, and “Websites or apps that have subscriptions or display advertisements” are listed as commercial use. The app calls only the free forecast endpoint (`HttpOpenMeteoWeatherDataSource`, `api.open-meteo.com/v1/forecast`). The facts and the owner’s options are in #368 (owner decision 9). |

Whether the other free sources’ terms allow OpenHikes’s use now that Pro is sold is also open in
#368.
