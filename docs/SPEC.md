# Delivrous: app updater design spec

Dec 13, 2026 · @Larry

## Summary

Delivrous is an Android app that installs and updates apps straight from where they are published, built to replace Obtainium. It treats Gneist as its first-class source and signs in to Gneist forges with passkeys only.

Where Obtainium asks people to configure each app, Delivrous aims to understand the source on its own: paste or share a link, see the app's real name, icon, signer and size, tap Install. Updates arrive quietly in the background, and every install is checked against a pinned signing key and the release's published SHA-256.

**Decisions taken**

| Decision | Choice |
| --- | --- |
| Platform | Android, Kotlin + Jetpack Compose, Android 12 (API 31) and up |
| Code | larrydewey/delivrous (package dev.delivrous.app), separate from the gneist repo; releases mirrored to your Gneist forge |
| Sources in v1 | Gneist, GitHub, Forgejo (Codeberg), GitLab, F-Droid-style repositories (F-Droid, IzzyOnDroid) |
| Sign-in | Read-only: public Gneist releases need nothing; private ones use a scanned releases-only token. Delivrous never holds an owner session or a passkey. Optional tokens for GitHub and GitLab |
| Gneist changes | A public, anonymous releases API (approved); no auth changes in v1 |
| Process | This spec and the screen designs first, build after your review |

## What Obtainium gets wrong

Obtainium's idea is right: install straight from the source and get told about new releases. Its friction sits in three places: it asks people to configure what it could work out, it trusts too little and verifies too little, and it gives weak feedback while work is happening.

| Problem | What people run into | Source |
| --- | --- | --- |
| Configuration burden | Regex APK filters, version-detection modes and track-only flags per app; a regex only allows silent updates when exactly one APK is left, and the architecture filter guesses from file names | [Obtainium wiki](https://imranr98.github.io/Obtainium-Wiki/sources) |
| Hard apps need outside help | A crowdsourced site of ready-made configurations exists because some apps are too fiddly to add by hand | [Obtainium README](https://github.com/oSoWoSo/Obtainium) |
| Scraping breaks | Several sources are scraped from web pages and fail when the site's design changes | [F-Droid listing](https://f-droid.org/en/packages/dev.imranr.obtainium.fdroid/) |
| Wrong source, failed update | An app installed from F-Droid must be tracked from F-Droid; a GitHub build has a different signature and Android refuses the update | [Android Authority](https://androidauthority.com/obtainium-how-to-add-update-android-apps-3677522) |
| Overlapping switches | "Exempt from background updates" and "Skip update notifications" sound alike but do different things | [Obtainium wiki](https://imranr98.github.io/Obtainium-Wiki/sources) |
| Options people are told to ignore | A popular walkthrough advises leaving an option on because it "sounds confusing" | [Side of Burritos](https://sideofburritos.com/blog/obtainium-overview/) |
| Slow to notice releases | Update checks poll every 6 hours by default | [feddit](https://feddit.it/post/634987/740616) |
| Flow papercuts | Requests to stay on the app page after an install, and to change the update queue while an update runs | [GitHub issues](https://www.GitHub.com/ImranR98/Obtainium/issues) |
| Verification doubts | Users question whether F-Droid repo metadata is verified at all | [Privacy Guides forum](https://discuss.privacyguides.net/t/f-droid-foss-android-app-store/13650/12) |

Two newer apps show what better looks like. [Accrescent](https://accrescent.app/features) pins each app's signing key before the first install, signs its metadata and updates unattended with no account. [GitHub Store](https://dev.to/rainxchzed/i-built-a-play-store-for-github-releases-with-kotlin-multiplatform-2c1d) picks the right asset for the device on its own, so "Install latest" is one tap.

## UX principles

Eight rules decide every screen. Each answers a problem in the table above.

1. **Work it out, don't ask.** A pasted or shared link is enough. Delivrous detects the source, reads the app's name, icon and package from the APK, and picks the build by CPU type, screen density and the signer of the copy already installed. No regex, no version-detection mode.
2. **One plain question when it can't decide.** When two builds both fit, it shows them side by side ("Full" 48 MB, "Lite" 12 MB) with its recommendation marked, and remembers the answer. Advanced rules live in a "Fine-tune" sheet that most people never open.
3. **Show trust, not toggles.** Every app shows who signed it and whether the download matched the release's SHA-256. A signer change is a hard stop with an explanation, never a silent failure.
4. **Quiet by default, clear when it matters.** Updates install in the background without prompts where Android allows it, and land in one grouped notification. A failure says what happened and offers the fix in one tap.
5. **Ask for permissions at the moment they're needed.** "Install unknown apps" comes up on the first install, notifications when you first turn on alerts, each with one sentence on why. Android's own guidance is to request a permission only when the feature needs it ([Android Developers](https://developer.android.com/training/permissions/usage-notes)).
6. **Always show the work.** Downloads, checks and installs appear in one queue you can reorder, pause or cancel. Finishing an install keeps you on the app's page.
7. **Plain words.** "Beta builds" rather than "pre-releases", "Signed by Larry Dewey's key" rather than a bare fingerprint (the fingerprint is one tap away).
8. **Accessible from the start.** 48 dp touch targets, TalkBack labels on every control, layouts that survive 200% font size, and contrast at WCAG AA or better in light and dark.

**Visual direction.** Material 3 with restraint: calm surfaces, one accent, motion only to show cause and effect (a card sliding from "Updating" to "Up to date"). The palette borrows Gneist's ink, bone and spark orange so the two apps read as a family without looking identical.

## Core flows

Eight flows cover the app. The first two and the Obtainium move decide whether people stay, so they get the most care in the designs.

**1. Add an app (about 10 seconds)**

1. Share a link from the browser, paste one, scan a QR code, or browse a Gneist forge you've added.
2. Delivrous identifies the source and fetches the latest release while showing a skeleton card.
3. A preview card shows the real name, icon, version, size, signer and source, with any warnings.
4. Tap Install. Only if two builds both fit does a one-question chooser appear first.

**2. Adopt apps already on the phone**

1. On first run, Delivrous lists apps it didn't install and looks each package up in the F-Droid-style repos and Gneist forges you've added.
2. Matches whose signer agrees with the installed copy are pre-ticked; you confirm the list in one tap.
3. Apps with no match stay listed, with "Add a source" beside each.

**3. Stay up to date**

1. A background check runs every 2 hours on an unmetered network (changeable), using Android's WorkManager.
2. After v1: forges you're signed in to can push instead through Gneist's UnifiedPush pings, so your own releases arrive within seconds.
3. Updates install without prompts where Android allows it; the rest wait in one grouped notification.

**4. Install or update**

1. Download, with resume after a dropped connection.
2. Check the SHA-256 against the release's published digest.
3. Check the signer against the key pinned for that app.
4. Hand the APK to Android's installer, asking for no user action when allowed.
5. Show the result on the app's page and in the queue; a failure states the cause and the fix.

**5. Sign in to a Gneist forge (after v1)**

1. Add a forge by URL; Delivrous reads its name and passkey settings from the forge.
2. Public repositories are browsable at once, with no account.
3. "Sign in with passkey" opens Android's passkey sheet; private repositories appear when it finishes.
4. The forge's token is stored encrypted with a key in the Android Keystore and can be revoked from the forge's session list.

**6. Hold, skip or roll back**

1. Hold an app at its current version, or skip one release and take the next.
2. Reinstall an older release from the app's history when the signer is the same (Android may still refuse a downgrade, which Delivrous explains).

**7. Move over from Obtainium**

The goal: every app Obtainium managed keeps updating, with no reinstall and no lost data, after one short sitting.

1. **Bring the list.** Pick or share Obtainium's export file (Settings, Import/export, which writes JSON holding each app's source URL, package ID and per-app settings). Delivrous also finds apps whose installer of record is Obtainium, so nothing is missed if the export is old.
2. **Map each app.** GitHub, GitLab, Forgejo/Codeberg and F-Droid-style sources map straight across. Obtainium's settings become Delivrous rules: an APK regex becomes the build choice, track-only stays track-only, and a skipped version stays skipped. Sources Delivrous doesn't support (APKPure, scraped HTML pages) are listed as "Needs a source", with a search of your Gneist forges and F-Droid repos for the same package and signer.
3. **Check signers.** Each mapped app's latest release must carry the installed copy's signer. A mismatch (an F-Droid build over a GitHub build, say) is held back with the reason, never forced.
4. **Take over updates.** On Android 14 and later, an installer can own an app's updates, and Obtainium requests that permission, so Android asks you to approve the first update from anyone else ([Android update ownership](https://source.android.com/docs/setup/create/app-ownership)). Delivrous runs that hand-over for all apps at once: it reinstalls each app's current version (same file, same signer, data kept) and asks Android to make Delivrous the update owner. You confirm one prompt per app, in a row, and later updates install with no prompts.
5. **Retire Obtainium.** Once every app shows "Delivrous updates this", Delivrous offers to open Obtainium's uninstall screen. It never uninstalls anything itself.

Obtainium's one-tap app links (the `obtainium://` links used by its crowdsourced config site) also open in Delivrous, which maps them the same way.

**8. First run**

A four-step tutorial, skippable from every step, that ends with you adding a real app. Long swipe-through tours tend not to help: Nielsen Norman Group found deck-of-cards tutorials didn't improve task performance, and recommends tips in context instead ([NN/g](https://www.nngroup.com/articles/mobile-app-onboarding/)). So the tutorial explains only what is new about Delivrous, and teaches the rest where it happens.

1. **Apps, straight from where they're made:** the sources Delivrous follows; no store, no account.
2. **Every install is checked:** SHA-256 and signer pinning, in one sentence.
3. **Updates take care of themselves:** the only permission ask, "Turn on update alerts", with "Not now" beside it.
4. **Try it:** "Follow Delivrous itself" (so it updates itself) or "Paste a link instead". Then the welcome screen, which offers the Obtainium import and lists apps already on the phone.

After that, three one-time tips appear in context and never return once dismissed: the first visit to the library points at Add and mentions sharing a link from the browser; the first finished install points at the app's trust panel; the first signer stop explains what a signer is. "Show tutorial again" lives in Settings.

## Architecture

Delivrous is one Kotlin app split into Gradle modules, so each source is a plug-in behind one interface and the install engine never knows where an APK came from. It has no Google Play services dependency, so it runs the same on GrapheneOS.

```
 Compose UI and view models (Library, Updates, Add, App page, Sources, Settings)
        |                                   |
        v                                   v
 Sources                           Install engine
 Gneist, GitHub, Forgejo,  ---->   select: CPU, density, Android version, signer
 GitLab, F-Droid-style repos       verify: SHA-256 and signer pin
 one SourceAdapter interface       install: PackageInstaller session
 token vault (read-only tokens)    work: background checks
        |                                   |
        v                                   v
 Forges and repos                  Android platform
 HTTPS release APIs,               PackageInstaller, WorkManager,
 signed F-Droid indexes            Keystore
```

Sources only describe releases; the engine alone downloads, verifies and installs, so adding a source never touches the security checks.

| Module | Job |
| --- | --- |
| `app` | Jetpack Compose UI, navigation, view models |
| `core:model` | App, Source, Release, Asset, Signer, Pin: plain data classes |
| `core:data` | Room database, DataStore settings, repositories, ETag cache |
| `sources:api` | The `SourceAdapter` interface: recognise a URL, resolve an app, list releases and assets, optional sign-in |
| `sources:gneist` | Gneist forges: v1: public releases API, anonymously; full API with a passkey token later |
| `sources:github` | GitHub releases API, optional personal token for private repos and rate limits |
| `sources:forgejo` | Forgejo and Gitea (Codeberg) releases API |
| `sources:gitlab` | GitLab releases API (gitlab.com and self-hosted) |
| `sources:fdroid` | F-Droid-style repos (index-v2), signature on the index checked against the repo's key |
| `engine:select` | Picks the asset: CPU type, screen density, minimum Android version, signer of the installed copy |
| `engine:verify` | SHA-256 check, APK signer extraction (apksig), signer pins |
| `engine:install` | Android PackageInstaller sessions, status handling, update ownership |
| `engine:work` | WorkManager checks and downloads, UnifiedPush receiver |
| `auth` | After v1: passkey sign-in (Credential Manager, adapted from the Gneist app's `Passkey.kt`), token vault in the Android Keystore |

**Stack.** Kotlin 2, Compose with Material 3, OkHttp, kotlinx.serialization, Room, WorkManager, androidx.credentials, apksig. Android 12 (API 31) minimum, because unattended updates start there; target the newest SDK, as the Gneist app does.

**Release and CI.** Built by Gneist CI on your Android runner; each tag publishes a signed APK as a Gneist release, so Delivrous updates itself through its own Gneist source.

## Gneist integration

Gneist is the first-class source: v1 reads public releases anonymously. Passkey sign-in, private repos and push follow once you settle in Gneist how a second app should authenticate. Everything below uses Gneist's v1 API as it stands at commit `3352acc`, plus one new public endpoint.

**What Delivrous uses today**

| Need | Gneist endpoint |
| --- | --- |
| Recognise a forge | `GET /api/v1/info` (no auth): site name, origin, passkey RP id, version |
| Sign in | `POST /api/v1/auth/passkey/begin` then `/finish` with the Credential Manager response; returns a 90-day bearer token |
| Private repos and releases | `GET /api/v1/repos`, `GET /api/v1/repos/{r}/releases`, files at `/releases/{tag}/files/{name}` |
| Push | `POST /api/v1/push` registers a UnifiedPush endpoint; a ping means "call `GET /api/v1/events?after=`", then Delivrous rechecks tracked repos |
| Sign out | `POST /api/v1/auth/logout` revokes the token |

Every Gneist release file already carries a SHA-256 digest, which Delivrous checks before install.

**New: public releases API (approved).** Today every `/api/v1` endpoint except `info` and the passkey pair needs a token, so nobody can follow a public Gneist repo without an account. The change adds:

- `GET /api/v1/public/repos` returns public repositories only, as `[Repo]`.
- `GET /api/v1/public/repos/{r}/releases` returns `[Release]` for a public repo, `404` for a private or missing one.
- `GET /api/v1/public/repos/{r}/releases/latest` returns the newest non-prerelease, so checks cost one small request.
- `ETag` and `If-None-Match` on all three, so an unchanged release list costs a `304`.

File downloads keep using the existing public web route, which already serves public repos' release files without sign-in.

**Private repos: a scanned, releases-only token.** The forge's `[android]` setting names one package (`dev.gneist.app`), and `/.well-known/assetlinks.json` lists only that package. Android's Credential Manager will therefore refuse a passkey request from Delivrous, even if it is signed with the same key. So Delivrous does not sign in with passkeys at all. Gneist instead gains a releases\_read token kind, refused on every other route by construction, made in Settings with a passkey confirmation and handed to Delivrous as a QR code. The proposal is in docs/app-grants.md (\[Gneist PR #1\](https://github.com/gneist-forge/gneist/pull/1)). Options considered and set aside:

1. **Let `[android]` list several apps** (recommended): the smallest change, confined to `config.rs` and the asset-links handler.
2. **Hand-off from the Gneist app:** Delivrous asks the Gneist app, through a signature-protected intent, for a token. This needs changes in the app and a new scoped token type on the forge.
3. **Browser sign-in with a one-time code:** passkey on the forge's web page, then a code pasted into Delivrous. It works, but it's clumsier than a native sheet.

## Security model

Delivrous treats every network answer as untrusted until two checks pass: the file's SHA-256 matches its release, and its signer matches the key pinned for that app.

| Threat | Defence |
| --- | --- |
| Tampered download or mirror | SHA-256 from the release (Gneist, GitHub, GitLab, Forgejo) or the signed index (F-Droid repos) must match before install |
| Swapped signing key on a first install | The signer is shown on the preview card and pinned at install; F-Droid repo entries carry the expected signer |
| Swapped key on an update | Android rejects a different signer; Delivrous checks first and stops with a plain explanation |
| Forged F-Droid index | The index signature is checked against the repo key pinned when the repo was added |
| Downgrade to an old, vulnerable build | Older releases need an explicit choice and are labelled as such; Android's own downgrade rules still apply |
| Stolen forge token | Tokens are encrypted with a non-exportable Android Keystore key, listed in the forge's sessions, revocable from either side |
| Phishing for credentials | Passkeys only for Gneist: nothing to type, and Android binds each passkey to the forge's domain |
| Another installer hijacking updates | On Android 14 and later, Delivrous declares itself update owner for apps it installs |

**Privacy.** No accounts, no analytics, no crash reporting that leaves the phone. Network requests go only to the sources you added. GitHub and GitLab tokens are optional and used only for private repos or rate limits.

## Roadmap and open questions

The build starts once you've reviewed this spec and the screen designs. Phases run in order; each ends with an APK on your Pixel 8a.

1. **Foundations:** new repo, Gradle modules, Gneist CI pipeline, design tokens, the install engine with SHA-256 and signer checks.
2. **Gneist source:** the public releases API in Gneist and anonymous follow. Passkey sign-in and UnifiedPush wait for your Gneist auth decision.
3. **Other sources:** GitHub, Forgejo/Codeberg, GitLab, F-Droid-style repos.
4. **Polish:** Obtainium import and update hand-over, adopt installed apps, hold/skip/roll back, accessibility pass, self-update through Gneist.

**Settled decisions**

| Question | Decision |
| --- | --- |
| Gneist sign-in | Read-only. Public releases anonymously; private releases with a releases-only token you make in Gneist Settings and Delivrous scans as a QR code (Gneist PR #1) |
| Repository and package | `larrydewey/delivrous`, `dev.delivrous.app` |
| Default check | Every 2 hours on Wi-Fi, changeable in Settings |

**Also in v1**

- **Split APKs and bundles.** Releases that ship as split APKs, `.apks`, `.xapk` or `.apkm` install through one PackageInstaller session. The engine picks the base plus the splits for this phone's CPU, screen density and language, checks every split's signer, and checks the archive's SHA-256 when the source publishes one.
- **Backup and restore.** Settings exports one JSON file holding sources, followed apps, build rules, holds, skips and signer pins, never tokens. Importing it on a new phone re-runs the signer checks before anything installs.
- **Dark theme.** Follows the system setting, with an override in Settings. Both themes come from one token set (ink, bone, paper, ember, spark), and every pairing passes WCAG AA.
- **Settings screen.** Check interval and networks, auto-update on or off, beta builds by default, source tokens (GitHub, GitLab), F-Droid repos and their keys, backup and restore, Obtainium import, show tutorial again, about and licences.

**Still open:** nothing blocks the build.

**Sources**

[Obtainium wiki: sources](https://imranr98.github.io/Obtainium-Wiki/sources) · [Obtainium on F-Droid](https://f-droid.org/en/packages/dev.imranr.obtainium.fdroid/) · [Android Authority on Obtainium](https://androidauthority.com/obtainium-how-to-add-update-android-apps-3677522) · [Side of Burritos walkthrough](https://sideofburritos.com/blog/obtainium-overview/) · [Obtainium issues](https://www.GitHub.com/ImranR98/Obtainium/issues) · [Accrescent features](https://accrescent.app/features) · [GitHub Store write-up](https://dev.to/rainxchzed/i-built-a-play-store-for-github-releases-with-kotlin-multiplatform-2c1d) · [Android permissions usage notes](https://developer.android.com/training/permissions/usage-notes) · [Android update ownership](https://source.android.com/docs/setup/create/app-ownership) · Gneist `docs/api.md` and `crates/gneist-server/src/config.rs` at `3352acc`
