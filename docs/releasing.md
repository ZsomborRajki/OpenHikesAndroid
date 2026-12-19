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

1. the `version` job works out the version numbers
   (`./gradlew releaseVersions`), failing on a malformed tag before anything
   builds or any secret is in reach, and shows them in its summary;
2. the `release` job, in the `google-play` environment, waits for the
   environment's approval, then checks it holds every secret and variable
   below;
3. it builds `:app:bundleRelease` on its own with the map keys and the upload key,
   then `:wear:bundleRelease` with the upload key alone;
4. checks both bundles for what Play would refuse
   (`.github/scripts/release/check_bundles.py`): bundletool's validation, the
   package, version name and codes, a target SDK at or above Play's floor (36
   for phones, 35 for Wear OS, since August 31, 2026), not debuggable or
   test-only, the watch's Wear OS declarations, the R8 mapping inside each
   bundle, and one upload key, the one in `UPLOAD_CERTIFICATE_SHA256`, signing
   both. Its summary lists the permissions that need a Play Console
   declaration (issue #301);
5. keeps both R8 mappings and the version numbers as a workflow artifact for 90
   days. It keeps no bundle: this repository is public, so its artifacts are,
   and the phone's bundle carries the map keys. Play keeps every bundle it is
   given (Test and release, App bundle explorer);
6. signs in to Google Cloud as the Play service account through Workload
   Identity Federation, with no stored key, and in one edit uploads both
   bundles with their mappings, releases the phone's to internal testing (API
   track `qa`) and the watch's to the Wear OS internal testing track
   (`wear:qa`), and commits. Any failure deletes the edit, so testers get both
   apps or neither. It refuses to release a version code at or below what a
   track already holds, so a re-run of an older release cannot roll testers
   back.

Run by hand or on a pull request that touches the release path, the `dry-run`
job does steps 1, 3 and 4 with a throwaway upload key made in the job and
placeholder map keys, keeps its bundles and mappings for a week as
`dry-run-<run>-not-for-play`, tests the upload script against a fake Play
(`test_upload_to_play.py`), and checks that a release built with no upload key
comes out unsigned. It needs no secret and uploads nothing. **Never upload a
dry run's bundle**: Play would take its throwaway key as the app's upload key.

## Version numbers

- **Tag:** `v<major>.<minor>.<patch>`, optionally with a lower-case suffix
  after a hyphen: `v1.2.3`, `v1.2.3-beta.1`, `v1.2.3-2`. No leading zeros, at
  most 40 characters. The version name is the tag without its `v`. Any other
  `v*` tag fails the run before it builds; delete it and push one of that shape.
- **Codes:** the phone's version code is the workflow's run number, and the
  watch's is 1,000,000,000 above it (run 57: phone 57, watch 1000000057).
  Play wants every artifact under `app.openhikes` to have its own code, across
  form factors. Dry runs and pull-request runs use up run numbers too, so codes
  skip; they only have to rise.
- **Re-running** a run keeps its run number and so its codes. It succeeds only
  if the failed attempt never committed its edit; otherwise Play refuses the
  codes as used, and nothing changes. To release again, push a new tag (a
  suffix such as `v1.2.3-2` keeps the version).
- **Every other build** (local, pull request, the tests) is version
  `0.0.0-dev`, phone code 1, watch code 1000000001, unsigned.
- **Renaming `release.yml`** restarts its run numbers at 1, below codes Play
  already holds. Don't, or first give `ReleaseVersions` an offset.

## One-time setup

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
2. Build both bundles locally, signed with the upload key, as run 1, with the
   map keys in your gitignored `secrets.properties`:

   ```sh
   export OPENHIKES_UPLOAD_STORE_FILE=<path to>/openhikes-upload.p12 OPENHIKES_UPLOAD_KEY_ALIAS=upload
   read -rs OPENHIKES_UPLOAD_STORE_PASSWORD && export OPENHIKES_UPLOAD_STORE_PASSWORD
   ./gradlew :app:bundleRelease -Popenhikes.release.tag=v0.1.0 -Popenhikes.release.runNumber=1
   ./gradlew :wear:bundleRelease -Popenhikes.release.tag=v0.1.0 -Popenhikes.release.runNumber=1
   ```

   Run 1 is this hand-made release's; the workflow's own run 1 was the dry run
   on the pull request that added it, so its releases start above.
3. **Test and release, Testing, Internal testing:** create a release with
   `app/build/outputs/bundle/release/app-release.aab`, add the testers' list,
   and roll it out.
4. **Test and release, Advanced settings, Form factors:** add **Wear OS**, use
   a dedicated release track for it
   ([form factor tracks](https://support.google.com/googleplay/android-developer/answer/13295490)),
   and create its internal testing release with
   `wear/build/outputs/bundle/release/wear-release.aab`.
5. Answer what Play asks under Policy, App content before review (issue #301
   holds the declarations; the workflow's summary lists the permissions that
   need them).

### 3. Let the workflow reach Play

In Google Cloud (any project you own; `gcloud` signed in as you):

```sh
PROJECT_ID=<your project>
REPO=$(gh repo view --json nameWithOwner --jq .nameWithOwner)
SA=play-release@$PROJECT_ID.iam.gserviceaccount.com
gcloud services enable androidpublisher.googleapis.com iamcredentials.googleapis.com \
  sts.googleapis.com --project "$PROJECT_ID"
gcloud iam service-accounts create play-release --project "$PROJECT_ID" \
  --display-name "OpenHikes Android release"
gcloud iam workload-identity-pools create github --project "$PROJECT_ID" \
  --location global --display-name "GitHub Actions"
gcloud iam workload-identity-pools providers create-oidc openhikes-android \
  --project "$PROJECT_ID" --location global --workload-identity-pool github \
  --issuer-uri https://token.actions.githubusercontent.com \
  --attribute-mapping "google.subject=assertion.sub,attribute.repository=assertion.repository" \
  --attribute-condition "assertion.repository == '$REPO' && assertion.environment == 'google-play' && assertion.ref.startsWith('refs/tags/v')"
POOL=$(gcloud iam workload-identity-pools describe github --project "$PROJECT_ID" \
  --location global --format 'value(name)')
gcloud iam service-accounts add-iam-policy-binding "$SA" --project "$PROJECT_ID" \
  --role roles/iam.workloadIdentityUser \
  --member "principal://iam.googleapis.com/$POOL/subject/repo:$REPO:environment:google-play"
gcloud iam workload-identity-pools providers describe openhikes-android \
  --project "$PROJECT_ID" --location global --workload-identity-pool github \
  --format 'value(name)'   # this is PLAY_WORKLOAD_IDENTITY_PROVIDER
```

Only a job of this repository in the `google-play` environment, run for a `v*`
tag, can act as the service account, and the account has no key to leak. Then
in Play Console, **Users and permissions, Invite new users:** the service
account's email, with app permissions for OpenHikes only: **View app
information (read-only)** and **Release apps to testing tracks**.

### 4. Make the `google-play` environment

Create it before the first tag (a run creates a missing one without
protection), with you as required reviewer and `v*` tags as the only refs that
may deploy to it:

```sh
gh api -X PUT "repos/$REPO/environments/google-play" --input - <<EOF
{"reviewers":[{"type":"User","id":$(gh api user --jq .id)}],
 "deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}
EOF
gh api -X POST "repos/$REPO/environments/google-play/deployment-branch-policies" -f name='v*' -f type=tag
```

Then its secrets (each `gh secret set` without `--body` asks for the value) and
variables:

| Name | Kind | What |
|---|---|---|
| `UPLOAD_KEYSTORE_BASE64` | secret | `base64 < openhikes-upload.p12 \| tr -d '\n' \| gh secret set UPLOAD_KEYSTORE_BASE64 --env google-play` |
| `UPLOAD_KEYSTORE_PASSWORD` | secret | The keystore's password. |
| `UPLOAD_KEY_ALIAS` | secret | `upload` |
| `UPLOAD_KEY_PASSWORD` | secret, optional | Only for a JKS keystore whose key has a password of its own; a PKCS12 keystore has one. |
| `STADIA_API_KEY`, `THUNDERFOREST_API_KEY` | secret | The map keys OpenHikes Pro sells (the same as the iOS `testflight` environment's). |
| `UPLOAD_CERTIFICATE_SHA256` | variable | The fingerprint from step 1, `AB:CD:…`, as Play Console shows it under App signing, Upload key certificate. |
| `PLAY_WORKLOAD_IDENTITY_PROVIDER` | variable | The provider name printed in step 3, `projects/<number>/locations/global/workloadIdentityPools/github/providers/openhikes-android`. |
| `PLAY_SERVICE_ACCOUNT` | variable | `play-release@<project>.iam.gserviceaccount.com` |

Set variables with `gh variable set <name> --env google-play --body '<value>'`.

## Cutting a release

1. Check that `ci.yml` is green on the commit you ship (the release workflow
   runs no tests).
2. Tag it and push the tag:

   ```sh
   git tag v1.2.3 <commit> && git push origin v1.2.3
   ```

3. Approve the `google-play` deployment on the run. When it finishes, both
   apps are on internal testing (Play may take a while to process them); the
   run's summary shows the version numbers and the bundle checks.

To try the whole path without uploading anything, run the dry run:
`gh workflow run release.yml -f tag=v1.2.3`.

## What has never run

Nothing in the `release` job after the version numbers has run against the real
Play Console or Google Cloud: the environment check, signing with the real
upload key, the comparison with `UPLOAD_CERTIFICATE_SHA256`, Workload Identity
Federation, and the upload itself. The dry run exercises the same build and
check scripts, and `test_upload_to_play.py` the upload's calls against a fake.
The first tag is their first real run; if a Play call fails, its message is in
the step's log and the edit is deleted.
