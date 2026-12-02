# :feature:recording — recorder, trigger policy and car-link source

## Role / responsibility

This module turns "the phone got into the car" into a stored drive. It owns the recorder
(`DriveRecorder`: Weft GPS updates → validated samples → periodic checkpoints → a saved `DriveLog`),
the pure start/stop rules (`CarTriggerPolicy`), the orchestration point the UI observes
(`DriveSessionController` and `ControllerState`), the user's recording preferences
(`RecorderSettings` with `SharedPreferencesSettingsStore`), and the Android car-link detector
(`AndroidCarLinkSource`). `DriveLiveActivityPresenter` publishes recording lifecycle updates through
Weft's `weft-live` capability. The automatic behaviour is the point of the app, so the decision logic
stays plain Kotlin with injected time, scope and stores; only the Bluetooth/Android plumbing lives in
`androidMain`.

## Entry points and public surface

- `DriveSessionController.start()` loads settings and sessions, subscribes to `CarLinkSource.events`
  and the recorder snapshot, forwards snapshots and finished sessions to `DriveLiveActivityPresenter`,
  and exposes `state: StateFlow<ControllerState>` to `:feature:home`.
- `DriveLiveActivityPresenter` starts, throttles updates to, and ends a platform-neutral live activity;
  it accepts an optional `LiveActivityPlugin` so recorder tests and non-Android callers can omit it.
- `startManual()`, `stopRecording()`, `updateSettings { }`, `refreshSessions()`,
  `deleteSession(id)`, `exportJson(id)`, `clearMessage()` are the actions the shell calls.
- Car Bluetooth selection: `ControllerState.carBluetoothDevices` / `carBluetoothPermissionGranted`,
  `refreshCarBluetoothDevices()`, `selectCarBluetoothDevice(device)` and the
  `CarBluetoothDeviceCatalog` interface (`bondedDevices()`, `canReadBondedDevices()`,
  `onCarSelectionChanged()`). `RecorderSettings.selectedCarBluetoothAddress` /
  `selectedCarBluetoothName` persist the choice and `matchesCarBluetoothDevice(...)` is the single
  matching rule; no selection means no automatic start.
- `CarLinkSource` / `CarLinkEvent` / `CarLinkStatus` are the platform-neutral contract;
  `AndroidCarLinkSource` implements it with `HEADSET`/`A2DP` profile broadcasts, a profile-proxy query
  and Weft's BLE scan, filtered to the selected device.
- `RecorderSettingsStore` (with `InMemoryRecorderSettingsStore`) and `TimeSource` are the seams that
  make the controller testable.
- `GpsSampleFilter` rejects fixes with poor reported accuracy or implausible jumps, exempts jumps
  after long GPS gaps, and accepts a new anchor after repeated rejected jumps.

## Dependencies and hierarchy

It depends on `:core:drivelog` for the schema, codec and store contract, on `weft-core`, `weft-gps`,
`weft-bluetooth`, `weft-live` and Koin, and on coroutines. `:feature:home` and `:androidApp` depend on it; it never
depends on them. Android types are limited to `androidMain` (`AndroidCarLinkSource`,
`SharedPreferencesSettingsStore`, `FileDriveLogStore`). The parent map is
[the repository AGENTS.md](../../AGENTS.md).

## Rules

- `commonMain` stays host-testable: no `android.*` import, no `System.currentTimeMillis()` without
  `TimeSource`, no global coroutine scope.
- A car-link event from a device that is not the selected one must never start, cancel or stop a
  session. The trigger policy enforces this a second time under the Android source filter.
- Automatic sessions are discarded when they are shorter than `discardShorterThanMillis` or moved less
  than `discardShorterThanMeters`; manual sessions are always kept.
- `DriveRecorder` filters fixes before appending them; missing accuracy passes, while an accuracy
  above `maxAccuracyMeters` or an implausible short-gap jump is dropped. Repeated jumps re-anchor,
  and long gaps are recorded without spike checking.
- Clearing the car selection must also stop the BLE watch, so a parked car cannot keep a session
  alive through a stale advertisement.
- Keep the module's declared dependencies inside the Weft allowlist; a new library needs a harness
  decision, not a local exception.

## Verification

```bash
./gradlew :feature:recording:testAndroidHostTest
./gradlew :feature:recording:verifyWeftAgents :feature:recording:verifyWeftDependencies
```

The host tests cover the trigger branches, the grace-period timer, discard rules and the controller's
settings/selection flow with fakes. A behaviour change in the car-link source itself needs a phone
test: pair two headsets, select one, and confirm only that one starts and stops a session.
