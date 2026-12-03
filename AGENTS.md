# AGENTS.md — grr-drive-log

An Android drive recorder for the "모닝 그르릉" channel: it watches the phone's Bluetooth link to the car,
records GPS traces into a versioned JSON session, and shows the sessions in a Compose Multiplatform UI
built on Montage KMP. The repository is a Weft app (`kmp-core-client-only` profile): top-level
`core/<capability>` and `feature/<capability>` modules, a `build-logic` included build, no `shared/`
wrapper. Weft main `64c9c98` is consumed from source through a composite build.

## Module map

Read the module's own `AGENTS.md` before opening its code; each one maps its role, entry points,
dependencies, rules and verification commands.

| Module | Landmark | Responsibility |
| --- | --- | --- |
| `:androidApp` | [androidApp/AGENTS.md](androidApp/AGENTS.md) | Application shell: Koin composition root, Activity, location foreground service, Bluetooth receiver, FileProvider. |
| `:feature:home` | [feature/home/AGENTS.md](feature/home/AGENTS.md) | Compose Multiplatform screens, Navigation 3 host, routes and entries, Montage theme and primitives, car Bluetooth picker, previews. |
| `:feature:recording` | [feature/recording/AGENTS.md](feature/recording/AGENTS.md) | Recorder, trigger policy, session controller, live-activity presenter, settings, Android car-link source. |
| `:core:drivelog` | [core/drivelog/AGENTS.md](core/drivelog/AGENTS.md) | Schema v1 models, JSON codec, track math, store contract. No Android, no Compose. |
| `build-logic` | [build-logic/AGENTS.md](build-logic/AGENTS.md) | Included build with the `weft.*` convention plugins and the dependency allowlist. |

Dependency direction: `androidApp → feature/home → feature/recording → core/drivelog`.

## Build and test

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

./gradlew check                     # verifyWeftAgents, verifyWeftPlugins, verifyWeftDependencies, tests, lint
./gradlew :androidApp:assembleDebug
./gradlew :core:drivelog:testAndroidHostTest :feature:recording:testAndroidHostTest
cd overlay && npm test
```

`../weft` must be a checkout of Weft main (`64c9c98` or newer) with
`./gradlew :weft-gradle-plugin:publishToMavenLocal` run once, because the build includes it as a
composite build and substitutes `weft-core`, `weft-gps`, `weft-bluetooth`, `weft-live`,
`weft-navigation`. Do not edit
`../weft` from this repository — change Weft upstream and bump the checkout in `WEFT.md` and
`settings.gradle.kts`.

## Invariants

- Every module applies a `weft.*` convention plugin; the dependency allowlist is enforced by
  `verifyWeftDependencies` through those conventions.
- Each Weft-managed module keeps a hierarchical `AGENTS.md` landmark that names the module and covers
  role, entry points/public API, dependencies/hierarchy, rules and verification; `verifyWeftAgents`
  runs inside `check`.
- Koin Annotations build the app graph and `Weft` is built from capability `WeftContribution` values.
  App code writes no Koin DSL module and no app-owned `Weft { install(...) }` factory; `verifyWeftPlugins`
  fails both. A configuration that only exists at runtime keeps `// WEFT_ALLOW_MANUAL_KOIN_DSL: <reason>`
  or `// WEFT_ALLOW_MANUAL_WEFT_INSTALL: <reason>` on its own line — today only `platformModule` does,
  for the `GrrApplication` instance.
- `core/drivelog` stays free of Android and Compose types; the drive-log schema is the contract shared
  with the overlay. Changing it means bumping `DRIVE_LOG_SCHEMA_VERSION` in Kotlin **and** the overlay
  validator, plus a fixture update.
- Android framework code belongs in `androidMain` or `androidApp`. The recorder and trigger policy are
  plain Kotlin and must stay host-testable with fakes.
- The UI stack is Montage KMP only. No `androidx.compose.material*` / `org.jetbrains.compose.material*`
  dependency or import, and colours come from `DesignSystemTheme.colors.*`, never from a local palette.
- Every concrete `@Composable` keeps a `@Preview @Composable` wrapper with fixed sample state;
  `verifyWeftPlugins` fails on a missing preview.
- `:feature:home` owns its Navigation 3 routes and `WeftNavEntry` implementations. The app host only
  collects entries with `koin.getAll<WeftNavEntry>()` and keeps `WeftNavTransitions` defaults; do not
  add another navigation stack or route registry.
- Only the car Bluetooth device the user selected may trigger automatic recording; no selection means
  no automatic start.
- Unusable GPS fixes and stationary drift never reach the recorded distance.
- Overlay rendering must use only the Canvas2D API so `paint.js` runs unchanged in the browser and in
  `@napi-rs/canvas`.
- Keep tracked content in English; keep generated output (`overlay/out`, `node_modules`, `build`) out of git.
