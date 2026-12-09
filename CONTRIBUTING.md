# Contributing to OpenHikes for Android

Thanks for helping improve OpenHikes for Android. This guide is the short path
to a first contribution; authoritative engineering rules, contracts, and
verification commands live in [AGENTS.md](AGENTS.md).

## Before you start

Read the docs that own the area you’re touching:

- [README.md](README.md) — prerequisites and the first no-key debug build and
  install steps.
- [AGENTS.md](AGENTS.md) — enforceable house rules, module dependency
  boundaries, accessibility and UDF contracts, verification commands, and
  settled decisions.
- [docs/architecture.md](docs/architecture.md) — module layout, storage/backup
  policy, map/location details, and Material 3 Expressive patterns.
- [docs/testing-and-roadmap.md](docs/testing-and-roadmap.md) — 3-tier test
  pyramid, fakes-over-mocks conventions, and static analysis standards.

## Reporting issues & proposing changes

Open work, bugs, and undecided product questions live in
[GitHub Issues](https://github.com/ZsomborRajki/OpenHikesAndroid/issues).

- **Bug reports:** Include the version from **Settings → About → Version**, your
  Android version and device, and steps to reproduce.
- **Larger features or architectural changes:** Check open issues and *Settled
  decisions* in [AGENTS.md](AGENTS.md) first, then open an issue to align on
  scope before writing code.

## Your first pull request

1. **Branch off `main` and verify a clean build.** Follow
   [Build and install](README.md#build-and-install) to confirm the no-key debug
   build succeeds locally. Never commit `local.properties`, `secrets.properties`,
   or API keys.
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
   - Use a concise Conventional Commit title (for example, `fix:`, `feat:`,
     `docs:`, `test:`, `ci:`).
   - Link any related issue (such as `Fixes #<number>`), summarize what changed
     and why, and report the checks you ran.

## License

By contributing to this repository, you agree that your contributions are
licensed under the [MIT License](LICENSE).
