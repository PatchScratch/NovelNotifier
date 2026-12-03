# NovelNotifier Roadmap

Status: **v3.4 released (2026-12-03)** · **Desktop Companion 0.3.0 (pre-release)**. This page says where the project stands and what comes next. What each release added is in the [release notes](https://github.com/PatchScratch/NovelNotifier/releases); what the app does today is in the [user guide](docs/USERGUIDE.md).

## Where it stands

- **Novel Updates** — reading lists, series pages, the read marker and list changes written back the way the website does them, search and rankings (with Scribble Hub series filtered out), chapter alerts through your personal feed, cross-device read positions, LAN NU data sync (phone ↔ desktop and Android ↔ Android), and the app updating itself from GitHub Releases.
- **Japanese sites** — Syosetu, Kakuyomu and AlphaPolis, each a workspace with the same layout and the same series-page template as NU; logins, site bookmarks and follows, update notifications on Syosetu and Kakuyomu.
- **Reading** — an extracted-text view with a full-page fallback, offline chapters kept as standard ePubs, a bulk download that resolves chapters through each host's own table of contents so Novel Updates is left alone, and read aloud through three engines.
- **Translation & AI covers with your own key** — paragraph under paragraph, corrections that survive re-translating, per-series prompt, glossary and voices files, machine-translated browsing of the Japanese sites, and AI cover generation on both Android and Desktop.
- **Your own ePub library** — several libraries, import or link, automatic series grouping, shelves (some hidden behind a fingerprint), storage locations and trash-first deleting.
- **Desktop companion (0.3.0 pre-release)** — standalone desktop app + phone remote over LAN (QR pairing, multi-device), opening directly on **This computer's library** (shelves, four sort modes, series merge, trash-first delete, scroll reader, lock-file editor & compare-and-merge) with all four sites (**Novel Updates**, **Syosetu**, **Kakuyomu**, **AlphaPolis**), site reader with offline chapter caching, AI translation & metadata translation, AI cover generation, and unified **Settings** (Appearance, Devices & Pairing, Site sessions, AI, Trash).

## What's next

### One codebase for Android, Linux and Windows

Done on the desktop (companion 0.3.0, Linux AppImage):
- **This computer's library** — shelves, four sort modes, series merge, trash-first delete (with Empty Trash in Settings), scroll reader, correction dialog over chapter translations, per-series prompt / glossary / voices editor, and conflict compare-and-merge.
- **All four web-novel sites** — Novel Updates, Syosetu, Kakuyomu, and AlphaPolis in one hamburger drawer switcher, with Grid/Detailed/List views, shared series detail pages, site reader (`SiteChapterExtractor` + `SiteReaderPane`) with automatic offline chapter caching, AI chapter + metadata translation, per-series translation lock files, and AI cover generation.
- **LAN sync & QR pairing** — QR pairing with multiple phones/desktops, two-way translation/lock-file sync, and NU + JP cover/series data sync from Android devices.

Still to build on the desktop:

1. **The Windows installer** — the Linux build cross-packages a Windows zip; a real installer wants a Windows machine.
2. **Later, each with its own plan:** a paged reader that reuses Readium's JavaScript and CSS inside the embedded browser, the background sync engine with tray notifications and speech, hidden content gating, and a desktop self-updater.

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
