# Delivrous

An Android app that installs and updates apps straight from where they are
published: Gneist forges, GitHub, Forgejo and Codeberg, GitLab, and
F-Droid-style repositories. Built to replace Obtainium.

Every install is checked twice before Android sees it: the download must
match the release's published SHA-256, and the APK must be signed by the key
pinned for that app.

- Product and technical spec: [`docs/SPEC.md`](docs/SPEC.md)
- Screen designs and tokens: [`design/`](design/README.md)
- Gneist read-only token contract: [`docs/gneist-app-grants.md`](docs/gneist-app-grants.md)

## Build

Requires JDK 21 and the Android SDK (set `ANDROID_HOME` or `sdk.dir` in
`local.properties`).

```sh
./gradlew check            # lint and unit tests
./gradlew :app:assembleDebug
```

Release builds are signed in CI from repository secrets. Tagging `vX.Y.Z`
publishes a GitHub release with the APK and its SHA-256.

## Modules

| Module | Job |
| --- | --- |
| `app` | Compose UI, navigation, view models |
| `core:model` | Plain data: App, Source, Release, Asset, Signer, Pin |
| `core:data` | Room, DataStore settings, repositories, ETag cache |
| `sources:api` | The `SourceAdapter` interface |
| `sources:gneist`, `github`, `forgejo`, `gitlab`, `fdroid` | One adapter per source |
| `engine:select` | Picks the asset and splits for this phone |
| `engine:verify` | SHA-256, APK signer extraction, signer pins |
| `engine:install` | PackageInstaller sessions |
| `engine:work` | Background checks and downloads |
| `auth` | Token vault in the Android Keystore |
