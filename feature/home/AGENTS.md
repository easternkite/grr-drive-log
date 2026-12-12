# :feature:home — Compose Multiplatform screens on the Weft design system

## Role / responsibility

This module owns the whole user interface and its Navigation 3 destinations: the home screen (status
top bar, live recording card with the live OBD-II readout, start/stop bar pinned in the scaffold's
bottom bar, snackbar host for the controller's one-line message, settings card with the car-Bluetooth,
ELM327 adapter, virtual-exhaust (ASD) engine pickers, and HUD simulator entry, recent session list),
the session detail screen (route canvas, statistics grid, export/delete actions), the interactive HUD
overlay and virtual exhaust simulator screen (`TelemetrySimulatorScreen`, `SimulatorDrive`,
`GrrSlider`), and the small formatting helpers the screens share. It is a Compose
Multiplatform module written against
`:weft-core`, not against a UI library: every screen is a `WeftScaffold` frame, every text, button,
switch, card, surface and divider is a `Weft*` component, and every colour, type role, spacing step and
shape comes from `LocalWeftTheme.current`. The one design system the app installs is Montage
(`run.thespot.weft:weft-designsystem-montage`), and this module only declares that leaf — never
`run.thespot.montage:montage-kmp`, Compose Material or Compose Material 3. The screens are stateless:
they receive a `ControllerState` and `GrrActions` and never touch Bluetooth, GPS or the file store,
which keeps every screen renderable in a preview.

## Entry points and public surface

- `GrrApp(weft, entries, controller, offsetMillis, hostActions)` is the single entry point
  `:androidApp` calls. It wraps the Navigation 3 host in `WeftApp(weft)`, so the installed design
  system applies its theme and publishes the tokens, and provides `LocalGrrHostActions` and
  `LocalUtcOffsetMillis` to the destinations. It is previewable: `previewWeft` (the same Montage
  `WeftContribution` the app installs), a fake entry that registers `HomeRoute`, `GrrNavigator()` and
  `NoOpGrrHostActions` render it without Koin or Android.
- `HomeRoute`, `SessionDetailRoute` and `TelemetrySimulatorRoute` are the serializable Navigation 3
  keys. `GrrNavEntry` owns all three destinations, and `grrEntry` installs them into the Weft
  Navigation 3 host.
- `TelemetrySimulatorScreen`, `SimulatorDrive` / `SimulatorTelemetry`, and `GrrSlider` provide the
  in-app HUD overlay and virtual exhaust simulator: `TelemetrySimulatorScreen` scales
  `:feature:overlay`'s `DriveHudOverlay` from its reference `SimulatorFrameWidth` ×
  `SimulatorFrameHeight` viewport into a 16:9 card, drives scripted mock telemetry (`SimulatorDrive`)
  or five stepped `GrrSlider` controls, auditions engine presets through the controller, and releases
  simulator exhaust playback in `DisposableEffect`.
- `GrrHomeModule` scans the feature's entries and `GrrNavigator` binds the feature navigator to
  `WeftNavController`; the app module includes `GrrHomeModule` with `@Module(includes = ...)`.
- `GrrHostActions` is the Android host contract for recording starts, Bluetooth permissions and
  session sharing. `LocalGrrHostActions` and `LocalUtcOffsetMillis` provide those host values to
  destinations without adding Android types to this module.
- `GrrActions` is the screen callback bundle for recording controls, settings, car Bluetooth, the
  ELM327 OBD-II adapter (toggle, scan, select, connect, disconnect, run the read-only UDS probe,
  share its report, capture the resting and operated passes of the comparison scan), the virtual
  exhaust ASD controls (`onToggleExhaustSound`, `onSelectExhaustPreset`, `onPlayExhaustTest`), the
  HUD simulator controls (`onOpenSimulator`, `onCloseSimulator`, `onSimulatorExhaustToggle`,
  `onSimulatorPresetSelected`, `onSimulatorTelemetry`, `onSimulatorStop`), the
  `이동 없어도 저장` toggle, the start slate beep toggle (`onToggleSyncSlate` behind the
  `시작 비프 (영상 싱크)` row), navigation, sharing, deletion, refresh and message dismissal.
- `ObdAdapterSection` / `ObdAdapterRow` render the adapter picker from `ControllerState.obd` and
  `obdDevices`; `UdsProbeRow` sits under the adapter status while the adapter is connected or a probe
  report exists, and `UdsDiffRow` follows it with `기준(정지) 찍기` / `조작(핸들·페달) 찍기` /
  `비교 결과 공유`; `UdsProbeRow` offers `UDS 프로브` / `프로브 중…` and `프로브 결과 공유`; `ObdTelemetryRow` shows
  RPM, throttle and coolant on the first row plus a conditional second row for the transmission
  selector (`기어`: `P`/`R`/`N`/`D3`/`M2` from the TCM block, or the `01A4` number when that is all the
  car answers), live steering (`조향`), brake switch (`브레이크`: `밟음`/`뗌`) and accelerator pedal
  (`엑셀`) on the recording card. `ExhaustSection` renders under the `가상 배기음 (ASD)`
  toggle when enabled with status caption, `엔진 선택` (opening `ExhaustPresetSheetContent` /
  `ExhaustPresetRow` in a sibling `WeftBottomSheet`), and `테스트 사운드` / `재생 중…`. Android-only
  starts, permission requests and both share paths (session JSON and probe report) are delegated
  through `GrrHostActions`.
- `ControllerState` (from `:feature:recording`) is the whole input: recorder snapshot, car link event,
  settings (including the selected car Bluetooth device), paired device list and its permission flag,
  stored sessions, pending stop time and the one-line message.
- `RouteCanvas(samples, modifier)` draws a north-up route preview with Compose Canvas only, using the
  theme's `primary`, `success`, `error`, `outline` and `background` roles.
- `HomeScreen` feeds `ControllerState.message` into one `WeftSnackbarHost` and exposes no message row
  of its own; `onDismissMessage` retires the message from the state as soon as it is shown.

## Dependencies and hierarchy

The module depends on `:core:drivelog`, `:feature:recording` (it reads their models and state), and
`:feature:overlay` (`feature/home → feature/overlay`, for `DriveHudOverlay` inside
`TelemetrySimulatorScreen`), `weft-core`, `weft-navigation`, `weft-designsystem-montage` (the one
design-system leaf), AndroidX
Navigation 3 runtime, Koin core and annotations, Kotlin serialization, Compose runtime/foundation/ui and
`ui-tooling-preview` for the `@Preview` annotation. It applies the Koin Compiler Plugin. Only
`:androidApp` depends on it, and it must stay free of Android APIs so the screens could be reused on
another platform later. The parent map is [the repository AGENTS.md](../../AGENTS.md).

## Rules

- Screens never import a UI library: no `com.wanted.android.wanted.design.*`, no
  `androidx.compose.material*`, no `org.jetbrains.compose.material*`. Text, buttons, toggles, containers,
  dividers and the screen frame come from `:weft-core`; if a component is missing, add it to Weft through
  a policy change rather than working around it here. The one exception is `InlineTextAction`, the
  app-side composition of the `button-text` component: the installed Montage leaf draws
  `WeftButtonVariant.Text` at the row's full width (`WantedTextButton` through `WantedTouchArea` uses
  `fillMaxSize`), which crushed the `weight(1f)` label beside it (v0.2.8 screenshot). It is built only
  from theme tokens, documented in `DESIGN.md`, and must be removed in favour of
  `WeftButtonVariant.Text` once the leaf wraps its content. `GrrSlider` follows the same rule for
  horizontal sliders (not provided by the Montage leaf yet): built purely from `LocalWeftTheme`
  tokens with accessibility range semantics, documented in `DESIGN.md`, and to be replaced once the
  leaf ships a slider.
- Colours, type, spacing and shapes come from `LocalWeftTheme.current`. A hex colour literal is a bug
  unless it is a bundled asset. Text picks a semantic `WeftTextRole` instead of a font size, so the
  screens render in every design system and in light or dark mode.
- Every screen renders inside `WeftScaffold` and applies the received `innerPadding` to its content
  root followed by `consumeWindowInsets(innerPadding)`, with `contentWindowInsets` left at its
  `WindowInsets.safeDrawing` default. That pair is what keeps the content clear of the status bar, the
  display cutout, the gesture bar and the iOS safe area; do not drop it or add a second set of insets.
- A screen whose content can outgrow the viewport is one root `LazyColumn`, never a fixed `Column`
  with a `weight(1f)` child: the weighted child collapses to zero height once a card above it grows and
  nothing scrolls. Such a screen carries the insets in `contentPadding` (`innerPadding` plus the token
  spacing) and keeps each block as its own lazy item, so an expanded settings card, a long session
  list or a short landscape viewport is always reachable by scrolling.
- The start/stop control is the scaffold's `bottomBar`, never a lazy item: it must stay reachable
  while the settings card and the session list scroll under it. `HomeBottomBar` draws its own
  `surface` fill plus a `WeftDivider` top edge, and because the frame already applies
  `WindowInsets.safeDrawing` and places the bar inside it, the bar adds no `navigationBarsPadding()`
  of its own.
- Montage's frame anchors the `snackbarHost` on the bottom edge of the whole screen, over any bottom
  bar, so `HomeScreen` measures the bar with `onSizeChanged` and lifts `WeftSnackbarHost` by exactly
  that height. Measuring, not a hard-coded button height, keeps the snackbar above the button at any
  font scale. The message is shown once from `LaunchedEffect(state.message)` and immediately cleared
  with `onDismissMessage()`: adding it back as a list row would both duplicate it and leave stale text
  to reappear on the next recomposition.
- Every concrete `@Composable` keeps a `@Preview @Composable` wrapper at the bottom of its file, with
  fixed sample state, no GPS/Bluetooth/file access, and `WeftApp(previewWeft) { ... }` around it. The
  Weft scanner (`verifyWeftPlugins`) counts them and fails on a gap; this module carries no
  `WEFT_MISSING_COMPOSE_PREVIEW` suppression.
- The feature owns `HomeRoute`, `SessionDetailRoute`, `TelemetrySimulatorRoute`, and their `@Factory GrrNavEntry`. The app gathers
  entries with `koin.getAll<WeftNavEntry>()`; keep Navigation 3 registration in `grrEntry`, do not
  add Compose Navigation, Voyager, Decompose or a custom back stack, and retain Weft's default
  `WeftNavTransitions`.
- The settings card is the only place that changes recording preferences; keep the car Bluetooth,
  ELM327 adapter, and virtual exhaust (ASD) controls there and keep the "no permission", "no paired
  device" and "no adapter found" states explained to the user. Adapter labels say `ELM327` /
  `OBD-II`; a brand name must not appear in the UI. `UdsProbeRow` and `ExhaustSection` stay inside
  the settings card (no new container level), `ExhaustPresetSheetContent` sits as a sibling
  `WeftBottomSheet` in `HomeScreen`'s root `Box`, and `UdsProbeRow` offers the probe only while the
  adapter is connected and the share action only while a report is held, saying `읽기 전용` about
  what the probe does.
- User-visible strings are Korean; comments, KDoc and preview names' descriptive part follow the
  existing mixed style.

## Verification

```bash
./gradlew :feature:home:verifyWeftAgents :feature:home:verifyWeftPlugins :feature:home:verifyWeftDependencies
./gradlew :feature:home:compileAndroidMain
```

`verifyWeftPlugins` reports `N composable(s), M preview(s)` — 74 and 43 after the virtual exhaust
section, preset sheet, and previews — and a missing preview fails the build. On the Mac mini,
`prevue` renders the previews to PNG so layout regressions (clipped lists, vertical text, inset
overlap) are caught before a phone install.
