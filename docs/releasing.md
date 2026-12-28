# Releasing to Google Play

How OpenHikes for Android reaches testers: the one-time setup in Play Console,
Google Cloud and GitHub, and how to cut a release. Decided on issue #296:
Google Play App Signing with an upload key kept in GitHub secrets, a `v*` tag
starts [`.github/workflows/release.yml`](../.github/workflows/release.yml), the
version name comes from the tag and the version code from the workflow's run
number, and both the phone's and the watch's bundles go to internal testing.

None of this is needed to change the app's code. Why the numbers and the
signing work the way they do is in the KDoc of build-logic's `ReleaseVersions`
and `UploadSigning`.

## What the release workflow does

On a `v*` tag:

1. the `version` job, with no secret in reach, fails unless the tag's commit is
   on `main` (an annotated or a plain tag, on `main`'s tip or an older commit
   of it), and works out the version numbers (`./gradlew releaseVersions`),
   failing on a malformed tag. Its summary shows what an approval would ship:
   the tag, the commit (linked, where its checks show), its subject and date,
   how many commits behind `main`'s tip it is, and the version numbers;
2. the `release` job, in the `google-play` environment, waits for the
   environment's approval, checks it is building the commit the `version` job
   showed, and checks the environment holds every secret and variable below;
3. it builds `:app:bundleRelease`, then `:wear:bundleRelease`, each on its own
   in its own step with the upload key, without a daemon or the build cache;
4. checks both bundles for what Play would refuse
   (`.github/scripts/release/check_bundles.py`): bundletool's validation, the
   package, version name and codes, a target SDK at or above Play's floor (36
   for phones, 35 for Wear OS, since August 31, 2026), not debuggable or
   test-only, the watch's Wear OS declarations, the R8 mapping inside each
   bundle, network trust (no network security config, no cleartext traffic,
   and nothing of the release journey's test anchor, which only
   `benchmarkRelease` trusts), picker-only media access (no media or storage permissions),
   16 KB page-size alignment for any bundle carrying
   native libraries (`PAGE_ALIGNMENT_16K` in `BundleConfig`, 64-bit ELF
   `PT_LOAD` alignment of at least `2**14` pointing to the exact ABI and library
   on regression, and `zipalign -c -P 16 -v 4` on locally generated installable
   APK splits in a private temp directory, whose entries must carry every
   64-bit library the bundle has; the phone's must carry `arm64-v8a`
   libraries, and native-free watch bundles are explicitly skipped), and one upload key, the one in
   `UPLOAD_CERTIFICATE_SHA256`, signing both. Its summary lists the
   permissions that need a [Play Console declaration](google-play.md);
5. keeps both R8 mappings and the version numbers as a workflow artifact for 90
   days. It keeps no bundle: this repository is public, so its artifacts are.
   Play keeps every bundle it is given (Test and release, App bundle
   explorer);
6. signs in to Google Cloud as the Play service account through Workload
   Identity Federation, with no stored key, for a 15-minute access token, and
   in one edit uploads both bundles with their mappings, releases the phone's
   to internal testing (API track `internal`) and the watch's to the Wear OS internal
   testing track (`wear:internal`), and commits. It refuses to release a version
   code at or below what a track already holds, so a re-run of an older
   release cannot roll testers back. Reads and uploads are retried on Play's
   429 and 5xx answers and on a dropped connection; the commit never is.

The upload step ends in one of three states, named at the start of its error
and in the run's summary:

- **not committed:** anything failed before the commit, or Play refused the
  commit outright (a 4xx answer). The edit is deleted, testers got nothing, and
  re-running is safe once the cause is fixed.
- **committed:** Play accepted the commit. If its answer was lost (a dropped
  connection, a timeout, a 5xx, a page that is not JSON), the uploader reads
  the tracks afterwards and reports committed only when they hold this run's
  version codes; the step then passes with a warning. If they hold neither,
  the commit did not land and it says re-running is safe.
- **unknown:** the commit's answer was lost and the tracks could not be read
  either. The release may be live. Before re-running or pushing a new tag, look
  in Play Console, Test and release, Testing, Internal testing (and the same
  page with the Wear OS form factor chosen) for the two version codes the
  error names: if they are there, the release is out; if not, re-running is
  safe.

Run by hand or on a pull request that touches the release path (the workflow,
its scripts, `build-logic/`, the root and the two apps' Gradle files, Gradle's
properties, catalog and wrapper, `app/proguard-rules.pro`, and the main
manifests outside `releasetest/` and `baselineprofile/`), the `dry-run` job does steps 1, 3 and 4
with a throwaway upload key made in the job, keeps its
bundles and mappings for a week as `dry-run-<run>-not-for-play`, and tests the
upload script against a fake Play (`test_upload_to_play.py`). It skips the
check that the tag is on `main`, needs no secret, uploads nothing, and takes
8 to 15 minutes, most of it the phone's minified bundle. It restores the Gradle
cache `ci.yml` saves on `main` and never writes one. That a
release built with no upload key comes out unsigned is checked by `ci.yml`, on
the release apps it already builds. **Never upload a dry run's bundle**: Play
would take its throwaway key as the app's upload key.

### What an approval trusts

GitHub grants `id-token: write` to a whole job, not a step. So any step of the
`release` job can ask GitHub for the OIDC token that Google's Workload Identity
provider accepts, and exchange it for an access token of the Play service
account: the checkout and setup actions, both Gradle builds (every plugin, KSP
processor and dependency they run), bundletool, the bundle checks, the
artifact upload, the sign-in, and the uploader. Such a token can do what the
service account may (release to OpenHikes's testing tracks, never production),
asked for while the job runs and good for up to an hour, the longest access
token the account gives without an organization policy. The sign-in comes after every build, so the 15-minute token
it mints reaches only the upload step, and `build-bundle.sh` hides the token
request variables from Gradle, which stops a tool from using them unasked. That
is no boundary: a process in a build step can read them from its parent.

This is accepted because those build steps already hold the upload key and
make the bundles that are uploaded: a build that wanted to put
something else in front of testers can already put it in the bundle, and the
upload key is the larger secret. Building in one job and uploading from
another, without `id-token`, would need the signed bundles handed across; on a
public repository artifacts are public, and these are the unreleased app
signed with the upload key, so the hand-off would have to be encrypted with a
key derived from a secret, more moving parts on a path that cannot be tried without Play. So an
approval trusts the commit the `version` job shows, and everything its build
resolves, with both the upload key and the Play testing tracks.

## Version numbers

- **Tag:** `v<major>.<minor>.<patch>`, optionally with a lower-case suffix
  after a hyphen: `v1.2.3`, `v1.2.3-beta.1`, `v1.2.3-2`. No leading zeros, at
  most 40 characters, on a commit of `main`. The version name is the tag
  without its `v`. Any other `v*` tag fails the run before it builds; delete
  it and push one of that shape.
- **Codes:** the phone's version code is the workflow's run number, and the
  watch's is 1,000,000,000 above it (run 57: phone 57, watch 1000000057).
  Play wants every artifact under `app.openhikes` to have its own code, across
  form factors. Dry runs and pull-request runs use up run numbers too, so codes
  skip; they only have to rise. The code follows the order tags are pushed, not
  their names: `v1.2.3` pushed after `v1.2.4` gets the higher code and reaches
  testers as the newer build, so read the `version` job's summary before
  approving.
- **Re-running** a run keeps its run number and so its codes. It succeeds only
  if the failed attempt never committed its edit. If one did, the re-run's
  first bundle upload is refused with Play's "version code that has already
  been used", and nothing changes: that message is the sign the release is
  already out. To release again, push a new tag (a suffix such as `v1.2.3-2`
  keeps the version).
- **Every other build** (local, pull request, the tests) is version
  `0.0.0-dev`, phone code 1, watch code 1000000001, unsigned.
- **Renaming `release.yml`** restarts its run numbers at 1, below codes Play
  already holds. Don't, or first give `ReleaseVersions` an offset.

## One-time setup

OpenHikes already has an upload key, both internal tracks and a working
release workflow. For an update, start with [Before each release](#before-each-release).

The owner does this once, in this order. Nothing here can be done from the
repository, and the first upload is by hand: Play's API cannot create an app,
and "You can only use this API to make changes to an existing app (that has at
least one APK uploaded)"
([Edits](https://developers.google.com/android-publisher/edits)).

### 1. Make the upload key

On your own machine, outside the repository (`*.p12`, `*.jks` and `*.keystore`
are gitignored as a safeguard, never as storage):

```sh
keytool -genkeypair -v -keystore openhikes-upload.p12 -storetype PKCS12 \
  -alias upload -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=OpenHikes"
keytool -list -v -keystore openhikes-upload.p12 -alias upload | grep 'SHA256:'
```

Keep the file and its password in your password manager. The fingerprint is
`UPLOAD_CERTIFICATE_SHA256` below. If the key is ever lost or leaks, Play
Console can reset the upload key (Test and release, App integrity, App
signing); the app's signing key, which Play holds, never changes.

### 2. Create the app and its first release in Play Console

1. **Create app**, package name `app.openhikes` (fixed by the first upload),
   free. New apps use Play App Signing: keep **Use a Google-generated key**.
   The key the first bundle is signed with becomes the upload key.
2. For a new app only, build the first phone bundle with the upload key as run 1:

   ```sh
   export OPENHIKES_UPLOAD_STORE_FILE=<path to>/openhikes-upload.p12 OPENHIKES_UPLOAD_KEY_ALIAS=upload
   read -rs OPENHIKES_UPLOAD_STORE_PASSWORD && export OPENHIKES_UPLOAD_STORE_PASSWORD
   ./gradlew :app:bundleRelease -Popenhikes.release.tag=v0.1.0 -Popenhikes.release.runNumber=1
   ```

   Run 1 is this hand-made release's; the workflow's own run 1 was the dry run
   on the pull request that added it, so its releases start above.
3. **Test and release, Testing, Internal testing:** create a release with
   `app/build/outputs/bundle/release/app-release.aab`, add the testers' list,
   and roll it out.
4. **Test and release, Advanced settings, Form factors:** add **Wear OS**, use
   a dedicated release track for it
   ([form factor tracks](https://support.google.com/googleplay/android-developer/answer/13295490)),
   and select the internal testers for **Wear OS only**. The first tagged
   release can supply the first watch bundle. Compare the watch draft with
   the workflow summary before rolling it out in Play Console.
5. Finish the app's setup before the first tag: every task under the
   Dashboard's **Set up your app** (App content's declarations, including
   [the permissions in the workflow summary](google-play.md); the
   main store listing; the store settings), until Play Console stops showing
   the app as a draft. Until then, Play takes only draft releases through the
   API and refuses the workflow's `completed` ones with "Only releases with
   status draft may be created on draft app". Google's API reference does not
   document that refusal; tools that use the API report it (for example
   [Codemagic](https://docs.codemagic.io/troubleshooting/common-google-play-errors/)
   and [FlutterFlow](https://docs.flutterflow.io/google-play-draft-release-error),
   read 2026-12-19). If you want releases before the setup is done, set
   `PLAY_RELEASE_STATUS` to `draft` (below) and roll each out by hand.

### 3. Let the workflow reach Play

The provider trusts only a push of a release tag by this repository's release
workflow in the protected environment. See [Workload Identity Federation with deployment
pipelines](https://docs.cloud.google.com/iam/docs/workload-identity-federation-with-deployment-pipelines)
("You must have an attribute mapping for all attribute condition fields", and
the numeric `repository_id` and `repository_owner_id`, which "can't be reused",
over names), [Workload Identity
Federation](https://docs.cloud.google.com/iam/docs/workload-identity-federation)
(principal identifiers use the project number),
[google-github-actions/auth](https://github.com/google-github-actions/auth)
(the provider and `roles/iam.workloadIdentityUser` binding for impersonating a
service account with `token_format: access_token`), and GitHub's [OpenID
Connect reference](https://docs.github.com/en/actions/reference/security/oidc)
(a job in an environment has the subject `…:environment:<name>`; a repository
created after July 15, 2026, as this one was, has the immutable subject
`repo:<owner>@<owner id>/<repository>@<repository id>`, not
`repo:<owner>/<repository>`, before it). Replace each `<…>` with your own
value; in Google Cloud (any project you own; `gcloud` signed in as you):

```sh
PROJECT_ID=<your project id>
REPO=<owner>/<repository>   # gh repo view --json nameWithOwner --jq .nameWithOwner
REPO_ID=<repository id>     # gh api "repos/$REPO" --jq .id
OWNER_ID=<owner id>         # gh api "repos/$REPO" --jq .owner.id
# The subject GitHub gives a job of this repository in the google-play environment. Check it prints
# repo:<owner>@<owner id>/<repository>@<repository id>:environment:google-play, with the ids above.
SUBJECT="$(gh api "repos/$REPO/actions/oidc/customization/sub" --jq .sub_claim_prefix):environment:google-play"
echo "$SUBJECT"
SA=play-release@$PROJECT_ID.iam.gserviceaccount.com
gcloud services enable androidpublisher.googleapis.com iamcredentials.googleapis.com \
  sts.googleapis.com --project "$PROJECT_ID"
gcloud iam service-accounts create play-release --project "$PROJECT_ID" \
  --display-name "OpenHikes Android release"
gcloud iam workload-identity-pools create github --project "$PROJECT_ID" \
  --location global --display-name "GitHub Actions"
gcloud iam workload-identity-pools providers create-oidc openhikes-android \
  --project "$PROJECT_ID" --location global --workload-identity-pool github \
  --display-name "OpenHikes Android releases" \
  --issuer-uri "https://token.actions.githubusercontent.com" \
  --attribute-mapping "google.subject=assertion.sub,attribute.repository_id=assertion.repository_id,attribute.repository_owner_id=assertion.repository_owner_id,attribute.environment=assertion.environment,attribute.ref=assertion.ref" \
  --attribute-condition "assertion.repository_id == '$REPO_ID' && assertion.repository_owner_id == '$OWNER_ID' && assertion.environment == 'google-play' && assertion.event_name == 'push' && assertion.ref.startsWith('refs/tags/v') && assertion.workflow_ref == '$REPO/.github/workflows/release.yml@' + assertion.ref"
POOL=$(gcloud iam workload-identity-pools describe github --project "$PROJECT_ID" \
  --location global --format 'value(name)')   # projects/<number>/locations/global/workloadIdentityPools/github
gcloud iam service-accounts add-iam-policy-binding "$SA" --project "$PROJECT_ID" \
  --role roles/iam.workloadIdentityUser \
  --member "principal://iam.googleapis.com/$POOL/subject/$SUBJECT"
gcloud iam workload-identity-pools providers describe openhikes-android \
  --project "$PROJECT_ID" --location global --workload-identity-pool github \
  --format 'value(name)'   # this is PLAY_WORKLOAD_IDENTITY_PROVIDER
```

The provider accepts a GitHub token only from this repository and its owner,
by their numeric ids, for a job in the `google-play` environment run for a
`v*` tag. The binding lets exactly one subject act as the service account, a
job of this repository in that environment, and the account has no key to
leak and no role in the Google Cloud project. A subject that does not match
what GitHub sends fails the first tag's sign-in step with a permission denied on
the service account, and nothing is uploaded: compare the binding with
`$SUBJECT`. Then in Play Console, **Users
and permissions, Invite new users:** the service account's email, with app
permissions for OpenHikes only: **View app information (read-only)** and
**Release apps to testing tracks**.

### 4. Make the `google-play` environment and protect the release tags

Two repository settings make a release need you, not just a push. Neither
exists until you add it; the workflow does not set them.

1. **The `google-play` environment, with you as its required reviewer and
   `v*` tags as the only refs that may deploy to it.** Create it before the
   first tag (a run creates a missing one without protection):

   ```sh
   gh api -X PUT "repos/$REPO/environments/google-play" --input - <<EOF
   {"reviewers":[{"type":"User","id":$(gh api user --jq .id)}],
    "deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}
   EOF
   gh api -X POST "repos/$REPO/environments/google-play/deployment-branch-policies" -f name='v*' -f type=tag
   ```

2. **A tag ruleset for `v*`**, so only you can create, move or delete a
   release tag. See GitHub's [rulesets API](https://docs.github.com/en/rest/repos/rules).

   ```sh
   gh api -X POST "repos/$REPO/rulesets" --input - <<EOF
   {"name":"Release tags","target":"tag","enforcement":"active",
    "conditions":{"ref_name":{"include":["refs/tags/v*"],"exclude":[]}},
    "rules":[{"type":"creation"},{"type":"deletion"},
             {"type":"update","parameters":{"update_allows_fetch_and_merge":false}}],
    "bypass_actors":[{"actor_type":"User","actor_id":$(gh api user --jq .id),"bypass_mode":"always"}]}
   EOF
   ```

   Everyone and everything else with write access (a collaborator, an app, a
   workflow's token) is stopped.
   Tools that push with your own credentials are you to GitHub, so for them the
   gates are the `version` job's check that the tag is on `main`, and your
   approval after reading its summary. For a stricter gate, leave
   `bypass_actors` empty and switch the ruleset to `disabled` for the minute
   you push a release tag.

Then the environment's secrets (each `gh secret set` without `--body` asks for
the value) and variables. Only what must stay private is a secret: GitHub masks
a secret's value wherever it appears in a log, so a plain word stored as one
(an alias such as `upload`) would turn every "upload" in the release's log into
`***`.

| Name | Kind | What |
|---|---|---|
| `UPLOAD_KEYSTORE_BASE64` | secret | `base64 < openhikes-upload.p12 \| tr -d '\n' \| gh secret set UPLOAD_KEYSTORE_BASE64 --env google-play` |
| `UPLOAD_KEYSTORE_PASSWORD` | secret | The keystore's password. |
| `UPLOAD_KEY_PASSWORD` | secret, optional | Only for a JKS keystore whose key has a password of its own; a PKCS12 keystore has one. |
| `UPLOAD_KEY_ALIAS` | variable | `upload`, the alias from step 1. |
| `UPLOAD_CERTIFICATE_SHA256` | variable | The fingerprint from step 1, `AB:CD:…`, as Play Console shows it under App signing, Upload key certificate. |
| `PLAY_WORKLOAD_IDENTITY_PROVIDER` | variable | The provider name printed in step 3, `projects/<number>/locations/global/workloadIdentityPools/github/providers/openhikes-android`. |
| `PLAY_SERVICE_ACCOUNT` | variable | `play-release@<project>.iam.gserviceaccount.com` |
| `PLAY_RELEASE_STATUS` | variable, optional | Unset means `completed`: testers get each release. `draft` only while Play treats the app as a draft (step 2.5). |
| `PLAY_CHANGES_NOT_SENT_FOR_REVIEW` | variable, optional | Unset means `false`. `true` only while Play asks for it (below). |

Set variables with `gh variable set <name> --env google-play --body '<value>'`.

### Google Drive sync

The phone can use Google Drive after the owner registers the installed app with
Google. This is separate from the Play upload service account. No client secret,
web client ID, API key or Google configuration file goes in the app or the build.
Every other feature works without this setup.

1. In a Google Cloud project, enable the Drive API. In Google Auth Platform,
   configure the OpenHikes branding, support contact, homepage, privacy policy,
   terms and audience. Add only the
   [private app data scope](https://developers.google.com/workspace/drive/api/guides/appdata)
   `https://www.googleapis.com/auth/drive.appdata`. Add test users during testing.
2. Register an [Android OAuth client](https://developer.android.com/identity/authorization)
   for `app.openhikes` with the **SHA-1 of the app signing key certificate**
   in Play Console. The upload key signs only what the workflow sends to Play.
   Keep the same Cloud project across releases so existing libraries stay accessible.
   For development register `app.openhikes.debug` and its debug certificate
   SHA-1 (`./gradlew :app:signingReport`) in a development project. Two test
   phones should use clients in the same test project.
3. Before rollout, check the [Play declarations](google-play.md) and published
   privacy and terms pages, finish any Google verification and publish the OAuth
   app for its intended audience. Test a Play-installed build with two phones
   and a dedicated account. Connect under Settings → Backup, save a hike with a
   walk and a photo, then relaunch each phone. Check that the hike and walk
   arrive, the photo stays local and neither launch asks for permission. Check
   deletion on a hike without photos, offline edits, disconnect, and revoking
   access in the Google account. A fresh install must start disconnected.

## Before the first tag

Run the read-only check as the repository owner from a checkout of this repository.

```sh
python3 .github/scripts/release/check_first_tag.py
```

It checks the GitHub settings in step 4 and requires `PLAY_RELEASE_STATUS=draft`
for the first tag. Without that override the uploader defaults to making the
release available to internal testers. The check never creates a tag, reads
secret values or contacts Play. A pass cannot prove that the key, federation
or Play permissions work. Confirm the identity binding in step 3 and the
testing-only grant to the service account.

In Play Console, check the Dashboard for unfinished setup. Confirm the first
manual app upload and both internal tester lists. Check the names returned by
[edits.tracks.list](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.tracks/list)
for `app.openhikes` with `gpc --app app.openhikes tracks list`. The two internal
tracks must match the uploader defaults. A closed track can also hold a draft
and must stay untouched. In
**Advanced settings → Form factors**, check Wear OS has its own track. In
[App signing](https://support.google.com/googleplay/android-developer/answer/9842756),
match the **Upload key certificate** SHA-256 to `UPLOAD_CERTIFICATE_SHA256`.
Keep it separate from the **App signing key certificate** used for Play
installs. Only the two public fingerprints belong in the website’s
`/.well-known/assetlinks.json` statement for `app.openhikes`. Verify their
labels before adding them. If both certificates are the same, list it once.

Once the site serves the statement as JSON over HTTPS without redirects,
check a Play-installed phone and an upload-signed test build separately.
On each disposable test device, request verification, wait for Android to
finish and inspect the result.

```sh
adb shell pm verify-app-links --re-verify app.openhikes
adb shell pm get-app-links app.openhikes
```

Require `openhikes.app: verified`. Open a sample shared link from outside
OpenHikes and confirm it shows the right preview. Keep the browser fallback
described until verification works. Never upload the keystore to the site.

For the first run, compare the two draft version codes and tracks against
the workflow summary. After the owner makes the internal builds available,
install from Play and try the free map styles, including dark and terrain.
Android has no subscription or paid map credentials to provision. Record
what the run proved under [Release verification](#release-verification).

## Before each release

Compare the Android sections of the published [policy](https://openhikes.app/privacy/),
[terms](https://openhikes.app/terms/) and [support](https://openhikes.app/support/)
in English and all eighteen translations with [the policy record](privacy-policy.md),
[terms record](terms.md), the build and [Play declarations](google-play.md).
Verify the deployed sharing endpoints with a synthetic hike. If the records
differ, the published policy and terms govern. **Block the release** until
the pages people can open and the records agree. An open website PR does
not meet this condition.

## Cutting a release

1. If the launch, the home sheet, recording, My Hikes or the hike details changed since the last
   release, record the Baseline Profile again and merge it
   ([testing.md](testing.md#the-baseline-profile-baselineprofile)):

   ```sh
   ./gradlew :app:generateReleaseBaselineProfile
   ```

2. Check that `ci.yml` is green on the commit of `main` you ship (the release
   workflow runs no tests).
3. Before opening or promoting a beta, exercise the minified `benchmarkRelease`
   app across the support floor (API 35), 16 KB baseline (API 36), and target
   SDK (API 37) without release signing or Play credentials:

   ```sh
   gh workflow run release-boundary-check.yml
   ```

   Each device's job fails unless its Gradle run succeeded and both named
   journeys (the offline recording journey and the served-network journey) ran
   and passed; its summary gives the API, page size, revision, and result.

   Or locally on managed devices:

   ```sh
   ./gradlew :releasetest:releaseBoundaryDevicesGroupBenchmarkReleaseAndroidTest
   ```

   If a managed-device system image is unavailable in the SDK repository, the
   lane fails and names the missing API; run the equivalent isolated API test
   device (`-Popenhikes.releasetest.connectedDevices=true`, never a
   contributor's personal phone) and record the API, revision, and result before
   promotion. Also run `gh workflow run release.yml -f tag=v1.2.3` (dry run) to
   verify 16 KB page alignment and `zipalign -c -P 16 -v 4` on the generated
   `arm64-v8a` APK splits.
4. Tag it and push the tag:

   ```sh
   git tag v1.2.3 <commit> && git push origin v1.2.3
   ```

5. Open the run and read the `version` job's summary: the commit, its subject
   and date, how far behind `main` it is, and the version numbers. Approve the
   `google-play` deployment only if that is what you meant to ship. When it
   finishes, both apps are on internal testing (Play may take a while to
   process them); the run's summary shows the bundle checks and the upload's
   outcome.

To try the build and the checks without uploading anything, run the dry run:
`gh workflow run release.yml -f tag=v1.2.3`.

## Opening a test to the public

The repository owner runs this step in Play Console. The workflow stays on
internal tracks, including for beta tags. Never give it production access.

1. Check **Testing → Open testing** for eligibility. A personal developer
   account created after November 13, 2023 needs at least 12 closed testers
   continuously opted in for 14 days, then approved production access
   ([testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)).
   Production access does not publish a build. Check the Wear OS track and
   its review separately.
2. Before asking for approval, record the countries, tester cap or unlimited
   enrollment, phone and optional watch scope, version codes, release notes
   and feedback channel for this test. Use Play private feedback where
   available and [Support](https://openhikes.app/support/) by email. See
   [how to report safely](../CONTRIBUTING.md). Record no tester identities.
3. Check the internal install, pre-launch results, release-boundary evidence,
   [release checks](#before-each-release) and the [listing, screenshots and
   declaration videos](google-play.md) against those builds.
4. **For a phone-only test**, say in the opt-in instructions that Wear OS
   is excluded. **If Wear OS is included**, install both candidate version
   codes from their Play internal tracks on a dedicated paired phone and
   watch. Follow the [companion checks](../README.md#wear-os-companion-optional)
   starting at “To check the link” and skip the debug installs.

   - Add the OpenHikes tile and allow watch notifications. Pause and resume
     a phone recording from the watch. Return to the watch face. Check that
     the tile and ongoing activity both show the phone recording. Return to
     the watch face and turn the display off. Pause on the phone. Wake the
     watch without reopening the app. Check the ongoing notification for
     the paused phone hike **before** swiping to the tile, since the tile
     can ask the phone for a fresh reading. Check the tile too. Resume on
     the phone and check both again in that order.
   - End the phone recording. Send a synthetic trail and follow it on the
     watch. Turn the watch display off and back on and check that the ongoing
     activity still shows the trail.
   - End following. With the phone idle and out of reach, record and save a
     short hike on the watch. Restart the watch app while disconnected and
     confirm the hike is still waiting. Reconnect and open both apps to
     request delivery. Confirm exactly one hike appears on the phone and
     remains there after another send request and a relaunch.
   - For an update, repeat the transfer with a hike waiting on the previous
     release. Upgrade one device first and verify delivery while the versions
     differ.

   For all paired checks, keep a private record of OS versions, version
   codes, results and blockers only. Omit coordinates, logs, account IDs
   and device IDs.

5. Wait for explicit owner approval of that scope and those exact codes.
   Promote the tested bundles to **open testing** only. Confirm the track
   and countries before rollout.
6. From an account outside the internal and closed lists, follow the public
   opt-in link. Confirm the version, promised watch availability, map, an
   offline recording and private feedback. Save a sample hike. Exercise
   leaving and rejoining without uninstalling, then an in-place update with
   a higher version code. Check that the hike remains. Record build codes,
   platforms, dates, results and any limitations privately.
7. To stop enrollment, use **Open testing → Manage track → Pause track**
   ([Play testing guide](https://support.google.com/googleplay/android-developer/answer/9845334)).
   Existing installs remain. Ship a fix through internal testing with higher
   codes, repeat the checks and approval, then update in place. Never ask a
   tester to uninstall or clear storage to downgrade. That can erase hikes.

## When Play refuses a release

The upload step's error names Play's message and what to do. Two refusals need
a setting rather than a fix:

- **"Only releases with status draft may be created on draft app"**: the app's
  setup in Play Console is not finished (step 2.5). Finish it, or set
  `PLAY_RELEASE_STATUS` to `draft`: each release then lands as a draft on the
  two internal testing tracks, beside the release testers already have, and
  you roll it out in Play Console. Delete the variable once the app is out of
  draft.
- **A commit refused until `changesNotSentForReview` is set**: Play will not
  send the edit's changes for review by itself, as after a rejection. The
  [commit reference](https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit)
  (read 2026-12-19) says the flag makes sure the changes "won't be reviewed
  until they are explicitly sent for review from within the Google Play
  Console UI". Set `PLAY_CHANGES_NOT_SENT_FOR_REVIEW` to `true`, re-run, then
  send the changes for review from Play Console's Publishing overview. Once
  Play answers that "The query parameter changesNotSentForReview must not be
  set", delete the variable.

Either refusal leaves nothing committed, so re-running the same run after
changing the variable is safe.

## Release verification

[Run 78](https://github.com/ZsomborRajki/OpenHikesAndroid/actions/runs/51838722660)
verified the protected tag, approval, signing and certificate checks, federation,
and upload of both bundles and mappings. Play returned 404 for the phone track
`qa`. The workflow deleted its edit before committing. The app's own track list
identified `internal` and `wear:internal`. Recovery after a lost commit response
and Play's review refusals are covered by the fake Play tests.

[Run 80](https://github.com/ZsomborRajki/OpenHikesAndroid/actions/runs/51846804288)
committed both signed bundles and their R8 mappings as internal drafts for
`v0.1.2-2` on December 25, 2026. The first Wear OS release prompted a check
for a large version jump. Its code matched the fixed watch offset plus the
run number. Both bundles had a warning about missing native debug symbols.

After separate rollouts in Play Console, both releases showed **Available to
internal testers**. The Play API reported `completed` for `internal` (80) and
`wear:internal` (1000000080). Closed testing still held draft 2 and both
production tracks were empty.

On December 28, 2026, an Android 16 phone listed Google Play
(`com.android.vending`) as the installer of `app.openhikes` version
`0.1.2-2` (80). With the phone online, the map drew in detail after each
selection in Map Modes across all six free styles (OpenHikes, OpenHikes
Dark, OpenHikes Terrain, OpenHikes Terrain Dark, OpenFreeMap and
OpenStreetMap). Both dark styles gave identical samples in the area
checked, so this test did not independently verify terrain contours.
The test did not include a watch install.
