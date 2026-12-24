# Contributing to OpenHikes for Android

Thanks for helping improve OpenHikes for Android. This guide is the short path
to a first contribution; authoritative engineering rules, contracts, and
verification commands live in [AGENTS.md](AGENTS.md).

## Beta feedback and bug reports

- **Support without GitHub.** In OpenHikes, go to **Settings → About → Support**
  to find help in your app’s language and the support email address. You can
  also open the [Support page](https://openhikes.app/support/) directly.
- **Private Google Play feedback.** If the Play Store shows **Private feedback
  to developer** on your tester listing for OpenHikes, tap **Write feedback**
  there. To find the listing, open the Play Store and go to **Profile → Manage
  apps & devices → Beta → OpenHikes**. Add a star rating and a note, then tap
  **Post**. If private feedback is unavailable, use OpenHikes Support.
  [Google Play Help](https://support.google.com/googleplay/answer/7003180?hl=en)
- **Public bug reports.** Search [open and closed issues](https://github.com/ZsomborRajki/OpenHikesAndroid/issues?q=is%3Aissue)
  first, then use the [bug report form](https://github.com/ZsomborRajki/OpenHikesAndroid/issues/new?template=bug-report.yml)
  if you don’t find a match. Filing requires a GitHub account. Issues, comments,
  and attachments are public. Tracks, screenshots, and photos can reveal a
  home, a routine, or other identifying details. Use an invented route or
  describe the steps with private details removed. Leave out personal GPX
  files, photos, screenshots that identify you, backups, exact locations, device
  identifiers, and raw logs.

For any report, include your Android or Wear OS version and whether you used a
phone, tablet, foldable, or watch. The phone app’s version and build are under
**Settings → About → Version**. For a watch issue, include the watch app’s
version and build if you know them, and the phone app’s version and build if it
was involved. Include connectivity and permission settings when they affect the
steps. Describe what you expected and what actually happened.

### Example using synthetic data

This fictional report can be followed using the invented GPX below.

- **Title** · Canceling Import Tracks adds a hike
- **Version and build** · 0.1.0 (123)
- **OS and form factor** · Android 16, phone
- **Conditions** · Airplane mode on, location permission off
- **Steps** · Save the sample locally as `test.gpx`. In My Hikes, tap **Import
  GPX** and pick `test.gpx`. When **Import Tracks** opens, tap **Cancel**.
- **Expected** · My Hikes stays as it was before the import.
- **Actual** · A new hike named Test A appears after tapping Cancel.

```xml
<gpx version="1.1" creator="OpenHikes report example" xmlns="http://www.topografix.com/GPX/1/1">
  <trk><name>Test A</name><trkseg>
    <trkpt lat="0.1" lon="0.1"/><trkpt lat="0.1" lon="0.101"/>
  </trkseg></trk>
  <trk><name>Test B</name><trkseg>
    <trkpt lat="0.102" lon="0.1"/><trkpt lat="0.102" lon="0.101"/>
  </trkseg></trk>
</gpx>
```

## Before you start

Read the docs that own the area you’re touching:

- [README.md](README.md) — prerequisites and the first debug build and install
  steps.
- [AGENTS.md](AGENTS.md) — enforceable house rules, module dependency
  boundaries, accessibility and UDF contracts, verification commands, and
  settled decisions.
- [docs/architecture.md](docs/architecture.md) — module layout, storage/backup
  policy, map/location details, and Material 3 Expressive patterns.
- [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md) — 3-tier test
  pyramid, fakes-over-mocks conventions, and static analysis standards.

## Proposing changes

For larger features or architectural changes, check [open issues](https://github.com/ZsomborRajki/OpenHikesAndroid/issues)
and *Settled decisions* in [AGENTS.md](AGENTS.md) first. Then open an issue to
align on scope before writing code.

## Your first pull request

1. **Branch off `main` and verify a clean build.** Follow
   [Build and install](README.md#build-and-install) to confirm the debug build
   succeeds locally. Never commit `local.properties` or any credential.
2. **Stay inside the module boundaries and contracts.** Follow
   [House rules](AGENTS.md#house-rules) and
   [Module dependency rules](AGENTS.md#module-dependency-rules): keep
   `:feature:*` modules independent, use deterministic fakes in `:core:testing`
   and `:core:testing-android` instead of mocks, and preserve accessibility
   semantics and touch-target contracts.
3. **Add or update tests.** Match the test tier to your change as described in
   [Multi-tier testing pyramid](docs/testing-and-roadmap.md#multi-tier-testing-pyramid)
   (fast JVM unit tests, Robolectric/Compose scenario and screenshot tests, or
   Gradle Managed Device tests when changing platform-runtime behavior).
4. **Run the checks before opening a PR.** Run the full local and CI
   verification gate in
   [Build, lint, and test commands](AGENTS.md#build-lint-and-test-commands),
   which mirrors [`.github/workflows/ci.yml`](.github/workflows/ci.yml)
   (Ktlint formatting, type-resolved Detekt, Android/Compose lint, JVM and
   Android/Robolectric unit tests, Compose screenshot tests, and debug
   builds). If you intentionally change rendered UI, refresh screenshot goldens
   with the update command in
   [AGENTS.md](AGENTS.md#build-lint-and-test-commands); if you touch MapLibre
   rendering, foreground services, notifications, or window resizes, also run
   the Gradle Managed Device suite listed there.
5. **Open a pull request against `main`.**
   - Keep the PR focused on one fix or vertical slice.
   - Title it with a plain sentence that says what it changes, as merged pull
     requests do (for example, “Tell a hiker in sight why a Trail Maker save
     stopped”).
   - Link any related issue (such as `Fixes #<number>`), summarize what changed
     and why, and report the checks you ran.

## License

By contributing to this repository, you agree that your contributions are
licensed under the [MIT License](LICENSE).
