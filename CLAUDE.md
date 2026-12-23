# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

HAgraphs is a single-module Android app (`app/`, package `nl.zencode.hagraphs`) that shows Home Assistant sensor history in home screen widgets. Kotlin, Jetpack Compose for the app's screens, WorkManager for refreshes. minSdk 29, target/compile SDK 37. There is no DI framework, no database and no networking library: dependencies are deliberately minimal (see `gradle/libs.versions.toml`).

## Commands

```sh
./gradlew assembleDebug              # APK at app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest          # JVM unit tests (app/src/test)
./gradlew connectedDebugAndroidTest  # instrumented tests on a device/emulator (app/src/androidTest)

# A single test
./gradlew testDebugUnitTest --tests "nl.zencode.hagraphs.ChartLogicTest.valueAxisFitsTheDataWithRoundTicks"
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=nl.zencode.hagraphs.DeviceTest
```

On Windows use `gradlew.bat` (or `./gradlew` from Git Bash).

## Testing split

Local unit tests run against Android stubs, so anything touching `org.json`, `android.util.JsonReader`, `Store`, or the keystore must go in `DeviceTest` (instrumented). Pure logic (axis ticks, time ticks, `Downsampler`, URL normalization) goes in `ChartLogicTest`. `DeviceTest` also spins up a local `ServerSocket` to exercise `HaClient` against fake HTTP responses.

## Architecture

Data flows one way: **WorkManager → HaClient → Store → WidgetUpdater → RemoteViews**. Widgets are never drawn from the network directly; they always render what is stored, which is what lets them keep showing the last graph when Home Assistant is unreachable.

There are two widget kinds (`WidgetKind`): a **graph** and a **meter** (latest value of one entity). Both are fetched, stored and scheduled identically (same `GraphData`). They differ in the bitmap (`chart/Format.kt` `renderWidget` picks `ChartRenderer` or `MeterRenderer`) and the layout: `widget_meter.xml` puts the title on its own row below the header, with the same view ids as `widget_graph.xml`. A widget's kind is not stored: it follows from its provider class (`WidgetUpdater.kind`). A graph is drawn *compact* (`widget_graph_compact.xml`, only the lines, no refresh button) when `WidgetUpdater.isCompactSize` says it is too low, judged by its portrait size; resizing switches layouts. `SmallGraphWidgetProvider` is the same graph kind, only with a 2×1 initial size. `MeterWidgetProvider` subclasses `GraphWidgetProvider`, and the refresh broadcast always goes to `GraphWidgetProvider`. Use `WidgetUpdater.widgetIds` to get widgets of every kind.

- `data/HaClient.kt` — minimal REST client over `HttpURLConnection`. Streams JSON with `JsonReader` and downsamples history on the fly (`Downsampler`, ~400 buckets) so 7-day histories stay small. Throws `HaException` whose message is shown to the user verbatim in the widget. Redirects are intentionally not followed (would leak the token). If `/api/states` fails server-side, it falls back to a `/api/template` query.
- `data/Store.kt` — all persistence: one SharedPreferences file (`url`, encrypted `token`, `widget_<id>` JSON config, `failure_<id>`) plus `graph_<id>.json` via `AtomicFile`. The token is AES-GCM encrypted with an AndroidKeyStore key. Saving a config deletes the old graph and failure.
- `data/Models.kt` — `WidgetConfig` (incl. `MAX_ENTITIES`, `RANGES`, `REFRESH_OPTIONS`), `GraphData`/`Series`/`Point`. A `NaN` point value means "unavailable" and breaks the line.
- `widget/RefreshWorker.kt` — one unique periodic work per widget (`periodic_<id>`) at the widget's own interval, plus one-time `refresh_<id>` for the refresh button. No network constraint on purpose (a LAN-only HA server doesn't count as "connected" to Android). After fetching it re-reads the config and drops the result if the widget changed or was removed meanwhile. `RefreshWorker.refresh` fetches full history only if the stored one is older than 15 min; otherwise it fetches just the current states (`HaClient.currentValues`) and appends them (`GraphData.advance`).
- `widget/FastRefreshReceiver.kt` — intervals under 15 min (`WidgetConfig.isFast`, meters only) use a chain of exact, non-wakeup `RTC` alarms (needs the user-granted `SCHEDULE_EXACT_ALARM`; falls back to inexact). The widget's periodic work still runs every 15 min and re-arms the chain, since alarms don't survive reboots. Intervals are stored in seconds (`refreshSeconds`; older configs stored `refreshMinutes`).
- `widget/GraphWidgetProvider.kt` — `onUpdate` only redraws and schedules; it must **not** enqueue a refresh, because WorkManager one-time work can itself trigger `APPWIDGET_UPDATE`, causing an infinite loop.
- `widget/WidgetUpdater.kt` — builds `RemoteViews` (layout `widget_graph.xml` or `widget_meter.xml`, per kind). The chart is a `Bitmap` from `chart/ChartRenderer`. On API 31+ it renders both a light and a dark bitmap and passes both via `setIcon` so the launcher switches on dark-mode toggle. Bitmap density is scaled down to stay under the system's RemoteViews memory budget. `chartSizeDp` subtracts each layout's header, title and padding — keep them in sync.
- `chart/` — `ChartRenderer` draws onto a Canvas; entities with different units get separate stacked panels sharing one time axis. `MeterRenderer` draws an arc, or a bar when the space is more than 3× wider than high, scaled to the size given. `Ticks.kt` holds the pure axis/tick math, including `meterScale` (round ends over the period's values, snapping to 0 when near and to 0–100 for `%`).
- `ui/` — `MainActivity` (connect/disconnect, list and pin widgets), `WidgetConfigActivity` (the `APPWIDGET_CONFIGURE` activity, with `ConfigModel` view model and a live preview using the same `ChartRenderer`), `ConnectForm` shared by both. `Theme.kt` also holds the range/interval label helpers.

Android 17+ needs the `ACCESS_LOCAL_NETWORK` runtime permission to reach a server on the home network; cleartext HTTP is allowed via `res/xml/network_security_config.xml`.
