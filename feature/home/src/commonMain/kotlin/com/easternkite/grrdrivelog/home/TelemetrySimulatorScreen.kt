package com.easternkite.grrdrivelog.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.InterpolatedTelemetryFrame
import com.easternkite.grrdrivelog.home.simulator.SimulatorDrive
import com.easternkite.grrdrivelog.home.simulator.SimulatorTelemetry
import com.easternkite.grrdrivelog.overlay.DriveHudOverlay
import com.easternkite.grrdrivelog.overlay.OverlayHudDefaults
import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import com.easternkite.grrdrivelog.overlay.ProvideOverlayHudTheme
import com.easternkite.grrdrivelog.recording.ControllerState
import com.easternkite.grrdrivelog.recording.ExhaustSoundState
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import run.thespot.weft.core.WeftApp
import run.thespot.weft.core.designsystem.LocalWeftTheme
import run.thespot.weft.core.designsystem.WeftBottomSheet
import run.thespot.weft.core.designsystem.WeftDivider
import run.thespot.weft.core.designsystem.WeftScaffold
import run.thespot.weft.core.designsystem.WeftSurface
import run.thespot.weft.core.designsystem.WeftText
import run.thespot.weft.core.designsystem.WeftTextRole
import run.thespot.weft.core.designsystem.WeftTopBar
import kotlin.math.roundToInt

private const val RPM_MIN: Double = 700.0
private const val RPM_MAX: Double = 7_500.0
private const val RPM_STEP: Double = 50.0
private const val RPM_DEFAULT: Double = 900.0

private const val SPEED_MIN: Double = 0.0
private const val SPEED_MAX: Double = 200.0
private const val SPEED_STEP: Double = 1.0

private const val PEDAL_MIN: Double = 0.0
private const val PEDAL_MAX: Double = 100.0
private const val PEDAL_STEP: Double = 1.0

private const val STEERING_MIN: Double = -540.0
private const val STEERING_MAX: Double = 540.0
private const val STEERING_STEP: Double = 5.0

private const val MAX_FRAME_DELTA_MILLIS: Long = 100L

/**
 * Interactive HUD overlay and virtual exhaust simulator screen.
 *
 * Renders `:feature:overlay`'s `DriveHudOverlay` scaled from its full reference dimensions and
 * lets the driver audition the virtual exhaust presets via either scripted mock playback or five
 * manual telemetry sliders without connecting to a car.
 */
@Composable
internal fun TelemetrySimulatorScreen(
    state: ControllerState,
    actions: GrrActions,
) {
    val theme = LocalWeftTheme.current
    val spacing = theme.spacing

    var mockPlaying by remember { mutableStateOf(false) }
    var mockElapsedMillis by remember { mutableLongStateOf(0L) }
    var rpm by remember { mutableDoubleStateOf(RPM_DEFAULT) }
    var speedKph by remember { mutableDoubleStateOf(0.0) }
    var accelPercent by remember { mutableDoubleStateOf(0.0) }
    var brakePercent by remember { mutableDoubleStateOf(0.0) }
    var steeringAngleDeg by remember { mutableDoubleStateOf(0.0) }
    var progress by remember { mutableFloatStateOf(0f) }
    var distanceMeters by remember { mutableDoubleStateOf(0.0) }
    var presetSheetOpen by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { actions.onSimulatorStop() }
    }

    LaunchedEffect(mockPlaying) {
        if (!mockPlaying) return@LaunchedEffect
        var lastFrameNanos = withFrameNanos { it }
        while (true) {
            val nowNanos = withFrameNanos { it }
            val deltaMillis = ((nowNanos - lastFrameNanos) / 1_000_000L)
                .coerceIn(0L, MAX_FRAME_DELTA_MILLIS)
            lastFrameNanos = nowNanos
            mockElapsedMillis += deltaMillis
            val sample = SimulatorDrive.telemetryAt(mockElapsedMillis)
            rpm = sample.rpm
            speedKph = sample.speedKph
            accelPercent = sample.throttlePercent
            brakePercent = sample.brakePercent
            steeringAngleDeg = sample.steeringAngleDeg
            progress = sample.progress
            distanceMeters = sample.distanceMeters
        }
    }

    LaunchedEffect(state.exhaust.simulatorActive, state.exhaust.preset, rpm, accelPercent) {
        if (state.exhaust.simulatorActive) {
            actions.onSimulatorTelemetry(rpm, accelPercent)
        }
    }

    val telemetry = SimulatorTelemetry(
        elapsedMillis = mockElapsedMillis,
        rpm = rpm,
        speedKph = speedKph,
        throttlePercent = accelPercent,
        brakePercent = brakePercent,
        steeringAngleDeg = steeringAngleDeg,
        progress = progress,
        distanceMeters = distanceMeters,
    )
    val frame = SimulatorDrive.frameFor(telemetry)
    val manualEnabled = !mockPlaying

    Box(Modifier.fillMaxSize()) {
        WeftScaffold(
            topBar = {
                WeftTopBar(
                    title = "HUD 시뮬레이터",
                    navigationIcon = {
                        InlineTextAction(
                            label = "← 뒤로",
                            onClick = actions.onCloseSimulator,
                        )
                    },
                )
            },
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding),
                contentPadding = PaddingValues(
                    start = innerPadding.calculateStartPadding(layoutDirection) + spacing.lg,
                    end = innerPadding.calculateEndPadding(layoutDirection) + spacing.lg,
                    top = innerPadding.calculateTopPadding() + spacing.md,
                    bottom = innerPadding.calculateBottomPadding() + spacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                item(key = "hud-preview") {
                    SimulatorHudPreview(
                        frame = frame,
                        route = SimulatorDrive.route,
                    )
                }
                item(key = "mock-playback") {
                    ToggleRow(
                        title = "Mock 주행 재생",
                        subtitle = "서울 강변 모의 주행으로 HUD와 배기음을 재생합니다",
                        checked = mockPlaying,
                        onCheckedChange = { mockPlaying = it },
                    )
                }
                item(key = "slider-rpm") {
                    GrrSlider(
                        label = "엔진 RPM",
                        value = "${rpm.roundToInt()} RPM",
                        fraction = fractionOf(rpm, RPM_MIN, RPM_MAX),
                        onFractionChange = { rpm = steppedValue(it, RPM_MIN, RPM_MAX, RPM_STEP) },
                        enabled = manualEnabled,
                    )
                }
                item(key = "slider-speed") {
                    GrrSlider(
                        label = "속도",
                        value = "${speedKph.roundToInt()} km/h",
                        fraction = fractionOf(speedKph, SPEED_MIN, SPEED_MAX),
                        onFractionChange = { speedKph = steppedValue(it, SPEED_MIN, SPEED_MAX, SPEED_STEP) },
                        enabled = manualEnabled,
                    )
                }
                item(key = "slider-accel") {
                    GrrSlider(
                        label = "엑셀",
                        value = "${accelPercent.roundToInt()} %",
                        fraction = fractionOf(accelPercent, PEDAL_MIN, PEDAL_MAX),
                        onFractionChange = { accelPercent = steppedValue(it, PEDAL_MIN, PEDAL_MAX, PEDAL_STEP) },
                        enabled = manualEnabled,
                    )
                }
                item(key = "slider-brake") {
                    GrrSlider(
                        label = "브레이크",
                        value = "${brakePercent.roundToInt()} %",
                        fraction = fractionOf(brakePercent, PEDAL_MIN, PEDAL_MAX),
                        onFractionChange = { brakePercent = steppedValue(it, PEDAL_MIN, PEDAL_MAX, PEDAL_STEP) },
                        enabled = manualEnabled,
                    )
                }
                item(key = "slider-steering") {
                    GrrSlider(
                        label = "핸들 조향각",
                        value = formatSteeringValue(steeringAngleDeg),
                        fraction = fractionOf(steeringAngleDeg, STEERING_MIN, STEERING_MAX),
                        onFractionChange = {
                            steeringAngleDeg = steppedValue(it, STEERING_MIN, STEERING_MAX, STEERING_STEP)
                        },
                        enabled = manualEnabled,
                    )
                }
                item(key = "sound-divider") {
                    WeftDivider()
                }
                item(key = "sound-section") {
                    SimulatorSoundSection(
                        simulatorActive = state.exhaust.simulatorActive,
                        preset = state.exhaust.preset,
                        rpm = rpm,
                        onToggle = actions.onSimulatorExhaustToggle,
                        onOpenPresetPicker = { presetSheetOpen = true },
                    )
                }
            }
        }

        WeftBottomSheet(
            visible = presetSheetOpen,
            onDismissRequest = { presetSheetOpen = false },
        ) {
            SimulatorExhaustPresetSheetContent(
                selectedPreset = state.exhaust.preset,
                onSelectPreset = { preset ->
                    actions.onSimulatorPresetSelected(preset)
                    presetSheetOpen = false
                },
                onDismiss = { presetSheetOpen = false },
            )
        }
    }
}

/**
 * Renders [DriveHudOverlay] at its full [OverlayHudDefaults.SimulatorFrameWidth] ×
 * [OverlayHudDefaults.SimulatorFrameHeight] reference size and scales it cleanly into a 16:9 box.
 */
@Composable
private fun SimulatorHudPreview(
    frame: InterpolatedTelemetryFrame,
    route: List<DriveSample>,
) {
    val theme = LocalWeftTheme.current
    val density = LocalDensity.current

    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(theme.shapes.large)
                .background(OverlayHudDefaults.theme.colors.surface),
        ) {
            val maxWidthPx = constraints.maxWidth.coerceAtLeast(1).toFloat()
            val widthPx = with(density) { OverlayHudDefaults.SimulatorFrameWidth.toPx() }
                .coerceAtLeast(1f)
            val scale = maxWidthPx / widthPx

            Box(
                modifier = Modifier
                    .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                    .size(
                        width = OverlayHudDefaults.SimulatorFrameWidth,
                        height = OverlayHudDefaults.SimulatorFrameHeight,
                    )
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0f)
                    },
            ) {
                ProvideOverlayHudTheme(OverlayHudDefaults.theme) {
                    DriveHudOverlay(
                        frame = frame,
                        route = route,
                        layout = OverlayHudLayout.Corner,
                    )
                }
            }
        }
        Spacer(Modifier.height(theme.spacing.xs))
        WeftText(
            text = "${(frame.rpm ?: 0.0).roundToInt()} RPM · ${frame.speedKph.roundToInt()} km/h · 조향 ${(frame.steeringAngleDeg ?: 0.0).roundToInt()}°",
            role = WeftTextRole.Caption,
            color = theme.colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SimulatorSoundSection(
    simulatorActive: Boolean,
    preset: ExhaustPreset,
    rpm: Double,
    onToggle: (Boolean) -> Unit,
    onOpenPresetPicker: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    Column(Modifier.fillMaxWidth()) {
        ToggleRow(
            title = "엔진 소리 켜기",
            subtitle = "슬라이더나 모의 주행 RPM에 맞춰 배기음을 재생합니다",
            checked = simulatorActive,
            onCheckedChange = onToggle,
        )
        if (simulatorActive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = theme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeftText(
                    text = "${preset.label} · ${rpm.roundToInt()} RPM에 맞춰 재생 중",
                    modifier = Modifier.weight(1f),
                    role = WeftTextRole.Caption,
                    color = theme.colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(theme.spacing.sm))
                InlineTextAction(
                    label = "엔진 선택",
                    onClick = onOpenPresetPicker,
                )
            }
        }
    }
}

@Composable
private fun SimulatorExhaustPresetSheetContent(
    selectedPreset: ExhaustPreset,
    onSelectPreset: (ExhaustPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeftText(
            text = "엔진 선택",
            modifier = Modifier.weight(1f),
            role = WeftTextRole.Title,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(theme.spacing.sm))
        InlineTextAction(
            label = "닫기",
            onClick = onDismiss,
        )
    }
    Spacer(Modifier.height(theme.spacing.md))
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = theme.spacing.xxl * 8),
    ) {
        items(items = ExhaustPreset.entries, key = { it.id }) { preset ->
            ExhaustPresetRow(
                preset = preset,
                selected = selectedPreset == preset,
                onClick = { onSelectPreset(preset) },
            )
        }
    }
}

private fun fractionOf(value: Double, min: Double, max: Double): Float =
    ((value - min) / (max - min)).toFloat().coerceIn(0f, 1f)

private fun steppedValue(fraction: Float, min: Double, max: Double, step: Double): Double {
    val raw = min + fraction.coerceIn(0f, 1f).toDouble() * (max - min)
    val snapped = ((raw - min) / step).roundToInt() * step + min
    return snapped.coerceIn(min, max)
}

private fun formatSteeringValue(angleDeg: Double): String {
    val rounded = angleDeg.roundToInt()
    return if (rounded > 0) "+${rounded}°" else "${rounded}°"
}

@Preview(name = "HUD 프리뷰 · 고정 텔레메트리", showBackground = true, widthDp = 380)
@Composable
private fun SimulatorHudPreviewPreview() {
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        val sample = SimulatorDrive.telemetryAt(6_000L)
        WeftSurface(color = theme.colors.background) {
            Box(Modifier.padding(theme.spacing.lg)) {
                SimulatorHudPreview(
                    frame = SimulatorDrive.frameFor(sample),
                    route = SimulatorDrive.route,
                )
            }
        }
    }
}

@Preview(name = "시뮬레이터 엔진 사운드 섹션", showBackground = true, widthDp = 380)
@Composable
private fun SimulatorSoundSectionPreview() {
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(color = theme.colors.background) {
            Box(Modifier.padding(theme.spacing.lg)) {
                SimulatorSoundSection(
                    simulatorActive = true,
                    preset = ExhaustPreset.V8_MUSCLE_620,
                    rpm = 2_850.0,
                    onToggle = {},
                    onOpenPresetPicker = {},
                )
            }
        }
    }
}

@Preview(name = "시뮬레이터 엔진 프리셋 시트", showBackground = true, widthDp = 380)
@Composable
private fun SimulatorExhaustPresetSheetContentPreview() {
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(color = theme.colors.surface) {
            Column(Modifier.padding(theme.spacing.lg)) {
                SimulatorExhaustPresetSheetContent(
                    selectedPreset = ExhaustPreset.BMW_M52B28,
                    onSelectPreset = {},
                    onDismiss = {},
                )
            }
        }
    }
}

@Preview(name = "HUD 시뮬레이터 화면", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun TelemetrySimulatorScreenPreview() {
    WeftApp(previewWeft) {
        TelemetrySimulatorScreen(
            state = ControllerState(
                exhaust = ExhaustSoundState(
                    enabled = false,
                    preset = ExhaustPreset.BMW_M52B28,
                    playing = true,
                    rpm = 1_850.0,
                    simulatorActive = true,
                ),
            ),
            actions = GrrActions(),
        )
    }
}
