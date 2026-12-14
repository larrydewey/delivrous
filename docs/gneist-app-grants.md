# Read-only grants for other apps (proposal)

Status: proposal, not built. Written from the Delivrous design session for
the session that maintains Gneist. Nothing here changes code yet. The owner
has chosen part 2 (scan a QR) for issuing tokens; part 3 stays deferred.

## The need

Delivrous, the owner's app updater for Android, follows releases on this
forge. Public releases need no sign-in, and the anonymous releases API
(below) covers them. To follow private repositories it needs to read three
things and nothing else: the repository list, their releases, and release
files.

## What not to do

**Do not give Delivrous an API session.** Every API token today is a
`Session` with `api: true`, and `ApiOwner` accepts any of them on every
`/api/v1` route. Such a token can create and delete repositories, merge pull
requests and read everything. An app that only installs updates must not
hold that.

**Do not add Delivrous to `[android]`.** The WebAuthn origin of an Android
app is `android:apk-key-hash:<certificate hash>`: the signing certificate,
not the package. Two problems follow:

- Built with the same key as the Gneist app, Delivrous would produce the
  same origin, and the forge could not tell the two apart.
- Even with its own key, a passkey sign-in mints an owner session today,
  which is the first problem again.

Making passkey sessions scoped by origin would fix both, but it touches the
sign-in path for every client, for an app that needs read access only.

## Proposal

### 1. A scoped token kind: `releases_read`

Add `Scope::ReleasesRead` to the existing `ApiToken` record, beside
`Registry` and `RunnerRegistration`. It is checked by its own extractor,
used only on the routes it may reach. `ApiOwner` never consults `ApiToken`,
so a scoped token is refused everywhere else by construction, not by a list
someone has to keep up to date. Registry tokens already work this way
(`oci.rs`).

A `releases_read` token may:

- `GET /api/v1/repos`, public and private, names and descriptions only
- `GET /api/v1/repos/{r}/releases` and `/releases/latest`
- `GET /api/v1/repos/{r}/releases/{tag}/files/{file}`

It may not change anything, read code, issues, pull requests, CI, events or
settings, register push endpoints, or work as a cookie. Its file downloads
follow the same rules as the owner's: `Content-Disposition: attachment`,
never rendered on the forge's origin.

Tokens are random 256-bit values, stored as SHA-256 like every other token.
Each carries the owner's name for it ("Delivrous on Pixel 8a"), expires
after 90 days, shows its last use, and can be ended from the web settings
like a session.

### 2. Issuing it: the owner makes it, the app scans it

The owner opens Settings, then Tokens, picks "Releases (read-only)", names
it, and confirms with their passkey. That confirmation is new: today a
token needs only a signed-in session and the form's CSRF token. Asking for
user verification again means a session left open on a shared computer
cannot quietly mint a token.
The page shows the token once, as text and as a QR code holding
`delivrous://grant?forge=<origin>&token=<token>`. Delivrous scans or pastes
it, checks it with one `GET /api/v1/repos`, and stores it encrypted with an
Android Keystore key.

This adds no endpoint, no WebAuthn origin and no redirect handling. It uses
the existing token page and form, CSRF check and passkey session.

### 3. Later, only if scanning proves clumsy: authorization code with PKCE

A smoother flow, following the OAuth practice for native apps (RFC 8252,
with PKCE, RFC 7636). Delivrous opens `/connect` on the forge in a Custom
Tab, the owner approves with their passkey, and the forge redirects to
`dev.delivrous.app:/grant` with a single-use code that expires in 60
seconds. Delivrous exchanges it, with its PKCE verifier, for a
`releases_read` token. The approval page names the requesting app as
self-described, and shows the scope and the redirect. This adds two
endpoints and one page, so it is deferred until there is a reason.

## Also needed, approved: anonymous releases API

- `GET /api/v1/public/repos`: public repositories only.
- `GET /api/v1/public/repos/{r}/releases`: `404` for a private or missing one.
- `GET /api/v1/public/repos/{r}/releases/latest`: newest non-prerelease.
- `ETag` and `If-None-Match` on all three.

File downloads stay on the existing public web route. These answer exactly
what the public web pages already show, so they add no new disclosure.

## Tests that should come with it

- Every `/api/v1` route (walk the router) answers `401` to a
  `releases_read` token, except the three above. This keeps the deny-by-
  default property true as routes are added.
- A `releases_read` token used as a `gneist_session` cookie is refused.
- An expired or ended token is refused, and ending it takes effect at once.
- The public routes return no private repository, release or file, and
  `404` (not `403`) for private names, matching the web pages.
- A registry token cannot read releases, and a releases token cannot reach
  the registry.

## Changes to security.md when built

"Who can do what" gains: **Read-only app tokens** can list repositories and
read releases and their files, nothing else; the owner makes them in
Settings and can end them there.
