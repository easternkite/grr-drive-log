# WEFT.md — GRR Drive Log

Project record for the Weft harness. Generated from the `kmp-core-client-only` profile and adjusted
by hand where this project's real build differs; every deviation is listed with its reason.

```yaml
profile: kmp-core-client-only
generator: weft-harness (main e3a58ea), manual completion
backend: none
app_stack: weft-standard
module_layout: top-level-core-feature
gradle_structure: multi-project-with-build-logic
auth_flow: none (no account in this app)
design_system: montage
ios_implementation: kotlin-first (no iOS target in this iteration)
```

## Modules

| Gradle project | Responsibility |
| --- | --- |
| `:androidApp` | `com.android.application` shell: `MainActivity` (edge-to-edge host), `DriveSessionService` (location FGS), `CarLinkReceiver`, `GrrApplication` composition root with `GrrAppModule`, `WeftContribution` aggregation including the design system, `FileProvider` sharing. |
| `:core:drivelog` | Schema v1 models, JSON codec and validation, haversine/bearing/track statistics, session ids, `DriveLogStore` contract and in-memory implementation. No Android types. |
| `:feature:recording` | `DriveRecorder` (Weft GPS → filtered samples → checkpoints), `GpsSampleFilter` (accuracy cut, implausible-jump cut, re-anchor after relocation), `CarTriggerPolicy` (pure start/stop/discard rules filtered to the selected car), `DriveSessionController` orchestration and car-device catalog state, `DriveLiveActivityPresenter` for `weft-live`, Android `AndroidCarLinkSource` (Bluetooth classic + Weft BLE for the selected device), `FileDriveLogStore`, `SharedPreferencesSettingsStore`. |
| `:feature:home` | Compose Multiplatform UI written against `:weft-core`: `WeftScaffold` frames with `WindowInsets.safeDrawing`, `WeftText`/`WeftButton`/`WeftSwitch`/`WeftCard`/`WeftSurface`/`WeftDivider`/`WeftTopBar`/`WeftSnackbarHost` components, `LocalWeftTheme` tokens, Koin-backed `GrrApp`, feature-owned routes and `WeftNavEntry`, recording card, a start/stop bar in the scaffold's bottom bar, settings with the car Bluetooth picker, session list, session detail with route canvas, formatting helpers. |
| `:feature:overlay` | Reusable Android + JVM Desktop Compose HUD gauges (`RpmSpeedArcGauge`, `PedalBarsGauge`, `SteeringWheelGauge`, `MiniRouteMap`, `DriveHudOverlay`), telemetry formatters, aspect-preserving route projection, and the `OverlayHudTheme` token projection (`androidMain` bridges `LocalWeftTheme` via `OverlayHudTheme.fromWeft`). |
| `build-logic` | Included build with `weft.kmp-library`, `weft.compose`, `weft.android-app` conventions; enables `run.thespot.weft.verify` with the dependency allowlist in every module. |

Dependency direction: `androidApp → feature/home → feature/recording → core/drivelog`, and
`feature/overlay → core/drivelog`. Every module may use `run.thespot.weft:*` artifacts. The UI is written against `:weft-core` only; the one
design-system leaf the app installs is `run.thespot.weft:weft-designsystem-montage`
(`:weft-designsystem:montage` in the composite build), and no module declares Montage KMP or another
UI library directly. `:feature:home` owns the routes and entries backed by `weft-navigation` and
AndroidX Navigation 3. No `shared/` wrapper directory.

## Module landmarks

Each module keeps its own hierarchical `AGENTS.md` and the root `AGENTS.md` maps them. The landmark
names the module in its `# ` title, states its role, its entry points and public API, its dependencies
and place in the hierarchy (a working relative link to the parent document), the rules that hold inside
it, and the commands that verify it. Weft main `e3a58ea` enforces this with `verifyWeftAgents`, which
runs inside `check`; the documents exist so an agent reads one module's map instead of the whole
repository. `build-logic` carries a landmark too even though the Weft plugin is not applied to that
included build.

## Stack and versions

| Component | Version | Source |
| --- | --- | --- |
| Kotlin | 2.4.21 | Weft `gradle/libs.versions.toml` |
| AGP | 9.3.1 | same |
| Gradle | 9.7.0 (wrapper) | Weft wrapper |
| Compose Multiplatform | 1.13.0 | unchanged; no Compose Material or Material 3 declared |
| Weft design system | `run.thespot.weft:weft-designsystem-montage` (Montage KMP 0.0.12 inside the leaf) | composite build `:weft-designsystem:montage` |
| compileSdk / targetSdk | 37.1 / 37 | Android SDK platform 37.1 |
| minSdk | 26 | Montage leaf floor and `java.time` in the Android layer |
| Koin | 4.2.2 with Annotations; Compiler Plugin 1.2.1 | Weft catalog and Koin plugin |
| Navigation 3 | 1.2.0 | AndroidX `navigation3-runtime` |
| Ktor / Ktorfit | not used | client-only app, no HTTP |
| Weft | `0.9.0` tag via composite build (`weft-core`, `weft-designsystem-montage`, `weft-gps`, `weft-bluetooth`, `weft-live`, `weft-navigation`); the same number is the Maven Central fallback | `includeBuild("../weft")` / `release.yml` `ref:` |

### Weft version pins

Three numbers can describe Weft here, and this project uses two of them.

| Where | What it names | Value |
| --- | --- | --- |
| `gradle/libs.versions.toml` `weft` | the `run.thespot.weft:weft-gradle-plugin` build-logic applies, and the published artifacts a clone with no `../weft` sibling compiles against | `0.9.0` |
| `.github/workflows/release.yml` `ref:` | the Weft source tag the release APK is built from through the composite build | `0.9.0` |
| `run.thespot.weft:weft-bom` | not declared. The platform carries a calendar version (`2026.12.10` for `0.9.0`) and constrains the same leaves the single `version.ref` already pins, so it would add a second number to keep in step and remove nothing | — |

- The two values are equal, and `.github/workflows/verify.yml` fails the PR gate when they are not.
  Before that guard, v0.2.22 and v0.2.23 released against the 0.7.0 source tree while a clean clone
  still compiled against 0.4.4 — the gate proved nothing about the artifact users install.
- Move them in one commit, with a verified build: `./gradlew check` on a clean clone (published
  artifacts, no `../weft`) and an `assembleDebug` against the source tag. If that fails, revert both
  numbers in the same change.
- `0.9.0` is additive over `0.7.0` for everything this app calls: the slot `WeftTopBar` is unchanged,
  `WeftSlider` and `WeftSegmentedControl` are new (`GrrSlider` exists because the pin lacked the
  former), the data `WeftTopBar` only gained a defaulted `subtitle`, and `run.thespot.weft.verify`
  differs by one capability-registry entry. The toolchain pairing is unchanged — 0.7.0, 0.8.0 and
  0.9.0 all ship Kotlin 2.5.0/AGP 9.3.1 while this app compiles with Kotlin 2.4.21, as it already
  does against the 0.7.0 tree.

## Design system and edge-to-edge

The app installs exactly one design system, Montage, through a `WeftContribution` in `GrrAppModule`
(`config.install(MontageDesignSystem) { darkTheme = true }`), so `Weft(contributions)` carries it next
to the GPS, Bluetooth and live-activity capabilities and `WeftApp(weft)` applies its theme and
publishes the tokens through `LocalWeftTheme`. `GrrApp` wraps the Navigation 3 host in `WeftApp`; the
screens read `LocalWeftTheme.current.colors/typography/spacing/shapes` and draw only the `Weft*`
components, so the cabin palette and type scale are the design system's, not the app's.

`MainActivity` calls `enableEdgeToEdge()` before `super.onCreate()` and every screen renders inside
`WeftScaffold`, whose `contentWindowInsets` defaults to `WindowInsets.safeDrawing`. Each screen applies
the received `innerPadding` to its content root and calls `consumeWindowInsets(innerPadding)`, which is
what keeps the recording card, the settings card and the list clear of the status bar, the display
cutout, the gesture bar and the iOS safe area in one place. The Montage leaf's scaffold applies those
insets on its outer container and hands the content zero padding today; the screens keep the standard
`padding` + `consumeWindowInsets` pair so the same code stays correct if a design system starts
distributing the insets through `innerPadding`.

## Compose previews

Every concrete screen and UI component in `:feature:home` carries a `@Preview @Composable` wrapper
with fixed sample state, as Weft main `e3a58ea` requires, and the module carries no
`WEFT_MISSING_COMPOSE_PREVIEW` suppression: `verifyWeftPlugins` reports `45 composable(s), 25
preview(s)` with 0 missing. The previews sit at the bottom of the file that owns the composable:

- `GrrApp.kt` — the screen components (`HomeScreen`, `SessionDetailScreen`) and the pieces they are
  built from (device status badge, recording card, buttons, settings, car Bluetooth picker and device
  rows, session rows, statistics, route canvas).
- `GrrNavigation.kt` — `GrrApp` itself: the preview hands it `previewWeft` (the same Montage
  contribution the app installs), a `PreviewHomeNavEntry` that registers `HomeRoute` with a blank
  destination, `GrrNavigator()`, `NoOpGrrHostActions` and a fixed UTC offset, so the Navigation 3 host
  renders without Koin or Android.

Sample timestamps are pinned and the recorder state is hand-built, so a render is identical from one
run to the next and no preview touches the GPS, Bluetooth, or the file store. `feature/home` declares
`org.jetbrains.compose.ui:ui-tooling-preview` (compile-time only) for the annotation, and `androidApp`
adds `org.jetbrains.compose.ui:ui-tooling` as a `debugImplementation`: layoutlib inflates a preview
through `androidx.compose.ui.tooling.ComposeViewAdapter`, and without it Android Studio and Prevue draw
the placeholder view instead of the screen. Neither ships in a release build.

## Live activity

`run.thespot.weft:weft-live` publishes the active drive as an ongoing notification through
`AndroidLiveActivityPlatform`, installed as `LiveActivityPlugin` in `GrrApplication`. The platform
posts on its own channel, `grr_drive_live`, with the activity id `drive-<sessionId>`; the
`DriveSessionService` foreground notification keeps the separate `drive-session` channel and id,
because Android requires that `startForeground()` notification for the `location` service type.
`DriveLiveActivityPresenter` starts the activity when a session appears, updates the subtitle
(`<distance> km · <speed>`) at most every 2.5 s, and ends it as `Completed` when the log is saved or
`Cancelled` when the session is discarded. Every call is best-effort: a missing notification
permission or a disabled channel leaves the recording untouched.

## Navigation

`:feature:home` owns the serializable `HomeRoute` and `SessionDetailRoute` keys, its `@Factory`
`GrrNavEntry`, and the `grrEntry` destination registration. `GrrHomeModule` scans that feature graph;
`GrrNavigator` binds to `WeftNavController`. `GrrApp(weft, entries, controller, offsetMillis,
hostActions)` applies the runtime theme with `WeftApp` and renders `WeftNavHost` with Weft's default
`WeftNavTransitions`. `GrrApplication` resolves the runtime, `koin.getAll<WeftNavEntry>()` and the
controller from Koin after `startKoin`, and `MainActivity` passes them in. `MainActivity` implements
`GrrHostActions`; Android permission requests, foreground-service starts, and JSON sharing cross the
host boundary through that interface. The Activity does not own session selection.

## Koin Annotations

`GrrAppModule` is the annotated application graph and defines the recording services, stores and
controller. Each capability contribution has its own primary type (`GpsWeftContribution`,
`BluetoothWeftContribution`, `WeftLiveWeftContribution` and `GrrDesignSystemContribution`), and the
single `weft(...)` definition injects those four values and calls `Weft(listOf(...))`. Koin keeps one
definition per primary type and qualifier, so several `@Single` definitions returning
`WeftContribution` collapse to the last definition. That caused the v0.2.0 startup crash with
`MissingWeftPluginException`; `androidApp`'s `GrrAppStartupTest` reproduces and guards against the
regression. App code never enumerates `install(...)` in a `Weft { }` factory. The graph is fully
annotated and carries no `WEFT_ALLOW_MANUAL_KOIN_DSL` marker: the module class takes the process
`GrrApplication` as a constructor parameter (`GrrAppModule(this@GrrApplication).module()`), publishes
it with one `@Single` definition, and includes the feature module with
`@Module(includes = [GrrHomeModule::class])`. Koin's compiler plugin therefore validates the whole
graph at compile time — no `KOIN-W003` "graph not verifiable" and no `KOIN-D003` missing definition —
and `verifyWeftPlugins` reports 0 wiring findings and 0 design-system duplicates for every module.

## Verification

Measured on the Mac mini (JDK 17, Android SDK 37.1, Weft main `e3a58ea`) after the design-system
migration, the edge-to-edge pass and the fully annotated Koin graph (2026-12-03), and the v0.2.1 startup-crash fix:

- `./gradlew check :androidApp:assembleDebug --rerun-tasks` → BUILD SUCCESSFUL, 274 tasks executed,
  0 failed. It runs `verifyWeftAgents`, `verifyWeftPlugins`, `verifyWeftDependencies`, the host tests
  and `:androidApp:lintDebug` in one pass.
- `verifyWeftAgents` → pass for `:androidApp`, `:core:drivelog`, `:feature:home` and `:feature:recording`;
  each module's landmark names the module and links up to the root `AGENTS.md`.
- `verifyWeftPlugins` → pass with 0 findings, no suppressions and no opt-out markers. `:androidApp`
  scans 7 files with 1 install (the design-system contribution) and 0 lookups; `:feature:home` reports
  `45 composable(s), 25 preview(s)`, 0 missing; `:core:drivelog` (5 files) and `:feature:recording`
  (11 files) carry no plugins or composables.
- `verifyWeftDependencies` → 16 / 3 / 13 / 8 declared dependencies accepted for androidApp, core,
  home and recording, with no `allowedDependencies` exception. `:androidApp` and `:feature:home` each
  declare exactly one design system, `weft-designsystem-montage`, and no module declares Montage KMP.
- `./gradlew :androidApp:assembleDebug` → APK built.
- Tests: `:core:drivelog` 20, `:feature:recording` 47 and `:androidApp` 1 (`GrrAppStartupTest`, which
  boots `GrrApplication` under Robolectric and resolves the Weft runtime, all four capabilities, the
  navigation entry and the route serializers) — 68 tests, 0 failures. The recording suite includes
  `GpsSampleFilterTest`, the accuracy, spike, tunnel-gap, re-anchor and stationary-jitter cases in
  `DriveRecorderTest`, and the start/update/throttle/completed/cancelled/permission cases in
  `DriveLiveActivityTest`.
- `./gradlew :androidApp:lintDebug` → passes; 0 errors, 21 warnings (newer-version notices, one API-31
  manifest attribute).
- Debug APK: 53,628,399 bytes (about 51 MiB), sha256
  `85ae0fa0b5b58225d73a992dc414a01f96582efd355e6ba9e3912c85575d8256`, `versionCode 3`,
  `versionName 0.2.1`; the Montage leaf contributes most of the bulk, mostly the four Pretendard
  weights it packages as both Compose resources and Android font resources.
- `grep -rn "run.thespot.montage\|com.wanted.android\|androidx.compose.material\|org.jetbrains.compose.material"` over `androidApp`, `feature`, `core`, `build-logic` → no matches.
- `cd overlay && npm test` → 23 tests; `node tools/render.mjs` → 60 fps VP9 `yuva420p` WebM whose
  decoded frames have alpha 0 at the corners (verified with ffmpeg + Pillow).

Measured on the Mac mini (JDK 17, Android SDK 37.1, Weft main `e3a58ea`) after adding `:feature:overlay`,
its 1080p HUD scale pass, the JVM `ImageComposeScene` → `ffmpeg` ProRes 4444 pipe renderer, and the
`DESIGN.md` overlay section (2026-12-04):

- `./gradlew --no-daemon check :androidApp:assembleDebug :androidApp:lintDebug :androidApp:verifyWeftPlugins :androidApp:verifyWeftDependencies --console=plain`
  → BUILD SUCCESSFUL in 4m 55s (300 actionable tasks: 152 executed, 1 from cache, 147 up-to-date).
- `verifyWeftAgents` → pass for all five modules (`:androidApp`, `:core:drivelog`, `:feature:home`,
  `:feature:overlay`, `:feature:recording`).
- `verifyWeftPlugins` → pass with 0 findings and no suppressions: `:androidApp` (8 files, 1 install),
  `:core:drivelog` (9 files), `:feature:home` (7 files, `63 composable(s), 36 preview(s)`),
  `:feature:overlay` (13 files, `12 composable(s), 6 preview(s)`), `:feature:recording` (13 files).
- `verifyWeftDependencies` → 16 / 3 / 13 / 8 / 8 declared dependencies accepted for `:androidApp`,
  `:core:drivelog`, `:feature:home`, `:feature:overlay`, and `:feature:recording`.
- Tests → 247 test executions, 0 failures: `:core:drivelog` 73 (`testAndroidHostTest`) + 73
  (`jvmTest`), `:feature:recording` 65 (`testAndroidHostTest`), `:feature:overlay` 12
  (`testAndroidHostTest`) + 23 (`jvmTest`), and `:androidApp` 1 (`testDebugUnitTest`).
- `:androidApp:lintDebug` → passes; 0 errors, 25 warnings.
- `cd overlay && npm test` → 24 tests, 24 passed, 0 failed.
- `npx --yes @google/design.md lint DESIGN.md` → exit `0` with 0 errors, 3 contrast warnings (on
  Montage's own button pairings), and 1 token-summary info.
- `:feature:overlay:renderOverlay` → `--verify-pixels` OK (`skia=RGBA_8888/PREMUL -> red=(255,0,0,255)
  transparent=(0,0,0,0)`); `--preview-png` at `t=36000 ms` wrote `docs/overlay-hud-preview.png`
  (81,668 bytes, 1920×1080 RGBA, transparent corners `(0,0,0,0)`, translucent mini-map center
  `(11,12,14,166)`); 1 s 60 fps ProRes pipe wrote `/tmp/grr-overlay-1s.mov` (60 frames, 15,844,530
  bytes, elapsed 7.20 s; `ffprobe`: `codec_name=prores`, `profile=4444`, `pix_fmt=yuva444p12le`,
  `1920x1080`, `r_frame_rate=60/1`).

## Recorded deviations

1. **Design system behind Weft (resolved).** The app used to import Montage KMP 0.0.12 directly and
   wrap its missing primitives in `GrrPrimitives.kt` because 0.0.12 publishes no text composable and
   keeps its switch internal. Weft main `e3a58ea` moved that adapter into `:weft-designsystem:montage`
   and made the screens design-system-neutral, so `GrrTheme.kt` and `GrrPrimitives.kt` are gone, the
   app declares no `run.thespot.montage` coordinate, and `verifyWeftDependencies` enforces the rule.
   The consequences of 0.0.12 are now the leaf's problem, not the app's.
2. **Local Weft plugin and included-build name.** `weft-gradle-plugin:0.1.0-SNAPSHOT` is resolved
   from `mavenLocal()` (`./gradlew :weft-gradle-plugin:publishToMavenLocal` in the Weft checkout, now
   also `:weft-core` and `:weft-designsystem:montage` for local artifact inspection), and
   `includeBuild("build-logic") { name = "grr-build-logic" }` avoids the included-build path clash with
   Weft's own `build-logic`.
3. **Koin Annotations.** `GrrAppModule` and `GrrHomeModule` use `@Module`, `@ComponentScan`,
   `@Configuration`, `@Single` and `@Factory` with the Koin Compiler Plugin. The app module instance
   carries the process `GrrApplication` into the graph and includes the feature module, so no file
   writes the Koin DSL, and the graph is verified at compile time. The plugin warns that Kotlin 2.4.21
   is newer than its newest verified version (2.4.20) and proceeds with the 2.4.20 adapter; the build
   and the generated wiring are unaffected. Compile-time verification does not catch two `@Single`
   definitions that share a primary type, because Koin keeps only one of them at runtime;
   `GrrAppStartupTest` covers that gap.
4. **compileSdk 37.1.** Compose 1.13.0 Android artifacts require API 37.1. The application convention
   sets `compileSdkMinor = 1`; the KMP library extension does not expose that property, so its
   convention uses AGP's `compileSdk { version = release(37) { minorApiLevel = 1 } }`. Both modules
   compile against the same platform, and the KMP AAR metadata check passes.
5. **Debug keystore in the repository.** The container's JVM `user.home` is not resolvable, which breaks
   AGP's default `~/.android/debug.keystore` path. A throwaway debug key is checked in for reproducible
   local and CI builds; release signing is not configured.
6. **No iOS target.** Building Kotlin/Native requires a macOS host; the module layout keeps the Kotlin
   UI and contracts platform-agnostic so an `iosApp/` + `iosArm64()` target can be added later.
7. **Weft Bluetooth is BLE-only.** Classic car hands-free links are detected through Android
   `BluetoothProfile` broadcasts; `weft-bluetooth` supplies the BLE presence source behind the same
   `CarLinkSource` contract.
8. **Overlay token projection and `jvm()` targets.** `run.thespot.weft:weft-core` and the Montage
   leaf publish no JVM Desktop target, so `:core:drivelog` and `:feature:overlay` add a `jvm()`
   target to support the upcoming Desktop video overlay renderer. `:feature:overlay` therefore reads
   `OverlayHudTheme` / `LocalOverlayHudTheme` — a *projection* of the Weft / `DESIGN.md` semantic
   roles rather than a second design system — with all literal colours, `Dp`, and text sizes
   isolated in `OverlayHudTheme.kt`, an `androidMain` bridge (`OverlayHudTheme.fromWeft`) so
   Android callers paint the identical HUD with the active `LocalWeftTheme`, and
   `weft { requireDesignSystemForComposeUi = false }` because selecting the design-system leaf
   remains `:androidApp`'s responsibility.

## Open decisions

- Whether the cabin readouts should keep their monospace face. `WeftText` selects one of the design
  system's six type roles and Montage's scale is proportional, so the speed readout now uses
  `WeftTextRole.Display`. A monospace option would belong to `:weft-core` and every design-system leaf
  through a policy change, not to this app.
- Whether auto-start should also fire on Android Auto / wireless projection connection, not only on the
  head-unit Bluetooth profile.
- Whether the overlay should bake map tiles in (offline Kakao/Naver tile cache) or stay a vector-style
  route card.
- Which editor target matters more for delivery: VP9 alpha WebM (Chrome, Resolve on some versions) or
  ProRes 4444 `.mov` (Final Cut, Premiere). Both are produced today; the channel's editing app decides
  the default.
