# :feature:overlay — reusable Compose HUD components

## Role / responsibility

This module owns the stateless Compose Multiplatform telemetry HUD components shared between the
Android app and the JVM Desktop video overlay renderer: the steering wheel gauge, accelerator/brake
pedal bars, 270° tachometer/speed arc, north-up mini route map, and full-frame `DriveHudOverlay`
composer, along with pure-Kotlin telemetry formatters and aspect-preserving route projection.

Because `run.thespot.weft:weft-core` (and the Montage design-system leaf) publishes no JVM target,
this module exposes its own small token contract (`OverlayHudTheme` / `LocalOverlayHudTheme`) as a
**projection** of the Weft / `DESIGN.md` semantic roles, never as a second design system. Desktop
callers render with `OverlayHudDefaults.theme`, while Android callers project the active
`LocalWeftTheme.current` onto the exact same contract via `OverlayHudTheme.fromWeft(...)`.

The headless JVM renderer CLI in `jvmMain` drives `DriveHudOverlay` frame-by-frame through
`ImageComposeScene` into a single preview PNG or directly into an `ffmpeg` Apple ProRes 4444
(`yuva444p10le`) pipe with preserved alpha and no intermediate PNG files.

## Entry points and public surface

- `OverlayHudTheme`, `OverlayHudColors`, `OverlayHudTypography`, `OverlayHudSpacing`,
  `OverlayHudShapes`, `OverlayHudDefaults`, `LocalOverlayHudTheme`, and `ProvideOverlayHudTheme`
  (`commonMain`) — token contract and single home for every literal colour, `Dp`, and text size in
  the module.
- `OverlayHudTheme.Companion.fromWeft(theme: WeftTheme)` (`androidMain`) — pure bridge mapping
  `LocalWeftTheme.current` onto `OverlayHudTheme` without introducing a Compose dependency on the
  design-system leaf.
- `formatSpeedKph`, `formatRpm`, `formatSteeringDegrees`, `formatPercent`, `formatGear`,
  `formatGearSelector`, `formatElapsed` (`OverlayFormat.kt`) — deterministic pure-Kotlin readout
  formatters. `formatGearSelector(selector, gear)` prefers the `gsel` label (`P`/`R`/`N`/`D3`/`M2`),
  falls back to the `01A4` byte, and ignores a label the car cannot report.
- `RoutePoint` and `normalizeRoute(samples, inset)` (`RouteProjection.kt`) — north-up,
  `cos(meanLatitude)`-scaled route projection into `[0, 1] x [0, 1]`.
- `FollowMapDefaults`, `RouteFix`, `MapTileImage`, `MapTileSource`, `followViewBox`,
  `projectIntoBox`, `remainingRoute` (`FollowCamera.kt`) — the chase camera: a north-up Mercator
  view centred on the car, the road still ahead, and the tile lookup the card draws from.
- `SteeringWheelGauge`, `PedalBarsGauge`, `RpmSpeedArcGauge`, `GearBadge`, `MiniRouteMap`,
  `GForceGauge`, `OverlayHudLayout`, and `DriveHudOverlay` — stateless Compose Canvas / `BasicText`
  gauges consuming `InterpolatedTelemetryFrame` and `List<DriveSample>` from `:core:drivelog`.
  `GearBadge` is the transmission chip the speed arc draws above its readout when the log carries a
  `gsel` selector label or an `01A4` gear (`P`/`R`/`N`/`D1`–`D8`/`M1`–`M8`, or `0` → `N`, `1`–`10` →
  the gear number for a log without the selector block).
- `GForceGauge` draws the 204 dp friction circle: 0.25/0.50/0.75/1.00 g rings, a fading trail of
  smoothed `GForcePoint` values, the session peak ring, a saturation dot past the outer ring, and
  optional stand-alone lateral/longitudinal bars. `formatG`/`formatPeakG` are its formatters.
- `HudPodsGeometry` (absolute 1920×1080 rectangles for the twin-pod option A layout) and
  `HudReferenceFrame` (uniform `min(w/1920, h/1080)` scale wrapper) — `OverlayHudLayout.Pods` uses
  both, which keeps the 1080×608 in-app simulator from clipping the right pod.
- `OverlayRenderOptions`, `OVERLAY_RENDER_USAGE`, `parseOverlayRenderOptions`,
  `OverlayRenderHelpRequestedException` (`jvmMain/.../overlay/render/OverlayRenderOptions.kt`) —
  CLI option parser for the headless renderer.
- `OverlayFrameRenderer` and `verifyPixelFormat()` (`jvmMain/.../overlay/render/OverlayFrameRenderer.kt`)
  — reusable `ImageComposeScene` renderer producing straight RGBA_8888 frames and PNG previews plus
  a headless RGBA/alpha self-check.
- `ProResPipeEncoder` (`jvmMain/.../overlay/render/ProResPipeEncoder.kt`) — raw-RGBA pipe into
  `ffmpeg` (`prores_ks`, profile `4444`, `yuva444p10le`), naming the path it tried when the binary
  cannot start and echoing ffmpeg's stderr when it dies mid-render.
- `formatRenderProgress`, `clampNotice` (`jvmMain/.../overlay/render/RenderProgress.kt`) — the CLI's
  whole-render percentage/ETA line and the note it prints when a requested time was clamped into the
  session window.
- `prepareFollowMapBackdrop`, `FollowMapBackdrop`, `cellOf`/`cellBox`, `maxFollowZoom`
  (`jvmMain/.../overlay/render/FollowMapBackdrop.kt`) — fetches the chase camera's Mapbox static
  tiles once per camera cell into the disk cache and decodes only the tile in view.
- `main(args)` (`jvmMain/.../overlay/render/OverlayRenderMain.kt`) — headless CLI invoked through
  the `:feature:overlay:renderOverlay` Gradle task.

## Dependencies and hierarchy

This module applies `weft.kmp-library`, `weft.compose`, and `org.jetbrains.compose` and declares
both Android and `jvm()` targets. In `commonMain`, it depends on `:core:drivelog` plus Compose
`runtime`, `foundation`, `ui`, and `ui-tooling-preview` (compile-time only). In `androidMain`, it
depends on `run.thespot.weft:weft-core` solely for the `WeftTheme` → `OverlayHudTheme` bridge;
selecting and installing the design-system leaf remains `:androidApp`'s responsibility (so
`feature/overlay/build.gradle.kts` sets `weft { requireDesignSystemForComposeUi = false }`).
`:feature:home` consumes `:feature:overlay` (`DriveHudOverlay`, `ProvideOverlayHudTheme`, and
`OverlayHudDefaults.SimulatorFrameWidth`/`SimulatorFrameHeight`) for `TelemetrySimulatorScreen`,
and the `jvmMain` video renderer consumes it for headless ProRes export. The parent map is
[the repository AGENTS.md](../../AGENTS.md).

## Rules

- **Token projection, not a second design system:** `OverlayHudTheme` mirrors the Weft / `DESIGN.md`
  roles for targets where `weft-core` is unavailable. Every literal colour, `Dp`, and `sp` value in
  the module lives exclusively in `OverlayHudTheme.kt`; component files read only tokens from
  `LocalOverlayHudTheme.current` and default constants on `OverlayHudDefaults`.
- **No Material or design-system leaf imports:** Never depend on or import `run.thespot.montage`,
  `androidx.compose.material*`, `org.jetbrains.compose.material*`, or MIUIX. Draw exclusively with
  Compose `Canvas`/`DrawScope`, `foundation` layout primitives, and `BasicText`.
- **Transparent background:** `DriveHudOverlay` must never paint a full-frame opaque background.
  Only individual gauge cards paint translucent `surface` fills so video frames composite cleanly
  over dashcam footage with transparent corners.
- **Previews for every composable:** Every concrete `@Composable` carries a `@Preview @Composable`
  wrapper at the bottom of its file with deterministic sample state and no
  `WEFT_MISSING_COMPOSE_PREVIEW` suppression; `verifyWeftPlugins` enforces this.
- **Cross-platform purity:** Keep `commonMain` free of Android APIs, clocks, and file I/O so both
  Android and `jvm()` compile and host tests run cleanly on the JVM. Keep tracked content in
  English.

## Verification

```bash
./gradlew --no-daemon :feature:overlay:verifyWeftAgents \
  :feature:overlay:verifyWeftPlugins :feature:overlay:verifyWeftDependencies \
  :feature:overlay:compileAndroidMain :feature:overlay:compileKotlinJvm \
  :feature:overlay:testAndroidHostTest :feature:overlay:jvmTest --console=plain

./gradlew --no-daemon :feature:overlay:renderOverlay -PoverlayArgs="--verify-pixels"
./gradlew --no-daemon :feature:overlay:renderOverlay -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --preview-png /tmp/grr-overlay-preview.png --preview-time 36"
./gradlew --no-daemon :feature:overlay:renderOverlay -PoverlayArgs="--session feature/overlay/samples/sample-drive.json --out /tmp/grr-overlay-1s.mov --start 36 --end 37 --fps 60"
```

`testAndroidHostTest` runs the `commonTest` formatter, route-projection and pod-geometry tests on
Android and `jvmTest` runs the JVM suite (including `OverlayFrameRendererTest`,
`OverlayRenderOptionsTest` and the offline `MapBackdropLoaderTest`);
`verifyWeftPlugins` verifies complete `@Preview` coverage (private layout/drawing helpers carry a
documented `WEFT_MISSING_COMPOSE_PREVIEW` suppression and are rendered through their public parent's
preview), and `verifyWeftDependencies` enforces the Weft dependency policy (8 declared dependencies).
