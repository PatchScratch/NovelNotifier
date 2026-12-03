# NovelNotifier Companion (pre-release, 0.3.0)

Big-screen management app for the NovelNotifier library on your phone —
Linux first, Windows from the same build. The phone stays the **source of
truth**: every change the companion makes goes over your home network to a
small authenticated API on the phone (app ≥ this batch, Settings →
**Desktop companion**), and that API only calls the app's own locked,
gate-tested operations. As a remote control, the companion has no library
logic and no index of its own.

Since 0.2.0 it is also an app of its own: it opens directly on **This
computer's library** (shelves, four sort modes, series merge, trash-first
delete, a reader, corrections to translations), keeps the same translation
lock files as the phone, syncs translations and covers with the phone when
asked, and browses & reads Novel Updates, Syosetu (小説家になろう), Kakuyomu
(カクヨム), and AlphaPolis (アルファポリス) directly via the hamburger drawer's
site switcher (with Grid/Detailed/List views, offline chapter caching, and
AI translation + metadata translation for JP sites). Unified **Settings**
(Appearance, Devices & Pairing, Site sessions, AI Translation, Trash) is
reachable from every workspace. See below.

## What it does (batch 1)

- **Shelves** — create, rename, delete, and see counts; deleting a shelf
  just unshelves its series (nothing is deleted).
- **Series** — searchable, sortable, multi-select list; bulk move
  series to a shelf / unshelve in one action.
- **Series detail** — rename, edit description, move volumes between
  series, merge into another series, remove-from-library or move-to-trash
  (the phone's v3.3 semantics: nothing is permanently destroyed except by
  **Empty Trash in the phone's Settings**, which the companion cannot do).
- **Merge suggestions** — same-key collisions and near-identical names
  (the auto-grouping misses). Suggestions only; **every merge needs your
  confirm** — the companion never merges or deletes on its own.

## This computer's library (in development)

The companion can also read epubs that live on the computer itself, with
no phone involved: **This computer's library** on the connect screen, or
**This computer** in the top bar when a phone is paired.

- **Choose folder…** — every epub directly in that folder is opened once
  and indexed; **Rescan** looks for files added since. The epubs are never
  written to.
- The list shows **series**, grouped by the app's own title rule and
  ordered by volume; a series of several volumes lists its volumes first.
- **Shelves**, as on the phone: the rail lists All series, Unshelved and
  every shelf with its count (click to filter), and a shelf is made,
  renamed and deleted there. A series is shelved from its own page (the ⚑
  button) or several at once through the checkboxes. Deleting a shelf only
  unshelves its series. The rules are the phone's own — `Categories` in the
  shared module — and the index keeps the shelves beside the books.
- The search box filters by series, volume and author names.
- **Translation files…** — the novel-mill style `prompt.txt`,
  `glossary.txt` and `voices.txt`: a global layer and one per picked series,
  the same files in the same layout the phone keeps (`LockFiles`, shared —
  under `~/.novelnotifier-desktop/xlate`). Each change saves its own file,
  whole and at once. Nothing translates on the desktop yet; these are for
  the sync and the translator to come.
- A chapter opens in a scroll reader with **Previous / Next**, and where
  you left each volume is remembered. A chapter the book has a translation
  of shows it under each paragraph; click a translated paragraph to correct
  it — the correction is marked and stands through later translations, the
  phone's own rule (`TranslationSidecar`, shared). Nothing translates on
  the desktop yet: its translations arrive from the phone.
- **Sync now** (with a phone paired) — one round of two-way translation
  sync with the phone: the chapters and lock files changed on each side
  meet through the shared rules, so a correction is never overwritten and
  both sides' glossary lines are kept. What one side cannot take — a book
  it does not have, a site chapter (this computer has none) — is said in
  the status line and left alone; nothing is ever deleted or created by a
  sync. The first sync announces everything this computer already has.
- When a sync keeps an older copy of a lock file beside the newer one
  (two edited prompts), **Translation files…** says so and **Compare…**
  puts the two side by side. The result field starts from what a line
  merge makes of them; save it as you like, or keep the file and discard
  the copy. Either way the copy goes — it was kept for that look — and a
  change here is handed to the phone by the next sync.
- The index is `~/.novelnotifier-desktop/library.json`; the folder is kept
  in the companion's config.

This is in the AppImage since 0.2.0. To run from source instead, the build
needs two artifacts published to `~/.m2` by the app's build first:

```bash
cd readium-jvm && ./gradlew publishToMavenLocal && cd ..
./gradlew :shared:publishToMavenLocal
cd companion && ./gradlew run
```

## The embedded browser

The companion ships without a browser engine. On its first start it
fetches Chromium (about 100 MB from Maven Central; 360 MB unpacked) into
`~/.cache/novelnotifier/companion/`, and a banner at the bottom of the
window says how that is going — the app works meanwhile, and everything
that needs no browser is unaffected. A later version of Chromium comes
the same way, without a new app release. If the download fails, the
banner says so and offers **Try again**.

The browser is the desktop's counterpart of the app's headless WebView:
a page is loaded and read with nothing on the screen, behind the same
`WebSession` interface and the same queue, pacing and Cloudflare rules as
the phone (`SiteClient`, shared). Novel Updates is the first site wired to
it (below).

Developers can see it work without a window:

```bash
python3 -m http.server 8765 --directory some/folder   # a page and a file named "probe"
./gradlew browserCheck --args="$HOME/.cache/novelnotifier/companion http://127.0.0.1:8765/"
```

It loads the page in a hidden browser, prints what came back (title,
User-Agent, a script's value, a fetch) and exits.

## Novel Updates on this computer (in development; in the AppImage since 0.3.0)

**Novel Updates** in the library's top bar opens the phone's own NU
screens, compiled from the same source: the reading list with its covers
and unread badges, a series page (INFO and RELEASES, CHANGE LIST, the read
marker), search, discover, the Lists window, and the site's own login and
list-editor pages. They run on this computer's store and files, in the
embedded browser's cookie jar — the same account, read and written through
the same scrape scripts as the phone.

Where it is thinner than the phone, it says so: tapping a chapter opens the
desktop site reader (extracted text mode with Sepia/Light/Dark themes,
serif/sans, font size, Prev/Next, chapter picker, **Mark read**, and
automatic or manual **Web view** fallback through the embedded browser);
the drawer's **Settings** is a small sheet with the login and logout; the
hidden (18+) unlock is not here yet, though lists already flagged hidden on
this computer stay hidden. The Lists window
offers no Scribble Hub scan; instead, after a list sync, the series whose
page is missing or three hours old are walked one pacing gap apart, at most
once every three hours, so a Scribble Hub series drops exactly as it does on
the phone (the first walk of a long list takes a while: one page read every
ten seconds). The chapter checks and notifications stay the phone's.

**The phone's data first.** On connect — and from **Sync now**, on the line
above the Novel Updates screens — the companion takes the phone's reading
lists, series pages and covers over the network, then gives back the pages
it read fresher itself. Nothing is deleted on either side: the fresher read
wins, releases and equally fresh lists are unioned, and a page one side
lacks is made from the other. The login and the RSS feeds never travel —
each device signs in itself. So a new install asks the site for nothing the
phone already read, and walks only for what is still missing; while the data
is being taken after a connect, the Novel Updates screen waits (with **Use this computer's data instead**, and by itself after
a minute without progress). Every request is capped at 4 MiB and checked
from its header before anything is read; a transfer cut off simply
continues at the next sync. With a phone saved, the companion also tries
once to connect when it starts. It needs a phone app that serves the sync
(`status` reports `nu: 1`); an older one pairs as before.

**First use.** Sign in from the drawer's **Settings → Log in**. The login
page is a real browser page painted inside the window — the app's answer to
the phone's visible WebView. It takes clicks, typing, pasting and scrolling,
and the app's own menus sit over it (checked on a local test page). Novel
Updates will probably show Cloudflare's "Verify you are human" first: the
companion presents itself as what it is, desktop Chromium, and that identity
has no clearance here yet. Tick it yourself; it is kept with the browser
profile. (A phone's identity was tried for a day and taken out: Cloudflare's
check looped on it.)

**Its files**, under `~/.novelnotifier-desktop/`: `list_cache.json`,
`series_cache/`, `covers/` and `prefs.json` — the phone's names and layout,
so a phone backup's caches can be read here.

**Status (2026-12-01):** the painted page is checked; Cloudflare's check was
passed by hand on a fresh profile; and signed in, the site's desktop pages
read through the same scrapers as the phone's — the home list, a series
page, search, discover, the Lists window and the site's own list editor —
with no variant for the desktop. Nothing was written in that check, and the
profile it was made on is deleted. Developers can probe the site with no
window at all:

```bash
./gradlew nuIdentityCheck --args="$HOME/.cache/novelnotifier/companion"
```

It loads the reading-list page, one series page and one search in a hidden
session, through the app's own scripts, and prints what the parsers read
(counts, never a page). It stops at a Cloudflare check — only a person can
pass one. `nuDesktopProbe` does the same for the site's public pages. A
signed-out reading-list page has no list on any layout: only a signed-in
session says whether a scraper reads a layout. The data sync is checked the
same way, with no browser and so no request to the site:

```bash
./gradlew nuSyncCheck --args="<a scratch home> <a 0600 config with the phone's host and token>"
```

It runs the sync twice into the scratch home and prints what each moved —
the second should move nothing. Shred the config afterwards.

## What 0.3.0 changed

- **Novel Updates on this computer**: the phone's own NU screens, from the
  same source, signed in through a page the app paints. On a connect the
  companion first takes the phone's Novel Updates data — reading lists,
  series pages, covers — so the computer asks the site for nothing the phone
  already read (only for what is still missing, at most once every three
  hours); **Sync now** repeats it. The phone's app must be the version that
  carries the data sync (its `status` reports `nu: 1`); an older one pairs as
  before and the companion reads the site itself.
- **Pairing by QR code and several devices**: the connect screen shows a
  code the phone scans (phone: Settings → **Desktop companion** → **Pair a
  desktop**, in the app version that carries pairing), and takes the address
  and token typed as before. One desktop can hold several phones (the device
  menu in the top bar switches, adds and forgets them) and one phone several
  desktops (each has a token of its own, revocable in the phone's Settings).
- The pairing file takes a new shape (several phones); a file from an
  earlier version is read as its one phone and takes the new shape at the
  next save. Close an older companion before starting this one: they share
  one config file.

## What 0.2.0 changed

- This computer's library, the translation files, the correction dialog,
  **Sync now**, compare-and-merge and the embedded browser — all above.
- Requests to the phone say their charset, so a Japanese shelf or series
  name typed here reaches the phone whole. Before 0.2.0 it arrived as `?`.
- The first start downloads Chromium (see above). Close an older
  companion before starting this one: they share one config file.

## Install / run (Linux)

**AppImage is the preferred package** (Wayne, 2026-11-02). Build it with one
command — it runs `packageAppImage` (jlink runtime) and wraps the result
into a portable single-file AppImage with appimagetool:

```bash
cd companion
dev/build-appimage.sh
# → dist/NovelNotifierCompanion-<version>-x86_64.AppImage
```

`chmod +x` and run it, or register a menu entry pointing `Exec=` at it (the
script's repo has the icon at `companion/icon-512.png`). The script needs
`appimagetool` (downloads to ~/.cache if not on PATH) and libfuse2 at
runtime — standard on most desktops.

For development iteration, `./gradlew run` starts the unbundled app faster
than repackaging.

Windows: `dev/build-windows-zip.sh` cross-builds a **windows-x64 zip from
Linux** (jpackage can't produce Windows packages on a Linux host, and CMP
1.9's cross-platform property is ignored): the OS-agnostic app jars with the
Windows skiko native swapped in, a bundled Temurin 21 Windows runtime, and a
`NovelNotifierCompanion.bat` launcher — unzip and run, no Java install
needed. Artifacts cache under `~/.cache/novelnotifier-companion/`. A proper
`packageMsi` still wants a Windows machine.

## Pairing with the phone

On the phone: Settings → **Desktop companion** → enable, then **Pair a
desktop** and point the camera at the QR code the companion shows (or tap
**Type it instead** to enter the text under it). The code works once, for
two minutes, and gives that computer its own token — you can pair several
desktops with one phone and **Revoke** any of them under **Paired desktops**
in Settings. You can also pair several phones with one desktop and switch,
add or forget them from the top bar's device menu.

If a firewall blocks the temporary pairing port, **Type the address and
token instead** pairs the old way with the phone's `http://<ip>:8790`
address and manual pairing token.

The pairing config is saved locally under `~/.novelnotifier-companion.json`
(v2: the list of paired phones, the active one, the library folder and the
Size setting; older single-phone configs migrate automatically; never
synced). With a phone saved, the companion tries once to connect to the
active phone when it starts; a failure is silent and the connect screen
stays.

Writing your own client? The API's JSON is UTF-8 and a request must say so
in its Content-Type (`application/json; charset=utf-8`): the phone's server
reads a body as US-ASCII otherwise, and a Japanese name arrives as `?`.

## Size

The UI is drawn at the desktop's scale. On Linux, Java scales its windows
only in whole steps and, on a desktop that scales its text by a fraction
(Mint at 150%, for one), applies none at all. So the companion reads the
desktop's font DPI itself and scales Compose, which takes any factor. The
**Size** button, on the connect screen and in the main window's top bar,
shows what is in use and offers a fixed factor instead (100% to 250%). The
choice is kept in the config; following the desktop is the default.

## Security model

- Bearer-token auth on every request; tokens are compared constant-time;
  failed attempts are logged on the phone (`LANAPI` tag).
- The server serves only the `/api/v1/…` JSON endpoints and cached cover
  images. It never serves files, never opens an epub for a remote request,
  and cannot empty the trash or delete a library.
- Traffic is plain HTTP scoped to your LAN. If you want it off, toggle the
  switch — the foreground service stops with it.

## Layout

Standalone Gradle build (the Android app's build never sees it). It takes
the app's shared code — parsers, the epub serving, the sync rules — and the
ported Readium parser from `~/.m2`, as `shared-jvm` and `readium-*:3.4.0-jvm1`:

- `src/main/kotlin/…/Model.kt` — mirror of the phone's `/api/v1` JSON.
- `ApiClient.kt` — the whole wire protocol in one file.
- `MergeSuggestions.kt` — pure title-similarity logic (unit-tested).
- `LocalLibrary.kt` — this computer's library: the index, scanning, reading
  through the shared serving, its shelves (tested on built EPUBs).
- `LocalPane.kt` — its screen and the scroll reader.
- `LocalLockFiles.kt` — the translation lock files of this computer's
  library, on the shared `LockFiles` (tested).
- `LocalSync.kt` — the desktop's end of two-way sync with the phone: the
  list of what the phone has not taken, the journal, and the taking of the
  phone's changes by the shared rules (tested against a scripted phone).
- `BrowserEngine.kt` — Chromium for this process: brought up at the start,
  the natives downloaded on the first, its state told to the banner.
- `JcefPlatform.kt` — `WebPlatform`/`WebSession` on the engine: a hidden,
  off-screen browser per site, driven from the Swing thread.
- `BrowserSmoke.kt` — a development check, run only with
  `-Dnovelnotifier.browserSmoke=<url>`.
- `LocalLockPane.kt` — their editor; `LocalComparePane.kt` — comparing and
  merging a conflict copy.
- `Main.kt` — Compose Desktop UI.
- `UiScale.kt` — how large the UI is drawn (unit-tested).
- `src/test/` — contract tests against a fake phone server.
