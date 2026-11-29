# desktop-spike: Chromium inside Compose Desktop

A spike, not a product. It answers, by running on this machine, what the desktop app can
rely on from an embedded Chromium (JCEF through jcefmaven, Chromium 152) under Compose
Desktop: how it can be drawn and driven, what a WebView's scrape queue needs, what Readium's
navigator needs from its host, how much memory it takes, and whether Novel Updates lets it
in. The answers, with their evidence, are in `RESULTS.md`.

A STANDALONE Gradle build on purpose, like `companion/` and `readium-jvm/`: the Android
app's build never configures this project and vice versa.

## Run it

```
./gradlew run
```

The first start downloads about 100 MB of natives and unpacks 360 MB into
`~/.cache/novelnotifier/desktop-spike/jcef`. The window shows one browser at a time, by
rendering mode, with buttons for each experiment and a log.

Arguments:

| | |
|---|---|
| `--auto` | run every experiment once, write `run/results.txt`, then exit after `--exit-after=<s>` (0 = stay) |
| `--layouts-only` | only the rendering modes, with screenshots into `run/` |
| `--cloudflare` | also load Novel Updates, once |
| `--only=cloudflare` | nothing but the Novel Updates load |
| `--jcef=--no-sandbox,--disable-gpu` | switches handed to Chromium itself |
| `--verbose` | Chromium logs at INFO |

```
./gradlew run --args="--auto --exit-after=3"            # everything, screenshots included
./gradlew run --args="--auto --layouts-only --exit-after=3"
./gradlew run                                            # to try it by hand, including the Cloudflare tick
```

`SPIKE_JVM_ARGS="-D…" ./gradlew run` adds JVM options without editing the build file.

## What is where

| File | |
|---|---|
| `Engine.kt` | Chromium's start-up, a tab with the handlers a WebView gets, JavaScript with a result, cookies, the DevTools input calls |
| `EchoServer.kt` | a local web server that records every request and serves a page exercising each behaviour |
| `NavigatorHost.kt` | Readium's two host names served from memory, and the `Android` bridge the page calls |
| `Experiments.kt` | one function per question, each writing what it measured |
| `Main.kt` | the window |
| `Memory.kt` | Pss from `/proc` |

Screenshots, `results.txt` and the timestamped `spike.log` go to `run/`, which is not kept
in git.

## Things learned the hard way

They are in `RESULTS.md`, under the question each belongs to. The two that stop Chromium
before it starts: `--no-first-run` is required with a profile on disk, and a
`HorizontalDivider()` inside a `Row` starves whatever comes after it.
