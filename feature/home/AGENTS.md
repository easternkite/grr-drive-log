# :feature:home — Compose Multiplatform screens on Montage

## Role / responsibility

This module owns the whole user interface and its Navigation 3 destinations: the home screen (status
header, live recording card, primary start/stop button, message bar, settings card, recent session
list), the session detail screen (route canvas, statistics grid, export/delete actions), and the small
formatting helpers the screens share. It is a Compose Multiplatform module whose only design system
is Montage KMP
(`run.thespot.montage:montage-kmp`): the theme, the buttons, the colours and the type scale all come
from Montage's dark tokens. Material 3 is deliberately absent — montage-kmp 0.0.12 does not publish
Compose API on its Android compile classpath, so app code must not import a material symbol either.
The screens are stateless: they receive a `ControllerState` and `GrrActions` and never touch Bluetooth,
GPS or the file store, which keeps every screen renderable in a preview.

## Entry points and public surface

- `GrrApp(koin, offsetMillis, hostActions)` is the single entry point `:androidApp` calls. It wraps
  `WeftNavHost` in `GrrTheme` and collects every feature entry from Koin.
- `HomeRoute` and `SessionDetailRoute` are the serializable Navigation 3 keys. `GrrNavEntry` owns
  both destinations, and `grrEntry` installs them into the Weft Navigation 3 host.
- `GrrHomeModule` scans the feature's entries and `GrrNavigator` binds the feature navigator to
  `WeftNavController`.
- `GrrHostActions` is the Android host contract for recording starts, Bluetooth permissions and
  session sharing. `LocalGrrHostActions` and `LocalUtcOffsetMillis` provide those host values to
  destinations without adding Android types to this module.
- `GrrActions` is the screen callback bundle for recording controls, settings, car Bluetooth,
  navigation, sharing, deletion, refresh and message dismissal. Android-only starts, permission
  requests and sharing are delegated through `GrrHostActions`.
- `ControllerState` (from `:feature:recording`) is the whole input: recorder snapshot, car link event,
  settings (including the selected car Bluetooth device), paired device list and its permission flag,
  stored sessions, pending stop time and the one-line message.
- `GrrTheme` / `grrType()` bind Montage's `DesignSystemTheme` and type scale; `GrrPrimitives.kt`
  provides `GrrText`, `GrrSwitch` and `GrrDivider` because 0.0.12 exposes no public text composable
  and keeps its switch internal.
- `RouteCanvas(samples, modifier)` draws a north-up route preview with Compose Canvas only.

## Dependencies and hierarchy

The module depends on `:core:drivelog` and `:feature:recording` (it reads their models and state),
`weft-core`, `weft-navigation`, AndroidX Navigation 3 runtime, Koin core and annotations, Kotlin
serialization, Compose runtime/foundation/ui and Montage KMP, plus `ui-tooling-preview` for the
`@Preview` annotation. It applies the Koin Compiler Plugin to expose its annotated module to
`:androidApp`. Only `:androidApp` depends on it, and it must stay free of Android APIs so the screens
could be reused on another platform later. The parent map is
[the repository AGENTS.md](../../AGENTS.md).

## Rules

- No `androidx.compose.material*` / `org.jetbrains.compose.material*` import and no second colour
  palette: read colours through `DesignSystemTheme.colors.*` and text styles through `grrType()`. A
  hex colour literal is a bug unless it is a bundled asset.
- Montage's `WantedTextButton` expands to the largest constraint it is offered, so every one placed in
  a `Row` must pin both sides (`Modifier.size(width = …, height = …)`). The previews make this visible.
- Every concrete `@Composable` keeps a `@Preview @Composable` wrapper at the bottom of its file, with
  fixed sample state, no GPS/Bluetooth/file access, and `GrrTheme` around it where colours are read.
  The Weft scanner (`verifyWeftPlugins`) counts them and fails on a gap.
- The feature owns `HomeRoute`, `SessionDetailRoute`, and their `@Factory GrrNavEntry`. The app gathers
  entries with `koin.getAll<WeftNavEntry>()`; keep Navigation 3 registration in `grrEntry`, do not
  add Compose Navigation, Voyager, Decompose or a custom back stack, and retain Weft's default
  `WeftNavTransitions`.
- `GrrApp` is the Koin-backed Navigation 3 host and cannot run in a preview. Keep its
  `WEFT_MISSING_COMPOSE_PREVIEW` suppression and provide fixed-state previews for the individual
  screens instead.
- The settings card is the only place that changes recording preferences; keep the car Bluetooth
  picker there and keep the "no permission" and "no paired device" states explained to the user.
- User-visible strings are Korean; comments, KDoc and preview names' descriptive part follow the
  existing mixed style.

## Verification

```bash
./gradlew :feature:home:verifyWeftAgents :feature:home:verifyWeftPlugins :feature:home:verifyWeftDependencies
./gradlew :feature:home:compileAndroidMain
```

`verifyWeftPlugins` reports `N composable(s), M preview(s)`; a missing preview fails the build. On the
Mac mini, `prevue` renders the previews to PNG so layout regressions (button expansion, clipped lists,
vertical text) are caught before a phone install.
