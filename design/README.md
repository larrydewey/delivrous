# Delivrous design

## Screens

The `screens/` files are the approved mockups, one phone screen each at
390 x 844. They are written in a design-canvas format (`.dc.html`): plain
HTML with inline styles, plus small `<sc-if>` / `<sc-for>` templates and a
script class for the interactive ones. They will not render on their own;
read them as the visual spec: layout, spacing, copy, colours and states.

| File | Screen |
| --- | --- |
| `Tutorial.dc.html` | First-run tutorial, 4 steps, skippable |
| `Adopt.dc.html` | Welcome: Obtainium import entry, adopt apps already installed |
| `Migrate.dc.html` | Move over from Obtainium, update hand-over progress |
| `Main.dc.html` | Library (home) with bottom navigation |
| `AddPreview.dc.html` | Add an app from a pasted or shared link |
| `Chooser.dc.html` | One-question build chooser sheet, plus per-app toggles |
| `AppPage.dc.html` | App page: trust panel, versions, install snackbar |
| `Updates.dc.html` | Updates queue: needs you, in progress, waiting |
| `Forge.dc.html` | Sources tab: Gneist forge, read-only token by QR |
| `SignerStop.dc.html` | Hard stop when a release's signer changes |

Not mocked; build them from the spec and these tokens:

- **Settings:** check interval and networks, auto-update, beta builds by
  default, GitHub/GitLab tokens, Gneist read-only tokens, F-Droid repos and
  their keys, backup and restore, Obtainium import, show tutorial again,
  about and licences.
- **Dark theme** for every screen. It follows the system setting, with an
  override in Settings.
- **Token scanner:** a camera QR scan with a paste fallback.

## Tokens

| Token | Light | Dark | Use |
| --- | --- | --- | --- |
| ink | #151412 | #FBF8F3 | Primary text |
| paper | #FBF8F3 | #151412 | Background |
| surface | #FFFFFF | #1F1D1A | Cards |
| bone | #E7E2DA | #3A3733 | Borders, tracks |
| muted | #57534E | #B8B1A7 | Secondary text |
| ember | #C2410C | #FB923C | Primary actions, links |
| spark | #FB923C | #FB923C | Highlights on dark cards |
| good | #15803D | #4ADE80 | Verified states |
| warn | #B45309 | #FBBF24 | Needs a look |
| bad | #B91C1C | #F87171 | Stops and failures |

Check every pairing at WCAG AA or better in both themes. The dark values
are a starting point, not final.

**Type:** Space Grotesk 700 for titles (22 to 28 sp). Inter for everything
else: 15 to 16 sp body, 12 to 13 sp secondary. Bundle both fonts in the app,
with no network font loading.

**Shape and space:** cards 18 to 22 dp radius, buttons fully rounded,
touch targets at least 48 dp, 16 dp screen margins, an 8 dp spacing step.

**Icons:** simple 1.8 dp stroke line icons, never emoji.

**Motion:** only to show cause and effect, for example a card moving from
Updating to Up to date. Respect "remove animations".
