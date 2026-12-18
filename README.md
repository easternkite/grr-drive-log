# GRR Drive Log

Drive-log capture and a transparent overlay renderer for the **모닝 그르릉** YouTube channel.

The phone records GPS while driving the Grandeur IG, the car's Bluetooth link starts and stops the
recording automatically, and the PC renders a 60 fps HUD over the dashcam footage with the car's
top-view marker following the route.

```
grr-drive-log/
  androidApp/            Android entry point: Activity, foreground service, Bluetooth receiver, sharing
  core/drivelog/         Drive-log schema, JSON codec, track math, statistics, store contract
  feature/recording/     Recorder, car-link trigger policy, OBD-II source, Android Bluetooth, storage
  feature/home/          Compose HUD screens (recording card, session list, route detail)
  feature/overlay/       Reusable Android + JVM Compose HUD gauges (arc, pedals, steering, mini map)
  build-logic/           Included build with the weft.* convention plugins
  overlay/               Browser preview and headless 60 fps renderer (node + canvas + ffmpeg)
  gradle/                Wrapper and version catalog
  settings.gradle.kts    Builds ../weft as a composite build when present, otherwise the published weft
```

## Build and test

Requirements: JDK 17, Android SDK platform **37.1**, and a Weft checkout beside the repository at
`../weft` (its tree at the tag `release.yml` pins — `0.9.0` — unless you are deliberately testing
another commit). When that checkout is absent the build resolves the published Weft release named by
`weft` in `gradle/libs.versions.toml` (`0.9.0`), so a clean clone builds without one — and the
pull-request gate builds exactly that way;
`-Pgrr.useLocalWeft=true` demands the source layout and fails instead
of falling back. With the checkout present the app consumes `weft-core`, `weft-designsystem-montage`,
`weft-gps`, `weft-bluetooth`, `weft-live` and `weft-navigation` from it through
`includeBuild("../weft")`; nothing has to be published first. The one design system the app installs
is the Montage leaf, so the UI stack is `WeftScaffold`/`WeftText`/`WeftButton`/… from `:weft-core` and
no module declares Montage KMP directly.

```bash
export JAVA_HOME=/workspace/.toolchains/jdk17
export ANDROID_HOME=/workspace/.toolchains/android-sdk

./gradlew :androidApp:assembleDebug                     # debug APK
./gradlew :core:drivelog:testAndroidHostTest            # log schema, ELM327 protocol, UDS probe, track math
./gradlew :feature:recording:testAndroidHostTest        # recorder, filters, trigger policy, OBD, probe
./gradlew :androidApp:verifyWeftPlugins :androidApp:verifyWeftDependencies   # Weft policy checks
```

Verified on 2026-12-04 on the Mac mini (JDK 17, Android SDK 37.1) against Weft main `e3a58ea`:
`./gradlew --no-daemon check :androidApp:assembleDebug :androidApp:lintDebug :androidApp:verifyWeftPlugins
:androidApp:verifyWeftDependencies` → BUILD SUCCESSFUL, 300 actionable tasks (63 executed, 237
up-to-date, 2m 3s); `assembleDebug` produced `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
(53,869,128 bytes, sha256 `872683a4…f490a2`, `versionName 0.2.10`, `versionCode 12`), all 150 host
tests passed (81 in `:core:drivelog`, 68 in `:feature:recording`, 1 in `:androidApp`),
`:androidApp:lintDebug` reported 0 errors and 24 warnings, and `verifyWeftAgents`, `verifyWeftPlugins`
(1 design-system install, 66 composables and 38 previews in `:feature:home`, no preview or wiring
suppressions) and `verifyWeftDependencies` passed for all four modules.
`npx --yes @google/design.md lint DESIGN.md` exits `0` with 0 errors, 3 contrast warnings on Montage's
own button pairings and 1 token-summary info.

That block is the last dated full run. On 2026-12-10 the v0.2.22 audit tree (`09666ad`, the tree that
became `49f7d6e`) ran the host suites on the container toolchain (JDK 21, published `weft` 0.4.4):
174 tests in `:core:drivelog` through `jvmTest` and again through `testAndroidHostTest`, 175 in
`:feature:recording`, all passing. Release notes live one file per tag in `docs/releases/<tag>.md`;
the `Release APK` workflow posts that file's first heading and body as the GitHub Release
(`docs/releases/README.md`).

### Real-time virtual exhaust / ASD (v0.2.11)

While an ELM327 OBD-II adapter is connected (or when the user taps `테스트 사운드` for a 4 s
`1,500 → 5,500` RPM demo sweep), the settings card's `가상 배기음 (ASD)` switch plays a continuous
RPM-synced exhaust note through the phone's media audio route. `AndroidExhaustSynth` streams
22.05 kHz mono float audio from pre-rendered, cycle-aligned loop bands under
`androidApp/src/main/assets/exhaust/`, crossfading adjacent bands and pitch-shifting them with
`ExhaustBandMixer` and throttle loudness from `ExhaustGain`. Four engine presets are bundled and
selectable in the `엔진 선택` bottom sheet (`BMW M52B28 직렬 6기통`, `6.2L 머슬 V8`, `혼다 B18C5 VTEC`,
`스바루 EJ25 박서`).

### In-car diagnostic scan (v0.2.10)

The settings card carries two OBD actions next to the read-only probe:

- `UDS 프로브` — the full plan, 58 read-only queries over `7DF`/`7C6`/`7D1`/`7D4`/`7D0`/`7B3`/`7B0`/`7E0`/`7E1`.
- `기준(정지) 찍기` → `조작(핸들·페달) 찍기` — the short `UdsDiffProbePlan` (30 queries over
  `7DF`/`7D1`/`7D4`/`7A0`/`730`/`7E0`/`7E1`) run twice, once parked and once with the wheel, brake and accelerator
  held; `UdsDiff.compare` reports every payload byte that moved, `UdsDiff.uncompared` names the
  queries the two passes could not compare (`NO DATA`, `7F …`, one pass only), and `비교 결과 공유` hands over
  `uds-diff-YYYYMMDDTHHMMSS.json` with the byte changes plus both raw passes.

## Overlay HUD (video + in-app)

![Overlay HUD preview](docs/overlay-hud-preview.png)

`:feature:overlay` draws the shared Compose Multiplatform telemetry HUD used both in-app (projected
from `LocalWeftTheme`) and for headless 1080p video compositing: a 270° tachometer/speed arc
(`RpmSpeedArcGauge`) with the transmission selector as a chip above the speed (`GearBadge`, `P`/`R`/`N`/`D3`/`M2`
from the TCM block, the `01A4` byte as the fallback), accelerator and
brake pedal bars (`PedalBarsGauge`), a rotating steering wheel
(`SteeringWheelGauge`), a north-up mini route map (`MiniRouteMap`), and the transparent full-frame
`DriveHudOverlay` composer.

```bash
./gradlew :feature:overlay:renderOverlay -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/hud.png --preview-time 36"
./gradlew :feature:overlay:renderOverlay -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --out /tmp/hud.mov --start 36 --end 37"
```

The headless JVM renderer drives `ImageComposeScene` frame-by-frame and pipes raw straight-RGBA
frames directly into `ffmpeg` (`prores_ks`, profile `4444`, `yuva444p10le`) so alpha transparency
is preserved without writing intermediate PNGs; passing `--verify-pixels` runs a fast self-check
confirming straight RGBA byte order and transparent alpha on the host before encoding.

## App icon

The launcher icon is generated with `iconkit-cli` — a Lucide `gauge` (speedometer) symbol on a dark
slate gradient with a cyan foreground, plus an Android 13+ monochrome layer:

```bash
npx --yes github:run-spot/iconkit-cli generate \
  --symbol gauge --set lucide \
  --gradient "#0F172A,#1E293B,135" --fg-color "#38BDF8" \
  --monochrome --preview --platforms android --out iconkit-out
cp -R iconkit-out/android/res/. androidApp/src/main/res/
```

`androidApp/src/main/AndroidManifest.xml` points `android:icon`/`android:roundIcon` at
`@mipmap/ic_launcher`/`@mipmap/ic_launcher_round`; the density PNGs under `mipmap-*` carry the adaptive
background, foreground and monochrome layers as well as the legacy square and round icons.

## What the app does

- **Recording** — `DriveRecorder` subscribes to `weft-gps`, keeps one ordered sample list, checkpoints
  every 15 s so a crash does not lose the drive, and writes a versioned JSON file on stop.
- **GPS filtering** — a fix that reports no accuracy, or one worse than 25 m, is not recorded as a
  position, so the first indoor/network-tower fix (37–46 m in a real parked session) never opens a
  route. A fix between 25 m and 200 m is a coarse (network or fused) fix and is handled by movement:
  while the car reports at least 10 km/h — its own speed or the engine controller's — it is kept as an
  approximate anchor marked `apx` that keeps the route continuous and adds no distance (the tunnel and
  overpass case), and while the car is parked or slow it is dropped exactly as before. Once a fix is
  recorded, a fix while the car stands still is held out of the track instead of being appended: either
  the OBD-II adapter reports 0 km/h, or the fix reports no speed (or under 1.8 km/h) and sits inside the
  larger of 15 m and its own accuracy radius. A held fix keeps the live duration and speed readout
  moving but adds no point and no distance, so a parked hour is a straight line, not a zigzag. A fix
  that implies a jump faster than 300 km/h from the last kept one is still treated as a spike, and gaps
  longer than 30 s (a tunnel) are kept without a spike check. Thirty seconds without a single fix
  re-registers the location listener, and `diag.gps` counts where the stream stalled.
- **Automatic trigger & ignition-off stop** — a car Bluetooth link starts a session; a disconnect
  schedules a stop after a two-minute grace period, a profile re-read every five seconds inside that
  window (and once more at its end) cancels the stop when the link is really still up, and reconnecting
  inside it cancels it as before. The link is tracked per profile: the car counts as connected while
  either the hands-free (`HEADSET`) or the media (`A2DP`) link is up, so a head unit that hands media
  back to the radio does not end the drive, and a profile query that never answers is reported as "no
  answer" (retried three times) rather than as a disconnect. When the engine that was running goes
  quiet (zero or absent OBD-II RPM for 45 s) while the head-unit Bluetooth stays awake in ACC standby,
  `IgnitionStopPolicy` ends the session automatically. Automatic sessions shorter than 90 s or 500 m
  are discarded as false triggers, except one that carried OBD-II telemetry (an engine or diagnostic
  test under the car's own ignition, kept once it lasted 5 s); manual sessions are always kept.
- **Car link detection** — classic `HEADSET`/`A2DP` profile broadcasts plus a profile-proxy query for
  the case where the app opens already connected, with `weft-bluetooth` as a second source: a BLE
  sighting of a device whose name starts with `GRANDEUR` marks the car present, and 45 s without a
  sighting clears it. Every observation carries the profile it was about, so the app never infers one
  profile from the other: a `CompanionDeviceManager` presence callback is re-read against the profiles
  instead of being taken as a connection, and only a profile query that answers empty twice ends a
  link it did not see drop.
- **Background recording** — `DriveSessionService` holds the `location` foreground-service type, and
  the `connectedDevice` type as well when the start came from the car link or a presence callback
  (Android 14 refuses that background start otherwise), plus an
  ongoing notification with a stop action, and a partial wake lock (`grr:drive`, bounded to six hours)
  spans the session so an OEM power manager cannot freeze the process between fixes. The home settings
  card shows whether the app is exempt from battery optimisation and asks for it in one dialog.
  `CarLinkReceiver` is manifest-declared so a Bluetooth broadcast can start the session with no screen
  open, and it ignores broadcasts from any device that is not the selected car. A notification stop, a
  car-link stop, an ignition stop and a service destroy each stamp their own `stopCause` into the log,
  so a closed drive says how it ended.
- **Process-death recovery** — while a session records, the recorder rewrites a marker beside the logs
  (`files/drive-logs/.active-session.marker`) and its header with a heartbeat every 5 s. If the process
  is killed, the next launch (or a `START_STICKY` service restart) closes the checkpoint the dead
  process left open at the last heartbeat, stamps `stopCause: "process_lost"`, and applies the usual
  discard rules — so a cut drive is saved where it really stopped instead of looking like a drive that
  never ended. A marker that was lost does not hide the checkpoint: a stored log with no end time is
  closed on its own. A session a live recorder is still writing is never closed under it.
- **OBD-II & live UDS telemetry** — an ELM327-style BLE adapter (vendor service `0xFFF0`, notify
  `0xFFF1`, write `0xFFF2`) is reset and configured on connect (`ATZ`, `ATE0`, `ATL0`, `ATS0`,
  `ATH0`, `ATAT2`, `ATST 19`, `ATSP6`, with `ATSP0` as the fallback), then polled on two ticks. The
  fast tick repeats every 80 ms and reads the five driver signals — steering (`7D4` `220101`), brake
  (`7D1` `22C101`), pedal (`7E0` `014A`), RPM (`010C`) and speed (`010D`) — over three controller
  headers with one `ATSH`/`ATCRA` pair per group and ELM327's one-response hint (`010C1`) on the
  standard PIDs. Every third second a slow tick swaps in coolant (`0105`), fuel (`012F`), gear
  (`01A4`), engine load (`0104`) and throttle (`0111`) on the `7DF` broadcast plus the transmission
  controller's selector block (`7E1` `2201A0`, answered from `7E9`, the one physical-header query of
  that round), so a missing
  housekeeping PID never stalls a driver round; a slow query that keeps going unanswered is retried
  on a backoff (6 s, 12 s, then once a minute) instead of every tick, and a controller that rejects
  one (`7F …`) is not asked again until the next connection — so an unsupported `01A4` costs one
  timeout a minute rather than one every three seconds. The settings card scans for nearby BLE peripherals —
  every device is listed and the ones advertising the `0xFFF0` service are marked `OBD` — and the
  picked adapter is persisted by address and reconnected automatically (with 5 s / 10 s / 15 s
  backoff) whenever the app is foregrounded, the car is linked, or a session records, unless the user
  explicitly disconnected it. Stopping a session disconnects the adapter so another diagnostic app
  can take it. A slow, absent or failing adapter never ends a recording; its reading is simply left
  out of the sample. The overlay timeline sampler prefers ECU `obdSpeedKph` over GPS `speedKph`
  across interpolation and tunnel hold frames.
- **Sessions** — the home screen shows a live recording card (speed, elapsed time, distance, fix
  count), the session list with distance and top speed, and a detail screen with a north-up route
  preview, statistics, JSON export through the share sheet, and delete.
- **Real-time virtual exhaust (ASD)** — optional `가상 배기음 (ASD)` toggle in the settings card
  synthesizes a continuous engine note synced to live OBD-II RPM and throttle across four bundled
  presets (`BMW M52B28 직렬 6기통`, `6.2L 머슬 V8`, `혼다 B18C5 VTEC`, `스바루 EJ25 박서`), plus a
  4 s `1,500 → 5,500` RPM `테스트 사운드` sweep that runs without an adapter. Audio failures degrade
  gracefully and never interrupt a recording.
- **HUD simulator** — accessible from `HUD 시뮬레이터` in the settings card, renders the full-scale
  `:feature:overlay` `DriveHudOverlay` scaled to screen width and auditions all four virtual exhaust
  presets against either a looping Seoul riverside mock drive (`Mock 주행 재생`) or five manual
  sliders (`엔진 RPM`, `속도`, `엑셀`, `브레이크`, `핸들 조향각`) without connecting to a car.
- **Read-only UDS probe** — while an ELM327 adapter is connected, the settings card offers `UDS
  프로브`. It turns CAN headers on (`ATH1`), clears the receive filter (`ATCRA`), walks the 58
  read-only queries of `UdsProbePlan` — standard OBD (`0100`, `0120`, `0140`, `0111`, `0149`, `014A` on
  `7DF`), cluster/steering/vehicle (`7C6`), ABS/brake (`7D1`, `7D0`), MDPS/steering-angle (`7B3`,
  `7B0`), engine/accelerator (`7E0`) and transmission (`7E1`, including the `22 01A0` selector and
  gear block that stays a candidate once `01A4` answers `NO DATA`) with mode `21`/`22` identifiers —
  and captures
  `(header, command, rawResponse, isPositiveResponse, elapsedMs)` for each answer, including the
  controller address that answered and the `0x7F` negative code when one rejected the request. It then
  restores `ATSH 7DF`, `ATCRA`, `ATAR` and `ATH0` so normal polling keeps working, saves
  `uds-probe-YYYYMMDDTHHMMSS.json` (UTC stamp, schema 1), and shares it through the same
  `FileProvider` share sheet. The probe pauses telemetry polling for its run, never sends a write,
  control or coding service, and never ends a session.

## Drive-log format (schema v1)

```json
{
  "schemaVersion": 1,
  "session": {
    "id": "20261202T053000-7c1a",
    "startedAtMillis": 1796193000000,
    "endedAtMillis": 1796193640000,
    "syncBeepAtMillis": 1796193000018,
    "vehicle": { "name": "Grandeur IG", "markerAsset": "grandeur-ig-marker-black-v2.png" },
    "trigger": { "kind": "car_bluetooth", "deviceName": "GRANDEUR" }
  },
  "syncAnchor": { "kind": "brake_release", "atMillis": 1796193004200 },
  "samples": [
    { "t": 0, "lat": 37.52, "lon": 126.92, "kph": 0, "brg": 47, "alt": 38,
      "rpm": 786, "okph": 0, "thr": 11.8, "clt": 83, "load": 21.2, "gear": 0 }
  ],
  "motion": [
    { "t": 0, "rpm": 786, "okph": 0, "str": 0.4, "apd": 0, "brk": 0, "glat": 0, "glon": 0 },
    { "t": 180, "rpm": 1210, "okph": 6, "str": 0.6, "apd": 12.5, "glat": 0.004, "glon": 0.061 }
  ]
}
```

`t` is milliseconds since `startedAtMillis`, so the overlay never depends on the phone clock. The
codec rejects wrong schema versions, non-monotonic offsets, impossible coordinates, negative speed,
and bearings outside `[0, 360)`.

The five OBD-II keys (`rpm`, `okph`, `thr`, `clt`, `load`) are additive within schema v1: they are
written only when an adapter answered, so a log recorded without one keeps the older shape, and a
reader that does not know them (including the overlay) ignores them. That is why the schema version
does not change and older logs still load. Their ranges are validated too (RPM `0..20000`, throttle
and load `0..100`, coolant `-40..250`).

The transmission is additive the same way, in two keys. The slow tick's `01A4` answer is written as an
integer `gear` (`0` is neutral or park, `1`–`10` a forward gear), and a byte outside that range never
reaches the log or the HUD. The transmission controller's `7E1` `2201A0` block is written as `gsel`,
the selector label the cluster would show — `P`, `R`, `N`, `D1`–`D8`, `M1`–`M8` from byte `[24]`
with the manual bit of `[27]` — plus `gman: true` when the lever sits in the manual gate. A log
recorded without an adapter, or on a car that answers neither query, has no `gear`/`gsel` key at all
and renders exactly as before; a value the car cannot report (a hand-edited file, a torn frame) is
rejected by the codec and ignored by both HUDs. **The Grandeur IG refuses `01A4`** (`7DF NO DATA`,
`7E1 7F 01 12`, 2026-12-09 scan), which is why the selector block is polled: it is the answer that
fills the chip on this car.

The start slate is additive the same way. When the app plays its 1 kHz beep as a session begins, the
session carries `syncBeepAtMillis`: the wall-clock instant the beep was handed to the platform, on the
same clock as `startedAtMillis`. The key is absent when the setting is off, when the host has no
player, when the platform refuses the tone, and for a log written before this feature, so nothing that
reads a log has to change. To line a log up with a dash-camera video, read the beep's onset from the
video's audio track (`beepVideoSec`) and compute
`videoZeroSec = beepVideoSec - (syncBeepAtMillis - startedAtMillis) / 1000`, the video second of log
`t = 0`; the speaker's own playback latency is a per-device constant applied on top of that, not
something the log stores. The codec and the overlay validator reject a stamp outside
`[startedAtMillis, endedAtMillis]`.

The close-out is additive the same way. A session the recorder itself ended carries
`stopCause` — one of `manual`, `bt_grace`, `ignition`, `service_destroy` — and a session a later
process closed after a death carries `process_lost`; both sit on the same clock as
`startedAtMillis`, so a reader can tell a finished drive from a killed one without reconstructing the
window. While a session runs, `heartbeatAtMillis` is refreshed every 5 s and is the last instant the
recorder proved it was alive; a recovered log closes exactly on it. A `stopCause` without
`endedAtMillis`, or a heartbeat outside `[startedAtMillis, endedAtMillis]`, is rejected by the codec,
and both keys are absent in older logs.

`diag.gps` is the recorder's own account of the GPS pipeline: fixes dropped for accuracy (`dropAcc`) or
as an impossible jump (`dropJump`), fixes held out of the track while the car stood still
(`dropParked`), coarse fixes kept as approximate anchors (`approx`), holes in the fix stream longer than
2 s (`gaps`, `gapMillis` — measured on the incoming fixes, so a red light is not a hole), and how often
the listener was re-registered after 30 s of silence (`reacquire`). It is written only when something
was counted, so an ordinary log keeps its shape.

The same block carries what the *writer* had to repair, because a drive that is written down imperfectly
is a fact the next investigation needs: samples brought inside the file's windows as they arrived
(`sanitized`, `clamped`), fixes whose own timestamp stepped back (`tBack`), fixes dropped because their
position was unusable (`dropBad`), writes that failed (`saveFails`), writes that only reached the disk
after the payload was repaired (`repaired`), and samples cut from the end of the body so the session
could be stored at all (`truncated`).

### A write never costs the drive

The codec's validator is the reader's contract: a file whose `t` steps back, whose pedal reads 118 %, or
whose diagnostics are out of order is a file no reader can trust. It used to be the writer's contract too
— `encode` validated, and the write path swallowed the refusal — so one bad value failed every
checkpoint from that second onward and the final write along with them. The 2026-12-13 drive lost two
hours past its last good checkpoint that way.

The contract is now enforced on both sides of the file instead of at the write:

- **At ingress** (`DriveSampleSanitizer`), a value outside its window is brought to the window and counted,
a value that cannot mean anything (`NaN`, an infinite speed) becomes absent, and a fix without a usable
position is dropped. `offsetMillis` is clamped up to the previous sample's instant, so a receiver that
stamps a fix a hair early cannot break the order.
- **At egress** (`DriveLogCodec.encodeForStorage`), a payload the contract rejects is repaired
(`DriveLogRepair`), re-validated, and only then written; if even that fails the body is shortened until it
encodes, and finally the header alone is written. Every step is named in `diag.events` (`save:checkpoint:repaired`,
`save:final:failed`) and counted in `diag.gps`.
- **Every write reports.** A checkpoint or close-out that fails leaves a line in the black box, a counter in
the file that is eventually written, and `RecorderSnapshot.lastSaveFailure` for the screen — instead of
being one of the silent failures the driver only discovered by looking for the drive.

### Sampling: the fix rate and the adapter rate are separate

A location fix arrives once a second or two, which is all a route and a distance need. The HUD does
not live on that clock: interpolating the speed, the brake or the steering between two fixes a second
apart is what made a hard stop or a corner arrive half a beat late in the overlay. So the log carries
two timelines. `samples` stays the GPS track, and `motion` is the adapter's own timeline — one entry
per reading, at the reading's instant, from the rounds the poller runs (see below). Everything in a
`motion` entry is additive inside schema v1, and a log recorded without an adapter simply has no
`motion` array.

The live poll round is composed rather than fixed. `ObdAdaptivePlanner` reads what is overdue inside a
command budget: brake, steering and speed first (150 ms targets), RPM and the accelerator pedal behind
them (300 / 900 ms), and a signal that keeps going unanswered is backed off instead of costing the
round a serial timeout every time. The round also travels by controller: it starts on the address the
adapter is already on and takes every query of a controller it visits, because the second
`ATSH`/`ATCRA` pair that a separate visit costs is more than the RPM and pedal queries it would pay
for. On the reference car a five-signal round was eleven commands and measured 3.6–6.1 Hz; the
nine-command round fits all five signals and is what buys the extra refresh, and each answer is
published as it arrives rather than at the end of the round. The fifteen-command slow tick still
reads coolant, fuel, gear, load and throttle every three seconds.

When the adapter goes quiet while the car stands still, the recorder writes a **hold** instead of a
gap: the sample or motion entry carries a zero speed and pedal, the last RPM measured while the car
stood still, and `"ohd": true`. An overlay or sampler that sees the flag keeps the frame still
instead of interpolating the parked car back up to the next moving value. A hold is re-stated once a
second, and a timeline entry stops standing in for the car two seconds after it was measured: an
adapter that drops out while the car is *moving* leaves no hold — correctly, since the car is not
standing still — and the HUD then follows the fixes instead of freezing the last speed for the rest
of the drive.

### The visual start anchor

The beep is the audio cue; `syncAnchor` is the one the camera sees. Before driving, press the brake
firmly and let go: the brake lamps go out in the picture at the same instant the ABS controller stops
reporting the switch, and the detector stamps that release as
`{"kind":"brake_release","atMillis":…}` once per session. It only arms in the first two minutes, only
while the car is stationary, and only for a press held at least 300 ms, so a traffic stop can never be
mistaken for the mark. `brake_release` is the only kind today; the key is additive and absent when no
mark was made.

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
- **Log retention.** `files/drive-logs/` is pruned by `DriveLogRetention` (`:core:drivelog`), which runs
  after every stop and once per launch. It reads file metadata only, keeps the newest
  `keepNewest = 100` sessions whatever happens, never touches the session the marker points at or a
  file written within six hours, drops anything older than two years, and then trims oldest first until
  the directory holds at most `maxFiles = 500` files and `maxTotalBytes = 500 MiB`. The limits are a
  fixed internal policy, not a setting: no screen exposes them, so what a drive keeps is decided here
  and changed only in a release. The drives feed a video channel, so nothing is deleted before the
  directory actually outgrows them. Each 15 s checkpoint commits a new file in the session’s `.parts` directory.
  After a successful final JSON replacement the parts are removed. Backups are off: `android:allowBackup="false"` plus `res/xml/data_extraction_rules.xml`
  excludes every domain from both cloud backup and device-to-device transfer, because the app's data is
  a GPS trail and the chosen car's Bluetooth address.
- **Retention guard.** Because backups are off, a pruned drive exists nowhere else, so the first pass
  that would delete anything is held: `RetentionGuardStore` (`SharedPreferencesRetentionGuardStore` on
  Android) is empty on an install that has never agreed, and `DriveSessionController.retentionPass`
  then publishes a `RetentionNotice` — count, bytes, and the ceilings that decided them — instead of
  deleting. The home screen shows it above the session list with `백업 내보내기` (a ZIP of exactly the
  sessions the pass would delete, written out of `files/drive-logs/` into `cache/share/`), `정리 실행`
  (a dialog, then `approveRetention`, which records the agreement and runs the pass) and `나중에` (hides
  the card for this session; the files stay and the next pass holds again). Every pass that does delete
  reports it — in the stop message or as a snackbar on launch — so a log never disappears silently. The
  archive is also the app's only whole-directory export path; a session list entry still shares one
  session as JSON.

## Endurance test

Run `GRR_ENDURANCE=1 ./gradlew -Pgrr.useLocalWeft=false :androidApp:testDebugUnitTest --tests '*DriveEnduranceTest'`.
The two eight-hour virtual drives use 1 Hz GPS with 5 Hz or 15 Hz OBD. GPS drops out for
120 seconds at hour one, OBD for 180 seconds at hour three, and both for 300 seconds at hour five.
See `androidApp/build/endurance-{5,15}/` for the exported logs and counts. Bytes are the sum
of committed part lengths plus the final JSON length. They exclude filesystem overhead, marker
updates and physical flash amplification. Virtual time pauses for real host file writes.
Finalization and recovery currently assemble a complete session in memory.
