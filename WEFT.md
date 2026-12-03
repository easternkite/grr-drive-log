# WEFT.md — GRR Drive Log

Project record for the Weft harness. Generated from the `kmp-core-client-only` profile and adjusted
by hand where this project's real build differs; every deviation is listed with its reason.

```yaml
profile: kmp-core-client-only
generator: weft-harness (main 64c9c98), manual completion
backend: none
app_stack: weft-standard
module_layout: top-level-core-feature
gradle_structure: multi-project-with-build-logic
auth_flow: none (no account in this app)
ios_implementation: kotlin-first (no iOS target in this iteration)
```

## Modules

| Gradle project | Responsibility |
| --- | --- |
| `:androidApp` | `com.android.application` shell: `MainActivity`, `DriveSessionService` (location FGS), `CarLinkReceiver`, `GrrApplication` composition root with `GrrAppModule`, `WeftContribution` aggregation and `platformModule`, `FileProvider` sharing. |
| `:core:drivelog` | Schema v1 models, JSON codec and validation, haversine/bearing/track statistics, session ids, `DriveLogStore` contract and in-memory implementation. No Android types. |
| `:feature:recording` | `DriveRecorder` (Weft GPS → filtered samples → checkpoints), `GpsSampleFilter` (accuracy cut, implausible-jump cut, re-anchor after relocation), `CarTriggerPolicy` (pure start/stop/discard rules filtered to the selected car), `DriveSessionController` orchestration and car-device catalog state, `DriveLiveActivityPresenter` for `weft-live`, Android `AndroidCarLinkSource` (Bluetooth classic + Weft BLE for the selected device), `FileDriveLogStore`, `SharedPreferencesSettingsStore`. |
| `:feature:home` | Compose Multiplatform UI on Montage and Navigation 3: Koin-backed `GrrApp`, feature-owned routes and `WeftNavEntry`, recording card, settings with the car Bluetooth picker, session list, session detail with route canvas, formatting helpers, `GrrTheme` (Montage dark theme, no local palette), `GrrPrimitives` (text/toggle/divider). |
| `build-logic` | Included build with `weft.kmp-library`, `weft.compose`, `weft.android-app` conventions; enables `run.thespot.weft.verify` with the dependency allowlist in every module. |

Dependency direction: `androidApp → feature/home → feature/recording → core/drivelog`, and every
module may use `run.thespot.weft:weft-*` and `run.thespot.montage:montage-kmp`. `:feature:home`
owns the routes and entries backed by `weft-navigation` and AndroidX Navigation 3. No `shared/`
wrapper directory.

## Module landmarks

Each module keeps its own hierarchical `AGENTS.md` and the root `AGENTS.md` maps them. The landmark
names the module in its `# ` title, states its role, its entry points and public API, its dependencies
and place in the hierarchy (a working relative link to the parent document), the rules that hold inside
it, and the commands that verify it. Weft main `64c9c98` enforces this with `verifyWeftAgents`, which
runs inside `check`; the documents exist so an agent reads one module's map instead of the whole
repository. `build-logic` carries a landmark too even though the Weft plugin is not applied to that
included build.

## Stack and versions

| Component | Version | Source |
| --- | --- | --- |
| Kotlin | 2.4.21 | Weft `gradle/libs.versions.toml` |
| AGP | 9.3.1 | same |
| Gradle | 9.7.0 (wrapper) | Weft wrapper |
| Compose Multiplatform | 1.13.0 | unchanged; the app no longer declares Compose Material3 |
| Montage KMP | 0.0.12 (Compose 1.10.0 / Kotlin 2.2.20 build) | Maven Central `run.thespot.montage:montage-kmp` |
| compileSdk / targetSdk | 37.1 / 37 | Android SDK platform 37.1 |
| minSdk | 26 | java.time in the Android layer |
| Koin | 4.2.2 with Annotations; Compiler Plugin 1.2.1 | Weft catalog and Koin plugin |
| Navigation 3 | 1.2.0 | AndroidX `navigation3-runtime` |
| Ktor / Ktorfit | not used | client-only app, no HTTP |
| Weft | main `64c9c98` (PR #29 merge) via composite build (`weft-core`, `weft-gps`, `weft-bluetooth`, `weft-live`, `weft-navigation`) | `includeBuild("../weft")` |

## Compose previews

Every concrete screen and UI component in `:feature:home` carries a `@Preview @Composable` wrapper
with fixed sample state, as Weft main `64c9c98` requires. The Koin-backed Navigation 3 host in
`GrrNavigation.kt` cannot run in a preview and carries the documented `WEFT_MISSING_COMPOSE_PREVIEW`
suppression; the previews sit at the bottom of the file that owns the composable so a screen or
helper can be rendered on its own:

- `GrrApp.kt` — the screen components (`HomeScreen`, `SessionDetailScreen`) and the pieces they are
  built from (header, recording card, buttons, settings, car Bluetooth picker and device rows,
  session rows, statistics, route canvas).
- `GrrNavigation.kt` — `GrrApp` is the host-only exception; fixed-state previews remain with the
  individual screen components in `GrrApp.kt`.
- `GrrPrimitives.kt` — `GrrText`, `GrrSwitch`, `GrrDivider`.
- `GrrTheme.kt` — `GrrTheme` and `grrType` on Montage's type scale.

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
`GrrNavigator` binds to `WeftNavController`. `GrrApp(koin, offsetMillis, hostActions)` collects
`koin.getAll<WeftNavEntry>()` and renders `WeftNavHost` with Weft's default `WeftNavTransitions`.
`MainActivity` implements `GrrHostActions`; Android permission requests, foreground-service starts,
and JSON sharing cross the host boundary through that interface. The Activity does not own session
selection.

## Koin Annotations

`GrrAppModule` is the annotated application graph and defines the recording services, stores and
controller. It contributes GPS, Bluetooth and live-activity `WeftContribution` values, then creates
one `Weft` from the injected contribution list with `Weft(contributions)` — app code never enumerates
`install(...)` in a `Weft { }` factory. The feature's generated Koin module is exposed to the app
through `grrHomeModule()`, and `GrrApplication` assembles the annotated modules and that bridge with
`startKoin { modules(...) }`; no inline `module { }` graph is written there.

`platformModule` is the one runtime-DSL exception, and it carries the file-level opt-out that Weft
main `64c9c98` introduced with `verifyWeftPlugins`: `WEFT_ALLOW_MANUAL_KOIN_DSL` with its reason.
Koin annotation module classes are instantiated by the compiler plugin, so the process's already
created `GrrApplication` instance cannot reach the graph through an annotated definition; the module
binds that single instance and every definition consuming it stays an annotated `@Single` factory.
The other finding the check reports, `WEFT_ALLOW_MANUAL_WEFT_INSTALL`, does not apply here because no
app-owned `Weft { install(...) }` exists.

## Verification

Measured on the Mac mini (JDK 17, Android SDK 37.1, Weft main `64c9c98`) after the GPS error filters,
the car Bluetooth picker, Montage token pass, module landmarks, the `weft-live` integration, the
Navigation 3 + Koin Annotations pass, and the Weft `64c9c98` dependency-injection alignment
(2026-12-03):

- `./gradlew check :androidApp:assembleDebug` → BUILD SUCCESSFUL, 0 failed tasks. It runs
  `verifyWeftAgents`, `verifyWeftPlugins`, `verifyWeftDependencies`, the host tests and
  `:androidApp:lintDebug` in one pass.
- `verifyWeftAgents` → pass for `:androidApp`, `:core:drivelog`, `:feature:home` and `:feature:recording`;
  each module's landmark names the module and links up to the root `AGENTS.md`.
- `verifyWeftPlugins` → pass. The `64c9c98` scan reports 0 wiring findings: the only Koin DSL is the
  reason-marked `platformModule` and no app-owned `Weft { install(...) }` exists. `:feature:home`
  reports `54 composable(s), 29 preview(s)`, 0 missing, because the Koin-backed `GrrApp` host carries
  the documented `WEFT_MISSING_COMPOSE_PREVIEW` suppression while every screen keeps its preview.
  `:androidApp` scans 8 files with 0 composables; its `installedTypes` names GpsPlugin,
  BluetoothPlugin and LiveActivityPlugin because the contributions install from Weft artifacts rather
  than app sources. `:core:drivelog` (5 files) and `:feature:recording` (11 files) carry no plugins or
  composables.
- `verifyWeftDependencies` → 16 / 3 / 13 / 8 declared dependencies accepted for androidApp, core,
  home and recording, no `allowedDependencies` exception. The additions are `weft-navigation`,
  AndroidX `navigation3-runtime` and `koin-annotations` in `:feature:home`, plus `koin-annotations` in
  `:androidApp`.
- `./gradlew :androidApp:assembleDebug` → APK built.
- Host tests: `:core:drivelog` 20 tests and `:feature:recording` 47 tests, 0 failures (the UI module has
  no host tests). The recording suite includes `GpsSampleFilterTest`, the accuracy, spike, tunnel-gap,
  re-anchor and stationary-jitter cases in `DriveRecorderTest`, and the start/update/throttle/
  completed/cancelled/permission cases in `DriveLiveActivityTest`.
- `./gradlew :androidApp:lintDebug` → passes; 0 errors, 21 warnings (newer-version notices, one API-31
  manifest attribute).
- Debug APK: 53,587,539 bytes (about 51 MiB), sha256
  `3cec872f9394a936a4c297346b3cef885d5676d87b87e6ad9dd68664d26543c8`; Montage contributes most of
  the bulk, mostly the four Pretendard weights it packages as both Compose resources and Android font
  resources. Release builds shrink unused resources.
- `grep -rn "androidx.compose.material\|org.jetbrains.compose.material"` over `androidApp`, `feature`,
  `core`, `build-logic` → no matches.
- `cd overlay && npm test` → 23 tests; `node tools/render.mjs` → 60 fps VP9 `yuva420p` WebM whose
  decoded frames have alpha 0 at the corners (verified with ffmpeg + Pillow).

## Recorded deviations

1. **Montage only (resolved).** `run.thespot.montage:montage-kmp:0.0.12` is the only declared design
   system; `androidx.compose.material3` is no longer declared or imported anywhere. The library is built
   against Compose 1.10.0 / Kotlin 2.2.20 while this app builds on Compose 1.13.0 / Kotlin 2.4.21, so the
   tuple is recorded here and the UI stays isolated in `feature/home`. Two consequences of 0.0.12 are
   handled in the app, not worked around in the harness:
   - Its Android `releaseApiElements` publishes no transitive dependencies, so Compose Material3 is not
     on the compile classpath even though Montage uses it internally at runtime. App code therefore
     imports no material3 symbol.
   - It exposes no public text composable and keeps `WantedSwitch` internal. `GrrPrimitives.kt` provides
     `GrrText` (Compose foundation `BasicText` with Montage type styles), `GrrSwitch` and `GrrDivider`
     drawn from Montage tokens, while buttons are Montage `WantedSolidButton`, `WantedOutlinedButton`
     and `WantedTextButton`. When Montage publishes those primitives, the adapters can be deleted.
     `verifyWeftDependencies` passes with no `allowedDependencies` exception.
   - Montage tokens are used directly. An earlier pass kept a local `GrrColors` palette and copied
     `DarkWantedColorScheme` field by field; that palette is gone. `GrrTheme` is plain
     `DesignSystemTheme(isDarkTheme = true)`, and the screens read `DesignSystemTheme.colors.*`
     (`backgroundNormalNormal`, `backgroundNormalAlternative`, `backgroundElevatedNormal`, `fillStrong`,
     `labelNormal`, `labelAlternative`, `labelDisable`, `lineNormalNormal`, `lineSolidAlternative`,
     `primaryNormal`, `statusPositive`, `statusNegative`) instead of hex literals.
2. **Local Weft plugin and included-build name.** `weft-gradle-plugin:0.1.0-SNAPSHOT` is resolved
   from `mavenLocal()` (`./gradlew :weft-gradle-plugin:publishToMavenLocal` in the Weft checkout), and
   `includeBuild("build-logic") { name = "grr-build-logic" }` avoids the included-build path clash with
   Weft's own `build-logic`.
3. **Koin Annotations.** `GrrAppModule` and `GrrHomeModule` use `@Module`, `@ComponentScan`,
   `@Configuration`, `@Single` and `@Factory` with the Koin Compiler Plugin. `platformModule` remains
   a small runtime-DSL bridge because the `GrrApplication` instance must be passed into the graph, and
   it records `// WEFT_ALLOW_MANUAL_KOIN_DSL: <reason>` — the file-level opt-out that `verifyWeftPlugins`
   requires since Weft main `64c9c98`; no other source writes the Koin DSL or an app-owned
   `Weft { install(...) }`. `Weft` is built from the app's `List<WeftContribution>`. The plugin warns
   that Kotlin 2.4.21 is newer than its newest verified version (2.4.20) and proceeds with the 2.4.20
   adapter; the build and the generated `getAll(WeftContribution::class)` wiring are otherwise
   unaffected. The same compilation reports `KOIN-W003` at `GrrApplication.kt:42`: the entry point
   loads a module set that includes the runtime `platformModule` factory, so the Koin compiler plugin
   skips compile-time graph verification for that entry point and suggests a runtime `checkModules()`
   pass instead. That is the cost of the one runtime-instance bridge; the rest of the graph stays in
   annotated modules.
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

## Open decisions

- Whether to contribute `Text`, a public switch and an `api`-scoped Compose dependency set to Montage
  KMP upstream, so the `GrrPrimitives` adapters can be removed from every Montage consumer.
- Whether auto-start should also fire on Android Auto / wireless projection connection, not only on the
  head-unit Bluetooth profile.
- Whether the overlay should bake map tiles in (offline Kakao/Naver tile cache) or stay a vector-style
  route card.
- Which editor target matters more for delivery: VP9 alpha WebM (Chrome, Resolve on some versions) or
  ProRes 4444 `.mov` (Final Cut, Premiere). Both are produced today; the channel's editing app decides
  the default.
