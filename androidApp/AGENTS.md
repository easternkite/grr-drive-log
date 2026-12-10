# :androidApp — Android application shell

## Role / responsibility

This module is the only `com.android.application` project in the repository and the only place that
knows about the Android framework lifecycle. It does not render screens and it does not record: it
hosts the functional core built in `:feature:*` and `:core:*`, wires it through Koin in
`GrrApplication`, and supplies the system entry points Android needs — an edge-to-edge Activity, a
foreground service, a manifest-declared Bluetooth receiver, and a `FileProvider` for sharing a session
JSON. Keeping the shell this thin is deliberate: everything that can be unit-tested on the JVM lives in
the other modules, and a change here should be about permissions, intents, notifications or wiring, not
about drive logic.

## Entry points and public surface

- `GrrApplication.onCreate()` is the composition root. It initializes Weft GPS and Bluetooth, starts
  Koin with `GrrAppModule(this).module()`, then resolves the `Weft` runtime, the collected
  `List<WeftNavEntry>`, the `WeftNavController`, the stores and the controller before starting the car
  link and the controller. `GrrAppModule` assembles `Weft` from the GPS, Bluetooth, live-activity and
  design-system `WeftContribution` values. Each capability has its own primary type (`GpsWeftContribution`,
  `BluetoothWeftContribution`, `WeftLiveWeftContribution`, `GrrDesignSystemContribution`) so Koin keeps
  all four definitions. `RecorderSettingsHolder` synchronously seeds the selected
  car before a cold Bluetooth broadcast can arrive, even when no screen exists.
- `GrrAppModule` also publishes the process's `AndroidElm327TelemetrySource` (the BLE OBD-II reader
  from `:feature:recording`), `AndroidExhaustSynth` (the real-time `AudioTrack` virtual exhaust
  engine backed by `ExhaustAssetBank` reading `assets/exhaust/<presetId>/`) and `AndroidSyncSlatePlayer`
  (`android/slate/`, the start slate beep: a `ToneGenerator` by default, or `SyncSlateBeep`'s PCM
  samples on a low-latency `AudioTrack` when `Engine.PCM` is selected), handing the OBD source to both
  the recorder and controller, and the exhaust synth and slate player to the controller.
- `MainActivity` calls `enableEdgeToEdge()` before `super.onCreate()`, forwards `onStart()` /
  `onStop()` visibility to `DriveSessionController.setAppInForeground(...)` so the saved OBD-II
  adapter reconnects automatically while the app is open, hosts
  `GrrApp(weft, entries, controller, offsetMillis, hostActions)` from `:feature:home` and implements
  `GrrHostActions` for permission requests, foreground-service starts and JSON sharing (drive log and
  UDS probe report). Navigation owns session selection; the Activity requests runtime permissions
  (fine location, `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`, notifications) but keeps no selected-session
  state.
- `DriveSessionService` holds the `location` foreground-service type (and `connectedDevice` when the
  start came from the car link or a presence callback, which is what Android 14 requires for a
  background start), shows the ongoing notification
  with a stop action, and stops itself when the controller reports the session ended. On the way out
  it posts an end notification on its own channel (`주행 기록 종료 알림`, id 4022) with the saved
  duration/distance/sample summary or the discard reason, so a stop cannot go unnoticed. It owns no
  recording state. It holds `ACCESS_BACKGROUND_LOCATION`, and a refused foreground start (`SecurityException`,
  `ForegroundServiceStartNotAllowedException`) never crashes the process: the service stops itself
  and posts a `주행 기록 종료 알림` channel notice asking for the "always" location grant (id 4023,
  best effort under a denied `POST_NOTIFICATIONS`).
- `CarLinkReceiver` receives `HEADSET`/`A2DP` connection-state broadcasts, `ACL_DISCONNECTED` and
  `ACTION_STATE_CHANGED` while the app is closed and forwards them to
  `GrrApplication.onSystemCarEvent(connected, name, address, profile)` / `onSystemBluetoothOff()`, then
  asks the service to start or notify. The profile is forwarded, never folded into one boolean, and the
  receiver only starts the service when the observation was about the selected car.
- `ShareLog` writes a session JSON or a probe report JSON into the cache and shares it through the
  `FileProvider` authority `${applicationId}.fileprovider` (both use the `share/` cache path).

## Dependencies and hierarchy

This is the top of the dependency graph: it depends on `:feature:home`, `:feature:recording` and
`:core:drivelog`, plus `weft-core`, `weft-designsystem-montage` (the one design system the app
installs), `weft-gps`, `weft-bluetooth`, `weft-live`, Koin core and annotations, the Koin Compiler
Plugin, and Compose runtime/foundation/UI. It does not declare Montage KMP, Compose Material or
Compose Material 3; `weft-navigation` and the AndroidX Navigation 3 artifacts arrive through
`:feature:home`. Nothing depends on it. The module applies the `weft.android-app` convention, which
turns on the dependency allowlist; capability plugins and the design system are installed through their
`WeftContribution` values. The parent map is [the repository AGENTS.md](../AGENTS.md).

## Rules

- Android framework code belongs here or in an `androidMain` source set, never in `commonMain`.
- The Koin graph is fully annotated. `GrrAppModule` takes the process `GrrApplication` as a constructor
  parameter, publishes it with one `@Single` definition, and includes `:feature:home`'s module with
  `@Module(includes = [GrrHomeModule::class])`. No file writes a Koin DSL module and none carries a
  `WEFT_ALLOW_MANUAL_KOIN_DSL` opt-out; keep it that way, and keep the module instance the only way
  Android objects enter the graph.
- Give every `WeftContribution` its own primary type and let the single `weft(...)` definition inject
  all of them (`Weft(listOf(gps, bluetooth, live, designSystem))`). Never declare two `@Single`
  definitions that both return `WeftContribution`: Koin keeps one definition per primary type and
  qualifier, so the later one replaces the earlier ones — that silently dropped GPS, Bluetooth and
  live activity and crashed v0.2.0 on launch with `MissingWeftPluginException`. Do not install
  capabilities or the design system through a second registry or a direct `Weft { }` app graph.
  Exactly one design system is allowed, and it is the Montage contribution.
- Keep `MainActivity` as the Android adapter for `GrrHostActions`; screen routing and selected-session
  state belong to the feature's Navigation 3 graph.
- The application id is `com.easternkite.grrdrivelog`; the debug keystore is checked in because the
  build environment has no writable `~/.android`. Never add release signing material.
- `debugImplementation` of `org.jetbrains.compose.ui:ui-tooling` exists only so layoutlib can inflate
  `@Preview` screens; it must not become a release dependency.
- A new system entry point means a manifest declaration, a permission review, and a note in
  `WEFT.md` if it deviates from the generated harness.
- Keep strings that the user reads in Korean; keep code, comments and docs in English.

## Verification

Run from the repository root:

```bash
./gradlew :androidApp:testDebugUnitTest
./gradlew :androidApp:assembleDebug
./gradlew :androidApp:lintDebug
./gradlew :androidApp:verifyWeftAgents :androidApp:verifyWeftPlugins :androidApp:verifyWeftDependencies
```

`check` also runs `verifyWeftAgents`, so this module cannot merge without the landmark you are
reading. `verifyWeftPlugins` scans 10 files, reports the one design-system install and no wiring
findings. A manual smoke test needs a phone with Bluetooth and location permission: pair a car head
unit, select it in the settings card, confirm the content clears the status bar and gesture bar, confirm
the notification service starts on connection, and confirm the session is written when the link drops.
`GrrAppStartupTest` boots `GrrApplication` under Robolectric, so a missing Koin definition, a dropped
Weft capability or an unregistered navigation route fails the build instead of the phone.
