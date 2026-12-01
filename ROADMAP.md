# NovelNotifier Roadmap

Status: **v3.3 released (2026-11-30)**. This page says where the project stands and what comes next. What each release added is in the [release notes](https://github.com/PatchScratch/NovelNotifier/releases); what the app does today is in the [user guide](docs/USERGUIDE.md).

## Where it stands

- **Novel Updates** — reading lists, series pages, the read marker and list changes written back the way the website does them, search and rankings, chapter alerts through your personal feed, cross-device read positions, and the app updating itself from GitHub Releases.
- **Japanese sites** — Syosetu, Kakuyomu and AlphaPolis, each a workspace with the same layout and the same series-page template as NU; logins, site bookmarks and follows, update notifications on Syosetu and Kakuyomu.
- **Reading** — an extracted-text view with a full-page fallback, offline chapters kept as standard ePubs, a bulk download that resolves chapters through each host's own table of contents so Novel Updates is left alone, and read aloud through three engines.
- **Translation with your own key** — paragraph under paragraph, corrections that survive re-translating, per-series prompt, glossary and voices files, and machine-translated browsing of the Japanese sites.
- **Your own ePub library** — several libraries, import or link, automatic series grouping, shelves (some hidden behind a fingerprint), storage locations and trash-first deleting.
- **Desktop companion (pre-release)** — drives the phone's library over the home network.

## What's next

### One codebase for Android, Linux and Windows

Done on the desktop (companion 0.2.0, Linux AppImage): a library of its own — a folder of ePubs read as series → volumes → chapters in a scroll reader, with shelves, search and multi-select; the same prompt / glossary / voices editor the phone has, with a screen to compare and merge the conflict copies a sync keeps; the correction dialog over a chapter's translation; **Sync now**, the other end of the phone's two-way sync; and the embedded browser behind the same interface and queue rules as the phone, downloaded on the first start and told as it happens. The parsing, Cloudflare handling, ePub serving, translation and sync logic live in a `shared/` module that both platforms compile.

Still to build on the desktop, in order:

1. **The sites** — Novel Updates first, then the Japanese sites, through the shared series-page template and the hidden browser. **Under way (after 0.2.0):** the NU screens are shared source now — the home list, the series page and its template, search, discover, the Lists window and the three web pages compile for the phone and the desktop from one file each, with the phone's behaviour unchanged and gated — and the desktop's NU pane ran for the first time on 2026-12-01: as far as Cloudflare's check. A phone's identity was tried there for a day and taken out again: the check looped on it, and the engine's own identity is the one that got through (on a fresh profile, with the box ticked by hand). Signed in, the site's desktop pages read through the same scrapers as the phone's — the home list, a series page, search, discover, the Lists window and the site's own list editor — with no variant for the desktop; nothing was written in that check.
2. **A page on screen** — the login screens need a visible browser, painted by the app so menus can overlay it. **Checked on a desktop (2026-12-01)** on a local test page and on Novel Updates' own login page: clicks, typing, pasting and the wheel reach the page, and the app's menu draws over it. Its viewport emulation (150% and 200%) worked on the test page but is off for now — Cloudflare's check looped on everything emulated — so a page on screen reads at 100% under a larger UI.
3. **The Windows installer** — the Linux build cross-packages a Windows zip; a real installer wants a Windows machine.

Later, each with its own plan: a paged reader that reuses Readium's JavaScript and CSS inside the embedded browser, the sync engine with tray notifications and speech, the fingerprint-gated hidden content, and a self-updater.

### On Android

Site consistency and visual polish first, then more of the Japanese web-novel sites — each new site is ported the way AlphaPolis was and rendered through the shared series-page template.

## Reference: Novel Updates endpoints verified live (2026-10-10)

Verified against the live site, logged in through the app's own WebView:

| Capability | Endpoint | Notes |
|---|---|---|
| Autocomplete | POST `/wp-admin/admin-ajax.php` — `action=nd_ajaxsearchmain`, `strType=mobile`, `strOne=<query>`, `strSearchType=series` | HTML rows (`li.search_li_results > a.a_search` with href, image and title; `<span class="search_hl">` marks the match). Autocomplete only — not the full search. |
| Full search | `/series-finder/?sf=1&sh=<term>&sort=sdate&order=desc` | Paged. |
| Lists a series is on | Same AJAX URL — `action=nu_genre_getlists`, `strPostID=<sid>`, `strType` | The user's lists as HTML. |
| Change list | GET `/updatelist.php?sid=<sid>&lid=<listId>&act=move` | Taken from the site's own `moveSeries_genre()`. |
| Discover / rankings | `/series-ranking/?rank=<value>&pg=<n>` | Rank tabs: `popmonth`, `popular`, `week`, `month`, `sixmonths`. |

Dead end: `/series-search/?src=` renders nothing.

The site hides decoy chapter links with CSS — random class names, zero-opacity text, JavaScript-injected traps — so the reader's extraction filters by *computed* styles, never by element presence.

## Decisions on record

- **Distribution** — GitHub Releases (the app updates itself from them) and Obtainium. Google Play is not pursued: its review treats single-site scrapers as repetitive content or impersonation. F-Droid proper and IzzyOnDroid are not pursued either.
- **Offline chapters are standard ePub files**, written by the app and readable anywhere — not a proprietary cache. Bulk download is opt-in per series: a library of over a thousand series must not fill device storage on its own.
- **Backups** go through the system file picker, which already reaches USB, OneDrive, Dropbox and the like; there is no cloud target of the app's own. A backup carries lists, shelves, settings and the library index, never logins.
