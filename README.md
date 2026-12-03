# GRR Drive Log

Drive-log capture and a transparent overlay renderer for the **모닝 그르릉** YouTube channel.

The phone records GPS while driving the Grandeur IG, the car's Bluetooth link starts and stops the
recording automatically, and the PC renders a 60 fps HUD over the dashcam footage with the car's
top-view marker following the route.

```
grr-drive-log/
  androidApp/            Android entry point: Activity, foreground service, Bluetooth receiver, sharing
  core/drivelog/         Drive-log schema, JSON codec, track math, statistics, store contract
  feature/recording/     Recorder, car-link trigger policy, Android Bluetooth source, file storage
  feature/home/          Compose HUD screens (recording card, session list, route detail)
  build-logic/           Included build with the weft.* convention plugins
  overlay/               Browser preview and headless 60 fps renderer (node + canvas + ffmpeg)
  gradle/                Wrapper and version catalog
  settings.gradle.kts    Includes ../weft as a composite build (Weft main @ e3a58ea)
```

## Build and test

Requirements: JDK 17, Android SDK platform **37.1**, and a Weft checkout at `../weft` (main @
`e3a58ea`). The app consumes `weft-core`, `weft-designsystem-montage`, `weft-gps`, `weft-bluetooth`,
`weft-live` and `weft-navigation` from that checkout through `includeBuild("../weft")`; nothing has to
be published first. The one design system the app installs is the Montage leaf, so the UI stack is
`WeftScaffold`/`WeftText`/`WeftButton`/… from `:weft-core` and no module declares Montage KMP directly.

```bash
export JAVA_HOME=/workspace/.toolchains/jdk17
export ANDROID_HOME=/workspace/.toolchains/android-sdk

./gradlew :androidApp:assembleDebug                     # debug APK
./gradlew :core:drivelog:testAndroidHostTest            # log schema, track math (20 tests)
./gradlew :feature:recording:testAndroidHostTest        # recorder, filters, trigger policy (47 tests)
./gradlew :androidApp:verifyWeftPlugins :androidApp:verifyWeftDependencies   # Weft policy checks
```

Verified on 2026-12-03 on the Mac mini (JDK 17, Android SDK 37.1) against Weft main `e3a58ea`:
`./gradlew check :androidApp:assembleDebug --rerun-tasks` → BUILD SUCCESSFUL, 267 tasks executed, 0
failed; `assembleDebug` produced `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
(53,628,399 bytes, `versionName 0.2.0`), all 67 host tests passed, `:androidApp:lintDebug` reported 0
errors and 21 warnings, and `verifyWeftAgents`, `verifyWeftPlugins` (1 design-system install, 45
composables and 25 previews in `:feature:home`, no preview or wiring suppressions) and
`verifyWeftDependencies` (16 / 3 / 13 / 8 declared dependencies) passed for all four modules.

## What the app does

- **Recording** — `DriveRecorder` subscribes to `weft-gps`, keeps one ordered sample list, checkpoints
  every 15 s so a crash does not lose the drive, and writes a versioned JSON file on stop.
- **GPS filtering** — a fix whose reported accuracy is worse than 50 m is not recorded, a fix that
  implies a jump faster than 300 km/h from the last kept one is treated as a spike, and gaps longer
  than 30 s (a tunnel) are kept without a spike check. While the car is stopped, jitter inside the GPS
  accuracy radius no longer adds distance.
- **Automatic trigger** — a car Bluetooth link starts a session; a disconnect schedules a stop after a
  45 s grace period, and reconnecting inside that window cancels it. Sessions shorter than 90 s or
  500 m are discarded as false triggers (manual sessions are always kept).
- **Car link detection** — classic `HEADSET`/`A2DP` profile broadcasts plus a profile-proxy query for
  the case where the app opens already connected, with `weft-bluetooth` as a second source: a BLE
  sighting of a device whose name starts with `GRANDEUR` marks the car present, and 45 s without a
  sighting clears it.
- **Background recording** — `DriveSessionService` holds the `location` foreground-service type and an
  ongoing notification with a stop action. `CarLinkReceiver` is manifest-declared so a Bluetooth
  broadcast can start the session with no screen open.
- **Sessions** — the home screen shows a live recording card (speed, elapsed time, distance, fix
  count), the session list with distance and top speed, and a detail screen with a north-up route
  preview, statistics, JSON export through the share sheet, and delete.

## Drive-log format (schema v1)

```json
{
  "schemaVersion": 1,
  "session": {
    "id": "20261202T053000-7c1a",
    "startedAtMillis": 1796193000000,
    "endedAtMillis": 1796193640000,
    "vehicle": { "name": "Grandeur IG", "markerAsset": "grandeur-ig-marker-black-v2.png" },
    "trigger": { "kind": "car_bluetooth", "deviceName": "GRANDEUR" }
  },
  "samples": [
    { "t": 0, "lat": 37.52, "lon": 126.92, "kph": 0, "brg": 47, "alt": 38 }
  ]
}
```

`t` is milliseconds since `startedAtMillis`, so the overlay never depends on the phone clock. The
codec rejects wrong schema versions, non-monotonic offsets, impossible coordinates, negative speed,
and bearings outside `[0, 360)`.

## Overlay

![Overlay preview](docs/overlay-preview.png)

[30초 샘플 렌더](docs/sample-overlay.webm) — 1920×1080, 60 fps, VP9 alpha (1,800 frames).

See [overlay/README.md](overlay/README.md). Quick start:

```bash
cd overlay
npm install
npm run sample                                  # generate samples/sample-drive.json
node tools/render.mjs --log samples/sample-drive.json --out out/drive.webm      # transparent VP9
node tools/render.mjs --log samples/sample-drive.json --format prores --out out/drive.mov
npm test
```

## Known limits and next steps

- **No iOS target yet.** The client modules are KMP with an Android target only; an Apple target needs
  a macOS host to compile and was deliberately left out instead of shipping an unbuildable target.
- **The design system is a Weft leaf.** The screens are written against `:weft-core`'s `Weft*`
  components and `LocalWeftTheme` tokens, and the app installs exactly one leaf,
  `run.thespot.weft:weft-designsystem-montage`. Switching to another leaf (Material 3 or MIUIX) is a
  dependency and `install(...)` choice in `GrrAppModule`, not a screen rewrite; the cabin monospace
  readout is the one visual detail that depends on Montage's type scale.
- **Fully annotated dependency graph.** Koin Annotations build the graph (`GrrAppModule` takes the
  `GrrApplication` instance and includes `GrrHomeModule`), so the Koin compiler plugin verifies the
  whole graph at compile time and no file writes the Koin DSL.
- **Device verification.** Auto-start from a Bluetooth broadcast, the foreground-service exemption on
  Android 14+, and GPS behaviour with the screen off need a real phone in the car; the host tests cover
  the policy and recorder logic but not the platform integration.
- **Map background.** The overlay draws the route on a dark card. A real map tile layer (Kakao/Naver)
  would need tile caching for offline rendering.
- **Session list cost.** `FileDriveLogStore.list()` decodes every JSON file; a sidecar summary index is
  the next step once logs grow past a few hundred sessions.
