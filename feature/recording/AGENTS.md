# :feature:recording — recorder, trigger policy and car-link source

## Role / responsibility

This module turns "the phone got into the car" into a stored drive. It owns the recorder
(`DriveRecorder`: Weft GPS updates → validated samples → periodic checkpoints → a saved `DriveLog`),
the pure start/stop rules (`CarTriggerPolicy` and `IgnitionStopPolicy`), the orchestration point the UI observes
(`DriveSessionController` and `ControllerState`), the user's recording preferences
(`RecorderSettings` with `SharedPreferencesSettingsStore`), the Android car-link detector
(`AndroidCarLinkSource`), the OBD-II telemetry source (`ObdTelemetrySource` with the Android
`AndroidElm327TelemetrySource`), and the platform-neutral virtual exhaust (ASD) contract and mixer
(`ExhaustPreset`, `ExhaustBandMixer`, `ExhaustGain`, `ExhaustSynth`), and the start slate beep
(`SyncSlatePlayer`, `SyncSlateBeep`). `DriveLiveActivityPresenter` publishes recording lifecycle updates through
Weft's `weft-live` capability. The automatic behaviour is the point of the app, so the decision logic
stays plain Kotlin with injected time, scope and stores; only the Bluetooth/Android plumbing lives in
`androidMain`.

## Entry points and public surface

- `DriveSessionController.start()` loads settings and sessions, subscribes to `CarLinkSource.events`
  and the recorder snapshot, forwards snapshots and finished sessions to `DriveLiveActivityPresenter`,
  and exposes `state: StateFlow<ControllerState>` to `:feature:home`.
- `DriveLiveActivityPresenter` starts, throttles updates to, and ends a platform-neutral live activity;
  it accepts an optional `LiveActivityPlugin` so recorder tests and non-Android callers can omit it.
- `startManual()`, `stopRecording()`, `setAppInForeground(foreground)`, `updateSettings { }`,
  `refreshSessions()`, `deleteSession(id)`, `exportJson(id)`, `clearMessage()` are the actions the
  shell calls.
- `IgnitionStopPolicy` is the pure Kotlin engine-off stop rule: once RPM has exceeded 200 RPM in a
  session, 45 s of zero or absent RPM emits `IgnitionStopDecision.STOP` so the controller ends the
  drive even if the head-unit Bluetooth link stays up in ACC standby.
- Car Bluetooth selection: `ControllerState.carBluetoothDevices` / `carBluetoothPermissionGranted`,
  `refreshCarBluetoothDevices()`, `selectCarBluetoothDevice(device)` and the
  `CarBluetoothDeviceCatalog` interface (`bondedDevices()`, `canReadBondedDevices()`,
  `onCarSelectionChanged()`). `RecorderSettings.selectedCarBluetoothAddress` /
  `selectedCarBluetoothName` persist the choice and `matchesCarBluetoothDevice(...)` is the single
  matching rule; no selection means no automatic start.
- `CarLinkSource` / `CarLinkEvent` / `CarLinkStatus` are the platform-neutral contract;
  `AndroidCarLinkSource` implements it with `HEADSET`/`A2DP` profile broadcasts, a profile-proxy query
  and Weft's BLE scan, filtered to the selected device. The two profiles are tracked as evidence in
  `ClassicCarLinkState` (one profile dropping is not the car leaving, and one connecting never claims
  the other), and a query round becomes `CarLinkProbe.CONNECTED`/`DISCONNECTED`/`UNKNOWN` through
  `CarLinkProbePolicy` — silence is retried, not read as a disconnect.
- `RecorderSettingsStore` (with `InMemoryRecorderSettingsStore`) and `TimeSource` are the seams that
  make the controller testable.
- Retention guard: `applyRetentionAtLaunch()`, `approveRetention()`, `dismissRetentionNotice()` and
  `exportPendingRetention(destinationPath)` wrap `DriveLogStore.enforceRetention` in `retentionPass`,
  which asks `pendingRetention` first and publishes a `ControllerState.retention` notice instead of
  deleting while `RetentionGuardStore.acknowledgedAtMillis()` is `null` (the first pass on an install
  that never agreed). `RetentionGuardStore` is the seam: `SharedPreferencesRetentionGuardStore` in the
  app, `NeverAcknowledgedRetentionGuard` (holds forever) as the default for tests and previews.
- OBD-II: `ObdTelemetrySource` (`status`, `canScan()`, `scan()`, `connect()`, `poll()`, `probe()`,
  `disconnect()`), `ObdStatus`, `ObdAdapterDevice`, `TimedObdTelemetry` and `UdsProbeState` are the
  platform-neutral contract; `AndroidElm327TelemetrySource` implements them over `weft-bluetooth`
  against `Elm327Gatt` (`0xFFF0` service, `0xFFF1` notify, `0xFFF2` write) and runs one tick of
  `core:drivelog`'s `ObdPollPlan` per `poll()`: the fast tick reads steering (`7D4` `220101`), brake
  (`7D1` `22C101`), pedal (`7E0` `014A`), RPM and speed, the slow tick every 3 s (via
  `ObdPollScheduler`) reads coolant, fuel, gear, load and throttle on `7DF` and then the transmission
  selector block (`7E1` `2201A0` → `7E9`) as its last query, and both send `ATSH`
  only when the controller really changes. The controller owns scanning, the persisted selection
  (`selectedObdAdapterAddress` / `selectedObdAdapterName`), a single link-maintenance reconnect loop
  (5 s / 10 s / 15 s backoff while recording, foregrounded, or linked to the car, suppressed on
  explicit disconnect), the fast-tick period (`obdPollIntervalMillis`, 80 ms, measured from the start
  of the round so the round itself is part of the period), and `runUdsProbe()`, and the recorder
  copies the newest reading (including steering, brake, pedal, the slow-tick gear and the selector
  label `gsel`/`gman`) into each sample through its `obdTelemetry` provider.
- The UDS probe is read-only and separate from recording: `runUdsProbe()` pauses the poll job, connects
  the selected adapter when needed, runs `probe()` under the source's operation mutex (so no poll
  command can slip between probe commands), stores the encoded report in
  `ControllerState.udsProbe` (`completed`, `answered`, `total`, `reportJson`, `reportFileName`) and
  resumes polling if a session was recording. `captureUdsDiffBaseline()` / `captureUdsDiffAction()`
  run the short `UdsDiffProbePlan` twice, keep the resting answers in memory, compare the operated
  pass with `UdsDiff.compare`, and publish `ControllerState.udsDiff` (`UdsDiffPhase`, `changedBytes`,
  `changedEntries`, `compared`, `reportJson`, `reportFileName`). A failed probe keeps the previous report and never
  stops, cancels or discards the recording.
- Virtual exhaust (ASD): package `com.easternkite.grrdrivelog.recording.exhaust` defines
  `ExhaustPreset` (4 engine presets + `fromId`), `ExhaustBand` / `ExhaustBandMix` /
  `ExhaustBandMixer` (adjacent-band selection, crossfade weight and clamped pitch ratios),
  `ExhaustGain` (throttle-to-loudness mapping) and the platform contract `ExhaustSynth`.
  `RecorderSettings` persists `exhaustSoundEnabled`, `exhaustPreset` and `exhaustVolume` through
  `SharedPreferencesSettingsStore`. `DriveSessionController` accepts an optional `ExhaustSynth`,
  exposes `ControllerState.exhaust: ExhaustSoundState`, `setExhaustSoundEnabled(enabled)`,
  `selectExhaustPreset(preset)`, `playExhaustTestSweep()`, and simulator exhaust ownership methods
  (`startSimulatorExhaust`, `updateSimulatorTelemetry`, `selectSimulatorPreset`,
  `stopSimulatorExhaust`), starts/stops playback as OBD-II
  connection and fresh readings (≤ 5 s) arrive (guarded while `simulatorActive` is true), and
  collects `ExhaustSynth.playing`.
- Start slate: `SyncSlatePlayer` (`emit()` → `Boolean`) is the platform contract for the 1 kHz 120 ms
  beep that lets a dash-camera video and a log find each other, and `SyncSlateBeep` is its waveform
  (pure Kotlin: 48 kHz mono float, −6 dBFS peak, 10 ms raised-cosine fades). `DriveSessionController`
  accepts an optional `SyncSlatePlayer` and, after `DriveRecorder.start()` returned `true` on either the
  manual or the car-Bluetooth path, plays the beep outside the recorder lock and stamps the request
  instant with `DriveRecorder.attachSyncBeep(atMillis)`. `RecorderSettings.syncSlateEnabled`
  (default on) gates it, `setSyncSlateEnabled(enabled)` persists the toggle, and `SessionMeta.syncBeepAtMillis`
  stays absent whenever no beep was accepted, so a session records normally on a host without audio.
- High-rate motion timeline: `MotionTimeline` keeps one `MotionSample` per adapter reading — the
  reading's own instant, no duplicates, and the g pair derived per reading with its own
  `GForceEstimator` — and `DriveRecorder.collectMotion()` (a `motionSampleIntervalMillis` watch that
  only looks for a new answer) feeds it while a session records. `DriveRecorder.buildLog` writes
  `motion = MotionTimeline.snapshot()` next to the samples, so the overlay and the frame renderer read
  the HUD channels at the poll rate instead of interpolating them across a GPS interval. The timeline
  stops at `MotionTimeline.DEFAULT_MAX_ENTRIES` and loses freshness, never the drive.
- Stationary dropout hold: `DriveRecorder` stamps `DriveSample.obdHold = true` (and
  `MotionTimeline.hold(...)` writes an `obdHold` entry once a second) when the newest adapter reading
  is stale and the car is standing still, carrying a zero speed and pedal and the last RPM measured
  while it stood still. It is a hold, not a measurement: `hasObdTelemetry` for the discard rule
  ignores hold samples, so a parked dropout cannot turn a short automatic session into a kept one.
- Visual start anchor: `BrakeAnchorDetector` (pure Kotlin, clock passed in) watches the ABS brake
  reading for a firm press and release while the car is stationary inside the first two minutes of a
  session, and `DriveSessionController.observeBrakeAnchor()` stamps it with
  `DriveRecorder.attachSyncAnchor(SyncAnchor(BRAKE_RELEASE, …))` once per session. A press shorter
  than 300 ms, a reading that is not fresh, or a car that has started moving never produces an anchor.
- `GpsSampleFilter` rejects fixes with no reported accuracy, holds stationary drift out of the track,
  rejects implausible jumps, exempts jumps after long GPS gaps, and accepts a new anchor after
  repeated rejected jumps. A fix worse than `maxAccuracyMeters` (25 m) but inside
  `approxAccuracyMeters` (200 m) is a coarse (network or fused) fix: while the car reports at least
  `approxMinSpeedKph` of movement it is kept as `KeepApprox` — recorded with `apx` and no leg added to
  the distance — because a tunnel gap tears the route, while a parked or slow car still drops it, which
  is what keeps a 40 m tower fix out of a parked session.
- `SteeringAngleFilter` cleans the MDPS steering reading before it is stamped into a sample: at or
  above 20 km/h a value one `±25.6°` (256-count) tier away from the trusted angle is unwrapped back
  toward it (torn byte pair), and a change faster than the speed allows (60 °/s at 40 km/h and up,
  600 °/s below) repeats the trusted angle until three rejects in a row re-anchor. Below 20 km/h a
  `25.6°` step is kept, because a parking turn really does sweep hundreds of degrees between samples.
  A fold only protects the angle it trusts, so each fold is also checked against the receiver's
  course: when an angle adopted while parking was itself a torn pair, every honest reading a tier
  away from it folds back onto it and nothing re-anchors at 20–60 km/h — the last few fixes are used
  to show that the raw reading explains the recorded heading far better, and the fold is released.
  That evidence window is the newest fixes covering at least 2000 ms, so the 500 ms cadence the
  recorder allows still reaches it, and a release needs the current reading itself to back it: a
  window of honest readings cannot admit a new torn one. Only a fix that reaches the log feeds the
  filter — `GpsSampleFilter.decide` runs first, so a dropped or stationary fix moves neither the
  trusted angle, the reading clock, nor the course window.

## Dependencies and hierarchy

It depends on `:core:drivelog` for the schema, codec and store contract, on `weft-core`, `weft-gps`,
`weft-bluetooth`, `weft-live` and Koin, and on coroutines. `:feature:home` and `:androidApp` depend on it; it never
depends on them. Android types are limited to `androidMain` (`AndroidCarLinkSource`,
`SharedPreferencesSettingsStore`, `SharedPreferencesRetentionGuardStore`, `FileDriveLogStore`). The parent map is
[the repository AGENTS.md](../../AGENTS.md).

## Rules

- `commonMain` stays host-testable: no `android.*` import, no `System.currentTimeMillis()` without
  `TimeSource`, no global coroutine scope.
- A car-link event from a device that is not the selected one must never start, cancel or stop a
  session. The trigger policy enforces this a second time under the Android source filter.
- Automatic sessions are discarded when they are shorter than `discardShorterThanMillis` or moved less
  than `discardShorterThanMeters`; manual sessions are always kept.
- `DriveRecorder` filters fixes before appending them. A fix that reports no accuracy, or one above
  `approxAccuracyMeters` (200 m), is dropped, so a parked phone no longer opens a route with a 40 m
  network-tower fix. A coarse fix inside that band is kept only while the car moves, as an approximate
  anchor that adds no distance (see `GpsSampleFilter`). Once a fix is recorded, a fix while the car
  stands still is held out of the track: the OBD speed is exactly 0, or the reported speed is missing or under `stationarySpeedKph` and the
  leg stays inside the larger of `stationaryDriftFloorMeters` and the fix's accuracy radius. A held
  fix still advances the live duration and speed readout, it just adds no point and no distance. An
  implausible short-gap jump is dropped, repeated jumps re-anchor, and long gaps are recorded without
  spike checking.
- `DriveRecorder.stop()` also stamps `SessionMeta.stopCause` and closes the crash marker. Every
  close-out path names itself (`MANUAL`/`BT_GRACE`/`IGNITION`/`SERVICE_DESTROY`), and the recorder
  writes `files/drive-logs/.active-session.marker` with a 5 s heartbeat for as long as a session runs.
  `SessionRecovery` runs at process start — before the car link and controller start listening — and
  again on a `START_STICKY` restart: it closes a checkpoint a killed process left open at the marker's
  heartbeat with `stopCause = PROCESS_LOST`, and applies the same discard rules as a normal stop. A
  recorder must never close a session without clearing its marker, and recovery must never promote a
  log that already has an end time, nor close a session a live recorder is still writing: it asks
  `isSessionLive` first (the controller's `recorder.isRecording`, true when the state cannot be read)
  and returns without touching the log or the marker while that is true. A marker that was never
  written or is unreadable does not hide its checkpoint — the stored log with no end time is promoted
  on its own — and a write that fails keeps the marker so the next launch retries instead of reporting
  a close that never reached the disk.
- `DriveRecorder` state (`samples`, `current`, `distanceMeters`, `gpsSampleFilter`, `steeringFilter`)
  is only touched inside its `RecorderLock`, because the GPS collector, the checkpoint loop and `stop()`
  run on the multi-threaded app scope; `checkpointLoop()` copies the log under the lock and writes the
  file outside it, and a failed checkpoint or final write is caught so it can never end the process.
- `DriveRecorder.stop()`, `DriveSessionController.stopRecording()` and the service's stop and
  `onDestroy` paths run under `NonCancellable`. The final write is the only place `endedAtMillis` and
  the samples after the last checkpoint are persisted, and the caller is regularly a scope that is
  cancelled in the same breath (the service cancels its scope in `onDestroy`).
- Clearing the car selection must also stop the BLE watch, so a parked car cannot keep a session
  alive through a stale advertisement.
- Telemetry is decoration on top of the track: a failing, absent or slow adapter must never stop,
  cancel or discard a session, and only a reading younger than five seconds reaches a sample. Polling
  runs only while a session records; stopping disconnects so another diagnostic app can take the
  adapter. No identifier, string or comment names an adapter brand — the code speaks `ELM327` and
  `OBD-II` only, and discovery works from the `0xFFF0` service or the user's pick.
- An automatic session that carried OBD telemetry, or that ran with `saveStationarySessions` on, is
  kept with only `stationaryMinimumMillis` (5 s) of recording instead of the 90 s / 500 m drive rule:
  a parked OBD or engine test must be openable afterwards.
- `AndroidCarLinkSource` treats `ACTION_ACL_DISCONNECTED`, `STATE_TURNING_OFF`/`STATE_OFF` and a
  disabled adapter as a disconnect (`acceptAdapterOff()`), because a profile broadcast is not
  guaranteed when Bluetooth switches off while a session records. Those are the only signals allowed
  to clear both profiles at once; a per-profile broadcast clears its own profile only, and a
  presence callback that names no profile is not evidence of a connection.
- The probe sends read-only mode `01`/`21`/`22` requests only, never a write or control service, and
  always finishes its restore walk (`ATSH 7DF`, `ATCRA`, `ATAR`, `ATH0`) so the next poll round sees
  header-free answers again. `probe()` holds the operation mutex for the whole walk and must not be
  called while polling is running.
- The start slate is decoration like telemetry and virtual exhaust: `emit()` is wrapped in
  `runCatching`, a `null` player is always safe, and nothing about recording depends on the beep. The
  stamp is the instant the beep was requested (not when the speaker emitted it), it is taken right
  after `DriveRecorder.start()` so it can never precede `startedAtMillis` unmapped, and `attachSyncBeep`
  clamps or refuses a value outside the session window because the codec and the overlay validator
  reject one.
- Virtual exhaust synthesis is optional decoration like telemetry: `DriveSessionController` wraps
  every `ExhaustSynth` call in `runCatching` so a missing asset or audio error never interrupts
  recording, and a `null` synth is always safe for host tests. Only OBD-II readings younger than
  5 s drive the target RPM/throttle; `ExhaustBandMixer` stays pure Kotlin with pitch ratios clamped
  to `[0.55f, 1.55f]`.
- Keep the module's declared dependencies inside the Weft allowlist; a new library needs a harness
  decision, not a local exception.

## Verification

```bash
./gradlew :feature:recording:testAndroidHostTest
./gradlew :feature:recording:verifyWeftAgents :feature:recording:verifyWeftDependencies
```

The host tests cover the trigger branches, the grace-period timer, discard rules, the controller's
settings/selection flow with fakes, the classic link's per-profile evidence and probe verdicts (and
the end-of-grace re-read that keeps a drive the events had ended), the observation de-duplicator, the
OBD-II selection/scan/poll flow, the sample stamping, the
probe run (polling paused and resumed, report stored, missing selection, failed run keeping the
previous report and the active session), the virtual exhaust mixer math plus controller
playback/preset/test-sweep wiring, the start slate waveform and its controller wiring (beep after the
start, setting off, refused platform call, absent player, one stamp per session). A behaviour change in the car-link source itself needs a phone
test: pair two headsets, select one, and confirm only that one starts and stops a session.
