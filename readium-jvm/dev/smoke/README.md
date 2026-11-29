# Smoke: open real EPUBs with the port

Opens EPUB files with the jars the port published to `~/.m2`, the way the
Android app's `ReadiumEngine` does, and prints their structure: metadata,
reading order, resources, table of contents, what could be read. It never
prints any prose.

```
cd readium-jvm
./gradlew publishToMavenLocal                          # once, and after any change
./gradlew -p dev/smoke run --args=<file>   # <file> holds one path per line
```

`gradlew` is the port's wrapper (`readium-jvm/gradlew`), run with
`-p dev/smoke` so the smoke is built as its own project. It is not part of
`settings.gradle.kts`, so it is never published and never runs in `test`.

Each path may contain spaces and any characters. The output is meant to be
compared with an independent reading of the same book — Python's `zipfile`
and `xml.etree` will do — which is how the port was first checked; see
"Step 9c" in `../PORT.md`.
