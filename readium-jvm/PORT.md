# Porting Readium's parser to a plain JVM

`shared/` and `streamer/` here are Readium Kotlin Toolkit 3.4.0 (see
`VENDORED.md`), adapted so they compile and run on a desktop JVM. Android
keeps the official artifacts; this port exists for the desktop app, which
needs Readium's parser (manifest, links, locators, resources, EPUB and
CBZ parsing) but not its Android navigator.

## How it is built

A standalone Gradle build (`./gradlew`), never included from the Android
app's `settings.gradle.kts`. Kotlin/JVM 21, the same JDK the companion
builds with, and the versions Readium 3.4.0 itself was built against
(`gradle/libs.versions.toml`).

```
./gradlew :shared:compileKotlin :streamer:compileKotlin   # build
./gradlew test                                             # Readium's tests and the port's own
./gradlew publishToMavenLocal                              # jars into ~/.m2
./gradlew -p dev/smoke run --args=<list>                   # open real EPUBs; <list> holds one path a line
```

`dev/smoke/` is a consumer like any desktop app would be, and nothing else:
not in `settings.gradle.kts`, not published, not run by `test`.

Coordinates: `org.readium.kotlin-toolkit:readium-shared:3.4.0-jvm1` and
`…:readium-streamer:3.4.0-jvm1` — the upstream group and names, a suffix
that keeps them apart from the Android artifacts.

## The edit list

This is the list the Kotlin compiler gave for the pristine sources
(`:shared:compileKotlin` on the untouched vendored tree): **1,271 errors in
63 of 155 files**. It is the real edit list, in the order the edits were
made. Each step was recompiled before the next began.

| # | Cause (from the compiler) | Files | Fix |
|---|---|---|---|
| 1 | `org.json.JSONObject`/`JSONArray` and their methods — over 500 errors | 30 | No edit. Android ships `org.json` in its SDK; the JVM takes the reference implementation as a dependency. |
| 2 | `timber.log.Timber` — 17 call sites | 11 | No edit. A shim with the same name (`timber/log/Timber.kt`). |
| 3 | `org.xmlpull.v1.XmlPullParser` | 1 | No edit. `net.sf.kxml:kxml2` provides it, as on Android. |
| 4 | `@Parcelize`, `Parcelable`, `@IgnoredOnParcel`, `@TypeParceler`, `Parcel` | 30 | Removed. Android's IPC has no counterpart on the desktop. |
| 5 | `R.string.*` (Android resources) | 2 | Removed from the port. An accessibility display helper for the navigator; nothing in the parser uses it. |
| 6 | `android.net.Uri`, `UrlQuerySanitizer` | 5 | `Url`, `String`, `HttpRequest`: re-implemented on `java.net.URI`. `ContentResolver`, `ContentResource`: removed. |
| 7 | `android.graphics.Bitmap`, `BitmapFactory`, `android.util.Size` | 4 | `Bitmap`, `Decoding`, `CoverService`, `PdfDocument`: re-implemented on `java.awt.image.BufferedImage` and `ImageIO`. |
| 8 | `android.icu.text.*` (`BreakIterator`, `Collator`, `StringSearch`), `android.os.Build` | 2 | Mapped to `java.text`. |
| 9 | `ContentResolver`, `MediaStore`, `Context`, `ComponentCallbacks2`, `Bundle` | 11 | The `content://` resource classes were removed; `MemoryObserver` and `CacheService` lost their Android half; `DefaultPublicationParser`, `ReadiumWebPubParser` and `PdfParser` take no `Context`. |

Five files were removed outright, all Android-only; the pristine commit
`5e4271d` still has them:

| File | Why it is Android-only |
|---|---|
| `accessibility/AccessibilityDisplayString.kt` | Strings from Android resources |
| `accessibility/AccessibilityMetadataDisplayGuide.kt` | Strings from Android resources |
| `util/content/ContentResource.kt` | `content://` URIs |
| `util/content/ContentResourceFactory.kt` | `content://` URIs |
| `extensions/ContentResolver.kt` | `content://` URIs |

They were removed rather than excluded in the build script: a source-set
`exclude` on these files did not reach the compile task's sources under
this Kotlin plugin (checked with an init-script probe), so the script
would have looked right and done nothing.

A sixth file, `util/pdf/PdfDocument.kt`, was removed in the same step and
brought back in step 9. That was a mistake of mine: it is the interface a
PDF engine plugs into, and only one line of it, `cover(context)`, was
Android's.

Each step below records what was actually done and what the compiler said
afterwards.

## Log

- **Pristine:** `5e4271d`, byte-identical to upstream.
- **Build added:** the first compile of the untouched sources gave the list above: 1,271 errors in 63 files.
- **Steps 1–3, no source edits:** `org.json`, `kxml2` and the `Timber` shim as dependencies. 684 errors in 50 files. Nothing about JSON, XML or logging is left in the compiler's list.
- **Step 4, Parcelable removed:** in 30 files — the `@Parcelize`, `@IgnoredOnParcel`, `@TypeParceler` and `@WriteWith` annotations, their imports, `Parcelable` in supertype lists, and the two custom parcelers (`InstantParceler`, `JSONParceler`). A script did the repetitive part; the two leftovers it missed were finished by hand. 485 errors in 25 files.
- **Step 5, Android-only classes removed:** the six files below the table. What referred to them was edited: `DefaultResourceFactory` and `AssetRetriever` take no `ContentResolver`; `InMemoryCacheService` takes no `Context` and registers no component callbacks; `MemoryObserver` keeps `Level` and `onTrimMemory`, and loses the Android adapter. 232 errors in 15 files — from here on, every file left needs real work.- **Step 6, `Url` on `java.net.URI`:** `Url`, `AbsoluteUrl` and `RelativeUrl` now hold a `java.net.URI`. Android's `Uri` keeps a URL as written and edits it one piece at a time through its `Builder`; a new internal helper, `util/RawUrl.kt`, does the same on the raw string (split with the regular expression of RFC 3986 appendix B, replace a piece, put it back together), so a piece that was not edited comes out byte for byte. Encoding and decoding follow Android's `Uri.encode` and `Uri.decode`, read off AOSP's source rather than from memory: the kept set is `A-Z a-z 0-9 _ - ! . ~ ' ( ) *` plus the allowed characters, UTF-8, upper-case hex; a path is cut on `/` before its segments are decoded. `String.kt` uses the same encoder. `HttpRequest.extras` is a `Map<String, Any>` instead of a `Bundle` (`DefaultHttpClient` keeps its redirect count in it). 96 errors in 5 files — only images (step 7) and ICU (step 8) are left.

  Gone from the API: `Uri.toUrl()`, `Uri.toAbsoluteUrl()`, `Uri.toRelativeUrl()` and `Url.toUri()`, since there is no `android.net.Uri` here.

  Four differences from Android, each deliberate:

  | What | Android | Here | Why |
  |---|---|---|---|
  | `normalize()` | `File.normalize()` | Collapses `.` and `..` with `/` as the only separator | `File` follows the platform separator; on Windows the URL would have got backslashes |
  | `Url.query` | Values go through `UrlQuerySanitizer`'s default sanitiser: a space, `"`, `'`, `&`, `%` or a non-ASCII character becomes `_`, and `%XX` is decoded one byte to one character | The decoded value | The KDoc says "decoded". Nothing in `shared` or `streamer` reads this property. |
  | `relativize()` | Android's `java.net.URI` does not add `/` to the base path | The regular JRE's | Readium's own unit tests run on the JRE and expect the JRE's result |
  | `URL.toUrl()`, `URI.toUrl()` | An illegal character is kept (`file:/a b`) | It is percent-encoded (`file:///a%20b`) | `java.net.URI` refuses it; the file is the same |

  Kept as upstream has it, although it looks like a bug: `HttpRequest.Builder.appendQueryParameter()` collects parameters that `build()` never reads, so they are not part of the request. No caller in `shared` or `streamer`; the fix belongs upstream.

  Noted, not changed: `File.toUrl()` encodes the `File`'s own path, so on Windows a URL would carry backslashes as `%5C`. `toFile()` accepts them back, so the two round-trip; this is worth a look when the desktop app opens books on Windows.

- **Step 7, images:** `android.graphics.Bitmap` is `java.awt.image.BufferedImage` and `android.util.Size` is `java.awt.Dimension`, in `Bitmap.kt`, `Decoding.kt` and `CoverService.kt`. No name changed — `decodeBitmap()`, `toPng()`, `coverFitting(maxSize)` — so the API has the shape it has on Android, and the app's `coverJpeg` (`ReadiumEngine.kt`) maps onto it line for line. Decoding is `ImageIO.read`, scaling a bilinear `drawImage`, PNG encoding `ImageIO.write`.

  The plan expected the cover service to "return bytes". It returns the image, as on Android: bytes are one `toPng()` away, and the app encodes JPEG itself.

  Two things measured on this JDK (Temurin 21):

  - Scaling an opaque image with bilinear `drawImage` leaves no dark fringe at the edges, at 1000 → 300 or 1000 → 333. (AWT is known for that fringe; it did not show.)
  - `ImageIO.write(image, "jpeg", …)` returns false for an image that has an alpha channel. Android's `compress(JPEG)` dropped the alpha itself. So a caller that wants JPEG must drop the alpha first, and `scaleToFit` does not add one to an image that had none.

- **Step 8, Android's ICU to `java.text`:** `IcuTextTokenizer` uses `java.text.BreakIterator` with the publication's language. Those are the JDK's rules, not ICU's, so tokens can differ for some languages. The port keeps the class name, so code written against Readium's API does not change. `NaiveTextTokenizer` is the same iterator with the default locale, and `DefaultTextContentTokenizer` always picks the first: the Android-version check is gone.

  `IcuAlgorithm` (`StringSearchService`) is the one class **re-implemented** rather than re-mapped. The JDK has no collation-based substring search, so both strings are folded — decomposed, combining marks dropped, lower-cased, each as the options allow — the folded query is looked up, and an index map turns a hit back into a range of the original text. Whole-word matches are checked against a word `BreakIterator`. This also lifts the FIXME Android had: a case-sensitive search works without diacritic sensitivity.

  `com.ibm.icu:icu4j` (about 14 MB) would give Android's exact rules with an import swap, if search parity ever matters. NovelNotifier uses neither the search nor the tokenizer today.

  **`:shared` compiles. 1,271 errors in 63 files become 0.**

- **Step 9, the streamer:** 66 errors in 6 files, and `:shared:compileKotlin :streamer:compileKotlin` succeeds.

  - `PdfDocument.kt` is back from the pristine commit, with one line ported: `cover()` returns a `BufferedImage` and takes no `Context`. The port ships the **interface** a PDF engine plugs into, not an engine: Android had none either, an app supplies a `PdfDocumentFactory`, and NovelNotifier passes `null` (it opens no PDFs). `PdfParser`, `PdfPositionsService` and `LcpdfPositionsService` are untouched by that.
  - `DefaultPublicationParser`, `ReadiumWebPubParser` and `PdfParser` take no `android.content.Context`; it only reached `InMemoryCacheService.createFactory(context)` and `cover(context)`. **This is an API change**: the Android call in the app, `DefaultPublicationParser(context, httpClient, retriever, null, emptyList())`, is on the JVM `DefaultPublicationParser(httpClient, retriever, null, emptyList())`.
  - `StringExt.kt` drops the Koi library. `sha1()` and `toHexByteArray()` derive the key that de-obfuscates EPUB fonts (`EpubDeobfuscator`), so they had to be exact: read off Koi's bytecode, `sha1` is SHA-1 over the UTF-8 bytes, which `MessageDigest` gives here; the hex string is two characters per byte either way.

- **Step 9b, Readium's own tests on the JVM:** the first run was 661 tests with 8 failures. Now **699 tests run and none fails** — 575 in `shared`, 124 in `streamer`.

  What the tests needed: the Robolectric runner and its import removed from 56 files (it was there to provide a real `org.json`, and the JVM has one on the classpath); `robolectric.properties` gone from both modules; two tests gone with the two accessibility classes removed in step 5; and five tests edited where they held Android classes. `UrlTest` builds `AbsoluteUrl` and `RelativeUrl` from the string; `BitmapTest` and `CoverServiceTest` decode with `ImageIO` and take a `Dimension`; `ZipContainerTest` uses JUnit's `Parameterized`; `ImageParserTest` builds its `AssetRetriever` without a `ContentResolver`.

  Two of Readium's tests needed more than that:

  1. `assertJSONEquals` in `TestUtils.kt` compared the stored number objects, and 7 tests failed on it, all for one reason: the reference library parses a decimal as a `BigDecimal` and Android as a `Double` (below). It compares numbers by value now, which is what JSON equality is.
  2. `IcuTextTokenizerTest`, `tokenizeBySentences`. ICU ends a sentence at a line break and the JDK's iterator does not. `IcuTextTokenizer` now tokenizes each line on its own for the `Sentence` unit, keeping the line terminator with the sentence before it as ICU does. Readium's test passes unchanged.

  Plus 38 tests of the port's own, in four files that say so in their header: `RawUrlTest`, `UrlOnJvmTest`, `IcuAlgorithmTest` (Readium ships none for its search) and `OrgJsonOnJvmTest`. They found a bug of mine: `quoteIllegal` read a `%XX` escape after a non-ASCII character at a byte offset as if it were a character offset. Fixed.

- **The reference `org.json` is not Android's, and no version of it is.** Read off AOSP's source — `JSONObject.java` is the same in `main`, 15, 14 and 13 — and measured against `json-20240303`:

  | | Android | The reference implementation |
  |---|---|---|
  | A decimal | `Double` | `BigDecimal`, in every release since 2023-10 |
  | Key order | That of the document | Its own (`HashMap`) |
  | `toMap()` | No such member. Readium's extension runs, and drops JSON nulls | A member, which **wins over Readium's extension** wherever the call is written `json.toMap()`, and keeps a JSON null as a Java `null` — in what Kotlin reads as a `Map<String, Any>` |

  What was done about each:

  - **Decimals: nothing.** Readium reads numbers through `optDouble` and its kind, which is why its suite passes. A caller on the JVM must do the same, and never cast a value straight from parsed JSON to `Double`.
  - **Key order: nothing.** It matters in one place in Readium: `LocalizedString` takes the first of several translations, so a multi-language title in a JSON manifest may come out in another language than on Android. The app reads EPUB and CBZ, whose titles come from XML.
  - **The shadowing: seven call sites.** `Properties`, `Locator` (twice), `Metadata`, `PublicationCollection`, `ArchiveProperties` and the streamer's `ResourceAdapter` import Readium's extension as `toMapSkippingNulls` and call that. So a JSON null is dropped from `otherProperties`, `otherLocations`, `otherMetadata` and the rest, as on Android, instead of a Java `null` sitting in a `Map<String, Any>`. Readium's own `toMapTest()` alias still reaches the member.

  **This is a decision for Wayne, and it is not settled here.** The app's own `:shared` module already uses the same reference artifact on its JVM side, so its shared JSON code has these three differences from Android too. The options: accept them, reading numbers through `opt*`, never relying on key order and using the alias; vendor AOSP's own `org.json` (five files, Apache-2.0) for the port and `:shared` alike, which is exact, but puts `org.json` on the classpath twice if anything else ever brings the artifact; or turn decimals into `Double` at the app's own parse points.

- **Step 9c, published, and opened with real books.** `./gradlew publishToMavenLocal` installs `readium-shared-3.4.0-jvm1.jar` (1.6 MB) and `readium-streamer-3.4.0-jvm1.jar` (320 KB), each with its sources and POM, under `~/.m2/repository/org/readium/kotlin-toolkit/`. The streamer's POM carries `readium-shared` and the rest, so a consumer needs one line.

  The end-to-end check is `dev/smoke/` (see its README). It calls the port as the app's `ReadiumEngine` does on Android — `AssetRetriever(httpClient)`, `DefaultPublicationParser(httpClient, retriever, null, emptyList())`, `PublicationOpener(…).open(asset)` — and prints a book's structure, never its prose. It ran on four real books from Wayne's own collection, read-only. Each package file was also read independently, with Python's `zipfile` and `xml.etree`, as the reference:

  | Book | The port says | The file says |
  |---|---|---|
  | English light novel, 25 MB | 32 in reading order, 19 resources, 10 contents entries, 2 landmarks; one spine entry has no file | 51 manifest items, 32 spine references; `Text/jln.xhtml` is listed and absent from the zip. The publisher's packaging error, reported correctly. |
  | English light novel, 22 MB | 21, 16 and 18; 3 landmarks; cover 1800 × 2560 | 37 manifest items, 21 spine references, a cover image |
  | Japanese novel with Adobe DRM, 11 MB | 61, 55, no contents | 116 manifest items, 61 spine references; every file but the package description is ciphertext |
  | Japanese fixed-layout manga with Adobe DRM, 42 MB | 162 pages, 3 resources, 162 alternates | 327 manifest items: 162 pages, each with a `fallback` to its image. Readium makes an alternate of a fallback. |

  What was read: every listed resource of all four books and the manga's alternates, 530 files and 102 MB. In the two readable books, every image and stylesheet reference inside the chapters (60 and 56) was resolved against its chapter's URL and read — the reader's path, `ReadiumEngine.bytesByHref`. One image from each was read again by Python straight out of the zip, and the CRC32 of the bytes matched on both, a ZIP32 entry and a ZIP64 entry. Opening took 12 to 158 ms.

  Adobe DRM: the port has no key and returns those files as they are. Metadata and reading order come from the package description, which is not encrypted; the contents are empty because both navigation files are. The app on Android does the same with these books. A desktop library should say so instead of opening a book to garbage: the sniffer already recognises them, as `Specification.Adept`.
