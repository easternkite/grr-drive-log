# WEFT.md — GRR Drive Log

Project record for the Weft harness. Generated from the `kmp-core-client-only` profile and adjusted
by hand where this project's real build differs; every deviation is listed with its reason.

```yaml
profile: kmp-core-client-only
generator: weft-harness (main 65aff0a), manual completion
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
| `:androidApp` | `com.android.application` shell: `MainActivity`, `DriveSessionService` (location FGS), `CarLinkReceiver`, `GrrApplication` composition root, `FileProvider` sharing. |
| `:core:drivelog` | Schema v1 models, JSON codec and validation, haversine/bearing/track statistics, session ids, `DriveLogStore` contract and in-memory implementation. No Android types. |
| `:feature:recording` | `DriveRecorder` (Weft GPS → samples → checkpoints), `CarTriggerPolicy` (pure start/stop/discard rules), `DriveSessionController` orchestration, Android `AndroidCarLinkSource` (Bluetooth classic + Weft BLE), `FileDriveLogStore`, `SharedPreferencesSettingsStore`. |
| `:feature:home` | Compose Multiplatform UI: `GrrApp`, recording card, settings, session list, session detail with route canvas, formatting helpers, `GrrTheme` tokens. |
| `build-logic` | Included build with `weft.kmp-library`, `weft.compose`, `weft.android-app` conventions; enables `run.thespot.weft.verify` with the dependency allowlist in every module. |

Dependency direction: `androidApp → feature/home → feature/recording → core/drivelog`, and every
module may use `run.thespot.weft:weft-*`. No `shared/` wrapper directory.

## Stack and versions

| Component | Version | Source |
| --- | --- | --- |
| Kotlin | 2.4.21 | Weft `gradle/libs.versions.toml` |
| AGP | 9.3.1 | same |
| Gradle | 9.7.0 (wrapper) | Weft wrapper |
| Compose Multiplatform | 1.13.0 | updated from Weft's 1.12.1 to get a stable Material3 for Android (reason below) |
| compileSdk / targetSdk | 37.1 / 37 | Android SDK platform 37.1 |
| minSdk | 26 | java.time in the Android layer |
| Koin | 4.2.2 (core DSL) | Weft catalog |
| Ktor / Ktorfit | not used | client-only app, no HTTP |
| Weft | main `65aff0a` via composite build | `includeBuild("../weft")` |

## Verification

- `./gradlew :androidApp:assembleDebug` → APK built.
- `./gradlew :core:drivelog:testAndroidHostTest :feature:recording:testAndroidHostTest` → 39 tests.
- `verifyWeftPlugins`, `verifyWeftDependencies` → pass for all modules.
- `cd overlay && npm test` → 22 tests; `node tools/render.mjs` → 60 fps VP9 `yuva420p` WebM whose
  decoded frames have alpha 0 at the corners (verified with ffmpeg + Pillow).

## Recorded deviations

1. **Montage → Compose Material3.** `run.thespot.montage:montage-kmp:0.0.12` (latest on Maven Central)
   is built against Compose 1.10.0 and Kotlin 2.2.20. Weft main uses Compose 1.12.1 / Kotlin 2.4.21 and
   this app builds on Compose 1.13.0. The policy says not to swap silently: the tuple is recorded here,
   the UI keeps Montage-style tokens (`GrrTheme.kt`) and is isolated in `feature/home` so the swap is
   local.
2. **Koin Annotations → Koin runtime DSL.** No KSP in the build; the graph is small enough for the DSL
   and the composition root stays in `GrrApplication`.
3. **compileSdk 37.1.** Compose 1.13.0 Android artifacts require API 37.1. The application convention
   sets `compileSdkMinor = 1`; the KMP library extension does not expose that property, so its
   convention uses AGP's `compileSdk { version = release(37) { minorApiLevel = 1 } }`. Both modules
   compile against the same platform, and the KMP AAR metadata check passes.
4. **Debug keystore in the repository.** The container's JVM `user.home` is not resolvable, which breaks
   AGP's default `~/.android/debug.keystore` path. A throwaway debug key is checked in for reproducible
   local and CI builds; release signing is not configured.
5. **No iOS target.** Building Kotlin/Native requires a macOS host; the module layout keeps the Kotlin
   UI and contracts platform-agnostic so an `iosApp/` + `iosArm64()` target can be added later.
6. **Weft Bluetooth is BLE-only.** Classic car hands-free links are detected through Android
   `BluetoothProfile` broadcasts; `weft-bluetooth` supplies the BLE presence source behind the same
   `CarLinkSource` contract.

## Open decisions

- Whether auto-start should also fire on Android Auto / wireless projection connection, not only on the
  head-unit Bluetooth profile.
- Whether the overlay should bake map tiles in (offline Kakao/Naver tile cache) or stay a vector-style
  route card.
- Which editor target matters more for delivery: VP9 alpha WebM (Chrome, Resolve on some versions) or
  ProRes 4444 `.mov` (Final Cut, Premiere). Both are produced today; the channel's editing app decides
  the default.
