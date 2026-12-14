# Delivrous: working rules

Delivrous is an Android app (package `dev.delivrous.app`) that installs and
updates apps straight from where they are published. `docs/SPEC.md` is the
source of truth; `design/` holds the approved mockups and design tokens;
`docs/gneist-app-grants.md` is the Gneist read-only token contract.

## Rules

- **Never install unless both checks pass:** the file's SHA-256 matches the
  release (or the signed index), and the APK's signer matches the pin for
  that app. Check every split APK. A mismatch stops with a clear message.
  There is no override except uninstall and reinstall, and the user must
  choose that.
- Store tokens encrypted with a non-exportable Android Keystore key. Never
  log tokens, URLs with credentials, or file contents.
- Network requests go only to sources the user added.
- Make each source a `SourceAdapter`. The install engine must not know where
  an APK came from.
- Accessibility is part of done: TalkBack labels, 48 dp targets, 200% font
  size, AA contrast in light and dark.
- Copy matches the mockups' plain wording, for example "Beta builds", not
  "pre-releases".

## Fixed decisions

- Kotlin 2, Jetpack Compose, Material 3. `minSdk 31`, target the newest
  stable SDK.
- No Google Play services, Firebase, analytics, crash reporting or ads. It
  must run the same on GrapheneOS.
- Gradle modules exactly as in the spec's Architecture table, with the
  version catalog in `gradle/libs.versions.toml` and shared build logic in
  `build-logic/`.
- Dependencies: OkHttp, kotlinx.serialization, Room, DataStore, WorkManager,
  apksig, the androidx Compose companions (core-ktx, activity-compose,
  lifecycle, navigation-compose), CameraX and zxing-core for the token
  scanner; tests use JUnit 4, kotlinx-coroutines-test, Robolectric, Turbine
  and MockWebServer. Ask before adding any other dependency.
- Default check every 2 hours on unmetered networks.
- Gneist access is read-only: the anonymous releases API for public
  releases, a scanned `releases_read` token for private ones. Never passkeys,
  never an owner session.
- The release signing key lives only in GitHub secrets and the owner's
  password manager. It is not the Gneist app's key. Never commit a keystore.

## Workflow

- Default branch `master`. One short-lived branch and pull request per
  roadmap phase.
- `./gradlew check` must pass before pushing (lint, unit tests).
- Remotes: `origin` (GitHub, private) and `gneist` (the owner's forge,
  public mirror). Push over SSH.
