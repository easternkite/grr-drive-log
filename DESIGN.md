---
version: alpha
name: "GRR Drive Log"
description: "Dark-only visual specification for GRR Drive Log, mapped onto WeftTheme semantic tokens resolved by the Montage design-system leaf."
colors:
  primary: "#3385FF"
  on-primary: "#FFFFFF"
  secondary: "#1A75FF"
  on-secondary: "#FFFFFF"
  background: "#1B1C1E"
  on-background: "#F7F7F8"
  surface: "#212225"
  on-surface: "#F7F7F8"
  surface-variant: "#0F0F10"
  on-surface-variant: "rgba(174, 176, 182, 0.61)"
  outline: "rgba(112, 115, 124, 0.28)"
  error: "#FF6363"
  success: "#1ED45A"
  disabled-container: "#2E2F33"
  on-disabled: "rgba(152, 155, 162, 0.16)"
typography:
  display:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 56px
    fontWeight: 700
    lineHeight: 72px
    letterSpacing: -0.0319em
  headline:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 32px
    fontWeight: 700
    lineHeight: 44px
    letterSpacing: -0.0253em
  title:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 22px
    fontWeight: 600
    lineHeight: 30px
    letterSpacing: -0.0194em
  body:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 16px
    fontWeight: 400
    lineHeight: 26px
    letterSpacing: 0.0057em
  body-numeric:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 16px
    fontWeight: 400
    lineHeight: 26px
    letterSpacing: 0.0057em
    fontFeature: "tnum"
  label:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 14px
    fontWeight: 500
    lineHeight: 20px
    letterSpacing: 0.0145em
  caption:
    fontFamily: "Pretendard, sans-serif"
    fontSize: 12px
    fontWeight: 400
    lineHeight: 16px
    letterSpacing: 0.0252em
rounded:
  small: 4px
  medium: 8px
  large: 16px
  pill: 999px
spacing:
  xxs: 2px
  xs: 4px
  sm: 8px
  md: 12px
  lg: 16px
  xl: 24px
  xxl: 32px
components:
  screen:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-background}"
    typography: "{typography.body}"
    padding: "{spacing.lg}"
  top-bar:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.on-surface}"
    typography: "{typography.title}"
    padding: "{spacing.lg}"
    height: 56px
  recording-card:
    backgroundColor: "{colors.surface-variant}"
    textColor: "{colors.on-surface}"
    typography: "{typography.display}"
    rounded: "{rounded.large}"
    padding: "{spacing.lg}"
  settings-card:
    backgroundColor: "{colors.surface-variant}"
    textColor: "{colors.on-surface}"
    typography: "{typography.label}"
    rounded: "{rounded.large}"
    padding: "{spacing.lg}"
  session-card:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.on-surface}"
    typography: "{typography.body}"
    rounded: "{rounded.large}"
    padding: "{spacing.lg}"
  empty-state-card:
    backgroundColor: "{colors.surface-variant}"
    textColor: "{colors.on-surface}"
    typography: "{typography.title}"
    rounded: "{rounded.large}"
    padding: "{spacing.xl}"
  route-canvas:
    backgroundColor: "{colors.surface-variant}"
    rounded: "{rounded.large}"
    padding: "{spacing.lg}"
    height: 260px
  metric-label:
    textColor: "{colors.on-surface-variant}"
    typography: "{typography.caption}"
  metric-value:
    textColor: "{colors.on-surface}"
    typography: "{typography.title}"
  stat-value:
    textColor: "{colors.on-surface}"
    typography: "{typography.label}"
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    typography: "{typography.label}"
    rounded: "{rounded.medium}"
    padding: "{spacing.md}"
  button-secondary:
    backgroundColor: "{colors.secondary}"
    textColor: "{colors.on-secondary}"
    typography: "{typography.label}"
    rounded: "{rounded.medium}"
    padding: "{spacing.md}"
  button-text:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.primary}"
    typography: "{typography.label}"
    rounded: "{rounded.small}"
    padding: "{spacing.sm}"
  status-pill:
    backgroundColor: "{colors.surface-variant}"
    textColor: "{colors.on-surface-variant}"
    typography: "{typography.caption}"
    rounded: "{rounded.pill}"
    padding: "{spacing.xs}"
  status-pill-ok:
    backgroundColor: "{colors.surface-variant}"
    textColor: "{colors.success}"
    typography: "{typography.caption}"
    rounded: "{rounded.pill}"
    padding: "{spacing.xs}"
  status-pill-alert:
    backgroundColor: "{colors.surface-variant}"
    textColor: "{colors.error}"
    typography: "{typography.caption}"
    rounded: "{rounded.pill}"
    padding: "{spacing.xs}"
  trigger-badge:
    backgroundColor: "{colors.disabled-container}"
    textColor: "{colors.success}"
    typography: "{typography.caption}"
    rounded: "{rounded.pill}"
    padding: "{spacing.xs}"
  bottom-bar:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.on-surface}"
    typography: "{typography.label}"
    padding: "{spacing.lg}"
  snackbar:
    backgroundColor: "{colors.on-surface}"
    textColor: "{colors.surface}"
    typography: "{typography.body}"
    rounded: "{rounded.medium}"
    padding: "{spacing.md}"
  divider:
    backgroundColor: "{colors.outline}"
    height: 1px
  control-disabled:
    backgroundColor: "{colors.disabled-container}"
    textColor: "{colors.on-disabled}"
    typography: "{typography.label}"
    rounded: "{rounded.medium}"
    padding: "{spacing.md}"
---

# GRR Drive Log Design Spec

Visual specification for `grr-drive-log` (`v0.2.9`), a Weft app on the `kmp-core-client-only` profile targeting Android in this iteration and styled exclusively through `:weft-designsystem:montage`.

## Overview

`grr-drive-log` (`모닝 그르릉 주행 로그`) is a cockpit telemetry recorder for a Hyundai Grandeur IG. It captures filtered GPS tracks and optional ELM327 OBD-II engine readings (`RPM`, throttle, coolant, speed, engine load) while driving, started and stopped automatically by the car's Bluetooth link, so recorded sessions feed the `모닝 그르릉` YouTube channel's dashcam HUD overlay. A session stores elapsed duration, moving duration, distance, route coordinates, and telemetry samples. A separate read-only diagnostic probe asks the standard-OBD and body/chassis controllers which identifiers they answer and saves the raw answers as a shareable JSON report; it never sends a write, control or coding service.

- **Personality:** Direct, instrument-grade, low-glare. Every screen prioritises legibility at a glance inside a dark cabin over decoration.
- **Avoid:** Bright daytime surfaces, ornamental chrome, marketing banners, multi-step onboarding walls, or dense secondary controls that obscure live speed and recording state.
- **Light/dark mode:** **Dark only.** `GrrDesignSystemContribution` in `:androidApp` installs `MontageDesignSystem { darkTheme = true }`. `WeftThemeProvider` therefore always resolves Montage's dark scheme and never follows the system theme; every colour token in this document describes that dark scheme.
- **Launcher icon vs. in-app accent:** The Android launcher icon renders a Lucide `gauge` symbol on a `#0F172A` to `#1E293B` 135° slate gradient with a `#38BDF8` sky-cyan foreground. Inside the app, the accent colour is Montage `primary` (`#3385FF`, signal blue). Icon and UI hue differ today because a Weft app cannot inject a custom palette into `WeftThemeProvider`; closing that gap requires a design-system or leaf change rather than a screen-level override.

## Colors

The YAML `colors:` values mirror what `:weft-designsystem:montage` (Montage KMP `0.0.13`) resolves in dark mode and are never an app-side override. YAML declares only the 15 `WeftColors` roles referenced by `components:` below so unused tokens are not emitted as orphans; all 17 `WeftColors` roles on `LocalWeftTheme.current.colors` are documented here, with the two roles this app never paints marked as leaf defaults.

Maintain at least 4.5:1 contrast for body text against its surface, at least 3:1 for large text and icons, and never paint `onPrimary` directly on `background`.

| `WeftColors` role | YAML key | Hue name | Montage dark token | Resolved value | Meaning and app usage |
| --- | --- | --- | --- | --- | --- |
| `primary` | `primary` | Signal blue | `primaryNormal` (`blue60`) | `#3385FF` | Primary CTA fill (`WeftButtonVariant.Primary`), `InlineTextAction` labels, `RECORDING` indicator, auto-stop grace notice, `GPS 대기` (waiting for fix), selected-device label, route path stroke (with 18% alpha halo), and 12% alpha fill on active `RecordingCard`. |
| `onPrimary` | `on-primary` | Static white | `staticWhite` | `#FFFFFF` | Text drawn on `primary` fills (`주행 기록 시작`, `JSON 내보내기`). Never painted directly on `background`. |
| `secondary` | `secondary` | Deep signal blue | `primaryStrong` (`blue55`) | `#1A75FF` | Secondary action fill (`WeftButtonVariant.Secondary`: `기록 정지`, `삭제`). |
| `onSecondary` | `on-secondary` | Static white | `staticWhite` | `#FFFFFF` | Text drawn on `secondary` fills. |
| `background` | `background` | Cabin charcoal | `backgroundNormalNormal` (`coolNeutral15`) | `#1B1C1E` | Root `WeftScaffold` canvas behind every surface, and inner center dots on `RouteCanvas` start/end markers. |
| `onBackground` | `on-background` | Crisp off-white | `labelNormal` (`coolNeutral99`) | `#F7F7F8` | Primary text and icons drawn directly on `background`. |
| `surface` | `surface` | Elevated slate | `backgroundElevatedNormal` (`coolNeutral17`) | `#212225` | `WeftTopBar`, `HomeBottomBar`, `SessionRow` (`WeftCard`), and inverted text inside `WeftSnackbarHost`. |
| `onSurface` | `on-surface` | Crisp off-white | `labelNormal` (`coolNeutral99`) | `#F7F7F8` | Primary text on surfaces: top-bar titles, active speed readout, `Metric` and `StatCell` values, setting titles, session dates and peak speed, `EmptySessions` heading, and `WeftSnackbarHost` container fill. |
| `surfaceVariant` | `surface-variant` | Deep cockpit black | `backgroundNormalAlternative` (`coolNeutral5`) | `#0F0F10` | Recessed instrument surfaces: `RecordingCard` (standby), `SettingsCard`, `EmptySessions`, `RouteCanvas` frame, and `DeviceStatusBadge` pill. |
| `onSurfaceVariant` | `on-surface-variant` | Muted cool grey | `labelAlternative` (`coolNeutral80Opacity61`) | `rgba(174, 176, 182, 0.61)` (`#AEB0B6` at 61%, Compose `#9CAEB0B6`) | Secondary copy, captions, `STANDBY` label, `km/h` unit, `Metric`/`StatCell` labels, setting subtitles, device addresses and RSSI, session metadata, disconnected/idle badges, and discard/GPS messages. |
| `outline` | `outline` | Hairline slate | `lineNormalNeutral` (`coolNeutral50Opacity28`) | `rgba(112, 115, 124, 0.28)` (`#70737C` at 28%, Compose `#4770737C`) | `WeftDivider` lines (between settings rows, above `ObdTelemetryRow`, top edge of `HomeBottomBar`) and the 4x4 reference grid in `RouteCanvas`. |
| `error` | `error` | Alert coral red | `statusNegative` (`red60`) | `#FF6363` | Active `PulsingDot` (animated 25%–100% alpha), `GpsBadge` failure states (`위치 권한 필요`, `위치 사용 불가`, `GPS 오류`), and `RouteCanvas` route end marker. |
| `onError` | — | Static white | `staticWhite` | `#FFFFFF` | **Leaf default — not painted directly by this app.** Error states paint `error` text or dots on `surfaceVariant` rather than solid `error` banners. |
| `success` | `success` | Signal green | `statusPositive` (`green60`) | `#1ED45A` | Connected dot in `DeviceStatusBadge`, `GpsBadge` live state (`GPS 수신`), connected OBD adapter status, automatic `TriggerBadge` (`자동`), and `RouteCanvas` route start marker. |
| `onSuccess` | — | Static white | `staticWhite` | `#FFFFFF` | **Leaf default — not painted directly by this app.** Positive states paint `success` text or dots on `surfaceVariant` or `disabledContainer`. |
| `disabledContainer` | `disabled-container` | Muted charcoal | `interactionDisable` (`coolNeutral22`) | `#2E2F33` | Fill of disabled controls (`control-disabled`) and pill fill of `TriggerBadge`. |
| `onDisabled` | `on-disabled` | Dim cool grey | `labelDisable` (`coolNeutral70Opacity16`) | `rgba(152, 155, 162, 0.16)` (`#989BA2` at 16%, Compose `#29989BA2`) | Disabled control labels (`control-disabled`) and standby `000` speed readout in `RecordingCard`. |

Launcher-icon note: `#38BDF8` (gauge cyan) on the `#0F172A` to `#1E293B` 135° gradient belongs solely to the launcher icon assets and is not a `WeftColors` role. Screens must never copy `#38BDF8` into Compose code.

## Typography

Montage resolves all six `WeftTypography` / `WeftTextRole` roles on `LocalWeftTheme.current.typography` in the **Pretendard** family (`sp` recorded as `px` at the 1:1 baseline). Select styles strictly through `WeftText(role = WeftTextRole.*)`. Keep at most one `Display` element per screen — the live speed readout on `RecordingCard` — with descending emphasis below it.

| `WeftTextRole` / Token | Montage scale | Metrics (size / line height, weight, tracking) | Job in `grr-drive-log` |
| --- | --- | --- | --- |
| `Display` (`display`) | `display1Bold` | `56px / 72px`, W700, `-0.0319em` | Single screen hero: zero-padded live speed readout (`042`) in `RecordingCard`. |
| `Headline` (`headline`) | `heading1Bold` | `32px / 44px`, W700, `-0.0253em` | Major section headline (reserved; no shipped screen uses `Headline` today). |
| `Title` (`title`) | `title1Bold` | `22px / 30px`, W600, `-0.0194em` | `WeftTopBar` title, `최근 주행` section header, `Metric` values, `SessionRow` peak speed, `EmptySessions` heading. |
| `Body` (`body`) | `body1ReadingRegular` | `16px / 26px`, W400, `+0.0057em` | Default reading copy and `WeftSnackbarHost` feedback banners. |
| `body-numeric` | Leaf requirement (`tnum` on body metrics) | `16px / 26px`, W400, `+0.0057em`, `fontFeature: "tnum"` | Tabular-figure requirement for live speed, durations, distance, sample counts, and OBD-II telemetry (`RPM`, throttle, coolant) so ticking digits do not jitter horizontally. |
| `Label` (`label`) | `label1Medium` | `14px / 20px`, W500, `+0.0145em` | `WeftButton` labels, `RECORDING`/`STANDBY` indicator, setting and picker row titles, `선택됨` tag, `SessionRow` dates, `StatCell` values. |
| `Caption` (`caption`) | `caption1Regular` | `12px / 16px`, W400, `+0.0252em` | `Metric` and `StatCell` labels, `km/h` unit, `DeviceStatusBadge`, `GpsBadge`, `TriggerBadge`, setting subtitles, Bluetooth addresses/RSSI, auto-stop grace and discard notices, session timestamps. |

Because `WeftText` takes a `WeftTextRole` rather than a Compose `TextStyle`, a screen cannot set `fontFeatureSettings = "tnum"` directly. The `body-numeric` token records tabular figures as a requirement on the Montage leaf; screens continue to pass the semantic role (`Display`, `Title`, or `Label`) rather than hand-rolling a `TextStyle`.

## Layout

All layout sits on a 4dp grid expressed through the seven `WeftSpacing` tokens on `LocalWeftTheme.current.spacing` (recorded at `1dp -> 1px` in YAML).

| Token | Compose `Dp` | YAML value | App usage |
| --- | --- | --- | --- |
| `xxs` | `2.dp` | `2px` | Vertical gap between label and value in `Metric` and `StatCell`, between row title and subtitle, and vertical padding inside `TriggerBadge`. |
| `xs` | `4.dp` | `4px` | Dot-to-label gap in `DeviceStatusBadge`, vertical padding inside `DeviceStatusBadge`, gap below `RecordingCard` speed, and gap below `SessionRow` date. |
| `sm` | `8.dp` | `8px` | Horizontal gap between status indicators and labels, `PulsingDot` and `DeviceStatusBadge` status-dot square size, gap between detail action buttons, vertical row padding in `SettingsCard`, and horizontal padding inside `TriggerBadge`. |
| `md` | `12.dp` | `12px` | Vertical gap between top-level items on `HomeScreen`, top list padding, vertical padding inside `HomeBottomBar`, and gap between rows in `StatsGrid`. |
| `lg` | `16.dp` | `16px` | Screen horizontal gutter, `RecordingCard` and `SessionRow` inner padding, `RouteCanvas` inner padding, `SettingsCard` horizontal padding, and vertical item gap on `SessionDetailScreen`. |
| `xl` | `24.dp` | `24px` | Horizontal spacing between sibling `Metric` blocks (`RecordingCard` and `ObdTelemetryRow`), `EmptySessions` inner padding, and bottom padding on `SessionDetailScreen`. |
| `xxl` | `32.dp` | `32px` | Bottom list padding on `HomeScreen` so the last `SessionRow` clears the pinned bottom bar comfortably. |

Edge-to-edge and scrolling rules:

- `MainActivity` calls `enableEdgeToEdge()`, and every screen renders inside `WeftScaffold` with the default `WindowInsets.safeDrawing`.
- Each screen's single root `LazyColumn` merges `innerPadding` with token spacing into `contentPadding` and calls `consumeWindowInsets(innerPadding)`.
- `HomeScreen` measures `HomeBottomBar` with `onSizeChanged` and lifts `WeftSnackbarHost` by that measured height so snackbars sit cleanly above the start/stop button at any font scale.
- The car-Bluetooth, ELM327 device, and virtual exhaust engine pickers open modal `WeftBottomSheet` overlays above `WeftScaffold`, so `HomeScreen` keeps a single root `LazyColumn` with no nested vertical scroll container; inside each sheet, the list is its own `LazyColumn` capped at `spacing.xxl * 8`.
- **Component sizing without literal `dp`:** Compact text actions are drawn by `InlineTextAction` at their intrinsic size (never a fixed `dp` width or height), status dots (`PulsingDot` and `DeviceStatusBadge`) are one `spacing.sm` square, the `삭제` action takes its intrinsic width beside `JSON 내보내기` (`weight(1f)`), and the `RouteCanvas` frame is a responsive `1.4:1` surface at the content width (`fillMaxWidth().aspectRatio(1.4f)` — YAML `route-canvas.height: 260px` remains only as the lintable nominal baseline).

## Elevation & Depth

`WeftTheme` exposes no elevation or shadow token. Layering on the dark cabin canvas relies strictly on surface contrast and `outline` dividers:

- **Level 0 (`background`, `#1B1C1E`):** `WeftScaffold` viewport behind scrolling content.
- **Level 1 (`surface`, `#212225` / `surfaceVariant`, `#0F0F10`):** Elevated chrome and tappable session rows (`WeftTopBar`, `HomeBottomBar`, `SessionRow` via `WeftCard`) sit on `surface`; recessed cockpit panels (`RecordingCard` in standby, `SettingsCard`, `EmptySessions`, `RouteCanvas` frame) sit on `surfaceVariant`. Active recording shifts `RecordingCard` to `primary` at 12% alpha.
- **Level 2 (maximum):** Pill badges nested inside Level 1 containers — `DeviceStatusBadge` (`surfaceVariant`) inside `WeftTopBar` (`surface`), and `TriggerBadge` (`disabledContainer`) inside `SessionRow` (`surface`).
- **Dividers (`outline`):** `WeftDivider` separates rows inside `SettingsCard`, separates live GPS metrics from `ObdTelemetryRow`, marks the top edge of `HomeBottomBar`, and draws the 4x4 grid inside `RouteCanvas`.

Two container levels (`surface` containing `surfaceVariant` or `disabledContainer`) is the hard maximum; never nest cards deeper.

## Shapes

Corner geometry comes solely from `LocalWeftTheme.current.shapes` (`1dp -> 1px` in YAML, `pill` recorded as `999px`):

- `small` (`4.dp` / `4px`): compact `InlineTextAction` targets and inline tags.
- `medium` (`8.dp` / `8px`): `WeftButton` (`Primary` and `Secondary`), `WeftSnackbarHost` banners, and default form controls.
- `large` (`16.dp` / `16px`): `RecordingCard`, `SettingsCard`, `EmptySessions`, `RouteCanvas` container (`WeftSurface(shape = theme.shapes.large)`), and `WeftCard` (`SessionRow`, which the Montage leaf clips to `16.dp`).
- `pill` (`CircleShape` / `999px`): `DeviceStatusBadge`, `TriggerBadge`, `WeftSwitch` tracks, `PulsingDot`, and circular connection status dots.

## Voice & Content Strategy

All user-visible copy is Korean. Standard telemetry abbreviations and units (`GRR DRIVE LOG`, `RECORDING`, `STANDBY`, `GPS`, `km/h`, `RPM`, `OBD-II`, `ELM327`, `JSON`, `dBm`) stay in Latin uppercase or SI symbols. Never display third-party OBD-II adapter brand names in the UI; refer to hardware generically as `ELM327` / `OBD-II`.

- **Sentence style:** Use concise polite-formal Korean (`합니다` / `습니다`) for setting subtitles, status notices, and empty or permission prompts (for example, `시동을 걸고 블루투스가 연결되면 자동으로 시작합니다`, `120초 안에 다시 연결되면 기록을 이어갑니다` (유예 시간에서 계산한 초를 씁니다), `차량 연결이 끊겨 잠시 후 자동 종료합니다`, `시동이 꺼진 것으로 보여 기록을 종료했습니다`, `아직 기록이 없습니다`, `짧은 세션은 저장하지 않았습니다`, `이동이 없어 저장하지 않았습니다`). Omit trailing periods on titles, metric labels, badges, and button text.
- **Two distinct duration labels:** Never merge total elapsed time and moving time into one label:
  - `주행 시간` — total elapsed session time from start to stop, including stationary intervals.
  - `주행 시간(이동)` — moving duration only, counting intervals where speed exceeds 3 km/h.
- **Canonical domain terminology:**
  - Live and detail metrics: `시간`, `거리`, `지점`, `주행 시간`, `주행 시간(이동)`, `이동 거리`, `최고 속도`, `평균 속도`, `기록 지점`, `최고 km/h`, `RPM`, `스로틀`, `냉각수`, `조향`, `브레이크` (`밟음`/`뗌`), `엑셀`.
  - GPS and car-link status: `GPS 수신`, `GPS 대기`, `위치 권한 필요`, `위치 사용 불가`, `GPS 오류`, `차량 연결됨`, `차량 연결 없음`, `연결 확인 중`, `연결 중`, `연결 안 됨`, `연결 오류`, `선택 안 함`, `선택됨`.
  - Diagnostics: `진단 ECU에 읽기 전용 UDS 질의를 보냅니다`, `UDS 프로브 12/58 진행 중`, `UDS 프로브 완료 · 응답 3건 · 결과를 공유할 수 있습니다`, and the snackbar lines `UDS 프로브를 시작합니다 · 읽기 전용 질의 58건`, `UDS 프로브 완료 · 응답 3건 / 58건`, `UDS 프로브가 중단됐습니다 · OBD-II 연결을 확인하세요`. Say `읽기 전용`; never suggest that the probe writes to or configures a controller.
  - Virtual exhaust (ASD): `가상 배기음 (ASD)` toggle with subtitle `OBD-II RPM에 맞춰 엔진 배기음을 스피커로 재생합니다`, idle caption `어댑터를 연결하면 재생됩니다`, active caption `재생 중 · {엔진} · {RPM} RPM`, sheet title `엔진 선택`, row caption `실시간 RPM 연동 · 22 kHz 루프`, and selected tag `선택됨`.
  - HUD simulator: `HUD 시뮬레이터` (entry subtitle `오버레이와 배기음을 차 없이 조정합니다`), `Mock 주행 재생`, `엔진 소리 켜기`, and the five telemetry sliders `엔진 RPM`, `속도`, `엑셀`, `브레이크`, `핸들 조향각`.
  - Session trigger badges: `자동` (car Bluetooth), `수동` (manual start).
- **Button labels (verb phrases):**
  - Primary and secondary CTAs: `주행 기록 시작` (idle), `기록 정지` (recording), `JSON 내보내기`, `삭제`.
  - Text actions (`InlineTextAction`, the app-side composition of `button-text`): `← 목록`, `← 뒤로`, `새로고침`, `기기 선택`, `어댑터 선택`, `엔진 선택`, `테스트 사운드` (`재생 중…` while the test sweep runs), `열기`, `닫기`, `권한 허용`, `주변 기기 검색` (`검색 중…` while scanning), `연결` / `연결 해제`, `취소`, `UDS 프로브` (`프로브 중…` while the probe runs), `프로브 결과 공유`.
- **Numeric and date formatting:** Zero-pad the hero speed to three digits (`042`); show summary speeds as whole integers (`92`); format durations as `mm:ss` under one hour and `h:mm:ss` at or above one hour; show distance in `m` below 1 km and one-decimal `km` at or above 1 km; format session dates as `YYYY.MM.DD (요일)` and local timestamps as `MM/DD HH:mm`.

## Components

Screens are composed exclusively from `:weft-core` primitives: `WeftScaffold`, `WeftTopBar`, `WeftSurface`, `WeftCard`, `WeftText`, `WeftButton` (`Primary`, `Secondary`), `WeftSwitch`, `WeftDivider`, `WeftSnackbarHost(rememberWeftSnackbarState())`, `WeftBottomSheet`, and `WeftDialog`, plus the app's `InlineTextAction` for the `button-text` component. In v0.2.9, `WeftBottomSheet` presents the car-Bluetooth and ELM327 adapter picker lists, and `WeftDialog` presents the blocking session-delete confirmation.

`InlineTextAction` exists because of a defect in the installed Montage leaf: its `button-text` implementation (`WantedTextButton` through `WantedTouchArea`) measures its content with `fillMaxSize` against the container's maximum width, so a `WeftButton(variant = WeftButtonVariant.Text)` placed in a `Row` took the whole line and squeezed the `weight(1f)` text beside it down to one character per line (`v0.2.8`). Until `run-spot/Weft` corrects the leaf, the app composes the same documented component from tokens only — `surface` fill, `primary` (`onDisabled` when disabled) `Label` text, `rounded.small`, `spacing.sm` padding, one `maxLines` line — so the action wraps its label and keeps its intrinsic width. This is a screen-level composition of a `DESIGN.md` component, not a second design system or a palette override; it must be deleted in favour of `WeftButtonVariant.Text` once the leaf wraps its content.
- **`InlineTextAction`:** `Box` with `clip(theme.shapes.small)`, `background(colors.surface)`, `clickable(enabled, onClick)`, `padding(theme.spacing.sm)`, and one `WeftText(role = Label, color = primary | onDisabled, maxLines = 1)`. It never takes `weight`, never paints a container level of its own beyond the Level 1 `surface` chip the YAML specifies, and every usage sits at the end of a `Row` whose label uses `weight(1f, fill = false)` with `TextAlign.End`.
- **`GrrSlider`:** app-composed horizontal slider used because the installed Montage / Weft leaf does not provide a Slider primitive yet. Built strictly from `LocalWeftTheme` tokens (no literal `dp`, no hex colours, no Material/Montage imports): a top `Row` with `label` (`Label` in `onSurface` / `onDisabled`) and right-aligned `value` (`Label` in `primary` / `onDisabled`), over a pill track (`outline` / `disabledContainer`), pill fill (`primary` / `onDisabled`), and circular `spacing.md` thumb (`onPrimary` with `primary` ring, or `disabledContainer` with `onDisabled` ring when disabled), wired to tap and horizontal drag gestures plus `progressBarRangeInfo` accessibility semantics. Replace with the Weft leaf's native slider once one ships.

- **Home screen (`HomeScreen`):** `WeftScaffold` with `WeftTopBar` (`GRR DRIVE LOG` title + `DeviceStatusBadge`), `HomeBottomBar` in `bottomBar`, `WeftSnackbarHost` in `snackbarHost`, and one root `LazyColumn` rendering `RecordingCard`, `SettingsCard`, the `최근 주행` header with `새로고침` text button, and `EmptySessions` or `SessionRow` cards. Handles four core states: standby, recording, auto-stop grace (`차량 연결이 끊겨 잠시 후 자동 종료합니다`), and first run without permissions (`위치 권한 필요` with empty session list).
- **`RecordingCard`:** `WeftSurface` (`rounded.large`, `spacing.lg` padding; `surfaceVariant` in standby, `primary` at 12% alpha while recording). Displays `PulsingDot` (`error` dot) + `RECORDING` (`primary`) or `STANDBY` (`onSurfaceVariant`), `GpsBadge`, live speed in `WeftTextRole.Display` (`onSurface` when recording, `onDisabled` in standby) beside `km/h` (`Caption`), three `Metric` blocks (`시간`, `거리`, `지점` — `Caption` in `onSurfaceVariant` over `Title` in `onSurface`), an optional `WeftDivider` + two-row `ObdTelemetryRow` (first row `RPM`, `스로틀`, `냉각수`; conditional second row `조향`, `브레이크` (`밟음`/`뗌`), `엑셀`, omitted entirely when all three are absent), and conditional `Caption` status lines (auto-stop grace in `primary`, non-live GPS message and discard reason in `onSurfaceVariant`).
- **Status pills and badges:** `DeviceStatusBadge` (`status-pill` on `surfaceVariant` with `success` dot when connected and `onSurfaceVariant` dot/text otherwise); `GpsBadge` (`Caption` tinted `success` for `GPS 수신`, `primary` for `GPS 대기` while waiting for a fix, `onSurfaceVariant` when idle, and `error` for `위치 권한 필요` / `위치 사용 불가` / `GPS 오류`); `TriggerBadge` (`disabledContainer` pill with `success` text for `자동` or `onSurfaceVariant` text for `수동`).
- **`SettingsCard`:** `WeftSurface` (`surfaceVariant`, `rounded.large`) separated by `WeftDivider` into `CarBluetoothSection` (`기기 선택` text button opening a modal `WeftBottomSheet` with `닫기`, a `권한 허용` notice when permission is missing, or a bounded `LazyColumn` of paired devices plus `선택 안 함`), `ObdAdapterSection` (live adapter status tinted `success` when connected, automatic background reconnection to the saved adapter while foregrounded, linked to the car, or recording, an `어댑터 선택` text button opening a modal `WeftBottomSheet` with `닫기`, `권한 허용`, `주변 기기 검색`, `연결`/`연결 해제`, and a bounded `LazyColumn` of scanned adapters, plus `UdsProbeRow` while an adapter is connected or a probe report exists), the `가상 배기음 (ASD)` `ToggleRow` with its conditional `ExhaustSection`, a `WeftDivider`-separated `HUD 시뮬레이터` entry row (`오버레이와 배기음을 차 없이 조정합니다` + `열기` `InlineTextAction`, placed in `SettingsCard` rather than `HomeScreen`'s `WeftTopBar` because the top bar holds `DeviceStatusBadge` and adding actions there would crowd the title), and five `ToggleRow` controls (`WeftSwitch`) for OBD-II recording, auto-start, auto-stop (covering both the two-minute car-Bluetooth disconnect grace, re-read every five seconds inside it, and the 45 s engine-off quiet rule with `시동이 꺼진 것으로 보여 기록을 종료했습니다`), saving stationary sessions, and the start slate beep (`시작 비프 (영상 싱크)`, on by default: a 1 kHz 120 ms tone when a session begins, whose request instant is stamped into the log as `syncBeepAtMillis` so a dash-camera video can be aligned with it rather than by hand), closed by a `배터리 최적화 예외` row (`적용됨 · 화면이 꺼져도 기록이 유지됩니다` when exempt, `화면이 꺼진 주행에서 기록이 끊길 수 있습니다` in `error` with a `허용` `InlineTextAction` when it is off, `이 기기에서는 상태를 읽을 수 없습니다` when the platform cannot answer).
- **`ExhaustSection` and `ExhaustPresetSheetContent`:** shown directly below the `가상 배기음 (ASD)` toggle inside `SettingsCard` when enabled (adding no container level, colour, or type role). Renders one `Caption` (`onSurfaceVariant`) reading `재생 중 · {preset.label}` (with ` · {rpm} RPM` appended when a live reading is active) or `어댑터를 연결하면 재생됩니다`, followed by right-aligned `InlineTextAction` buttons `엔진 선택` and `테스트 사운드` (`재생 중…`, disabled during the 4 s sweep). `엔진 선택` opens a sibling modal `WeftBottomSheet` (`ExhaustPresetSheetContent`) with title `엔진 선택`, `닫기`, and a bounded `LazyColumn` of four `ExhaustPresetRow` items (engine label in `Label`/`onSurface`, `실시간 RPM 연동 · 22 kHz 루프` in `Caption`/`onSurfaceVariant`, and `선택됨` in `Label`/`primary` on the active preset).
- **`UdsProbeRow`:** a `Caption` status line (`onSurfaceVariant`) under the adapter status, followed by right-aligned `InlineTextAction` buttons at intrinsic size. The line reads `진단 ECU에 읽기 전용 UDS 질의를 보냅니다` before the first probe, `UDS 프로브 12/58 진행 중` while it runs, and `UDS 프로브 완료 · 응답 3건 · 결과를 공유할 수 있습니다` once a report exists. `UDS 프로브` (label `프로브 중…`, disabled while running) appears only while the adapter is connected; `프로브 결과 공유` appears only when a report is held (enabled again once the run ends). Both are text buttons inside the existing settings card, so the row adds no container level, colour or type role. The probe writes a versioned, read-only diagnostic report (`uds-probe-YYYYMMDDTHHMMSS.json`, UTC stamp) and hands it to the share sheet through the same `FileProvider` authority the session JSON uses, as `application/json` with the chooser title `UDS 프로브 공유`.
- **Session list (`SessionRow` and `EmptySessions`):** `SessionRow` uses a clickable `WeftCard` (`surface`/`onSurface`) showing session date (`Label`), `TriggerBadge`, timestamp/duration/distance metadata (`Caption`), and right-aligned peak speed (`Title` + `최고 km/h` `Caption`). `EmptySessions` uses `WeftSurface` (`surfaceVariant`, `rounded.large`, `spacing.xl` padding) with centered `아직 기록이 없습니다` (`Title`) and setup guidance (`Caption`, `onSurfaceVariant`).
- **Primary CTA (`HomeBottomBar`):** Pinned in `WeftScaffold(bottomBar = { ... })` on `surface` with a top `WeftDivider`, containing one full-width `WeftButton`: `WeftButtonVariant.Primary` (`주행 기록 시작`) while idle, switching to `WeftButtonVariant.Secondary` (`기록 정지`) while recording. Never float the primary action inside scrolling content.
- **Session detail screen (`SessionDetailScreen`):** `WeftScaffold` with `WeftTopBar` (session date title, `← 목록` `InlineTextAction` navigation action, `TriggerBadge` action) and one root `LazyColumn` holding start-time/vehicle metadata (`Caption`), `RouteCanvas` (north-up Compose `Canvas` in a responsive `1.4:1` `surfaceVariant` `rounded.large` frame sized from content width, using `outline` for the 4x4 grid, `primary` for the route stroke and 18% halo, `success` for the start dot, `error` for the end dot, and `background` for marker cores), `StatsGrid` (six `StatCell` items in two rows: `주행 시간`, `이동 거리`, `최고 속도`, `평균 속도`, `기록 지점`, `주행 시간(이동)` — each `Caption` over `Label`), and an action row with `JSON 내보내기` (`WeftButtonVariant.Primary`, `weight(1f)`) and `삭제` (`WeftButtonVariant.Secondary`, intrinsic width). Tapping `삭제` opens a confirmation `WeftDialog` (`기록을 삭제할까요?` / `삭제한 기록은 복구할 수 없습니다.`, `취소` text button and `삭제` secondary button) before calling `onDeleteSession`.
- **HUD simulator screen (`TelemetrySimulatorScreen`):** `WeftScaffold` with `WeftTopBar` (`HUD 시뮬레이터` title and `← 뒤로` `InlineTextAction`) and one root `LazyColumn` (no nested vertical scroll) plus a sibling `WeftBottomSheet` for preset selection. Top-to-bottom items: (1) a 16:9 `SimulatorHudPreview` rendering `:feature:overlay`'s `DriveHudOverlay(layout = OverlayHudLayout.Corner)` at `OverlayHudDefaults.SimulatorFrameWidth` × `SimulatorFrameHeight` (`1080 × 608 dp`) over `OverlayHudDefaults.theme.colors.surface` and scaling it down to screen width, followed by `{rpm} RPM · {speed} km/h · 조향 {deg}°` (`Caption`); (2) `Mock 주행 재생` `ToggleRow` driving `SimulatorDrive.telemetryAt` via `withFrameNanos` (disabling manual sliders while playing and retaining the last frame when paused); (3) five stepped `GrrSlider` controls — `엔진 RPM` (`700..7500`, step 50, default 900), `속도` (`0..200 km/h`, step 1), `엑셀` (`0..100 %`, step 1, drives both `accelPedalPercent` and `throttlePercent`), `브레이크` (`0..100 %`, step 1), and `핸들 조향각` (`-540..+540°`, step 5); (4) `WeftDivider` followed by `엔진 소리 켜기` `ToggleRow`, active caption `{preset.label} · {rpm} RPM에 맞춰 재생 중`, and `엔진 선택` `InlineTextAction` opening the four-preset `WeftBottomSheet` (`선택됨` indicator; switching restarts playback immediately). `DisposableEffect(Unit)` calls `onSimulatorStop()` on screen exit so audio always stops and OBD-driven ASD resumes cleanly.
- **Transient confirmation (`WeftSnackbarHost`):** `HomeScreen` forwards `ControllerState.message` once to `WeftSnackbarHost(rememberWeftSnackbarState())` in `WeftScaffold`'s `snackbarHost` slot and immediately calls `onDismissMessage()` so messages never repeat across recompositions.
- **Empty, loading, and error states:** Empty session lists render `EmptySessions` on `surfaceVariant` with `onSurfaceVariant` copy; loading a session log keeps `RouteCanvas` framed on its `outline` grid and populates `StatsGrid` from `summary.stats` so layout bounds do not jump; GPS or permission failures paint the `error` role (`GpsBadge`) paired with explanatory copy and an explicit recovery control (`권한 허용`), never neutral `surface` alone.
- **Icons:** v0.2.7 uses text labels, circular status dots (`spacing.sm` square), and Compose `Canvas` without vector icon packs. Any future icons must inherit adjacent text colour (`onSurface`, `onSurfaceVariant`, or `onPrimary` inside filled buttons).

`npx --yes @google/design.md lint DESIGN.md` exits `0` with no errors and three `contrast-ratio` findings, all on Montage's own pairings rather than app overrides: `button-primary` `#FFFFFF` on `#3385FF` at 3.54:1, `button-secondary` `#FFFFFF` on `#1A75FF` at 4.17:1, and `button-text` `#3385FF` on `#212225` at 4.50:1. The app does not restyle them; closing any of them needs a leaf or design-system change, so they are recorded here rather than fixed in screen code. The same ownership applies to `control-disabled`, whose `on-disabled` label is `#989BA2` at 16% — the dimmest pairing in the app — and to the 12% `primary` tint that marks an active `RecordingCard`, which is a fill-only treatment that carries no text.

## Overlay HUD (video compositing)

`:feature:overlay` draws the telemetry HUD that is burned over dashcam footage: one transparent
Compose frame per time sample, rendered headless on the PC at 60 fps and streamed into `ffmpeg`, plus
the same composables inside the app. It is a second *surface* for the same tokens, not a second design
system.

### Why the HUD carries its own token contract

`run.thespot.weft:weft-core` and the Montage leaf publish no JVM Desktop target, so a Desktop source
set cannot read `LocalWeftTheme`. The module therefore declares `OverlayHudTheme` — colours,
typography, spacing and shapes with exactly the shape of the `WeftTheme` contract — and reads it
through `LocalOverlayHudTheme`:

- `OverlayHudDefaults.theme` is the video palette: a translucent cockpit over footage, tabular
  monospace digits, sized for a 1080p frame. The renderer and every preview use it.
- `androidMain` exposes `OverlayHudTheme.fromWeft(LocalWeftTheme.current)`, which projects the
  installed design system's roles onto the same contract, so an in-app HUD inherits Montage's
  palette, family, spacing grid and shapes instead of the video palette.

Every literal colour, `Dp` and `sp` in the module lives in `OverlayHudTheme.kt`; a component file
reads only tokens, exactly as the screens do.

### Palette

| Token | Value | `DESIGN.md` role | Job in the HUD |
| --- | --- | --- | --- |
| `surface` | `#A60B0C0E` | `surface-variant` at 65% | card fill behind each gauge, translucent over video |
| `surfaceStroke` | `#1AFFFFFF` | `outline` | 1 dp card edge |
| `text` | `#F4F5F7` | `on-surface` | speed and numeric readouts |
| `textDim` | `#9EF4F5F7` | `on-surface-variant` | captions, units, tick marks |
| `accent` | `#38BDF8` | `primary` | tachometer sweep, travelled route, current-position dot |
| `acceleratorLow` | `#38BDF8` | `primary` | accelerator bar gradient, bottom |
| `acceleratorHigh` | `#22C55E` | `success` | accelerator bar gradient, top; route start dot |
| `brake` | `#EF4444` | `error` | brake bar, tachometer redline zone |
| `routeDim` | `#42F4F5F7` | `on-surface-variant` at 26% | untravelled route on the fitted inset card |
| `routeAhead` | `#22E1FF` | `primary` (bright cyan) | road still ahead of the car on the chase camera |
| `grid` | `#14FFFFFF` | `outline` | mini-map reference grid |
| `tube` | `#24FFFFFF` | `outline` | arc track, wheel rim, pedal-bar tracks |

The instrument cyan, green and red exist only on this video surface. They are the launcher icon's
instrument family (`#38BDF8`) and the pedal semantics the frame needs, and the screens never paint
them: app screens keep the Montage roles in the table above. Typography is monospace on video because
no Pretendard travels with a headless render, and every numeric role sets `fontFeatureSettings =
"tnum"` so a ticking digit never shifts the frame.

### Components

- **`RpmSpeedArcGauge`** — a 270° tachometer starting at 135°: a `tube` track, the
  `redlineRpm..maxRpm` band in `brake` underneath, one `textDim` tick per 1,000 rpm, and the live
  `accent` sweep on top. The centre holds the zero-padded speed in `Display`-scale tabular figures
  with `km/h` below it, and the bottom line reads `RPM`. A missing speed draws `---`; a missing rpm
  leaves the sweep empty. When the log carries a transmission gear, a `GearBadge` chip sits above the
  speed (`N` for the neutral/park byte, `1`–`10` for a forward gear); a log without one draws no chip.
- **`GearBadge`** — the gear chip: `accent` tabular text on a `surface` pill with a `surfaceStroke`
  edge, `readout` scale on the corner arc and `podsReadout` inside the twin-pod cluster. It reuses
  the `surface` token rather than the pod fill so it stays legible on both.
- **`PedalBarsGauge`** — two vertical rounded bars on `tube` tracks: the accelerator fills with a
  vertical `accent`→`success` gradient, the brake with solid `error`. Percentages sit above the bars
  in tabular figures, `ACC` and `BRK` below in `caption`. When the UDS accelerator pedal is absent
  the bar falls back to the throttle plate reading, and shows `–` when both are absent.
- **`SteeringWheelGauge`** — a vector wheel (rim, hub, three spokes) that rotates by the steering
  angle, clamped to ±540°, with a fixed 12 o'clock index outside the rotating rim and an `accent`
  marker on it. The degree readout (`+124°`) sits under the wheel with `STEER` beneath it. A missing
  angle rests the wheel at 0° in track colours.
- **`MiniRouteMap`** — a `surface` card with a `surfaceStroke` edge. Two modes:
  - **Chase camera (default in the video HUD)**: the high-zoom Mapbox tile under the car is cropped
    to the card, the car sits dead centre at 34 % of the card's short side, and only the road still
    ahead is drawn in `routeAhead` over a `surface` casing — the travelled road, the whole-route tail
    and the start dot are erased, not dimmed. The card is always north up; only the car image turns
    with the bearing.
  - **Fitted inset** (no tile source: `--map-backdrop none`, `file`, `carto`, or `--map-camera fit`):
    the whole route in `routeDim`, the travelled part in `accent` with a translucent halo, a `success`
    start dot and the marker at 11 % of the card at the travelled end, on the `grid` when no backdrop
    image exists. Route points are fitted by `normalizeRoute`, which keeps the shape (Mercator, north
    up).
- **`DriveHudOverlay`** — composes all four on a transparent root. `Corner` puts the speed cluster
  bottom-left, the pedals and wheel beside it and the map bottom-right, with a `GRR DRIVE LOG`
  wordmark and elapsed time top-left; `BottomStrip` lays brand, arc, pedals, wheel and map in one
  translucent strip along the bottom edge. `showBrand = false` drops the wordmark for a tighter
  frame. `Pods` (the video HUD) draws no wordmark at all so the windshield above its bottom-left and
  bottom-right pods stays clear; the pods draw no footer line, and the left pod ends tight under the
  arc to keep vertical coverage minimal.

### Rendering rules

- The HUD root never paints the frame; only the card fills are opaque, so the render composites over
  footage with real alpha (`prores_ks -profile:v 4444 -pix_fmt yuva444p10le`).
- The default frame is 1920×1080 at `Density(1f)`, so one `Dp` is one pixel and the exported HUD is
  identical at any render size that scales the same way.
- A frame is a pure function of its time sample: no clock, no animation, no state that survives a
  frame, so the same session renders the same bytes twice.
- `--preview-png` writes one frame at a chosen timestamp; it is the acceptance check for every HUD
  change before a video is rendered.

## Do's and Don'ts

- Do render every screen inside `WeftScaffold` with one root `LazyColumn` and never nest vertical scroll containers inside it.
- Do keep container nesting to at most two levels (`surface` containing `surfaceVariant` or `disabledContainer`); never nest a card inside a card beyond one container level.
- Do read every colour, typography role, spacing step, and corner shape from `LocalWeftTheme.current`; never write literal colours, corner radii, or `dp` spacing values in screen code, and never copy hex values, font sizes, or pixel values from `DESIGN.md` into Kotlin.
- Do provide a `@Preview @Composable` with deterministic sample state wrapped in `WeftApp(previewWeft)` for every concrete UI composable (use function-level `@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")` with `// WEFT_MISSING_COMPOSE_PREVIEW: <reason>` on the preceding line only when genuinely non-previewable).
- Do keep `WeftNavTransitions` (5% slide plus fade) from `:weft-navigation` as the sole navigation animation; never invent custom transitions or add another navigation stack.
- Don't install or declare a second design system alongside `MontageDesignSystem { darkTheme = true }` recorded in `WEFT.md`.
- Don't import `MaterialTheme`, `MiuixTheme`, `androidx.compose.material*`, `org.jetbrains.compose.material*`, `top.yukonga.miuix.*`, `run.thespot.montage.*`, or `com.wanted.android.wanted.design.*` in `:androidApp` or `:feature:home`.
- Don't paint any colour that the installed Montage leaf does not resolve (including the `#38BDF8` launcher-icon cyan) or inject an app-side palette.
