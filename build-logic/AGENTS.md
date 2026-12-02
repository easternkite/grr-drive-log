# build-logic — Weft convention plugins for this app

## Role / responsibility

This included build holds the Gradle conventions every module applies, so build settings exist once
instead of in each `build.gradle.kts`. `weft.kmp-library` configures a Kotlin Multiplatform library
with the Android target (namespace derived from the Gradle path, `compileSdk` 37.1 via the
`CompileSdkSpec` DSL, minSdk from `gradle.properties`, JVM 17, host tests with default return values)
and applies `run.thespot.weft.verify` with the dependency allowlist. `weft.compose` applies the Compose
compiler plugin. `weft.android-app` configures the application module (compile/target/minSdk, Java 17,
Compose enabled), applies the Weft verify plugin and declares the Weft plugin types the app installs
(`GpsPlugin`, `BluetoothPlugin`). It is an included build named `grr-build-logic` because Weft's own
`build-logic` would otherwise clash by path.

## Entry points and public surface

- `src/main/kotlin/weft.kmp-library.gradle.kts`, `weft.compose.gradle.kts` and
  `weft.android-app.gradle.kts` are the plugin ids modules request with `id("weft.…")`.
- `build.gradle.kts` declares the Kotlin, AGP, Compose compiler and `run.thespot.weft:weft-gradle-plugin`
  dependencies that these precompiled scripts need.
- `settings.gradle.kts` resolves plugins from `google()`, `mavenCentral()`, `gradlePluginPortal()` and
  `mavenLocal()`, and reads the app's version catalog from `../gradle/libs.versions.toml`.

## Dependencies and hierarchy

This build sits beside the app build, not inside it: `settings.gradle.kts` in the repository root adds
it with `includeBuild("build-logic") { name = "grr-build-logic" }`. It depends on the Weft Gradle
plugin (resolved from `mavenLocal()`, published there with
`./gradlew :weft-gradle-plugin:publishToMavenLocal` in the Weft checkout), AGP and the Kotlin plugins.
Every app module depends on it through the plugin ids; it depends on no app module. The parent map is
[the repository AGENTS.md](../AGENTS.md).

## Rules

- Android and Kotlin versions live in the version catalog (`gradle/libs.versions.toml`), not here; the
  convention reads them through `libs`.
- Both library and application conventions must compile against the same SDK platform: application
  uses `compileSdkMinor`, the KMP library extension uses `compileSdk { version = release(37) { minorApiLevel = 1 } }`.
- The dependency allowlist is enforced here (`enforceDependencyWhitelist.set(true)`), so a module that
  needs a new library fails `verifyWeftDependencies` instead of quietly adding it.
- Changing a plugin id or a convention's applied plugins is a repository-wide change; update
  `WEFT.md`, every module's documentation and the verification record together.
- This is a `kotlin-dsl` build, so its scripts are compiled: a syntax error breaks configuration for
  every module.

## Verification

```bash
./gradlew :build-logic:build
./gradlew help --warning-mode all
./gradlew :androidApp:verifyWeftAgents :androidApp:verifyWeftDependencies
```

The app build resolves these conventions through the included build, so a successful
`:androidApp:assembleDebug` and a clean `./gradlew check` are the real end-to-end check. Also confirm
that `./gradlew :weft-gradle-plugin:publishToMavenLocal` in the Weft checkout is current when the
Weft version in `WEFT.md` changes.
