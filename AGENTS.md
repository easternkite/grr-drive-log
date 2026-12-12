# AGENTS.md — grr-drive-log

An Android drive recorder for the "모닝 그르릉" channel: it watches the phone's Bluetooth link to the car,
records GPS traces into a versioned JSON session, and shows the sessions in a Compose Multiplatform UI
written against the Weft design-system contract (Montage is the one installed leaf). The repository is a
Weft app (`kmp-core-client-only` profile): top-level `core/<capability>` and `feature/<capability>`
modules, a `build-logic` included build, no `shared/` wrapper. Weft `0.9.0` is consumed from
source through a composite build when `../weft` is present, and from the published `0.9.0` otherwise.

## Module map

Read the module's own `AGENTS.md` before opening its code; each one maps its role, entry points,
dependencies, rules and verification commands.

| Module | Landmark | Responsibility |
| --- | --- | --- |
| `:androidApp` | [androidApp/AGENTS.md](androidApp/AGENTS.md) | Application shell: Koin composition root, edge-to-edge Activity, location foreground service, Bluetooth receiver, FileProvider. |
| `:feature:home` | [feature/home/AGENTS.md](feature/home/AGENTS.md) | Compose Multiplatform screens on the Weft components and theme tokens, Navigation 3 host, routes and entries, car Bluetooth picker, previews. |
| `:feature:overlay` | [feature/overlay/AGENTS.md](feature/overlay/AGENTS.md) | Reusable Android + JVM Compose HUD gauges, telemetry formatters, route projection, and `WeftTheme` → `OverlayHudTheme` token projection bridge. |
| `:feature:recording` | [feature/recording/AGENTS.md](feature/recording/AGENTS.md) | Recorder, trigger policy, session controller, live-activity presenter, settings, Android car-link source, ELM327 OBD-II telemetry source. |
| `:core:drivelog` | [core/drivelog/AGENTS.md](core/drivelog/AGENTS.md) | Schema v1 models, JSON codec, ELM327/OBD-II protocol, track math, store contract. No Android, no Compose. |
| `build-logic` | [build-logic/AGENTS.md](build-logic/AGENTS.md) | Included build with the `weft.*` convention plugins and the dependency allowlist. |

Dependency direction: `androidApp → feature/home → {feature/recording, feature/overlay} → core/drivelog`.

## Build and test

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

./gradlew check                     # verifyWeftAgents, verifyWeftPlugins, verifyWeftDependencies, tests, lint
./gradlew :androidApp:assembleDebug
./gradlew :core:drivelog:testAndroidHostTest :feature:recording:testAndroidHostTest
cd overlay && npm test
```

`../weft` must be a checkout of Weft at the tag `release.yml` pins (`0.9.0`) or newer with
`./gradlew :weft-gradle-plugin:publishToMavenLocal` run once (add `:weft-core` and
`:weft-designsystem:montage` when you want the leaf artifacts in `mavenLocal` for inspection), because
the build includes it as a composite build and substitutes `weft-core`, `weft-designsystem-montage`,
`weft-gps`, `weft-bluetooth`, `weft-live` and `weft-navigation`. Do not edit `../weft` from this
repository — change Weft upstream and bump the checkout in `WEFT.md` and `settings.gradle.kts`.

## Invariants

- Every module applies a `weft.*` convention plugin; the dependency allowlist is enforced by
  `verifyWeftDependencies` through those conventions.
- Each Weft-managed module keeps a hierarchical `AGENTS.md` landmark that names the module and covers
  role, entry points/public API, dependencies/hierarchy, rules and verification; `verifyWeftAgents`
  runs inside `check`.
- Koin Annotations build the app graph and `Weft` is built from capability `WeftContribution` values.
  App code writes no Koin DSL module and no app-owned `Weft { install(...) }` factory; `verifyWeftPlugins`
  fails both. `GrrAppModule` takes the process `GrrApplication` as a constructor parameter, publishes it
  with one `@Single`, and includes `GrrHomeModule`, so the graph is fully annotated and verified at
  compile time. No file carries a `WEFT_ALLOW_MANUAL_*` opt-out.
- Exactly one design system is installed, through the Montage `WeftContribution` in `GrrAppModule`.
  App and feature modules never declare or import `run.thespot.montage`, Compose Material/Material 3 or
  MIUIX; screens use the `Weft*` components and the `LocalWeftTheme` tokens from `:weft-core`.
- `core/drivelog` stays free of Android and Compose types; the drive-log schema is the contract shared
  with the overlay. Changing it means bumping `DRIVE_LOG_SCHEMA_VERSION` in Kotlin **and** the overlay
  validator, plus a fixture update.
- Android framework code belongs in `androidMain` or `androidApp`. The recorder and trigger policy are
  plain Kotlin and must stay host-testable with fakes.
- Every concrete `@Composable` keeps a `@Preview @Composable` wrapper with fixed sample state;
  `verifyWeftPlugins` fails on a missing preview, and the module carries no preview suppression.
- `:feature:home` owns its Navigation 3 routes and `WeftNavEntry` implementations. The app host only
  collects entries with `koin.getAll<WeftNavEntry>()` and keeps `WeftNavTransitions` defaults; do not
  add another navigation stack or route registry.
- Only the car Bluetooth device the user selected may trigger automatic recording; no selection means
  no automatic start.
- Unusable GPS fixes and stationary drift never reach the recorded track or distance, and a torn or
  impossible one-frame steering reading never reaches a recorded sample. A fix too coarse to be a
  position (`maxAccuracyMeters`, 25 m) is either dropped or, while the car is demonstrably moving,
  kept as an approximate anchor marked `apx` that adds no distance.
- Overlay rendering must use only the Canvas2D API so `paint.js` runs unchanged in the browser and in
  `@napi-rs/canvas`.
- Keep tracked content in English; keep generated output (`overlay/out`, `node_modules`, `build`) out of git.
