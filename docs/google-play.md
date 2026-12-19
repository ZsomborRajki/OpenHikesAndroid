# Google Play — Store Listing and Play Console Declarations

> This file records what the Play Console is told about OpenHikes for Android: each answer, ready to
> paste, and the reasons behind the answers that needed judgment. A change that alters what the app
> declares updates this file in the same pull request, as it does `docs/privacy-policy.md` (see
> *Documentation ownership* in [AGENTS.md](../AGENTS.md#documentation-ownership)). That covers a
> permission, a foreground service type, an exported component, a network host, or data sent
> anywhere. The store listing in [section 9](#9-store-listing-proposal) is a **proposal** until the
> owner approves it.

*Written for `main` as of December 19, 2026. Google’s pages were read on that date (section 12).*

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
  in the pull request.
- **Policy pages change.** Section 12 lists each Google page these answers rest on and the day it
  was read. Before each submission, check the forms again against the current pages.

## 2. Checklist before the first release

The steps are in the order they come up in the Play Console. **Owner** marks a step that only the
account owner can take. None of what those steps produce belongs in this repository: no account
IDs, keys, tester addresses, or personal contact details.

1. **Owner — developer account.** Create the account and complete Google’s identity verification.
   A personal account created after November 13, 2023 has an extra step before production: a closed
   test that at least 12 testers stay opted in to for 14 days in a row, then *Apply for production*.
2. **Owner — trader status (EEA and UK).** New accounts declare this when they are created, and
   existing accounts must declare it by February 1, 2027. Google lists “remuneration for your apps
   (for example, paid apps, in-app purchases …)” as a sign of a profit-seeking motive, so selling
   OpenHikes Pro points to **trader**. For a personal account that is a trader, Google shows a phone
   number and address on the listing from March 1, 2027. Declaring non-trader means Google tells EEA
   and UK buyers that consumer-protection rights do not apply. This is the owner’s decision. It
   weighs which kind of account to use.
3. **Owner — payments profile.** A merchant payments profile is needed before the subscription can
   be sold (section 6).
4. **Owner — create the app.** Package name `app.openhikes`, default language English (United
   States), type *App*, *Free* (Pro is sold inside it), and accept the declarations.
5. **Owner — first upload, by hand.** Enroll in Play App Signing. Keep the upload key out of the
   repository. Upload the first phone bundle by hand to **Internal testing**. Later uploads go
   through the release workflow of [#296](https://github.com/ZsomborRajki/OpenHikesAndroid/issues/296),
   which also gives the phone and watch bundles unique version codes. Both are `versionCode 1` on
   `main` today, and Play refuses two bundles with the same code.
6. **Owner — internal testers.** Create the tester list in the Console. Internal testing takes up
   to 100 testers and can start before the rest of the setup is done. Google says internal tests
   “might not be subject to standard Play policy or security reviews”. The Console can still refuse
   a release whose sensitive-permission forms (section 5.12) are incomplete.
7. **Monetize — the subscription** (section 6). It can be created once a bundle that holds the
   billing permission is uploaded.
8. **App content — the forms in section 5**, in the order the Console lists them. **Owner:** record
   the declaration videos (sections 5.12.2 and 5.12.4) and put them on YouTube, unlisted.
9. **Store presence — main store listing and store settings** (sections 9 and 10). **Owner:** the
   contact email, and the screenshots captured on devices.
10. **Wear OS form factor** (section 8). Under *Test and release → Advanced settings → Form factors*,
    add Wear OS. Upload the watch bundle to its own Wear OS track. Google asks for a closed-testing
    release first.
11. **Closed testing.** **Owner:** the tester list (12 or more for a new personal account, for 14
    days).
12. **Production.** Countries, then a staged rollout.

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
| Permission | `android.permission.ACTIVITY_RECOGNITION` | *Motion Sensors* for Auto-Pause: the step counter. Health apps declaration (section 5.10). |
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
| Permission | `app.openhikes.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX Core’s own signature permission. No form. |
| Foreground service | `app.openhikes.wear.follow.TrailFollowService` (`location`) | Following a trail sent from the phone. Foreground service declaration. |
| Foreground service | `app.openhikes.wear.record.WatchRecordingService` (`location`) | Recording a hike on the watch, started by the hiker’s tap on **Start hike**. Foreground service declaration. |
| Exported | `app.openhikes.wear.ui.MainActivity` | The watch app’s launcher. |
| Exported | `app.openhikes.core.wearable.DataLayerListenerService` | Messages from the phone app over the Wearable Data Layer, under `/openhikes/watch/v1`, including the phone’s answers about hikes the watch recorded. Only Google Play services can deliver to it. |
| Exported | `app.openhikes.wear.tile.PhoneRecordingTileService` | The tile. Only the system binds it (`BIND_TILE_PROVIDER`). |
| Exported | `androidx.profileinstaller.ProfileInstallReceiver` | Installs the Baseline Profile, reachable only through `adb` (`DUMP`). |

<!-- /inventory:watch -->

The watch app has no `INTERNET` permission. It reaches nothing but the phone.

## 4. Network hosts

These are every host OpenHikes’s own code sends requests to. Every request uses HTTPS: there is no
cleartext traffic and no network security configuration. The `User-Agent` is
`OpenHikes/<version> (Android; +https://github.com/ZsomborRajki/OpenHikesAndroid)`, with no device
details. The watch app sends nothing to the internet.

| Host | What OpenHikes asks it for | Run by | Location it reveals | Privacy policy |
|---|---|---|---|---|
| `tiles.openhikes.app` | OpenHikes map styles and tiles, offline country downloads and their catalog, and grid squares for elevation, routing, places, community trails and hiking routes. Also the town tiles that name a recording and the map under a walk picture. | The developer | Tile and square coordinates of the area shown or analyzed | §2, §5 |
| `openhikes.app` | `GET /api/hikes/<id>` when a shared link is opened | The developer | None (the link’s id) | §8 |
| `tiles.openfreemap.org` | The Liberty map style and its tiles | OpenFreeMap | Tile coordinates | §2 |
| `tile.openstreetmap.org` | The OpenStreetMap raster map, and Map Modes previews of a fixed valley | OpenStreetMap Foundation | Tile coordinates | §2 |
| `tiles.stadiamaps.com` | Stadia Outdoors and Stamen Terrain (OpenHikes Pro) | Stadia Maps | Tile coordinates | §2, §16 |
| `tile.thunderforest.com` | Thunderforest Outdoors (OpenHikes Pro) | Thunderforest | Tile coordinates | §2, §16 |
| `api.open-meteo.com` | Forecasts | Open-Meteo | Latitude and longitude to 4 decimal places | §3 |
| `api.weather.gov` | U.S. watches, warnings and advisories | U.S. National Weather Service | Latitude and longitude to 4 decimal places | §3 |
| `overpass-api.de` | Fallback trail and place searches | The public Overpass API | Bounding boxes to 6 decimal places | §5 |
| `commons.wikimedia.org`, `upload.wikimedia.org`, `thumb.wikimedia.org` | Photos near an area or along a hike’s line, and their files | Wikimedia Foundation | Centers to 6 decimal places, with a radius | §6, §10 |
| `www.wikidata.org`, `<lang>.wikipedia.org` | Descriptions of OpenStreetMap places that link to Wikidata | Wikimedia Foundation | None (Wikidata ids and article titles) | §6 |

Other data goes out through Android or Google services, not through OpenHikes’s own requests:

- **The device’s geocoder** (`android.location.Geocoder`) gets search text and coordinates. It is
  another app on the device, and it passes them to its own provider (§4).
- **Google Play** handles the Play Billing Library, with its own logging (§16), and the Play
  In-App Review library (§14).
- **The Wearable Data Layer** carries messages between the phone and a nearby watch only, through
  Google Play services (§12).
- **Health Connect** stays on the device (§9).

Links the hiker taps open in the browser. OpenHikes itself requests nothing from those sites
(OpenStreetMap, Waymarked Trails, Copernicus, ESA WorldCover, Open-Meteo, the National Weather
Service forecast page, GitHub, the Play subscription page, the map providers’ sites, Creative
Commons).

## 5. App content forms

These answers are in the order of *Policy and programs → App content*. Where an answer rests on a
judgment, the conservative answer is given first, followed by the reasoning and the policy sentence
it rests on.

### 5.1 Privacy policy

`https://openhikes.app/privacy/`. The app links to that page, in each app language, from Settings,
the Pro screen, and Health Connect’s permission screen (`LegalLinks`). The page must stay public,
active, not a PDF, and not geofenced.

### 5.2 App access

Answer: **some functionality is restricted**. There is no sign-in. The Console’s instructions field
should explain these restrictions:

> OpenHikes has no account or login. Everything works without one. OpenHikes Pro is a monthly subscription that unlocks five extra map styles in Map Modes (the button at the map’s top corner); Settings also offers it. [Owner: a way for reviewers to reach it, such as a promo code if the Console offers one for subscriptions. Put it only in the Console.] The Wear OS app needs a phone with OpenHikes installed, and shows the phone’s recording and trails sent from the phone. Background Trail Tracking acts only when the user physically arrives at a trail. The background location video shows it working.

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

Google’s definitions decide each answer:

- “Collect” means transmitting data off the device.
- Data processed only on the device is not declared.
- Sharing means transferring data to a third party. A transfer to another app on the same device
  also counts.
- A service provider acting “on behalf of the developer and based on the developer’s instructions”
  is exempt.
- So is a transfer “based on a specific user-initiated action” that the user reasonably expects.
- Data an SDK in the app sends counts as the app’s.

**Does the app collect or share any of the required user data types?** Yes.

| Data type | Collected | Shared | Processed ephemerally | Required or optional | Purposes | What and where | Privacy policy |
|---|---|---|---|---|---|---|---|
| Location → Approximate location | Yes | Yes | No | Optional | App functionality | Tile and grid-square coordinates of the area shown or analyzed, sent to `tiles.openhikes.app` (the developer) and to the map providers. | §2, §5 |
| Location → Precise location | Yes | Yes | No | Optional | App functionality | Forecast coordinates (Open-Meteo, National Weather Service); Commons and Overpass search areas, including along a hike’s line; coordinates sent to the device’s geocoder; a hike’s route written to Health Connect (on-device sharing); a simplified route sent to the hiker’s watch. | §3, §4, §5, §6, §9, §10, §12 |
| Financial info → Purchase history | Yes | No | No | Optional | App functionality | OpenHikes reads which subscriptions the Google Account holds and acknowledges a new purchase to Google Play. | §16 |
| Health and fitness → Fitness info | Yes | Yes | No | Optional | App functionality | Collected: a recording’s time and distance, sent to the hiker’s paired watch. Shared: hiking sessions, their distance and elevation gain, written to Health Connect. | §9, §12 |
| App activity → In-app search history | No | Yes | No | Optional | App functionality | Typed search text passed to the device’s geocoder, another app, which sends it to its provider. | §4 |
| App activity → Other user-generated content | Yes | No | No | Optional | App functionality | A hike’s title, sent to the hiker’s watch with *Send to Watch*. A rating or review the hiker writes in Google Play’s review card. | §12, §14 |
| App info and performance → Diagnostics | Yes | Yes | No | Required | Analytics | The Play Billing Library’s own logs of its requests and connection problems, sent to Google. | §1, §16 |

**Security practices**

- *Is all of the user data collected by your app encrypted in transit?* **Yes.** Everything goes
  over HTTPS, the watch link uses Google Play services’ encrypted Data Layer, and billing goes
  through Google Play.
- *Do you provide a way for users to request that their data is deleted?* **No** (owner to
  confirm). The developer holds nothing linked to a person: no account, no identifiers, and no hike
  ever reaches the developer. What the hiker keeps lives on their device and is deleted there.
  Before answering, the owner confirms how long `tiles.openhikes.app` and `openhikes.app` keep
  request logs. If those logs are kept and could be deleted on request, answer Yes and add a
  sentence on how to ask to the privacy policy’s contact section.
- *Account creation:* **My app does not allow users to create an account.**
- *Independent security review:* No.

**Judgments behind the table**

1. **Location is shared, not only collected.** The forecast, Overpass, Wikimedia, map and geocoder
   providers answer requests the developer chose to make, but they process the data under their own
   terms, not on the developer’s instructions. So the service-provider exemption is not clearly met.
   The answer is also *not* ephemeral: Google defines ephemeral as data “only stored in memory and
   retained for no longer than necessary”, and the developer cannot vouch for those providers’ logs
   or for its own server’s logs (see the deletion question).
2. **Location is optional.** Location permission is asked for only when the hiker taps My Location,
   starts recording or following, or turns on Background Trail Tracking. Commons photos for hikes can be turned off in Settings, and
   Data Saver or no signal stops every request. Google calls data optional when users can choose
   whether it is collected.
3. **Purchase history is collected.** Google exempts payment data only if “your app never accesses
   this information” and the payment service collects it directly. OpenHikes queries purchases and
   acknowledges them, so the exemption does not hold. It is not shared, because it goes only back
   to Google Play, which sold the subscription.
4. **The Play Billing Library’s logging is declared.** Google’s release notes say Play Billing
   Library 6 and later “includes additional logging, which provides insight into API usage (such as
   success and failure) and service connection issues”, used “to improve the performance of the
   Play Billing Library”. That is Google’s purpose, not the developer’s instructions, so the logs
   count as shared, for Analytics. They are required, because the library runs whenever OpenHikes
   comes to the screen on a device with Google Play. Google publishes no Data safety guidance for
   the Billing library, so whether it also sends device identifiers is unknown. If Google publishes
   guidance, follow it.
5. **The watch link counts as collection.** Phone-to-watch messages leave the phone, though they
   go only to the hiker’s own nearby watch and never to the developer or a server. Google defines
   collection as transmitting data off the device, so the conservative answer counts it. The
   alternative, not declaring it because it goes between two installs of the same app on the
   hiker’s own devices, rests on no sentence in Google’s pages.
6. **Health Connect is sharing.** Google says a transfer to another app on the device must be
   disclosed as sharing. The user-initiated exemption is arguable: the hiker turns the switch on
   once, and every later recorded hike is written. So the answer is Yes, for Fitness info and for
   the route under Precise location.
7. **The geocoder gets search text.** Typed text goes to the device’s geocoder, another app, and
   then to its provider. The hiker expects a search to look things up, but the declared answer is
   Yes.
8. **The review card is declared.** Google’s Play Core data safety note says the In-App Review
   library collects the rating and review the user enters, and Google publishes the review. Under
   Other user-generated content, that costs nothing more on the label.

**Not declared, and why**

- **Step counts** (*Motion Sensors*) never leave the phone (§15). Data processed only on the device
  is out of scope, and “ephemeral” applies only to collected data, so they are not declared as
  ephemeral either.
- **Photos.** *Find Photos of This Hike* matches photos on the phone, and nothing is uploaded (§7).
  Photos the hiker shares, exports or backs up go only where the hiker sends them, by a
  user-initiated action (§8, §11).
- **Files and docs.** GPX files, archives and library backups also go out only by a user-initiated
  action (§8, §11).
- **Personal info, contacts, messages, calendar, audio, web browsing, device or other ids, crash
  logs.** Nothing of these is sent. OpenHikes has no crash reporting.
- **IP address.** It reaches each host as part of any request, and OpenHikes does not use it to
  find a location.
- **Spoken junction cues** go to the device’s text-to-speech engine. They are generic directions
  such as “Keep left at the fork in 50 m” and carry no user data.
- **Widgets, launcher shortcuts and notifications** stay on the device (§13).
- **The shared-link id** names a hike someone else shared, not data of the person opening it.

**Agreement with the privacy policy.** Each row above matches the privacy policy section it names.
Writing this record found no sentence of the policy that contradicts these answers, so the policy
is unchanged. The deletion answer may add a sentence (above).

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
  - recording hikes, with time, distance and elevation;
  - following trails;
  - Auto-Pause, which can use the phone’s step counter;
  - saving recorded hikes to Health Connect.
- **Health-related permissions:**
  - `ACTIVITY_RECOGNITION`. The prominent disclosure before Android’s prompt is the *Motion
    Sensors* dialog (`motion_sensors_disclosure_title` and `_body` in `:core:ui`): “Use Motion
    Sensors for Auto-Pause?” It explains that step counts stay on the phone and are never saved
    or sent, and it offers **Continue** or **Not Now**. It appears only after the hiker taps
    **Motion Sensors** on a recording or in Settings (§15).
  - The location permissions, declared in section 5.12.
- **Health Connect: write only.** Use: fitness, wellness and coaching. Nothing is read, sold, or
  used for ads. Health Connect’s permission screen links to the same privacy policy as the store
  listing. Justification for each permission:

  | Permission | Justification |
  |---|---|
  | Exercise (write) | When the user turns on *Save Hikes to Health Connect*, each hike they record in OpenHikes is saved as a hiking session with its start, end and pauses. |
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

- **Live tracking.** Recording a hike: a GPS track accurate to a few meters, which gives its
  distance, elevation and pauses.
- **Navigation.** Following a saved trail, on the phone or on a Wear OS watch: progress along it,
  the warning when the hiker is about 150 m off it, and the spoken cue or wrist tap before each
  junction. Also My Location, which follows the hiker and turns the map to their heading.
- **Area-specific actions (geofencing).** Background Trail Tracking: noticing the hiker is within
  about 150 m of the trail they last opened.
- **Search nearby and location tagging.** Places Nearby and *Add Place* while recording (within
  150 m of the hiker), and photos taken in the app placed where the hiker took them.

**Why approximate location is not enough:** Android’s approximate location is accurate only to a
few square kilometers. A hike’s track, its distance, a 150 m off-trail warning and a cue before a
fork all need meters.

**Why the location button is not enough:** the location button gives location for one session in
the app. A recording or a followed trail runs for hours with the screen off, in a `location`
foreground service the hiker started. Background Trail Tracking works while OpenHikes is closed.
OpenHikes asks for location only when the hiker taps My Location, starts recording or following, or
turns on Background Trail Tracking, never at launch.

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
| Following a trail (phone and watch) | Background Location Updates: Navigation | The user starts following a saved trail, on the phone or on a Wear OS watch. The service shows progress, warns when the user leaves the trail or may finish after dark, and gives a cue before each junction. | The user would lose their progress and the off-trail and junction guidance mid-hike. |
| Background Trail Tracking’s arrival check (phone) | Geofencing | After the user turned on Background Trail Tracking and arrived at their trail, GPS runs for at most 15 minutes, under a “Near the trail” notification with Not Now, to see whether they set off along it. | Following would not start, and the user would have to start it themselves. |

**Approval risk:** Google allows a location foreground service as the continuation of a
user-initiated action. The arrival check starts from a background location delivery the user turned
on in Settings, not from a tap at that moment. The description therefore says that the user turned
it on, and that a notification with Not Now shows for the whole time it runs.

**Video (Owner):** start a recording and lock the screen, then show the notification. Start
following a trail. Reuse the background location video for the arrival check.

## 6. OpenHikes Pro on Google Play

- **Product:** a subscription with product ID `app.openhikes.pro.maps.monthly`
  (`ProSubscription.PRODUCT_ID`). It is permanent: Play never lets a product ID be changed or
  reused.
- **Base plan:** `monthly`, auto-renewing, every month (`P1M`), with prices for each country.
- **Offers:** optional. The paywall sells only the base plan, or a free trial on it that then
  continues at the base plan’s price (`ProOfferSelection`). Play allows free trials of 3 days to 3
  years. Any other offer, such as a discounted introductory price, is ignored by the app and never
  sold, so do not create one without changing the app.
- **Policy:** Google’s subscriptions policy wants the price, the billing period, automatic renewal
  and how to cancel to be visible without extra steps. The paywall shows “%1$s a month”, “Renews
  automatically every month until you cancel. Cancel anytime in Google Play …”, the trial’s terms
  when there is one, and links to *Manage in Google Play*, *Restore Purchases*, the terms and the
  privacy policy. The store listing’s full description (section 9) names the subscription and says
  it renews monthly.
- **The map keys** for Stadia Maps and Thunderforest ship in the Play bundle only, from CI secrets,
  by the owner’s decision on #95, and `verifyReleasePlayBundleKeys` checks them. No Console form
  asks about them.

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

- **Packaging:** the watch app ships under the same package, `app.openhikes`, and the same signing
  key as the phone app (WO-G7). With `com.google.android.wearable.standalone` set to `false`, Play
  lists it as needing the phone app. The phone and watch bundles need distinct version codes
  ([#296](https://github.com/ZsomborRajki/OpenHikesAndroid/issues/296)).
- **Opting in:** add the Wear OS form factor under *Test and release → Advanced settings → Form
  factors*, then release the watch bundle on its Wear OS track. Google asks for a closed-testing
  release before review.
- **Listing (WO-G2):**
  - list the watch’s main features and mention the tile;
  - do not say “Android Wear”;
  - Google’s packaging page still lists not mentioning “Wear OS” as a common rejection, so the
    description names it.
- **Screenshots (WO-G5):** at least one, square (1:1), at least 384 × 384, with no device frame
  (section 10).
- **Quality checks before review:**
  - an ongoing activity while following (WO-V4): present;
  - a tile preview (WO-V10): `androidx.wear.tiles.PREVIEW` is declared;
  - black backgrounds (WO-V13), round-screen layout and 48 dp targets (WO-V1/V2/V16): check them
    on a device before submitting.
  - The watch app has no paid features, so WO-G8 does not apply.
- **What is declared:** the watch’s location permissions and its `location` foreground service are
  in sections 5.12.1 and 5.12.4, and its link with the phone in Data safety (section 5.7, judgment 5).

## 9. Store listing (proposal)

**This section is a proposal awaiting the owner’s decision.** It claims only what the Android app
does today. In particular:

- there is no satellite map;
- the app cannot publish a hike to community trails from the hiker’s account;
- there is no sync;
- the watch does not record by itself (see section 11 for #350).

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

**Full description** (3,909 of 4,000 characters):

```text
OpenHikes is a private hiking app with free offline maps of any country. Record a hike, open a GPX file or draw a trail, then walk it with its elevation profile in hand. There is no account, and your hikes stay on your phone.

Offline maps of any country
• Download the OpenHikes map of a whole country, or of a state, province or region of the United States, Canada and Russia, free and with no account. It comes down over Wi-Fi and is drawn from your phone, so every path and summit is there with no signal.
• Add Extra Detail for buildings and small places such as water taps, and Elevation Data for elevation profiles with no signal.

Record your hikes
• Record with the screen off, with Auto-Pause, crash recovery, and the phone’s barometer for the climb where it has one.
• See it in an ongoing notification, a Live Update on Android 16 and later, and on your widgets.
• The track is matched to OpenStreetMap’s paths and saved when you stop.

Follow a trail
• Follow any saved hike with your progress along it, the time left, and a reminder when you leave the trail or may finish after dark.
• Spoken junction warnings say which way to go before each fork.
• Background Trail Tracking, off until you turn it on in Settings: OpenHikes collects location data to notice when you reach the trail you last opened and to start following it once you set off, even when the app is closed or not in use. The locations it checks stay on your phone: they’re never saved with a hike and never sent anywhere.

Plan and edit
• Draw a trail stop by stop: each leg follows the paths OpenStreetMap has mapped.
• Trim the ends off a recording, pull a stretch onto another path, or reverse a route.
• Import GPX files from Files, a download or any share sheet, and share any hike back as GPX, or as an archive with its photos.

Know the trail
• An interactive elevation profile, surface and difficulty from OpenStreetMap, totals and a history of every hike and walk.
• Summits, water, shelters and viewpoints along the way, your own places and photos pinned to where on the trail they were taken, and openly licensed photos from Wikimedia Commons.
• Community trails: OpenStreetMap’s waymarked routes near you, with photos, and no account needed.
• The weather where you are, now, for the next twelve hours and for the week, with official warnings in the United States.

Maps
• The OpenHikes map, drawn on your phone from OpenStreetMap’s data, and OpenHikes Terrain, with shaded relief and contour lines.
• OpenFreeMap’s Liberty map and openstreetmap.org’s own map.
• OpenStreetMap’s marked hiking routes as a layer you can switch off.

Wear OS
• On a Wear OS watch paired with your phone, see the hike your phone is recording in the watch app, a tile and an ongoing activity, and pause, resume or stop it from your wrist.
• Send a trail to the watch and follow it there, with a tap on your wrist before each junction.

And more
• Save the hikes you record to Health Connect, behind a switch that starts off. OpenHikes only writes there and never reads.
• Back up your whole library to one file you keep, and restore it on a new phone.
• Trail and Trail Stats widgets, a Quick Settings tile, and shortcuts from the app icon.
• In English and sixteen more languages, from German and French to Ukrainian and Greek.

OpenHikes Pro
OpenHikes Pro, an optional monthly subscription, unlocks five more map styles: OpenHikes Dark, OpenHikes Terrain Dark, Stadia Outdoors, Stamen Terrain and Thunderforest Outdoors. It renews automatically every month until you cancel it in Google Play. Everything else in OpenHikes is free.

Private by design
No account, no ads and no tracking. Your hikes live on your phone and are left out of Android’s cloud backup. The privacy policy says exactly what each feature sends, and to whom: https://openhikes.app/privacy/

OpenHikes is open source: https://github.com/ZsomborRajki/OpenHikesAndroid
```

## 10. Screenshot plan

The screenshot goldens are renders of single components. Use them as references for what each
frame should look like, but capture the store screenshots from the running app. The launch extras
that seed fixtures are read only by debug builds (`LaunchConfigReader` in `app/src/debug`), whose
screens match the release build’s. Before capturing:

- turn on Android’s demo mode for a clean status bar;
- show the map credits as the app does;
- add no captions, frames or stock photos, like the iOS set.

**Phone:** eight portrait frames at 1080 × 2400 or larger, on the managed Pixel phone or a real
phone. The order follows the iOS App Store set, without what Android does not have.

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

**Tablet:** frames 1, 3, 5 and 6 again, in the docked side-panel layout on the managed Pixel Tablet.
That makes at least four, with every side between 1080 and 7680 px.

**Wear OS:** four square frames on a large round Wear OS emulator (454 × 454), with no device mask:

| # | Frame | Reference golden |
|---|---|---|
| 1 | Following a trail on the watch | `TrailScreensScreenshotTestKt` (`WatchHomeFollowingPreview`) |
| 2 | The cue before a junction | `TrailScreensScreenshotTestKt` (`TrailFollowJunctionCuePreview`) |
| 3 | The phone’s recording, on the watch | `PhoneRecordingScreenScreenshotTestKt` |
| 4 | The tile | `PhoneRecordingTileScreenshotTestKt` |

## 11. Changes waiting in open pull requests

This record describes `main`. Two open pull requests will change parts of it when they merge:

- **#350, recording on the watch with its own location.** This record does not declare it. When
  #350 merges:
  - its phone-side `app.openhikes.core.wearable.DataLayerListenerService` needs a row in section
    3.1, and `GooglePlayRecordTest` will fail until it has one;
  - the watch’s foreground-service entry in section 5.12.4 gains a *recording on the watch* task;
  - Data safety judgment 5 gains the recorded hike that the watch hands to the phone;
  - the store listing’s Wear OS lines can then say that the watch records on its own.
- **#351, step counts as distance evidence.** It changes the Motion Sensors disclosure that section
  5.10 quotes:
  - the title becomes “Use Motion Sensors While Recording?”;
  - the purposes add “to tell which of two paths you took where GPS dropped out”;
  - step counts are kept “only until the recording ends” instead of about half a minute.

  The Data safety answers do not change, because step counts still never leave the phone. The
  pull request that merges second updates the quote in section 5.10.

## 12. Google pages read

All pages were read on **December 19, 2026**.

| Page | Used for |
|---|---|
| [Data safety section](https://support.google.com/googleplay/android-developer/answer/10787469) | Collection, sharing, exemptions, ephemeral, optional, data types, purposes |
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
| [Testing tracks](https://support.google.com/googleplay/android-developer/answer/9845334), [testing for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465) | Section 2 |
| [Trader status declaration](https://support.google.com/googleplay/android-developer/answer/17594752) | Section 2 |
| [Store listing](https://support.google.com/googleplay/android-developer/answer/9859152), [preview assets](https://support.google.com/googleplay/android-developer/answer/9866151) | Sections 9 and 10 |
| [Wear OS app quality](https://developer.android.com/docs/quality-guidelines/wear-app-quality), [packaging Wear OS apps](https://developer.android.com/training/wearables/packaging) | Section 8 |
