# :core:drivelog — drive-log schema, codec and track math

## Role / responsibility

This module owns the data contract of a recorded drive and nothing else. It defines the schema v1
models (`DriveLog`, `SessionMeta`, `DriveSample`, `MotionSample`, `SyncAnchor`, `SyncAnchorKind`,
`DriveStats`, `DriveLogSummary`, `VehicleProfile`, `TriggerInfo`, `TriggerKind`), the JSON codec and
its validation, the session-id format, the
`DriveLogStore` interface with an in-memory implementation, the ELM327/OBD-II protocol helpers
(`Elm327Protocol`, `Elm327ResponseFramer`, `ObdPid`, `ObdTelemetry`, `ObdPollPlan`,
`ObdPollScheduler`, `ObdAdaptivePlanner`, `ObdSignalCadence`, `commandCost`), the read-only diagnostic probe
(`UdsProbePlan`, `UdsProbeProtocol`, `udsProbeSteps`, `UdsProbeReport` and `UdsProbeReportCodec`), and
the geometry/statistics helpers
(haversine distance, initial bearing, effective bearing, track distance with a GPS-gap rule, and
`DriveStats`/`DriveLog.summary()`). It is plain Kotlin: no Android type, no Compose type, no file
system, no clock. The overlay that renders the video uses the same JSON, so this module is the
contract between the app and the overlay rather than an internal detail of the UI.

## Entry points and public surface

- `DriveLogCodec.encode(log)` / `DriveLogCodec.decode(json)` — the only place that knows the JSON
  shape, the schema version and the validation rules.
- `DriveLogStore` — `list()`, `read(id)`, `save(log)`, `delete(id)`, `readRaw(id)`; the Android file
  implementation lives in `:feature:recording`, this module ships `InMemoryDriveLogStore` for tests
  and previews.
- `DriveLog.stats()` and `DriveLog.summary()` derive the numbers the list and detail screens show.
- `legDistanceMeters(previous, current)` applies the stationary drift rule using reported speed and
  the GPS accuracy radius; `TrackDistance.of(samples, gapMillis)` uses it while keeping gap counting
  independent. `DriveStats.Companion.of(...)` derives the session statistics.
- `SessionIds.newSessionId(...)` produces ids in the `yyyyMMddTHHmmss-xxxx` form used as file names.
- `Elm327Protocol` frames the adapter's ASCII stream (`>` prompt, echo, `SEARCHING...`, `NO DATA`,
  `?`, `7F` negative responses), decodes the standard PIDs, and appends the one-response count hint
  to a mode `01` request (`withResponseCount`); `Elm327ResponseFramer` buffers the chunks a BLE
  notification delivers. Both are pure Kotlin so the framing rules are host-tested; the Bluetooth
  transport lives in `:feature:recording`'s `androidMain`.
- `ObdPollPlan` is the live poll plan: `fast` holds the five driver signals over three controller
  headers, `slow` the housekeeping values on `7DF`, `steps(...)` expands either into the exact
  command order with `ATSH`/`ATCRA` only on a real address change, `decode(...)` turns one answer
  into the telemetry fields it carries, and `commandCost`/`roundCommandCost` price a request or a
  round in the commands the adapter actually sees. `ObdPollScheduler` keeps the slow tick on a fixed
  3 s cadence whatever a fast round costs; `ObdAdaptivePlanner.round(...)` composes each fast round
  from the signals that are overdue inside a nine-command budget (brake, steering and speed first,
  RPM and the pedal riding along in the engine controller's visit, one command each) and
  `observe(...)` backs off a signal that stays silent. A round starts on the controller the adapter is
  already addressed to and takes a controller's queries together, because a second `ATSH`/`ATCRA`
  pair costs more than the queries it would carry. `ObdSlowPollGuard` does the same for the slow
  tick: a housekeeping PID that goes unanswered is retried at 6 s, 12 s, then at most once a minute,
  and one a controller rejects as not implemented (`7F 11`, `7F 12`) is skipped until the next
  connection, while a temporary negative answer (`0x78` responsePending, `0x21`, `0x22`) keeps the
  normal backoff.
- `UdsProbePlan` is the fixed read-only query walk (58 queries over `7DF`, `7C6`, `7D1`, `7D4`, `7D0`,
  `7B3`, `7B0`, `7E0`, `7E1`); `udsProbeSteps(...)` expands it into the exact command order the adapter sees
  (`ATH1`, a pinned `ATSH 7DF`, `ATCRA`, one `ATSH <header>` per controller group, then
  `ATSH 7DF`/`ATCRA`/`ATAR`/`ATH0`). `UdsProbeProtocol.answer(...)` reads a headered answer
  (ISO-TP PCI byte, positive service, `7F` negative code, respondent header) without decoding ECU
  payloads, `UdsProbeProtocol.payloadBytes(...)` extracts framing-agnostic positive payload bytes for
  both `ATH0`/`ATS0` live polling and `ATH1`/`ATS1` probe answers, and `UdsProbeReportCodec` encodes
  the shareable `uds-probe-YYYYMMDDTHHMMSS.json` payload.
- `HyundaiUdsTelemetry` decodes the verified Grandeur IG live UDS and pedal responses (`7D4`/`7DC`
  `220101` steering angle, `7A0`/`7A8` `22B008` brake switch bit `0x10`, `7E0`/`7E8` `014A`
  accelerator pedal raw/normalized %, and `7E1`/`7E9` `2201A0` selector and gear -> `GearSelector`)
  on top of `UdsProbeProtocol.payloadBytes(...)`. The selector rules are the five in-car patterns:
  `[24]=00`+`[26]=F0` is `P`, `[24]=00`+`[26]=F1` is `N`, `[24]=0E` is `R`, and `[24]=01..08` is
  `D{n}` or, with bit `0x01` of `[27]`, `M{n}`; anything else decodes to `null` instead of a guess.
- `UdsDiffProbePlan` is the short two-pass walk (30 queries over `7DF`, `7D1`, `7D4`, `7A0`, `730`,
  `7E0`, `7E1`) that the in-car comparison scan runs twice; `UdsProbeProtocol.positiveResponsePayload(...)` reads
  one answer's value bytes (identifier bytes included, consecutive ISO-TP frames joined) and
  `UdsDiff.compare(...)` aligns two passes by `(header, command)` into `UdsDiffEntry`/`UdsByteChange`,
  while `UdsDiff.uncompared(...)` keeps the queries the diff cannot settle (`NO DATA`, `7F <nrc>`, one
  pass only) so an unsupported PID still shows up in the report.
  `UdsDiffReport`/`UdsDiffReportCodec` carry both raw passes plus the changes and the uncompared list as
  `uds-diff-YYYYMMDDTHHMMSS.json`.
- `OverlayTimelineSampler` interpolates 1 Hz logs into smooth overlay frames, preferring ECU
  `obdSpeedKph` over GPS `speedKph` across interpolation, boundaries, and tunnel hold frames; the
  discrete transmission gear (`gear`) and selector label (`gsel`) ride along unchanged instead of
  being averaged. When the log carries
  the high-rate `motion` timeline, its entry at the frame time supplies the HUD channels (speed, RPM,
  steering, brake, pedal, g) instead of the interpolated ones, and a span with `obdHold` on either
  end is held rather than ramped. An entry older than `MOTION_STALE_AFTER_MILLIS` (2 s) no longer
  speaks for the car: a timeline that stops is an adapter dropout, and the frame goes back to the
  fixes instead of freezing the last reading.

## Dependencies and hierarchy

The module depends only on `kotlinx-serialization-json` and `kotlinx-coroutines-core`, and it applies
the `weft.kmp-library` convention. It depends on no other project module; `:feature:recording` and
`:feature:home` depend on it, so a change here reaches both the recorder and the UI. The parent map
is [the repository AGENTS.md](../../AGENTS.md).

## Rules

- No Android or Compose imports. If a change needs a `Context` or a composable, it belongs in another
  module.
- The schema is a versioned public contract: bump `DRIVE_LOG_SCHEMA_VERSION` in Kotlin and the
  overlay validator (`overlay/src/schema.js`), and update the fixture (`overlay/samples/sample-drive.json`)
  in the same change. The one exception is an additive optional key: the OBD-II fields (`rpm`, `okph`,
  `thr`, `clt`, `load`) were added inside v1 because they are absent without an adapter, every reader
  ignores unknown keys, and a version bump would have made earlier logs unreadable. The same argument
  covers `syncBeepAtMillis`, `syncAnchor`, the per-sample `ohd` hold flag, and the optional `motion`
  array of `MotionSample` entries; each is absent from a log that did not record it, so the shape of
  an older log is unchanged and no reader has to know the new key. The
  session-level `SessionMeta.syncBeepAtMillis` start-slate stamp joined them under the same argument
  (absent without a beep), with `INVALID_TIME_RANGE` guarding both ends of the session window.
- Statistics are deterministic and testable on the host; keep them free of wall-clock access and pass
  timestamps in.
- Keep every declaration `public` only when another module needs it; helpers stay internal.
- The probe is read-only by contract: it may send only mode `01`, `21` and `22` requests. Never add a
  write, actuator-control, routine, coding, session-change (`10`), security-access (`27`) or clear-DTC
  service to the plan, and keep `UdsProbeProtocol.restoreCommands` complete so normal polling gets its
  header-free state back. A probe report is a diagnostic record, not part of the drive-log schema:
  changing it does not touch `DRIVE_LOG_SCHEMA_VERSION` or the overlay.
- Keep tracked content in English, including KDoc.

## Verification

```bash
./gradlew :core:drivelog:testAndroidHostTest
./gradlew :core:drivelog:verifyWeftAgents :core:drivelog:verifyWeftDependencies
```

The tests cover codec round-trips and rejection (including the OBD-II ranges), the ELM327 framing and
PID decoding, session ids, haversine/bearing math and statistics, and the UDS probe plan, command
order/header restoration, positive/negative answer parsing and report serialization.
When the schema changes, also run `cd overlay && npm test` so the JavaScript validator and the Kotlin
codec still agree.
