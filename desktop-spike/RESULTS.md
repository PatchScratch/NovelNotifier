# Results: Chromium inside Compose Desktop

Measured on this machine on 2026-11-29, by running the spike in this directory. Every
number below is copied from a run; `./gradlew run --args="--auto --exit-after=3"` prints
them again into `run/results.txt`.

## The machine, as the run found it

| | |
|---|---|
| Desktop | Linux Mint 22.3, Cinnamon, X11; kernel 7.0.0-44 |
| Display | 1920 × 1080, with text scaling 1.5 and font DPI 144 |
| Graphics | AMD Radeon (Renoir), Mesa, OpenGL 4.6 |
| Java | Temurin 21.0.13. It sees the screen at 96 DPI, scale 1.0 |
| Compose, Kotlin | 1.9.3, 2.4.21, the companion's versions |
| Browser | jcefmaven 152.0.6: CEF 152.0.6, Chromium 152.0.7977.83 |

## Starting Chromium

- The natives are fetched from Maven Central on the first start: about 100 MB packed, **360 MB
  unpacked** into `~/.cache/novelnotifier/desktop-spike/jcef` (`libcef.so` alone is 256 MB).
  First start 24 s; after that 0.3 s.
- **`--no-first-run` is required.** With a profile on disk, Chromium runs its own first-run
  flow, finds nobody to show it to, and the browser process exits with code 28, Chrome's
  `EULA_REFUSED`. jcefmaven reports it as `INITIALIZATION_FAILED`.
- `--disable-popup-blocking` is needed for a `window.open()` without a user gesture to reach
  `onBeforePopup` at all. It is the counterpart of a WebView with multiple windows switched off.
- JDK 16+ needs `--add-opens java.desktop/sun.awt=ALL-UNNAMED` and the exports of `sun.awt`,
  `sun.java2d` and `java.lang` (in `build.gradle.kts`).
- Chromium's process sandbox worked as it is: this kernel allows unprivileged user namespaces,
  and `--no-sandbox` was not needed. A machine without that would need the setuid helper or the
  switch.

## 1. Rendering under Compose: three ways, all measured

| | Windowed | Off-screen, JCEF's component | Off-screen, painted by Compose |
|---|---|---|---|
| How | Compose's `SwingPanel` holds JCEF's canvas, a native window | `SwingPanel` holds JCEF's off-screen component (a JOGL `GLCanvas`) | Each frame Chromium paints is copied into a Skia bitmap and drawn with Compose `Image`. JCEF's canvas sits in a popup-type window parked off-screen |
| Page's `devicePixelRatio` here | **1.5** | 1 | 1 |
| Fits its 979 × 592 surface | **No**: drawn 1.5×, a third cut off | Yes | Yes |
| Compose drawn over it | Hidden behind | Hidden behind | **Shown on top** |
| Input | **None under Compose.** Drawn, but a click does nothing | Java events on the component, which Compose forwards. **Driven with the real mouse and keyboard:** a click focused the page's text field, typed text went in, the wheel scrolled, a second click landed, each at the coordinates aimed at | DevTools `Input.dispatch…`: click, key and wheel reached the page |
| Loads with nothing on screen | No (10 s, still `about:blank`) | **Yes**: 200 in 179 ms, JavaScript and fetch work, 0 frames painted | Yes |

What that means:

- **Windowed mode can't be used under Compose, anywhere.** Compose's surface is a native
  window above the browser's own; the page shows through a transparent part of it, but every
  mouse event lands on Compose, which hands it on as a Java mouse event. JCEF's windowed
  browser listens to nothing in Java, and its native window never sees the event, so a click
  does nothing. (Found by Wayne's hand on 2026-11-29; read afterwards off the native window
  tree and Compose's `dispatchToView`.) Off-screen works because its component does listen in
  Java.
- **Windowed mode can't be used on this desktop either.** JCEF takes a scale of 1.5 from the font DPI
  (144) while its surface is reported in pixels, so the page is laid out for 979 CSS pixels and
  painted at 1.5×. `--force-device-scale-factor=1` is ignored. Nothing on the Java side moves it
  either: `sun.java2d.uiScale` had no effect on Temurin 21 here, and of what was tried only
  `GDK_SCALE` changed Java's scale (tested with 2, which gave 2). On a desktop at 100% scaling
  the two should agree; this one is at 150%.
- **A browser placed with `SwingPanel` is above the Compose surface**, whichever mode: menus,
  sheets and bars drawn by Compose over it do not show. They must go beside the browser, or in
  a window of their own.
- **Off-screen, painted by Compose lifts that limit**, and it is the mode that lets the reader
  have Compose menus over the page. Its price is a copy of each frame, and a host window for
  JCEF's canvas. The canvas has to exist and be showing *somewhere*: JCEF creates and resizes an
  off-screen browser only from its own canvas (a GL resize callback and the canvas's window
  handle). An ordinary window parked at negative coordinates was pulled back to (0,0),
  by the window manager one presumes; a window of type `POPUP`, which the window manager does
  not manage, stays put.
- **A scrape queue needs no window at all**: an off-screen browser created with
  `createImmediately()` loads, runs JavaScript and fetches with nothing on screen.
- Compose itself runs at density 1.0 on this desktop: a 1320 dp window is 1320 pixels, while
  other apps draw at 1.5×. That is a finding for the desktop app, not only for the browser.

Found on the way, and worth keeping: a `HorizontalDivider()` inside a `Row` takes all the width
the row has to offer and left the browser area 0 wide. It took a plain AWT panel in the same
place to show that the cause was the layout, not JCEF. Compose 1.9.3 has no `ImageBitmap`
factory that takes an `IntArray`, so frames go in through `org.jetbrains.skia.Bitmap`.
Chromium's BGRA is Skia's layout on this machine, so nothing is swapped (the blue heading of the
test page came out blue).

## 2. What the WebView scrape queue does, and its counterpart here

All read back from a local echo server that records each request's method, host, fetch
destination, user agent and cookies.

| On Android | Here | Result |
|---|---|---|
| `loadUrl`, `onPageFinished` | `CefBrowser.loadURL`, `CefLoadHandler` | 200 in 85 ms for the local page; status, URL and title observed |
| `evaluateJavascript` with a value | `executeJavaScript`, result returned through `CefMessageRouter` (`cefQuery`) | number, string, object, DOM text, a promise, a throw and `undefined` all came back as JSON, in 1 to 25 ms |
| `setUserAgentString` per host | a header rule in `onBeforeResourceLoad` | the document, its images and its fetches carried the rule's agent — but `navigator.userAgent` and the brands still said what the engine is. **A site can see the two disagree.** |
| the same, properly | `Emulation.setUserAgentOverride` through DevTools, on that one tab | `navigator.userAgent` and every request carried the override. JCEF's future for the call never completes, yet the command takes effect |
| `shouldOverrideUrlLoading` → true | `onBeforeBrowse` returning true | no request reached the server, for a `loadURL` and for a clicked link alike |
| blocking a request | `onBeforeResourceLoad` returning true | the blocked image stayed 0 wide, the blocked script never ran, no request for either |
| several windows off | `onBeforePopup` returning true, then the URL loaded in the same browser | done once, the target showed in the same browser |
| `CookieManager` | one global cookie jar | a second tab on its own client, and a brand-new client, both saw the cookies another set; kept apart per host; listed by name and domain |

So for a site that needs a particular user agent, the DevTools override is the way; and Novel
Updates should get the engine's own, one identity in header and script alike.

## 3. The navigator's host

- **Two host names served from memory**, as Readium's `WebViewServer` does on Android:
  `https://readium_package/` for the publication's resources and `https://readium_assets/` for
  the app's scripts. A `CefResourceHandler` returned from `getResourceHandler` answers them
  without a network or a certificate. The XHTML got a script injected into its `<head>` (as
  `HtmlInjector` does), the page's CSS applied, its image loaded, and a range request was
  answered `206` with `Content-Range: bytes 0-9/205`.
- **The bridge.** In Readium 3.4.0 the page calls a global `Android` object with **11 methods**
  (`R2BasicWebView`), and six of them return a boolean at once: `shouldPreventDefault =
  Android.onTap(…)`. JCEF has no call from a page to Java that returns at once. The injected
  shim gives the page the same object: it answers at once from what it knows (`getViewportWidth()`
  returned 980) and reports the call as a message. All 11 arrived. The other direction,
  Kotlin to the page, is `executeJavaScript`, with the result through the router:
  `readium.findFirstVisibleLocator()` returned a locator.
- What that costs: "did the app handle it natively?" is decided before the app can be asked, so
  on the desktop the answer is always no. For a reader that is nothing lost.

## 4. Memory

Pss read from `/proc/<pid>/smaps_rollup` for this JVM and its children, which is where
Chromium's renderer, GPU and utility processes are. `smem` is not installed.

| | JVM | JVM with Chromium's processes |
|---|---|---|
| Before Chromium | 140 MB | 140 MB, 1 process |
| After start, two blank tabs | 370 MB | 588 MB, 9 processes |
| Tabs in use | 570 MB | 820 MB, 12 processes |
| Six more tabs on a page | 575 MB | 876 MB, 18 processes |
| After closing those six | 578 MB | 823 MB, 12 processes |

Each extra tab on a small page is a renderer of 11 to 22 MB. The GPU process was anywhere from
23 to 382 MB between runs. Closing tabs does not hand memory back at once.

## 5. Novel Updates: three loads, no retry

- First, automated, with that tab hidden behind another: **403**, "Just a moment…", and
  "Performing security verification" for the whole two minutes. Not a fair test, because a
  challenge page can wait while its browser is hidden.
- Then, automated, windowed and on screen with the browser's own user agent
  (`Chrome/152.0.0.0`, Linux): **403**, and the page showed Cloudflare's **interactive** check,
  a "Verify you are human" checkbox, for the whole two minutes. The spike's own probe reported no
  widget, because the checkbox sits in a cross-origin frame the page's document cannot see; the
  screenshot showed it.
- Then, by Wayne's hand, in the off-screen view: **403** first, Cloudflare's **"Verify you are
  human" box**, **he ticked it**, and the **whole of Novel Updates** followed: the latest-updates
  table, the sidebar, its ads, within ten seconds of the challenge page. That is his account of
  it. The browser profile agrees: the clearance cookie and the page's own cookies were created
  at the moment he did.

What is established: **the embedded browser gets Novel Updates in the off-screen view, once a
person ticks the box.** Cloudflare did not clear by itself in any of the three attempts. On the
phone the WebView is let through by itself; here a tick is needed. The lesson: show the page in
the off-screen view, leave the box to the person, and keep the browser profile so the clearance
lasts. How long it lasts was not measured.

The spike never clicked it. A bot check is for a person, and the plan asked for a manual one;
Wayne ticked it himself.

Also from that page's console: it could not play Novel Updates' `video/mp4`, most likely
because this Chromium build has no H.264. Not needed for reading, worth knowing.

## Decisions for Wayne

1. **Which rendering for the desktop app.** Off-screen painted by Compose, which lets Compose
   draw menus and bars over the page and costs a frame copy and an off-screen host window; or
   JCEF's own component, the simplest, with nothing over the browser.
2. **Novel Updates on the desktop.** It works in the embedded browser, in the off-screen view,
   with a person's tick the first time and the browser profile kept after that. That makes the
   desktop independent of the phone for it. The alternative stays: take it from the phone over
   the LAN API, as the companion does today.
3. **How the natives arrive.** Downloaded on first use, 360 MB unpacked per install and nothing
   in the installer; or bundled, about 100 MB packed per platform in the installer.

## What this spike did not test

- Frame rate and scroll smoothness of the Compose-painted mode: a static page gave 7 frames.
- Real mouse and keyboard into windowed mode: none beyond Wayne's finding that it takes no
  input at all, and the reason is read off the window tree. Off-screen was driven with the
  real pointer and keyboard once Wayne handed the desktop over.
- Keyboard focus moving between Compose and the embedded component.
- Pointer events of Compose reaching the browser in the painted mode: the injection was tested
  from code, the wiring from Compose gestures was not built.
- Windows, and a desktop at 100% scaling, where windowed mode should be right.
