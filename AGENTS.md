# AGENTS.md

## Build and test

```bash
export JAVA_HOME=/workspace/.toolchains/jdk17
export ANDROID_HOME=/workspace/.toolchains/android-sdk

./gradlew :androidApp:assembleDebug
./gradlew :core:drivelog:testAndroidHostTest :feature:recording:testAndroidHostTest
./gradlew :androidApp:verifyWeftPlugins :androidApp:verifyWeftDependencies
cd overlay && npm test
```

`../weft` must be a checkout of Weft main (65aff0a or newer); the build includes it as a composite
build and substitutes `weft-core`, `weft-gps`, `weft-bluetooth`, `weft-live`. Do not edit `../weft`
from this repository — change Weft upstream and bump the checkout.

## Invariants

- App layout is Weft's: `androidApp/`, `core/<capability>`, `feature/<capability>`, `build-logic/`.
  No `shared/` wrapper.
- `core/drivelog` stays free of Android and Compose types; the drive-log schema is the contract shared
  with the overlay. Changing it means bumping `DRIVE_LOG_SCHEMA_VERSION` in Kotlin **and** the overlay
  validator, plus a fixture update.
- Android framework code belongs in `androidMain` or `androidApp`. The recorder and trigger policy are
  plain Kotlin and must stay host-testable with fakes.
- Every Gradle module applies a `weft.*` convention plugin; the dependency allowlist is enforced by
  `verifyWeftDependencies` through those conventions.
- Overlay rendering must use only the Canvas2D API so `paint.js` runs unchanged in the browser and in
  `@napi-rs/canvas`.
- Keep tracked content in English; keep generated output (`overlay/out`, `node_modules`, `build`) out
  of git.
