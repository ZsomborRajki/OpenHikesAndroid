# Privacy Policy — OpenHikes for Android

*Last updated: December 2026*

OpenHikes for Android is designed to keep your hiking data private and on your device:

## 1. No Accounts, No Analytics, No Tracking

- OpenHikes does not require an account or sign-in.
- OpenHikes does not include advertising SDKs, behavioral analytics, or crash telemetry servers controlled by the developer.
- Saved hikes, recordings, places, photos, cached forecasts, and preferences (such as units, overlay toggles, and map settings) stay stored locally in app-private storage.
- Automatic Android cloud backup (`android:allowBackup="false"`) and automatic device-to-device data extraction (`data_extraction_rules.xml`) are disabled for app data, so Android never copies your library to Google’s backup or to a new phone by itself. The only way your whole library leaves the phone is a backup file you make yourself (section 11).
- Location permission is requested only when you tap **My Location** or start recording or following a hike, never at launch.

## 2. Online Map Tiles, Styles & Pre-Built Map Data

When you use online map features and your device is online without Android Data Saver restricting metered access, the app fetches map styles, vector/raster tiles, and pre-built grid data directly from public providers:

- **OpenHikes Tile Server (`tiles.openhikes.app`)** — serves the default OpenHikes vector basemap, hiking extras, the OpenStreetMap hiking routes drawn when Hiking Routes are on (fetched by map square for the area on screen and kept on the device), optional offline country downloads, and pre-built grid squares used by route elevation profiles and terrain shading (Copernicus DEM), Trail Maker / Edit Route path snapping and surface/difficulty analysis (routing-graph squares), OpenStreetMap hiking place lookup, and curated Community trail browsing.
- **OpenFreeMap (`tiles.openfreemap.org`)** — serves the optional `Liberty` vector basemap style when selected in Map Modes.
- **OpenStreetMap (`tile.openstreetmap.org`)** — serves the optional standard OpenStreetMap raster map when selected in Map Modes, and fixed-sample preview tiles when opening Map Modes online.

Local debug builds configured with optional developer API keys may additionally contact **Stadia Maps (`tiles.stadiamaps.com`)** or **Thunderforest (`tile.thunderforest.com`)** when their styles are selected or previewed in Map Modes; distributed release builds do not embed these keys.

These requests naturally include your IP address and the approximate geographic viewport or grid cell (tile coordinates `z/x/y` or square/cell coordinates) being displayed or analyzed, plus standard HTTP headers including the OpenHikes app `User-Agent`. Automatic Map Modes preview cards always sample a fixed Alpine valley rather than sending your device’s GPS location to third-party providers. OpenHikes does not attach user identifiers, account tokens, or advertising IDs to map requests. Requests are blocked when offline or when Android Data Saver restricts metered connections.

## 3. Weather Forecasts

- **Destination:** **Open-Meteo** (`api.open-meteo.com/v1/forecast`).
- **Inputs sent:** Requested `latitude` and `longitude` rounded to four decimal places, forecast field parameters (current conditions, 12-hour hourly, and 7-day daily forecasts), your IP address, and standard HTTP headers including the OpenHikes `User-Agent`. No place name, hike title, account token, or device identifier is sent.
- **When requests happen:**
  - **Your location:** If location permission has been granted, OpenHikes fetches a forecast for your cached or current location at launch when no other forecast subject is focused, and refreshes as you move (at least 500 m from the previous forecast anchor, throttled to at most once per minute) or every 15 minutes. During an **active hike recording**, the forecast is pinned to your live recording position and updates as you move rather than switching to browsed trails or places.
  - **A selected saved trail:** When you select or open a saved hike (and are not actively recording), OpenHikes requests weather for the trail’s midpoint — or follows your position while you are within 25 km of the trail.
  - **A searched place, dropped pin, or previewed community trail:** Selecting a place in Search Maps, long-pressing the map to drop a pin, previewing a community trail (using its route midpoint), or opening a place’s weather sheet requests a forecast for that location.
  - **Manual refresh:** Tapping **Try Again** in a weather sheet requests a fresh forecast for its subject.
- **Official weather warnings:** With every forecast request for a place in the United States or its territories (the 50 states, Puerto Rico, the U.S. Virgin Islands, Guam, the Northern Mariana Islands, and American Samoa, with their coastal waters and the U.S. part of the Great Lakes), OpenHikes also asks the **U.S. National Weather Service** (`api.weather.gov/alerts/active`) which watches, warnings, and advisories stand there. It sends the same `latitude` and `longitude` rounded to four decimal places, your IP address, and standard HTTP headers including the OpenHikes `User-Agent`; nothing else. OpenHikes decides this on the device from outlines drawn around those places; along the land borders with Canada, Mexico, and the British Virgin Islands the outlines reach up to about 10 km past the border, so a place just across it (such as Windsor, Ontario, or Tijuana) is sent too, and the Weather Service answers that it does not cover it. For any other place no warning request is made, and the weather sheet says OpenHikes has no warning source there. National Weather Service data is public domain and needs no account or key. Tapping a warning opens the National Weather Service forecast page for the same coordinates in your browser.
- **Controls & storage:** Weather and warning requests are skipped when offline or when Android Data Saver restricts metered connections. The latest forecast and the warnings it came with are cached locally in app-private no-backup storage (and mirrored into local no-backup widget snapshots when the home-screen widget is active).

## 4. Search & Geocoding

OpenHikes uses Android’s platform **`Geocoder`** service (`android.location.Geocoder`) to turn typed text into places and coordinates into place names. Android routes these lookups — along with your device’s locale — to the geocoding provider configured on your device under your device and provider privacy terms. If your device has no `Geocoder` service, none of the lookups below happen. Finding mapped OpenStreetMap hiking places (summits, water, shelters, and so on) is a separate lookup that never uses `Geocoder` and never sends typed text; section 5 describes it.

- **Forward place search:**
  - **Home map search (Search Maps):** Typing a query (after a short pause, for suggestions) or submitting a search sends your trimmed **search text** and, when available, the current **map viewport bounds** (`south`, `west`, `north`, `east`) to bias results to the visible area; the bounds are left out when the visible area crosses the 180° meridian. If the viewport-biased lookup returns no matches, OpenHikes runs a second global lookup with only the search text. *(Matching your own saved hikes runs entirely on-device; matching Community trail titles runs locally against downloaded offline countries, local cache, or pre-built trail cells from `tiles.openhikes.app` without sending your search text to `tiles.openhikes.app` or Overpass.)*
  - **Trail Maker (New Trail):** Searching for a start, destination, or stop sends your typed **search text** (without viewport bounds) to the device’s `Geocoder`.
- **Reverse geocoding (coordinates to place name or address):**
  - **Trail Maker:** Automatically sends stop **coordinates** to label unnamed stops added on the map or via **My Location**, and sends a stop or dropped pin’s **coordinates** to look up an address when you inspect its detail card.
  - **Weather detail sheet:** Opening a forecast sheet for a saved trail or a searched, pinned, or community place sends that forecast’s **coordinates** to resolve a town or locality name for the header (not called for the plain **My Location** forecast when no trail or place is focused, though a trail forecast may follow your position within 25 km).
  - **Community trails & community photos:** Browsing Community trails sends the **center coordinate of the searched map area** to build the “Near …” area heading, and opening a Wikimedia Commons area photo detail sheet sends that **photo’s coordinates** to display a nearby place name.

Every `Geocoder` lookup above — home map search, Trail Maker search and stop names, weather place names, and Community area and photo names — is skipped when your device is offline or when Android Data Saver restricts metered connections, so nothing is sent. Except in home map search, OpenHikes checks again just before asking, so a lookup still waiting when the connection drops or Data Saver takes over is not sent either. While lookups are skipped, home search shows no suggestions and reports that you appear to be offline, Trail Maker keeps a stop’s plain label and a pin’s coordinates, weather sheets keep the trail’s or place’s own title, and Community headings go without a place name. On an unmetered connection, Data Saver does not stop these lookups.

## 5. Trail & Place Discovery (Overpass API Fallback)

OpenHikes answers trail and place discovery from data already on the device or pre-built on **`tiles.openhikes.app`** before asking a public service. When those cannot answer an area, OpenHikes can fall back to the public **OpenStreetMap Overpass API (`overpass-api.de/api/interpreter`)**:

- **Community trail discovery:** Browsing Community trails, tapping **Search This Area**, tapping **Trails nearby** on a searched or pinned place, or opening a curated trail preview whose route geometry is not cached locally checks installed offline country archives, then cached and `tiles.openhikes.app` trail cells, first. If cells are missing or incomplete and the search reach is within 40 km, OpenHikes sends an Overpass `POST` query containing the **searched area’s bounding box(es)** (coordinates formatted to six decimal places) to find `route=hiking` relations, and may send **OpenStreetMap relation IDs** to load full route geometry.
- **Hiking place discovery (Places Around Trail, Places Nearby, and Add Place while recording):** Mapped OpenStreetMap features (summits, water, shelters, viewpoints, campsites, parking) come from pre-built 1°×1° place squares covering the **search bounding box(es)** — derived from the visible map area, the saved trail’s corridor, your active recording area in **Places Nearby**, or a 150 m radius around your recording position in **Add Place**. OpenHikes looks for each square in this order:
  1. **An installed offline country download.** Squares a download holds are read on the device and nothing is sent. A download holds place squares only once it has its area’s places file. When the area catalog from `tiles.openhikes.app` lists a places file for the version of an area you already have, OpenHikes fetches that file the next time it reads the catalog, like any download only over Wi-Fi or another unmetered connection; if the catalog lists one only for a newer version of the area, it comes with that update. Until the file is installed, and for any square this version of the app can’t read, OpenHikes goes on to the next step.
  2. **The local cache** of squares fetched in the last 30 days.
  3. **`tiles.openhikes.app`**, asked for each square still missing by its **square grid coordinates**. This request is skipped when offline, when Android Data Saver restricts metered connections, or while the server has asked OpenHikes to wait.

  When every square is answered, nothing more is sent. When a square cannot be fetched, or `tiles.openhikes.app` currently publishes no place squares, OpenHikes sends one Overpass `POST` query containing the **search bounding box(es)** (formatted to six decimal places) and the **enabled place categories**. That query covers the whole search, including any part a download already answered, and it too is skipped when offline, when Android Data Saver restricts metered connections, or while Overpass has asked OpenHikes to wait. When nothing can be reached, OpenHikes shows the matching places it already has on the device from downloads, cached squares, and earlier Overpass answers.

Both `tiles.openhikes.app` square/cell fetches and Overpass queries include your IP address and the OpenHikes `User-Agent`, attach no user or device identifiers, are blocked when offline or when Android Data Saver restricts metered connections, and are cached locally in app-private no-backup storage. OpenHikes reuses a cached answer for up to 30 days and ignores older entries; the files themselves stay on disk until the cache trims its oldest files past a fixed count, the app’s storage is cleared, or the app is uninstalled, so an unused entry can remain longer than 30 days.

## 6. Community Photos & Place Descriptions (Wikimedia)

When you use Community browsing or inspect OpenStreetMap places that link to Wikidata, OpenHikes contacts Wikimedia public APIs and image hosts. All requests below include your IP address and the OpenHikes `User-Agent`, attach no user or device identifiers, and are blocked when offline or when Android Data Saver restricts metered connections.

- **Community photo discovery — Wikimedia Commons (`commons.wikimedia.org/w/api.php`, `upload.wikimedia.org`, `thumb.wikimedia.org`):**
  - **Displayed map area:** Browsing Community trails or searching an area queries `commons.wikimedia.org` (`list=geosearch`) with the **center coordinate of the displayed map area** (formatted to six decimal places) and a **search radius** (up to 10 km), requests file and license metadata (`prop=imageinfo`) by Commons **page ID**, and downloads 960 px JPEG thumbnails for selected photos from Wikimedia’s HTTPS image hosts (`upload.wikimedia.org` or `thumb.wikimedia.org`). Reopening an area photo whose staged copy was cleared re-downloads its thumbnail.
  - **Curated trail preview:** Opening a curated trail preview divides the route into up to 16 corridor circles (up to 10 km radius each), queries `commons.wikimedia.org` with each circle’s **center coordinate** (six decimal places) and **radius**, fetches metadata by **page ID**, and downloads thumbnails along the route.
  - **Storage:** Commons photo metadata is cached locally in app-private no-backup storage. OpenHikes reuses cached metadata for up to 30 days and ignores older entries; the files stay on disk until the cache trims its oldest files past a fixed count, so an unused entry can remain longer than 30 days. Staged preview thumbnails are deleted when you close a preview (and staged area thumbnails are replaced on the next search or swept from app cache), unless you explicitly import the community trail into My Hikes, in which case copies stay inside OpenHikes’s app-private photo store.
- **Place descriptions & photos — Wikidata, Wikipedia & Wikimedia Commons (`www.wikidata.org/w/api.php`, `<lang>.wikipedia.org/api/rest_v1/page/summary/...`, `commons.wikimedia.org/w/api.php`, `upload.wikimedia.org`, `thumb.wikimedia.org`):**
  - **When requests happen:** Triggered on demand only when you open or select an OpenStreetMap place carrying a `wikidata` tag (in a saved place’s detail sheet, **Places Around Trail**, or **Places Nearby**).
  - **Inputs sent:** The public **Wikidata item ID** (such as `Q…`) and your **device’s preferred language code** (plus English fallback) are sent to `www.wikidata.org`. If a matching Wikipedia article exists, its **article title** is requested from `<lang>.wikipedia.org`; if the entity links a primary image (`P18`), its **Commons file title** and thumbnail are requested from Wikimedia Commons. No GPS coordinates or typed search terms are sent in these lookups.
  - **Storage:** Returned summaries and thumbnails stay strictly in memory for the current app session and are never written to disk.

## 7. Device Photo Library & “Also Save to Photos”

- **App-private by default:** Photos you take or attach to a hike are stored in OpenHikes’s app-private no-backup storage, excluded from Android cloud backup and device-to-device transfer.
- **Optional “Also Save to Photos” (Settings → Photos → Also Save to Photos):**
  - This setting is **off by default**.
  - When you turn it on, whenever you take a **new camera photo inside OpenHikes** (for a hike or a place on a hike), OpenHikes keeps the primary copy in app-private storage and also exports a JPEG copy (`OpenHikes-<timestamp>.jpg`) to your device’s shared photo library via Android `MediaStore` in **`Pictures/OpenHikes`**.
  - Before writing the copy to `Pictures/OpenHikes`, OpenHikes stamps the capture timestamp (with timezone offset) and — when available — the photo’s resolved **GPS coordinates** (from your recording track or the tagged place) into the file’s EXIF metadata.
  - Photos you pick from your existing gallery, photos matched through **Photos of This Hike**, and Wikimedia Commons photos imported with a community trail are **never** written to `Pictures/OpenHikes`.
  - Once copied to `Pictures/OpenHikes`, that file lives in Android’s shared media library rather than app-private storage: it is visible to your gallery and other apps with photo access, may be backed up by your device’s cloud photo backup (such as Google Photos) according to your device settings, and is not removed if you later delete the photo inside OpenHikes.
- **Reading from your device photo library:** Adding photos via Android’s system Photo Picker gives OpenHikes access only to the specific images you select. Opening **Photos of This Hike** requests photo-library permission (and optional media-location access to read EXIF GPS) to scan `MediaStore` locally for photos taken during that hike’s time window and match them on-device; nothing is uploaded and nothing is attached until you tap **Add**.

## 8. External Links, Sharing & Exporting a Hike

Links in Settings, map attributions, weather alerts, and trail or place details (such as OpenStreetMap, Wikipedia, Wikimedia Commons, Open-Meteo, Copernicus DEM, or route websites) open in your device’s browser only when you tap them. Sharing a hike, route, place, or photo uses Android’s share sheet and sends only the item you choose to the app you select.

A single hike can be exported in two forms, each either through **Share** or with **Save to Files**, which writes it to a place you pick in Android’s file picker:

- **GPX file:** the hike’s title, description, author, keywords, and date; its current route with each point’s elevation and time, keeping the breaks where a recording was paused; its places with their names and notes; and the location, time, and credit of each photo that has a location. It holds no photos, no earlier versions of an edited route, and no record of the times you followed the hike.
- **Archive with photos (`.zip`):** the same GPX file, the original files of the hike’s photos that are on this phone, and a `Credits.txt` and `Credits.json` listing the authors and licenses of openly licensed photos. Photo originals are copied as OpenHikes stores them, so a photo you picked from your gallery keeps whatever location and time its file carries. A photo whose original isn’t on the phone is left out. An archive too large to be opened again as a complete hike is not written.

For **Share**, OpenHikes writes the file to a folder in its app cache that only the app you choose is given read access to, and deletes it the next time you share a hike or open the app once it is about an hour old; Android may clear it sooner. Once another app or the place you saved to has a copy, that copy is under its control, not OpenHikes’s.

## 9. Health Connect (Optional)

*Save Hikes to Health Connect* in Settings is off until you turn it on. OpenHikes asks Health Connect for permission only when you turn it on, and it asks to **write** data only: it never reads your health or fitness data.

While it is on, each hike you record on this device is saved to Health Connect as one hiking exercise session containing:

- when the hike started and ended, and the stretches it was paused;
- its route: the timestamped GPS points of the line, with their altitude;
- its distance;
- its elevation gain, when the hike has one;
- that it was actively recorded on a phone, and an identifier derived from the hike’s own identifier, so OpenHikes can replace or delete the session later without reading it.

The hike’s title, notes, places, and photos are not written. Hikes you import, draw, or save from the community are never written. If you edit the route of a hike saved there, OpenHikes replaces its session with the edited one (an edit made while the switch is off is written once you turn it back on). If you delete the hike, OpenHikes deletes its session from Health Connect, even if the switch is off by then. Turning the switch off writes nothing more and leaves sessions already saved in Health Connect, where you can review or delete them and revoke OpenHikes’s access at any time.

Health Connect stores this data on your device under its own privacy controls. OpenHikes sends nothing to the developer or any server to do this. To know which hikes it still owes Health Connect, OpenHikes keeps a small record on this device, excluded from backups and device transfers.

## 10. Wikimedia Commons Photos for Your Hikes

**Add Photos from Wikimedia Commons** (Settings → Photos) is on by default. The first time you open a saved hike that has no photos — an imported GPX file, a drawn trail, or a recording — OpenHikes asks **Wikimedia Commons (`commons.wikimedia.org/w/api.php`)** for openly licensed photos taken along that hike’s line, and copies up to 12 of them into the hike with their author and license.

- **What is sent:** Because the hike is yours, its line is where you walked or plan to walk. To search along it, OpenHikes divides the line into up to 16 stretches and sends the **center coordinate** (six decimal places) and **search radius** (up to 10 km) of each stretch to `commons.wikimedia.org` (`list=geosearch`). It then requests file and license details by Commons **page ID** (`prop=imageinfo`) and downloads the chosen 960 px thumbnails from Wikimedia’s image hosts (`upload.wikimedia.org` or `thumb.wikimedia.org`). The hike’s title, its full track, timestamps, and any identifier for you or your device are never sent. Like any web request, these include your IP address and the OpenHikes `User-Agent`.
- **When:** Only while the hike’s screen is open, once per hike. If Commons can’t be reached, the hike is asked about again the next time you open it; once Commons has answered (with photos or with none), that hike is never asked about again, and photos you delete are not added back. Requests are blocked when offline or when Android Data Saver restricts metered connections, and stop when you leave the hike or turn the setting off.
- **Storage:** Copies stay in OpenHikes’s app-private photo store and are never written to your device photo library. They are left out of walk share images, and a hike’s photo archive lists their credits. Commons file details are cached in app-private no-backup storage for up to 30 days.
- **Downloading a saved copy again:** If a Wikimedia Commons photo saved with a hike is missing from this device, tapping **Try Again** on it in the photo viewer sends that photo’s **Commons file name** to `commons.wikimedia.org` (`prop=imageinfo`, and the file’s revision history when the file has changed since it was saved) and downloads its 960 px thumbnail from Wikimedia’s image hosts. This happens only when you tap, whether or not the setting above is on, and like any web request it includes your IP address and the OpenHikes `User-Agent`. Nothing is sent for your own photos or for GPX place markers, and nothing is sent when offline or when Android Data Saver restricts metered connections. The photo keeps the author and license it was saved with.

## 11. Backing Up Your Library

**Back Up Library** (Settings) writes your whole library to one `.zip` file, named like `OpenHikes Library 2026-12-14.zip`, in a place you pick in Android’s file picker: a folder on the phone, a USB drive, or a cloud storage app you have installed. **Restore Library** reads such a file back. No account or server is involved, and nothing is sent to the developer.

- **What a backup holds:** every finished hike, each with its title, description, and route style; its current route, the route as it was before you edited it, and the raw recorded track, with each point’s location, elevation, time, and pause breaks; its places with their notes; the times you followed it; its photos’ details (time, location, credits, and which place they belong to), Wikimedia Commons photos it is still waiting to fetch, and the original photo files. Photo originals are copied as OpenHikes stores them, including any location and time a picked photo’s file carries. Its surface and difficulty figures and how you edited its route are kept too.
- **What it never holds:** a hike still being recorded or drawn, crash-recovery recording files, offline maps, cached map, place, or photo data, your settings, the progress of a hike you are following, or links to photos in your device photo library.
- **Photos left out:** an original larger than 64 MiB, or one that is missing or can’t be read on the phone, is left out of the file, while the photo’s details are still saved. When that happens, Settings says how many photos were left out and why, so you can keep separate copies before you replace your phone.
- **Who controls the file:** the backup is not encrypted, and it is yours. It goes only where you save it, and whoever can open that place (your cloud storage provider, for example) can read it. OpenHikes does not keep access to it after writing it, and never deletes a finished backup. Uninstalling OpenHikes deletes the library inside the app but leaves your backup files, and any GPX or archive files you saved, where you put them. If a backup can’t be written to the end, OpenHikes tries to delete the partial file.
- **Restoring:** OpenHikes copies the backup into its app cache, checks it against fixed limits on size and contents and against free space before adding anything, and deletes that copy when the restore ends. Hikes are added by their identifier, so a hike already in your library stays exactly as it is and restoring the same backup twice adds nothing.

Automatic cloud backup and device-to-device transfer stay off whatever you do here (section 1): a library backup only exists when you make one.

## 12. Wear OS Watch

If OpenHikes is installed on a Wear OS watch paired with your phone, the watch can show and control a recording running on the phone. The phone and watch talk through the Wearable Data Layer of Google Play services, using messages sent only to a watch or phone that is directly connected and nearby. OpenHikes does not use the Data Layer’s synced data items, which can travel through Google’s servers, and does not answer a message from a device that isn’t nearby. Without Google Play services or a paired watch running OpenHikes, nothing is sent.

- **What the phone sends:** whether a recording is running, paused, or auto-paused; the time and distance recorded so far and your distance unit; the name of the trail you are on, when OpenHikes recognizes one; the phone’s clock time of the reading; and a random token naming the recording, created when it starts. No GPS position, track, hike title, place, photo, or weather is sent.
- **When:** at once when a recording starts, pauses, resumes, or stops; and regularly while it runs, more often while OpenHikes is on the watch screen. The watch asks for the current reading when its app or tile comes on screen.
- **What the watch sends:** that request, and a press of **Pause**, **Resume**, or **Stop** with a random command identifier and the recording’s token. The phone answers each press with whether it acted and the current reading. When stopping needs a choice from you, such as whether to keep a short hike, the watch does not decide: it asks you to finish on the phone.
- **What stays on the phone:** the recording itself, its track, and everything in your library. The watch cannot start a recording, has no location access, records nothing, and keeps the latest reading only in memory. Its app, tile, and ongoing notification show only these figures and the trail name.
- **When the connection drops:** the recording carries on, unchanged, on the phone. Readings for a watch out of reach are dropped, not queued. The watch forgets its reading as soon as the phone goes out of reach, or when it hasn’t heard from the phone for about 11 minutes, and a press the phone doesn’t answer within a few seconds is dropped and never sent again.

Separately from this link, Android and your watch’s settings decide whether OpenHikes’s phone notifications (section 13), which can name a hike or trail, also appear on the watch.

## 13. Hike Titles Outside the App

Hike titles appear in a few places outside OpenHikes’s own screens. All of them stay on your device; none is sent to the developer or to Google by OpenHikes.

- **Launcher shortcuts:** OpenHikes publishes shortcuts to the two saved hikes you opened most recently, labeled with their titles, wherever your launcher shows app shortcuts (such as when you touch and hold the app icon). You can pin one to your home screen. OpenHikes publishes them only to Android on your phone and does not use Google’s shortcut integration, which would share them with Google. A hike being recorded never gets one. When you rename a hike, its shortcut and any pinned copy take the new title. When you delete a hike, its shortcut is removed; an app can’t remove a pinned copy, so OpenHikes disables it: it no longer opens the hike, and tapping it may show “This hike was deleted”. Depending on your launcher, a disabled pinned shortcut can stay on your home screen, often grayed out, with the hike’s last title, until you remove it.
- **Trail widget:** the home-screen widget shows the title, a simplified line, and figures of the hike you last opened, or of the hike you chose for that widget, and your progress along it while you follow it. During a recording it shows the recording’s figures and line without a title. To draw it, OpenHikes keeps this data in app-private no-backup storage, together with the latest temperature reading, which is not shown after 3 hours. The widget follows a rename. When you delete a hike, its widget data is deleted, and a widget set to that hike shows “Trail unavailable”. The recording’s widget data is deleted when the recording ends.
- **Notifications and Live Updates:** while you record, the ongoing notification (shown as a Live Update on Android 16 and later, when allowed) shows the recording’s working title, such as “Morning Hike”, with the date, and its figures. While you follow a saved hike, it shows that hike’s title and your progress. Hike reminders such as **Still on the trail?**, **Off the trail**, and **Finishing after dark** name the trail you are following. OpenHikes marks these notifications as safe to show in full on the lock screen; your device’s lock-screen settings decide whether they do. The recording notification goes away when the recording ends, and the following notification and its reminders when you stop following, including by deleting that hike. Other reminders go away when they no longer apply, or when you open or dismiss them. Severe weather alerts name the nearby town or, when none is known, the trail or place the forecast is for, and stay until you open or dismiss them.

## 14. Contact

Questions or privacy reports can be submitted via the [OpenHikesAndroid GitHub repository](https://github.com/ZsomborRajki/OpenHikesAndroid/issues).
