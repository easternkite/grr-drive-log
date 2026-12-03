# :core:drivelog — drive-log schema, codec and track math

## Role / responsibility

This module owns the data contract of a recorded drive and nothing else. It defines the schema v1
models (`DriveLog`, `SessionMeta`, `DriveSample`, `DriveStats`, `DriveLogSummary`, `VehicleProfile`,
`TriggerInfo`, `TriggerKind`), the JSON codec and its validation, the session-id format, the
`DriveLogStore` interface with an in-memory implementation, the ELM327/OBD-II protocol helpers
(`Elm327Protocol`, `Elm327ResponseFramer`, `ObdPid`, `ObdTelemetry`), and the geometry/statistics helpers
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
  `?`, `7F` negative responses) and decodes the standard PIDs; `Elm327ResponseFramer` buffers the
  chunks a BLE notification delivers. Both are pure Kotlin so the framing rules are host-tested;
  the Bluetooth transport lives in `:feature:recording`'s `androidMain`.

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
  ignores unknown keys, and a version bump would have made earlier logs unreadable.
- Statistics are deterministic and testable on the host; keep them free of wall-clock access and pass
  timestamps in.
- Keep every declaration `public` only when another module needs it; helpers stay internal.
- Keep tracked content in English, including KDoc.

## Verification

```bash
./gradlew :core:drivelog:testAndroidHostTest
./gradlew :core:drivelog:verifyWeftAgents :core:drivelog:verifyWeftDependencies
```

The tests cover codec round-trips and rejection (including the OBD-II ranges), the ELM327 framing and
PID decoding, session ids, haversine/bearing math and statistics.
When the schema changes, also run `cd overlay && npm test` so the JavaScript validator and the Kotlin
codec still agree.
