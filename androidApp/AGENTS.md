# :androidApp — Android application shell

## Role / responsibility

This module is the only `com.android.application` project in the repository and the only place that
knows about the Android framework lifecycle. It does not render screens and it does not record: it
hosts the functional core built in `:feature:*` and `:core:*`, wires it through Koin in
`GrrApplication`, and supplies the system entry points Android needs — an Activity, a foreground
service, a manifest-declared Bluetooth receiver, and a `FileProvider` for sharing a session JSON.
Keeping the shell this thin is deliberate: everything that can be unit-tested on the JVM lives in the
other modules, and a change here should be about permissions, intents, notifications or wiring, not
about drive logic.

## Entry points and public surface

- `GrrApplication.onCreate()` is the composition root. It initialises Weft GPS and Bluetooth, creates
  `AndroidLiveActivityPlatform`, installs `LiveActivityPlugin`, starts Koin, builds `DriveRecorder`,
  `AndroidCarLinkSource`, `DriveSessionController`, the file store and the settings store, then starts
  the car link and the controller. A cold process started by a Bluetooth broadcast reaches this
  method before any screen exists.
- `MainActivity` hosts `GrrApp` from `:feature:home`, collects `controller.state`, owns the session
  detail selection, and requests the runtime permissions (fine location, `BLUETOOTH_CONNECT`,
  `BLUETOOTH_SCAN`, notifications).
- `DriveSessionService` holds the `location` foreground-service type, shows the ongoing notification
  with a stop action, and stops itself when the controller reports the session ended. It owns no
  recording state.
- `CarLinkReceiver` receives `HEADSET`/`A2DP` connection-state broadcasts while the app is closed and
  forwards them to `GrrApplication.onSystemCarEvent(...)`, then asks the service to start or notify.
- `ShareLog` writes a session JSON into the cache and shares it through the `FileProvider` authority
  `${applicationId}.fileprovider`.

## Dependencies and hierarchy

This is the top of the dependency graph: it depends on `:feature:home`, `:feature:recording` and
`:core:drivelog`, plus `weft-core`, `weft-gps`, `weft-bluetooth`, `weft-live`, Koin, Compose runtime/UI
and Montage KMP. Nothing depends on it. The module applies the `weft.android-app` convention, which turns
on the dependency allowlist and requires the `GpsPlugin`/`BluetoothPlugin`/`LiveActivityPlugin` installs. The parent map is
[the repository AGENTS.md](../AGENTS.md).

## Rules

- Android framework code belongs here or in an `androidMain` source set, never in `commonMain`.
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
./gradlew :androidApp:assembleDebug
./gradlew :androidApp:lintDebug
./gradlew :androidApp:verifyWeftAgents :androidApp:verifyWeftPlugins :androidApp:verifyWeftDependencies
```

`check` also runs `verifyWeftAgents`, so this module cannot merge without the landmark you are
reading. A manual smoke test needs a phone with Bluetooth and location permission: pair a car head
unit, select it in the settings card, confirm the notification service starts on connection, and
confirm the session is written when the link drops.
