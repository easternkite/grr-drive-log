package com.easternkite.grrdrivelog.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogDiag
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.GearRange
import com.easternkite.grrdrivelog.core.GearSelector
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.UdsProbePlan
import com.easternkite.grrdrivelog.core.VehicleProfile
import com.easternkite.grrdrivelog.core.stats
import com.easternkite.grrdrivelog.core.summary
import com.easternkite.grrdrivelog.recording.ActiveSession
import com.easternkite.grrdrivelog.recording.BatteryOptimizationState
import com.easternkite.grrdrivelog.recording.BondedBluetoothDevice
import com.easternkite.grrdrivelog.recording.CarDevicePresenceState
import com.easternkite.grrdrivelog.recording.CarLinkEvent
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.ControllerState
import com.easternkite.grrdrivelog.recording.DrivePhase
import com.easternkite.grrdrivelog.recording.DriveStatus
import com.easternkite.grrdrivelog.recording.DriveStatusRules
import com.easternkite.grrdrivelog.recording.DriveTone
import com.easternkite.grrdrivelog.recording.drive
import com.easternkite.grrdrivelog.recording.ExhaustSoundState
import com.easternkite.grrdrivelog.recording.GpsState
import com.easternkite.grrdrivelog.recording.ObdAdapterDevice
import com.easternkite.grrdrivelog.recording.ObdConnectionState
import com.easternkite.grrdrivelog.recording.ObdStatus
import com.easternkite.grrdrivelog.recording.RecorderSettings
import com.easternkite.grrdrivelog.recording.RecorderSnapshot
import com.easternkite.grrdrivelog.recording.RetentionNotice
import com.easternkite.grrdrivelog.recording.UdsDiffPhase
import com.easternkite.grrdrivelog.recording.UdsDiffState
import com.easternkite.grrdrivelog.recording.UdsProbeState
import com.easternkite.grrdrivelog.recording.WirelessCarProxyNames
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import run.thespot.weft.core.Weft
import run.thespot.weft.core.WeftApp
import run.thespot.weft.core.designsystem.LocalWeftTheme
import run.thespot.weft.core.designsystem.WeftBottomSheet
import run.thespot.weft.core.designsystem.WeftButton
import run.thespot.weft.core.designsystem.WeftButtonVariant
import run.thespot.weft.core.designsystem.WeftCard
import run.thespot.weft.core.designsystem.WeftDialog
import run.thespot.weft.core.designsystem.WeftDivider
import run.thespot.weft.core.designsystem.WeftScaffold
import run.thespot.weft.core.designsystem.WeftSnackbarHost
import run.thespot.weft.core.designsystem.WeftSurface
import run.thespot.weft.core.designsystem.WeftSwitch
import run.thespot.weft.core.designsystem.WeftText
import run.thespot.weft.core.designsystem.WeftTextRole
import run.thespot.weft.core.designsystem.WeftTopBar
import run.thespot.weft.core.designsystem.rememberWeftSnackbarState
import run.thespot.weft.designsystem.montage.koin.MontageDesignSystemWeftContribution
import kotlin.math.roundToInt

/** The shared preview runtime installs the same Weft design-system implementation as the app. */
internal val previewWeft: Weft = Weft(listOf(MontageDesignSystemWeftContribution()))

/** Callbacks the app shell provides to the shared UI. */
public data class GrrActions(
    public val onStart: () -> Unit = {},
    public val onStop: () -> Unit = {},
    public val onToggleAutoStart: (Boolean) -> Unit = {},
    public val onToggleAutoStop: (Boolean) -> Unit = {},
    public val onSelectCarBluetooth: (BondedBluetoothDevice?) -> Unit = {},
    public val onRefreshCarBluetooth: () -> Unit = {},
    public val onRequestCarDeviceAccess: () -> Unit = {},
    public val onOpenBatteryOptimization: () -> Unit = {},
    public val onRequestBatteryExemption: () -> Unit = {},
    public val onRequestBluetoothPermission: () -> Unit = {},
    public val onToggleObdTelemetry: (Boolean) -> Unit = {},
    public val onRefreshObdAdapters: () -> Unit = {},
    public val onSelectObdAdapter: (ObdAdapterDevice?) -> Unit = {},
    public val onConnectObd: () -> Unit = {},
    public val onDisconnectObd: () -> Unit = {},
    public val onRunUdsProbe: () -> Unit = {},
    public val onShareUdsProbe: () -> Unit = {},
    public val onCaptureUdsDiffBaseline: () -> Unit = {},
    public val onCaptureUdsDiffAction: () -> Unit = {},
    public val onShareUdsDiff: () -> Unit = {},
    public val onToggleSaveStationary: (Boolean) -> Unit = {},
    public val onToggleSyncSlate: (Boolean) -> Unit = {},
    public val onToggleExhaustSound: (Boolean) -> Unit = {},
    public val onSelectExhaustPreset: (ExhaustPreset) -> Unit = {},
    public val onPlayExhaustTest: () -> Unit = {},
    public val onOpenSimulator: () -> Unit = {},
    public val onCloseSimulator: () -> Unit = {},
    public val onSimulatorExhaustToggle: (Boolean) -> Unit = {},
    public val onSimulatorPresetSelected: (ExhaustPreset) -> Unit = {},
    public val onSimulatorTelemetry: (rpm: Double?, throttlePercent: Double?) -> Unit = { _, _ -> },
    public val onSimulatorStop: () -> Unit = {},
    public val onOpenSession: (String) -> Unit = {},
    public val onCloseSession: () -> Unit = {},
    public val onShareSession: (String) -> Unit = {},
    public val onDeleteSession: (String) -> Unit = {},
    /** Approves the retention pass the card is holding; this is the only action that deletes. */
    public val onApproveRetention: () -> Unit = {},
    /** Hides the retention card for this session; the files stay and the pass stays held. */
    public val onDismissRetention: () -> Unit = {},
    /** Zips the sessions the held pass would delete and opens the share sheet. */
    public val onExportRetentionBackup: () -> Unit = {},
    public val onRefresh: () -> Unit = {},
    public val onDismissMessage: () -> Unit = {},
)

/** How many black-box lines the session diagnosis card shows; the file keeps up to a hundred. */
private const val DIAG_EVENTS_SHOWN: Int = 5

@Composable
internal fun HomeScreen(state: ControllerState, offsetMillis: Long, actions: GrrActions) {
    val spacing = LocalWeftTheme.current.spacing
    val snackbar = rememberWeftSnackbarState()
    var carBluetoothSheetOpen by remember { mutableStateOf(false) }
    var obdAdapterSheetOpen by remember { mutableStateOf(false) }
    var exhaustSheetOpen by remember { mutableStateOf(false) }
    // The retention card's destructive action goes through a dialog: the pass deletes the only copy of
    // a drive, and a button that deletes on one tap is not how the app treats the session list either.
    var retentionConfirmOpen by remember { mutableStateOf(false) }
    // The pinned bar reports its measured height. The installed design system lays the scaffold's
    // snackbar host on the bottom edge of the frame, over a bottom bar, so a message is lifted by
    // exactly that height to sit above the start/stop button instead of covering it. Measuring keeps
    // the offset correct at any font scale instead of hard-coding the button height.
    var bottomBarHeight by remember { mutableIntStateOf(0) }
    val snackbarOffset = with(LocalDensity.current) { bottomBarHeight.toDp() }

    LaunchedEffect(carBluetoothSheetOpen) {
        if (carBluetoothSheetOpen) actions.onRefreshCarBluetooth()
    }
    LaunchedEffect(obdAdapterSheetOpen) {
        if (obdAdapterSheetOpen) actions.onRefreshObdAdapters()
    }

    // One message at a time: the snackbar replaces its text, and clearing the controller's message
    // here retires it from the state so the same text is not shown again by a later recomposition
    // and a message that repeats later still shows.
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbar.show(message)
        actions.onDismissMessage()
    }

    // WeftBottomSheet in the installed Montage leaf renders a full-screen scrim and bottom-aligned
    // sheet inside its caller's layout bounds rather than a separate Window, so both picker sheets
    // sit as siblings above WeftScaffold instead of inside the settings LazyColumn item.
    Box(Modifier.fillMaxSize()) {
        WeftScaffold(
            topBar = {
                WeftTopBar(
                    title = "GRR DRIVE LOG",
                    actions = { DeviceStatusBadge(state.drive) },
                )
            },
            bottomBar = {
                HomeBottomBar(
                    isRecording = state.recorder.isRecording,
                    onStart = actions.onStart,
                    onStop = actions.onStop,
                    modifier = Modifier.onSizeChanged { bottomBarHeight = it.height },
                )
            },
            snackbarHost = {
                WeftSnackbarHost(state = snackbar, modifier = Modifier.padding(bottom = snackbarOffset))
            },
        ) { innerPadding ->
            // The whole screen is one LazyColumn with no nested vertical scroll containers: each
            // block is a lazy item, the start/stop control lives in the scaffold's bottom bar, and
            // the Bluetooth / ELM327 pickers open modal WeftBottomSheet overlays outside this list.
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
                item(key = "recording-card") {
                    RecordingCard(state = state, offsetMillis = offsetMillis)
                }
                state.retention?.let { notice ->
                    item(key = "retention-card") {
                        RetentionNoticeCard(
                            notice = notice,
                            onApprove = { retentionConfirmOpen = true },
                            onExport = actions.onExportRetentionBackup,
                            onDismiss = actions.onDismissRetention,
                        )
                    }
                }
                item(key = "settings-card") {
                    SettingsCard(
                        state = state,
                        actions = actions,
                        onOpenCarBluetoothPicker = { carBluetoothSheetOpen = true },
                        onOpenObdAdapterPicker = { obdAdapterSheetOpen = true },
                        onOpenExhaustPicker = { exhaustSheetOpen = true },
                    )
                }
                item(key = "sessions-header") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WeftText("최근 주행", role = WeftTextRole.Title, color = LocalWeftTheme.current.colors.onSurface)
                        Spacer(Modifier.weight(1f))
                        InlineTextAction(
                            label = "새로고침",
                            onClick = actions.onRefresh,
                        )
                    }
                }
                if (state.sessions.isEmpty()) {
                    item(key = "sessions-empty") { EmptySessions() }
                } else {
                    items(items = state.sessions, key = { it.id }) { session ->
                        SessionRow(
                            summary = session,
                            offsetMillis = offsetMillis,
                            onClick = { actions.onOpenSession(session.id) },
                        )
                    }
                }
            }
        }

        WeftBottomSheet(
            visible = carBluetoothSheetOpen,
            onDismissRequest = { carBluetoothSheetOpen = false },
        ) {
            CarBluetoothPickerSheetContent(
                state = state,
                actions = actions,
                onDismiss = { carBluetoothSheetOpen = false },
            )
        }

        WeftBottomSheet(
            visible = obdAdapterSheetOpen,
            onDismissRequest = { obdAdapterSheetOpen = false },
        ) {
            ObdAdapterPickerSheetContent(
                state = state,
                actions = actions,
                onDismiss = { obdAdapterSheetOpen = false },
            )
        }

        WeftBottomSheet(
            visible = exhaustSheetOpen,
            onDismissRequest = { exhaustSheetOpen = false },
        ) {
            ExhaustPresetSheetContent(
                state = state,
                actions = actions,
                onDismiss = { exhaustSheetOpen = false },
            )
        }
    }

    WeftDialog(
        visible = retentionConfirmOpen,
        onDismissRequest = { retentionConfirmOpen = false },
        title = "주행 로그를 정리할까요?",
        text = "보관 한도를 넘은 오래된 로그를 삭제합니다. 삭제한 기록은 복구할 수 없고, " +
            "앱은 백업을 쓰지 않으므로 필요하면 먼저 내보내세요.",
        dismissButton = {
            InlineTextAction(
                label = "취소",
                onClick = { retentionConfirmOpen = false },
            )
        },
        confirmButton = {
            WeftButton(
                text = "정리",
                onClick = {
                    retentionConfirmOpen = false
                    actions.onApproveRetention()
                },
                variant = WeftButtonVariant.Secondary,
            )
        },
    )
}

@Composable
private fun DeviceStatusBadge(status: DriveStatus) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val color = when (status.tone) {
        DriveTone.ACTIVE -> colors.success
        DriveTone.PENDING -> colors.onSurfaceVariant
        DriveTone.WARNING -> colors.primary
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .background(colors.surfaceVariant, theme.shapes.pill)
                .padding(horizontal = theme.spacing.md, vertical = theme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(theme.spacing.sm).background(color, CircleShape))
            Spacer(Modifier.width(theme.spacing.xs))
            WeftText(
                status.badge,
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RecordingCard(state: ControllerState, offsetMillis: Long) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val session = state.recorder.session
    val status = state.drive
    val recording = status.isRecording

    WeftSurface(
        modifier = Modifier.fillMaxWidth(),
        color = if (recording) colors.primary.copy(alpha = 0.12f) else colors.surfaceVariant,
        shape = theme.shapes.large,
    ) {
        Column(Modifier.padding(theme.spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recording) {
                    PulsingDot()
                    Spacer(Modifier.width(theme.spacing.sm))
                    WeftText("RECORDING", role = WeftTextRole.Label, color = colors.primary)
                } else {
                    WeftText("STANDBY", role = WeftTextRole.Label, color = colors.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                GpsBadge(state.recorder.gpsState)
            }
            Spacer(Modifier.height(theme.spacing.md))
            Row(verticalAlignment = Alignment.Bottom) {
                WeftText(
                    formatSpeedReadout(session?.speedKph),
                    role = WeftTextRole.Display,
                    color = if (recording) colors.onSurface else colors.onDisabled,
                )
                Spacer(Modifier.width(theme.spacing.sm))
                WeftText(
                    "km/h",
                    role = WeftTextRole.Caption,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = theme.spacing.sm),
                )
            }
            Spacer(Modifier.height(theme.spacing.xs))
            Row {
                Metric("시간", formatDuration(session?.durationMillis ?: 0L))
                Spacer(Modifier.width(theme.spacing.xl))
                Metric("거리", formatDistance(session?.distanceMeters ?: 0.0))
                Spacer(Modifier.width(theme.spacing.xl))
                Metric("지점", "${session?.sampleCount ?: 0}")
            }
            state.obd.telemetry?.let { telemetry ->
                Spacer(Modifier.height(theme.spacing.md))
                WeftDivider()
                Spacer(Modifier.height(theme.spacing.sm))
                ObdTelemetryRow(telemetry)
            }
            // One line for the state under the numbers: the same string the notification carries, so a
            // driver who looks at the phone and then at the shade is never told two different things.
            status.detail?.let { note ->
                Spacer(Modifier.height(theme.spacing.sm))
                WeftText(
                    note,
                    role = WeftTextRole.Caption,
                    color = if (status.phase == DrivePhase.STOP_GRACE) colors.primary else colors.onSurfaceVariant,
                )
            }
            state.recorder.gpsMessage?.takeIf { state.recorder.gpsState != GpsState.LIVE }?.let { message ->
                Spacer(Modifier.height(theme.spacing.sm))
                WeftText(message, role = WeftTextRole.Caption, color = colors.onSurfaceVariant)
            }
            state.recorder.lastDiscardReason?.let { reason ->
                Spacer(Modifier.height(theme.spacing.sm))
                WeftText(
                    when (reason) {
                        com.easternkite.grrdrivelog.recording.DiscardReason.TOO_SHORT -> "짧은 세션은 저장하지 않았습니다"
                        com.easternkite.grrdrivelog.recording.DiscardReason.TOO_LITTLE_MOVEMENT -> "이동이 없어 저장하지 않았습니다"
                    },
                    role = WeftTextRole.Caption,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PulsingDot() {
    val theme = LocalWeftTheme.current
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
    )
    Box(Modifier.size(theme.spacing.sm).background(theme.colors.error.copy(alpha = alpha), CircleShape))
}

@Composable
private fun GpsBadge(state: GpsState) {
    val colors = LocalWeftTheme.current.colors
    val (label, color) = when (state) {
        GpsState.LIVE -> "GPS 수신" to colors.success
        GpsState.WAITING_FOR_FIX -> "GPS 대기" to colors.primary
        GpsState.IDLE -> "GPS 대기" to colors.onSurfaceVariant
        GpsState.PERMISSION_REQUIRED -> "위치 권한 필요" to colors.error
        GpsState.UNAVAILABLE -> "위치 사용 불가" to colors.error
        GpsState.ERROR -> "GPS 오류" to colors.error
    }
    WeftText(label, role = WeftTextRole.Caption, color = color)
}

@Composable
private fun Metric(label: String, value: String) {
    val colors = LocalWeftTheme.current.colors
    Column {
        WeftText(label, role = WeftTextRole.Caption, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(LocalWeftTheme.current.spacing.xxs))
        WeftText(value, role = WeftTextRole.Title, color = colors.onSurface)
    }
}

/**
 * A compact inline text action that paints the `button-text` component of `DESIGN.md`.
 *
 * The Montage leaf draws `WeftButtonVariant.Text` through Montage's `WantedTouchArea`, whose inner
 * layout measures its content with `fillMaxSize` against the container's maximum width, so inside a
 * `Row` the button took the whole line and squeezed a `weight(1f)` sibling down to one character per
 * line (v0.2.8). Until `run-spot/Weft` corrects the leaf, the app composes the documented component
 * from theme tokens instead: the action wraps its label, so it keeps its intrinsic width and can sit
 * at the end of a row.
 */
@Composable
internal fun InlineTextAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val theme = LocalWeftTheme.current
    Box(
        modifier = modifier
            .clip(theme.shapes.small)
            .background(theme.colors.surface)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(theme.spacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        WeftText(
            label,
            role = WeftTextRole.Label,
            color = if (enabled) theme.colors.primary else theme.colors.onDisabled,
            maxLines = 1,
        )
    }
}

@Composable
private fun PrimaryButton(
    isRecording: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = if (isRecording) "기록 정지" else "주행 기록 시작"
    WeftButton(
        text = label,
        onClick = { if (isRecording) onStop() else onStart() },
        modifier = modifier.fillMaxWidth(),
        variant = if (isRecording) WeftButtonVariant.Secondary else WeftButtonVariant.Primary,
    )
}

/**
 * The pinned start/stop bar below the scrolling home content.
 *
 * It draws its own surface and a top divider, so the session list scrolls under a visible edge
 * instead of ending at nothing. The frame it sits in already applies `WindowInsets.safeDrawing` and
 * places the bar inside that area, so the bar adds no safe-area padding of its own: a
 * `navigationBarsPadding()` here would lift the button a second time above the gesture bar. The
 * Montage frame also hands the content zero `innerPadding`, so nothing double-counts the bar height.
 */
@Composable
private fun HomeBottomBar(
    isRecording: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalWeftTheme.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(theme.colors.surface),
    ) {
        WeftDivider()
        PrimaryButton(
            isRecording = isRecording,
            onStart = onStart,
            onStop = onStop,
            modifier = Modifier.padding(
                horizontal = theme.spacing.lg,
                vertical = theme.spacing.md,
            ),
        )
    }
}

/**
 * The retention pass the guard is holding, as a card above the settings.
 *
 * v0.2.23 pruned `files/drive-logs/` on every launch without saying so. The app also excludes those
 * files from cloud backup and device transfer, so a pruned drive exists nowhere else; an install that
 * upgrades with more than the ceilings' worth of logs would have lost drives it was never warned about.
 * This card states what the pass would delete, offers the archive first, and leaves the deletion to an
 * explicit second tap through the dialog.
 */
@Composable
private fun RetentionNoticeCard(
    notice: RetentionNotice,
    onApprove: () -> Unit,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    WeftSurface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surfaceVariant,
        shape = theme.shapes.large,
    ) {
        Column(Modifier.padding(horizontal = theme.spacing.lg, vertical = theme.spacing.md)) {
            WeftText("보관 정리 확인이 필요합니다", role = WeftTextRole.Title, color = colors.onSurface)
            Spacer(Modifier.height(theme.spacing.xs))
            WeftText(
                "보관 한도(최대 ${notice.maxFiles}개 · ${formatBytes(notice.maxTotalBytes)})를 넘어 오래된 로그 " +
                    "${notice.count}개(${formatBytes(notice.pendingBytes)})가 정리 대상입니다. " +
                    "가장 최근 ${notice.keepNewest}개는 그대로 남습니다.",
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(theme.spacing.xxs))
            WeftText(
                "이 앱은 백업을 쓰지 않아 삭제한 기록은 되돌릴 수 없습니다. 필요한 기록은 먼저 내보내세요.",
                role = WeftTextRole.Caption,
                color = colors.error,
            )
            Spacer(Modifier.height(theme.spacing.sm))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.spacing.sm)) {
                WeftButton(
                    text = "백업 내보내기",
                    onClick = onExport,
                    modifier = Modifier.weight(1f),
                    variant = WeftButtonVariant.Secondary,
                )
                WeftButton(
                    text = "정리 실행",
                    onClick = onApprove,
                    modifier = Modifier.weight(1f),
                    variant = WeftButtonVariant.Primary,
                )
            }
            Spacer(Modifier.height(theme.spacing.xs))
            InlineTextAction(label = "나중에", onClick = onDismiss)
        }
    }
}

@Composable
private fun SettingsCard(
    state: ControllerState,
    actions: GrrActions,
    onOpenCarBluetoothPicker: () -> Unit = {},
    onOpenObdAdapterPicker: () -> Unit = {},
    onOpenExhaustPicker: () -> Unit = {},
) {
    val theme = LocalWeftTheme.current
    WeftSurface(
        modifier = Modifier.fillMaxWidth(),
        color = theme.colors.surfaceVariant,
        shape = theme.shapes.large,
    ) {
        Column(Modifier.padding(horizontal = theme.spacing.lg, vertical = theme.spacing.sm)) {
            CarBluetoothSection(
                state = state,
                onOpenPicker = onOpenCarBluetoothPicker,
                actions = actions,
            )
            WeftDivider()
            ObdAdapterSection(
                state = state,
                actions = actions,
                onOpenPicker = onOpenObdAdapterPicker,
            )
            WeftDivider()
            ToggleRow(
                title = "가상 배기음 (ASD)",
                subtitle = "OBD-II RPM에 맞춰 엔진 배기음을 스피커로 재생합니다",
                checked = state.exhaust.enabled,
                onCheckedChange = actions.onToggleExhaustSound,
            )
            if (state.exhaust.enabled) {
                ExhaustSection(
                    exhaust = state.exhaust,
                    onOpenPicker = onOpenExhaustPicker,
                    onPlayTest = actions.onPlayExhaustTest,
                )
            }
            WeftDivider()
            SimulatorEntryRow(onOpen = actions.onOpenSimulator)
            WeftDivider()
            ToggleRow(
                title = "OBD-II 주행 데이터 기록",
                subtitle = "RPM·스로틀·냉각수를 표준 OBD-II PID로 함께 기록합니다",
                checked = state.settings.obdTelemetryEnabled,
                onCheckedChange = actions.onToggleObdTelemetry,
            )
            WeftDivider()
            ToggleRow(
                title = "차량 블루투스 연결 시 자동 기록",
                subtitle = "선택한 차량 블루투스가 연결되면 바로 시작합니다",
                checked = state.settings.autoStartOnCarBluetooth,
                onCheckedChange = actions.onToggleAutoStart,
            )
            WeftDivider()
            ToggleRow(
                title = "연결이 끊기면 자동 종료",
                subtitle = "${state.settings.stopGraceMillis / 1_000}초 안에 다시 연결되면 기록을 이어갑니다",
                checked = state.settings.autoStopOnCarDisconnect,
                onCheckedChange = actions.onToggleAutoStop,
            )
            WeftDivider()
            DriveHealthRow(
                battery = state.batteryOptimization,
                presence = state.carDevicePresence,
                onRequestExemption = actions.onRequestBatteryExemption,
            )
            WeftDivider()
            ToggleRow(
                title = "이동 없어도 저장",
                subtitle = "주차 중 OBD·엔진 테스트 기록도 저장합니다",
                checked = state.settings.saveStationarySessions,
                onCheckedChange = actions.onToggleSaveStationary,
            )
            WeftDivider()
            ToggleRow(
                title = "시작 비프 (영상 싱크)",
                subtitle = "기록을 시작할 때 짧은 비프음을 내 영상과 로그를 맞춥니다",
                checked = state.settings.syncSlateEnabled,
                onCheckedChange = actions.onToggleSyncSlate,
            )
        }
    }
}

/**
 * The settings that decide whether a screen-off drive survives, as one block.
 *
 * A foreground service is what keeps a screen-off drive recording, and an OEM power manager can still
 * destroy it; a location service started from a Bluetooth broadcast also needs the background location
 * grant. The previous build offered one row — the battery exemption — and left the other two to be
 * guessed at.
 *
 * The 12/13 drive had the exemption and `항상 허용` and still lost twenty-six minutes, so this block does
 * not present them as the answer: it states all three facts, marks the missing one in the error colour,
 * and leaves the explanation to the session's own diagnosis card.
 */
@Composable
private fun DriveHealthRow(
    battery: BatteryOptimizationState,
    presence: CarDevicePresenceState,
    onRequestExemption: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                WeftText(
                    "배터리 최적화 예외",
                    role = WeftTextRole.Label,
                    color = colors.onSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(theme.spacing.xxs))
                WeftText(
                    when (battery.exempt) {
                        true -> "적용됨 · 화면이 꺼져도 기록이 유지됩니다"
                        false -> "화면이 꺼진 주행에서 기록이 끊길 수 있습니다"
                        null -> "이 기기에서는 상태를 읽을 수 없습니다"
                    },
                    role = WeftTextRole.Caption,
                    color = if (battery.exempt == false) colors.error else colors.onSurfaceVariant,
                )
            }
            if (battery.exempt == false) {
                Spacer(Modifier.width(theme.spacing.sm))
                InlineTextAction(label = "허용", onClick = onRequestExemption)
            }
        }
        Spacer(Modifier.height(theme.spacing.sm))
        HealthFactRow(
            label = "백그라운드 위치",
            value = when (battery.backgroundLocation) {
                true -> "항상 허용 · 블루투스로 시작해도 기록됩니다"
                false -> "사용 중에만 · 차에서 자동 기록이 시작되지 않을 수 있습니다"
                null -> "확인할 수 없음"
            },
            warn = battery.backgroundLocation == false,
        )
        Spacer(Modifier.height(theme.spacing.xs))
        HealthFactRow(
            label = "차량 연결 감지",
            value = when {
                !presence.supported -> "이 기기에서는 블루투스 방송으로 감지합니다"
                presence.associated -> "등록됨 · 차에 타면 OS가 앱을 깨웁니다"
                else -> "등록 안 됨 · 차량 행에서 '연결 허용'을 눌러 주세요"
            },
            warn = presence.supported && !presence.associated,
        )
    }
}

/** One fact of the health block: a label on the left, its state on the right. */
@Composable
private fun HealthFactRow(label: String, value: String, warn: Boolean) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        WeftText(
            label,
            modifier = Modifier.weight(1f),
            role = WeftTextRole.Caption,
            color = colors.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.width(theme.spacing.sm))
        WeftText(
            value,
            modifier = Modifier.weight(1.6f, fill = false),
            role = WeftTextRole.Caption,
            color = if (warn) colors.error else colors.onSurface,
        )
    }
}

@Composable
private fun CarBluetoothSection(
    state: ControllerState,
    onOpenPicker: () -> Unit,
    actions: GrrActions,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val selectedAddress = state.settings.selectedCarBluetoothAddress
    val selectedName = state.settings.selectedCarBluetoothName
    val hasSelection = !selectedAddress.isNullOrBlank() || !selectedName.isNullOrBlank()
    val selectionLabel = selectedName?.takeIf { it.isNotBlank() }
        ?: selectedAddress?.takeIf { it.isNotBlank() }
        ?: "선택 안 함"

    Column(Modifier.fillMaxWidth().padding(vertical = theme.spacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeftText(
                "차량 블루투스 기기",
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Label,
                color = colors.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            WeftText(
                selectionLabel,
                modifier = Modifier.weight(1f, fill = false),
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
            )
        }
        Spacer(Modifier.height(theme.spacing.xxs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeftText(
                if (hasSelection) {
                    "이 기기가 연결될 때만 자동 기록합니다"
                } else {
                    "기기를 선택해야 자동 기록이 시작됩니다"
                },
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            InlineTextAction(
                label = "기기 선택",
                onClick = onOpenPicker,
            )
        }
        if (hasSelection && state.settings.carSelectionIsWirelessProxy()) {
            // The dongle the driver paired for wireless Android Auto is in the same bonded list as
            // the head unit, and picking it makes recording follow the dongle's own link — which it
            // drops right after the AA handshake. Say so where the selection is shown.
            Spacer(Modifier.height(theme.spacing.xxs))
            WeftText(
                "무선 안드로이드 오토 동글로 보이는 기기입니다. 차량 헤드유닛을 선택해야 주행이 기록됩니다",
                modifier = Modifier.fillMaxWidth(),
                role = WeftTextRole.Caption,
                color = colors.error,
            )
        }
        if (hasSelection && state.carDevicePresence.supported) {
            val presence = state.carDevicePresence
            Spacer(Modifier.height(theme.spacing.xxs))
            Row(verticalAlignment = Alignment.CenterVertically) {
                WeftText(
                    when {
                        presence.requesting -> "Android 기기 연결 창을 여는 중…"
                        presence.associated -> "화면이 꺼져 있어도 자동으로 기록을 시작·종료합니다"
                        else -> "백그라운드 자동 기록을 위해 기기 연결을 허용하세요"
                    },
                    modifier = Modifier.weight(1f),
                    role = WeftTextRole.Caption,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(theme.spacing.sm))
                InlineTextAction(
                    label = when {
                        presence.requesting -> "여는 중…"
                        presence.associated -> "연결됨"
                        else -> "연결 허용"
                    },
                    enabled = !presence.requesting,
                    onClick = {
                        if (presence.associated) {
                            actions.onOpenBatteryOptimization()
                        } else {
                            actions.onRequestCarDeviceAccess()
                        }
                    },
                )
            }
            // The platform's own messages are English and easy to miss in a log, and a failed
            // association used to leave this row looking untouched; show whatever it said.
            presence.message?.takeIf { it.isNotBlank() }?.let { message ->
                Spacer(Modifier.height(theme.spacing.xxs))
                WeftText(
                    message,
                    modifier = Modifier.fillMaxWidth(),
                    role = WeftTextRole.Caption,
                    color = colors.error,
                )
            }
        }
    }
}

@Composable
private fun CarBluetoothPickerSheetContent(
    state: ControllerState,
    actions: GrrActions,
    onDismiss: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val selectedAddress = state.settings.selectedCarBluetoothAddress
    val selectedName = state.settings.selectedCarBluetoothName
    val hasSelection = !selectedAddress.isNullOrBlank() || !selectedName.isNullOrBlank()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeftText(
            "차량 블루투스 기기",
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
    if (!state.carBluetoothPermissionGranted) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeftText(
                "블루투스 권한을 허용하면 페어링된 기기를 불러옵니다",
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            InlineTextAction(
                label = "권한 허용",
                onClick = actions.onRequestBluetoothPermission,
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = theme.spacing.xxl * 8),
        ) {
            item(key = "car-bt-none") {
                CarBluetoothDeviceRow(
                    device = null,
                    selected = !hasSelection,
                    onClick = {
                        actions.onSelectCarBluetooth(null)
                        onDismiss()
                    },
                )
            }
            if (state.carBluetoothDevices.isEmpty()) {
                item(key = "car-bt-empty") {
                    WeftText(
                        "페어링된 기기가 없습니다. 폰 설정에서 차량 블루투스를 먼저 연결하세요.",
                        modifier = Modifier.fillMaxWidth().padding(vertical = theme.spacing.sm),
                        role = WeftTextRole.Caption,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                items(items = state.carBluetoothDevices, key = { it.address }) { device ->
                    CarBluetoothDeviceRow(
                        device = device,
                        selected = if (!selectedAddress.isNullOrBlank()) {
                            selectedAddress.equals(device.address, ignoreCase = true)
                        } else {
                            selectedName?.equals(device.name, ignoreCase = true) == true
                        },
                        onClick = {
                            actions.onSelectCarBluetooth(device)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CarBluetoothDeviceRow(
    device: BondedBluetoothDevice?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = theme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            WeftText(
                device?.name?.takeIf { it.isNotBlank() } ?: device?.address ?: "선택 안 함",
                role = WeftTextRole.Label,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            device?.let {
                Spacer(Modifier.height(theme.spacing.xxs))
                WeftText(
                    it.address,
                    role = WeftTextRole.Caption,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
                if (WirelessCarProxyNames.looksLikeWirelessProxy(it.name)) {
                    Spacer(Modifier.height(theme.spacing.xxs))
                    WeftText(
                        "무선 안드로이드 오토 동글",
                        role = WeftTextRole.Caption,
                        color = colors.error,
                    )
                }
            }
        }
        if (selected) {
            Spacer(Modifier.width(theme.spacing.sm))
            WeftText("선택됨", role = WeftTextRole.Label, color = colors.primary, maxLines = 1)
        }
    }
}

@Composable
private fun ObdAdapterSection(
    state: ControllerState,
    actions: GrrActions,
    onOpenPicker: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val selectedAddress = state.settings.selectedObdAdapterAddress
    val selectedName = state.settings.selectedObdAdapterName
    val hasSelection = !selectedAddress.isNullOrBlank() || !selectedName.isNullOrBlank()
    val selectionLabel = selectedName?.takeIf { it.isNotBlank() }
        ?: selectedAddress?.takeIf { it.isNotBlank() }
        ?: "선택 안 함"
    val statusLabel = when {
        state.obd.message != null && state.obd.connection == ObdConnectionState.ERROR ->
            state.obd.message ?: "연결 오류"
        state.obd.isConnected -> buildString {
            append(state.obd.adapterIdentity?.takeIf { it.isNotBlank() } ?: "ELM327")
            state.obd.deviceName?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        }
        state.obd.connection == ObdConnectionState.CONNECTING -> "연결 중"
        state.obd.connection == ObdConnectionState.ERROR -> "연결 오류"
        hasSelection -> "연결 안 됨"
        else -> "선택 안 함"
    }

    Column(Modifier.fillMaxWidth().padding(vertical = theme.spacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeftText(
                "ELM327 OBD-II 어댑터",
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Label,
                color = colors.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            WeftText(
                selectionLabel,
                modifier = Modifier.weight(1f, fill = false),
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
            )
        }
        Spacer(Modifier.height(theme.spacing.xxs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeftText(
                statusLabel,
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Caption,
                color = if (state.obd.isConnected) colors.success else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            InlineTextAction(
                label = "어댑터 선택",
                onClick = onOpenPicker,
            )
        }
        if (state.obd.isConnected || state.udsProbe.hasReport || state.udsDiff.hasBaseline) {
            UdsProbeRow(
                probe = state.udsProbe,
                connected = state.obd.isConnected,
                onRun = actions.onRunUdsProbe,
                onShare = actions.onShareUdsProbe,
            )
            WeftDivider()
            UdsDiffRow(
                diff = state.udsDiff,
                connected = state.obd.isConnected,
                onCaptureBaseline = actions.onCaptureUdsDiffBaseline,
                onCaptureAction = actions.onCaptureUdsDiffAction,
                onShare = actions.onShareUdsDiff,
            )
        }
    }
}

@Composable
private fun UdsProbeRow(
    probe: UdsProbeState,
    connected: Boolean,
    onRun: () -> Unit,
    onShare: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val caption = when {
        probe.running -> "UDS 프로브 ${probe.completed}/${probe.total} 진행 중"
        probe.hasReport -> "UDS 프로브 완료 · 응답 ${probe.answered}건 · 결과를 공유할 수 있습니다"
        else -> "진단 ECU에 읽기 전용 UDS 질의를 보냅니다"
    }

    Column(Modifier.fillMaxWidth().padding(top = theme.spacing.sm)) {
        WeftText(
            caption,
            role = WeftTextRole.Caption,
            color = theme.colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(theme.spacing.sm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            if (connected) {
                InlineTextAction(
                    label = if (probe.running) "프로브 중…" else "UDS 프로브",
                    enabled = !probe.running,
                    onClick = onRun,
                )
            }
            if (probe.hasReport) {
                if (connected) Spacer(Modifier.width(theme.spacing.sm))
                InlineTextAction(
                    label = "프로브 결과 공유",
                    enabled = !probe.running,
                    onClick = onShare,
                )
            }
        }
    }
}

/**
 * The two-step diff scan: capture the resting answers, capture them again while the driver holds the
 * wheel and the pedals, then share the byte changes. Kept as two text actions because the driver
 * taps them in the car, one stage at a time, between the two passes.
 */
@Composable
private fun UdsDiffRow(
    diff: UdsDiffState,
    connected: Boolean,
    onCaptureBaseline: () -> Unit,
    onCaptureAction: () -> Unit,
    onShare: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val caption = when {
        diff.running -> "비교 스캔 ${diff.completed}/${diff.total} 진행 중 · 화면을 끄지 마세요"
        diff.hasReport -> buildString {
            append("변경 바이트 ${diff.changedBytes}곳 감지 · ${diff.changedEntries}개 항목 / ${diff.compared}개 비교")
            if (diff.unanswered > 0) append(" · 미응답 ${diff.unanswered}건")
        }
        diff.hasBaseline -> "기준(정지) 기록됨 · 핸들·페달을 조작한 뒤 2단계를 누르세요"
        else -> "정지 상태와 조작 상태의 응답 바이트를 비교합니다"
    }
    val label = if (diff.running) "스캔 중…" else null

    Column(Modifier.fillMaxWidth().padding(top = theme.spacing.sm)) {
        WeftText(
            caption,
            role = WeftTextRole.Caption,
            color = theme.colors.onSurfaceVariant,
        )
        if (connected) {
            Spacer(Modifier.height(theme.spacing.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                InlineTextAction(
                    label = label ?: "기준(정지) 찍기",
                    enabled = !diff.running,
                    onClick = onCaptureBaseline,
                )
                Spacer(Modifier.width(theme.spacing.sm))
                InlineTextAction(
                    label = label ?: "조작(핸들·페달) 찍기",
                    enabled = !diff.running && diff.hasBaseline,
                    onClick = onCaptureAction,
                )
            }
        }
        if (diff.hasReport) {
            Spacer(Modifier.height(theme.spacing.xs))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                InlineTextAction(
                    label = "비교 결과 공유",
                    enabled = !diff.running,
                    onClick = onShare,
                )
            }
        }
    }
}

@Composable
private fun ObdAdapterPickerSheetContent(
    state: ControllerState,
    actions: GrrActions,
    onDismiss: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val selectedAddress = state.settings.selectedObdAdapterAddress
    val selectedName = state.settings.selectedObdAdapterName
    val hasSelection = !selectedAddress.isNullOrBlank() || !selectedName.isNullOrBlank()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeftText(
            "ELM327 OBD-II 어댑터",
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
    if (!state.obdPermissionGranted) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeftText(
                "블루투스 권한을 허용하면 OBD-II 어댑터를 찾을 수 있습니다",
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            InlineTextAction(
                label = "권한 허용",
                onClick = actions.onRequestBluetoothPermission,
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InlineTextAction(
                label = if (state.obdScanning) "검색 중…" else "주변 기기 검색",
                onClick = actions.onRefreshObdAdapters,
            )
            Spacer(Modifier.weight(1f))
            if (hasSelection) {
                InlineTextAction(
                    label = if (state.obd.isConnected) "연결 해제" else "연결",
                    onClick = if (state.obd.isConnected) actions.onDisconnectObd else actions.onConnectObd,
                )
            }
        }
        Spacer(Modifier.height(theme.spacing.xs))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = theme.spacing.xxl * 8),
        ) {
            item(key = "obd-none") {
                ObdAdapterRow(
                    device = null,
                    selected = !hasSelection,
                    onClick = { actions.onSelectObdAdapter(null) },
                )
            }
            if (state.obdDevices.isEmpty()) {
                item(key = "obd-empty") {
                    WeftText(
                        if (state.obdScanning) {
                            "가까운 ELM327 어댑터를 찾는 중입니다"
                        } else {
                            "검색된 기기가 없습니다. 어댑터를 차에 꽂고 검색하세요."
                        },
                        modifier = Modifier.fillMaxWidth().padding(vertical = theme.spacing.sm),
                        role = WeftTextRole.Caption,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                items(items = state.obdDevices, key = { it.id }) { device ->
                    ObdAdapterRow(
                        device = device,
                        selected = !selectedAddress.isNullOrBlank() &&
                            selectedAddress.equals(device.id, ignoreCase = true),
                        onClick = { actions.onSelectObdAdapter(device) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ObdAdapterRow(
    device: ObdAdapterDevice?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = theme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            WeftText(
                device?.name?.takeIf { it.isNotBlank() } ?: device?.id ?: "선택 안 함",
                role = WeftTextRole.Label,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            device?.let {
                Spacer(Modifier.height(theme.spacing.xxs))
                WeftText(
                    buildString {
                        append(it.id)
                        it.rssi?.let { rssi -> append(" · ").append(rssi).append(" dBm") }
                        if (it.advertisesElm327Service) append(" · OBD")
                    },
                    role = WeftTextRole.Caption,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(theme.spacing.sm))
            WeftText("선택됨", role = WeftTextRole.Label, color = colors.primary, maxLines = 1)
        }
    }
}

@Composable
private fun ObdTelemetryRow(telemetry: ObdTelemetry) {
    val theme = LocalWeftTheme.current
    val liveChassisItems = buildList {
        // The selector block is what the cluster shows (P/R/N/D3/M2); the `01A4` byte is the fallback
        // for a car that answers the standard PID instead.
        val gear = telemetry.gearSelector?.label
            ?: telemetry.gear?.let { raw -> if (raw == 0) "N" else "D$raw" }
        gear?.let { add("기어" to it) }
        telemetry.steeringAngleDeg?.let { add("조향" to "${it.roundToInt()}°") }
        telemetry.brakePressed?.let { pressed -> add("브레이크" to if (pressed) "밟음" else "뗌") }
        telemetry.accelPedalPercent?.let { add("엑셀" to "${it.roundToInt()} %") }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Metric("RPM", telemetry.rpm?.let { "${it.roundToInt()}" } ?: "-")
            Spacer(Modifier.width(theme.spacing.xl))
            Metric("스로틀", telemetry.throttlePct?.let { "${it.roundToInt()} %" } ?: "-")
            Spacer(Modifier.width(theme.spacing.xl))
            Metric("냉각수", telemetry.coolantTempC?.let { "${it.roundToInt()} °C" } ?: "-")
        }
        if (liveChassisItems.isNotEmpty()) {
            Spacer(Modifier.height(theme.spacing.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                liveChassisItems.forEachIndexed { index, (label, value) ->
                    if (index > 0) Spacer(Modifier.width(theme.spacing.xl))
                    Metric(label, value)
                }
            }
        }
    }
}

@Composable
private fun ExhaustSection(
    exhaust: ExhaustSoundState,
    onOpenPicker: () -> Unit,
    onPlayTest: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val caption = if (exhaust.playing) {
        buildString {
            append("재생 중 · 화면이 꺼져도 계속 · ")
            append(exhaust.preset.label)
            exhaust.rpm?.let { rpm ->
                append(" · ")
                append(rpm.roundToInt())
                append(" RPM")
            }
        }
    } else {
        "어댑터를 연결하면 재생됩니다"
    }

    Column(Modifier.fillMaxWidth().padding(bottom = theme.spacing.sm)) {
        WeftText(
            caption,
            role = WeftTextRole.Caption,
            color = theme.colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(theme.spacing.sm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            InlineTextAction(
                label = "엔진 선택",
                onClick = onOpenPicker,
            )
            Spacer(Modifier.width(theme.spacing.sm))
            InlineTextAction(
                label = if (exhaust.testing) "재생 중…" else "테스트 사운드",
                enabled = !exhaust.testing,
                onClick = onPlayTest,
            )
        }
    }
}

@Composable
private fun ExhaustPresetSheetContent(
    state: ControllerState,
    actions: GrrActions,
    onDismiss: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeftText(
            "엔진 선택",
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
                selected = state.exhaust.preset == preset,
                onClick = {
                    actions.onSelectExhaustPreset(preset)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun SimulatorEntryRow(onOpen: () -> Unit) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(vertical = theme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            WeftText("HUD 시뮬레이터", role = WeftTextRole.Label, color = colors.onSurface)
            Spacer(Modifier.height(theme.spacing.xxs))
            WeftText(
                "오버레이와 배기음을 차 없이 조정합니다",
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(theme.spacing.sm))
        InlineTextAction(
            label = "열기",
            onClick = onOpen,
        )
    }
}

@Composable
internal fun ExhaustPresetRow(
    preset: ExhaustPreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = theme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            WeftText(
                preset.label,
                role = WeftTextRole.Label,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(theme.spacing.xxs))
            WeftText(
                "실시간 RPM 연동 · 22 kHz 루프",
                role = WeftTextRole.Caption,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Spacer(Modifier.width(theme.spacing.sm))
            WeftText("선택됨", role = WeftTextRole.Label, color = colors.primary, maxLines = 1)
        }
    }
}

@Composable
internal fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = theme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            WeftText(title, role = WeftTextRole.Label, color = colors.onSurface)
            Spacer(Modifier.height(theme.spacing.xxs))
            WeftText(subtitle, role = WeftTextRole.Caption, color = colors.onSurfaceVariant)
        }
        WeftSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun EmptySessions() {
    val theme = LocalWeftTheme.current
    WeftSurface(
        modifier = Modifier.fillMaxWidth(),
        color = theme.colors.surfaceVariant,
        shape = theme.shapes.large,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(theme.spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WeftText("아직 기록이 없습니다", role = WeftTextRole.Title, color = theme.colors.onSurface)
            Spacer(Modifier.height(theme.spacing.xs))
            WeftText(
                "시동을 걸고 블루투스가 연결되면 자동으로 시작합니다",
                role = WeftTextRole.Caption,
                color = theme.colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SessionRow(summary: DriveLogSummary, offsetMillis: Long, onClick: () -> Unit) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    WeftCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WeftText(
                        formatSessionDate(summary.startedAtMillis, offsetMillis),
                        role = WeftTextRole.Label,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.width(theme.spacing.sm))
                    TriggerBadge(summary.trigger)
                }
                Spacer(Modifier.height(theme.spacing.xs))
                WeftText(
                    "${formatLocalStamp(summary.startedAtMillis, offsetMillis)} · ${formatDuration(summary.stats.durationMillis)} · ${formatDistance(summary.stats.distanceMeters)}",
                    role = WeftTextRole.Caption,
                    color = colors.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                WeftText(formatSpeed(summary.stats.maxSpeedKph), role = WeftTextRole.Title, color = colors.onSurface)
                WeftText("최고 km/h", role = WeftTextRole.Caption, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TriggerBadge(trigger: TriggerKind) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val (label, color) = when (trigger) {
        TriggerKind.CAR_BLUETOOTH -> "자동" to colors.success
        TriggerKind.MANUAL -> "수동" to colors.onSurfaceVariant
        // A segment that continues a drive a stopped process left open: it is a car-link drive, and the
        // badge says so, but its file starts where the previous one ended.
        TriggerKind.RESUME -> "이어서" to colors.success
    }
    WeftText(
        text = label,
        role = WeftTextRole.Caption,
        color = color,
        modifier = Modifier
            .background(colors.disabledContainer, theme.shapes.pill)
            .padding(horizontal = theme.spacing.sm, vertical = theme.spacing.xxs),
    )
}

@Composable
internal fun SessionDetailScreen(
    summary: DriveLogSummary,
    log: DriveLog?,
    offsetMillis: Long,
    actions: GrrActions,
) {
    val theme = LocalWeftTheme.current
    var confirmDelete by remember { mutableStateOf(false) }

    WeftScaffold(
        topBar = {
            WeftTopBar(
                title = formatSessionDate(summary.startedAtMillis, offsetMillis),
                navigationIcon = {
                    InlineTextAction(
                        label = "← 목록",
                        onClick = actions.onCloseSession,
                    )
                },
                actions = { TriggerBadge(summary.trigger) },
            )
        },
    ) { innerPadding ->
        // Same shape as the home screen: one lazy list for the whole detail, so the route, the stats and
        // the export/delete row stay reachable on a short screen instead of being clipped by a Column
        // whose children do not fit.
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(layoutDirection) + theme.spacing.lg,
                end = innerPadding.calculateEndPadding(layoutDirection) + theme.spacing.lg,
                top = innerPadding.calculateTopPadding() + theme.spacing.md,
                bottom = innerPadding.calculateBottomPadding() + theme.spacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.lg),
        ) {
            item(key = "session-meta") {
                WeftText(
                    "${formatLocalStamp(summary.startedAtMillis, offsetMillis)} 시작 · ${summary.vehicleName}",
                    role = WeftTextRole.Caption,
                    color = theme.colors.onSurfaceVariant,
                )
            }
            item(key = "session-route") {
                WeftSurface(
                    modifier = Modifier.fillMaxWidth().aspectRatio(1.4f),
                    color = theme.colors.surfaceVariant,
                    shape = theme.shapes.large,
                ) {
                    RouteCanvas(samples = log?.samples.orEmpty(), modifier = Modifier.fillMaxSize())
                }
            }
            item(key = "session-stats") {
                StatsGrid(log = log, summary = summary)
            }
            // The drive's own account of itself, when it has one: the black box, the main-thread stalls and
            // the platform's exit reason. A session with a clean run writes no diag block and shows no card.
            log?.diag?.let { diag ->
                item(key = "session-diagnosis") {
                    SessionDiagnosisCard(log = log, diag = diag)
                }
            }
            item(key = "session-actions") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.spacing.sm)) {
                    WeftButton(
                        text = "JSON 내보내기",
                        onClick = { actions.onShareSession(summary.id) },
                        modifier = Modifier.weight(1f),
                        variant = WeftButtonVariant.Primary,
                    )
                    WeftButton(
                        text = "삭제",
                        onClick = { confirmDelete = true },
                        variant = WeftButtonVariant.Secondary,
                    )
                }
            }
        }
    }

    WeftDialog(
        visible = confirmDelete,
        onDismissRequest = { confirmDelete = false },
        title = "기록을 삭제할까요?",
        text = "삭제한 기록은 복구할 수 없습니다.",
        dismissButton = {
            InlineTextAction(
                label = "취소",
                onClick = { confirmDelete = false },
            )
        },
        confirmButton = {
            WeftButton(
                text = "삭제",
                onClick = {
                    confirmDelete = false
                    actions.onDeleteSession(summary.id)
                },
                variant = WeftButtonVariant.Secondary,
            )
        },
    )
}

/**
 * What the session says about its own recording, for the drive that did not go to plan.
 *
 * A driver who shares a log — or opens it after a bad drive — used to see the same numbers whether the
 * app recorded cleanly or lost twenty-six minutes: the file's `diag` block was invisible. These lines
 * are the readable half of it, and each one is only shown when it says something: the platform's exit
 * reason (which the OS wrote, not the app), a main-thread stall, the GPS re-acquisitions and the
 * recorder's own fixes, the adapter's silences, and the last few black-box lines.
 */
@Composable
private fun SessionDiagnosisCard(log: DriveLog, diag: DriveLogDiag) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val gps = diag.gps
    val main = diag.mainThread
    val exit = diag.exit
    val lines = buildList {
        log.session.stopCause?.let { cause -> add("종료 경로" to stopCauseLabel(cause)) }
        exit?.let { info ->
            add(
                "OS 종료 사유" to buildString {
                    append(exitReasonLabel(info.reasonName))
                    info.description?.takeIf { it.isNotBlank() }?.let { description ->
                        append(" · ")
                        append(description)
                    }
                },
            )
        }
        main?.let { stall ->
            add(
                "메인 스레드 정지" to buildString {
                    append("${stall.stalls}회 · 최대 ${formatDuration(stall.maxMillis)}")
                    stall.lastAtMillis?.let { offset -> append(" · 마지막 ${formatDuration(offset)}") }
                },
            )
        }
        if (gps.noFixReacquireCount > 0 || gps.gapCount > 0 || gps.fallbackFixes > 0) {
            add(
                "GPS" to buildString {
                    append("재구독 ${gps.noFixReacquireCount}회")
                    if (gps.fallbackFixes > 0) append(" · 자체 수신 ${gps.fallbackFixes}개")
                    if (gps.primaryStreamEnds > 0) append(" · 스트림 종료 ${gps.primaryStreamEnds}회")
                    if (gps.gapCount > 0) append(" · 공백 ${formatDuration(gps.gapMillis)}")
                },
            )
        }
        if (gps.obdSilenceCount > 0) {
            add("OBD" to "응답 없음 ${gps.obdSilenceCount}회 · 합계 ${formatDuration(gps.obdSilenceMillis)}")
        }
        if (gps.freezeGaps > 0) {
            add("프로세스 정지" to "${gps.freezeGaps}회 · 합계 ${formatDuration(gps.freezeGapMillis)}")
        }
    }
    val events = diag.events.takeLast(DIAG_EVENTS_SHOWN)
    if (lines.isEmpty() && events.isEmpty()) return
    WeftSurface(
        modifier = Modifier.fillMaxWidth(),
        color = theme.colors.surfaceVariant,
        shape = theme.shapes.large,
    ) {
        Column(Modifier.fillMaxWidth().padding(theme.spacing.md)) {
            WeftText("기록 진단", role = WeftTextRole.Label, color = colors.onSurface)
            lines.forEach { (label, value) ->
                Spacer(Modifier.height(theme.spacing.xs))
                HealthFactRow(label = label, value = value, warn = exit != null || (main?.stalls ?: 0) > 0)
            }
            if (events.isNotEmpty()) {
                Spacer(Modifier.height(theme.spacing.sm))
                WeftText("최근 기록", role = WeftTextRole.Caption, color = colors.onSurfaceVariant)
                events.forEach { event ->
                    Spacer(Modifier.height(theme.spacing.xxs))
                    WeftText(
                        "${formatDuration(event.offsetMillis)} · ${event.kind}" +
                            (event.detail?.let { detail -> " · $detail" } ?: ""),
                        role = WeftTextRole.Caption,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

/** The close-out path that wrote the file, in the driver's words. */
private fun stopCauseLabel(cause: StopCause): String = when (cause) {
    StopCause.MANUAL -> "직접 종료"
    StopCause.BT_GRACE -> "차량 연결 끊김"
    StopCause.IGNITION -> "시동 꺼짐"
    StopCause.SERVICE_DESTROY -> "서비스 종료"
    StopCause.PROCESS_LOST -> "프로세스 소실 · 다음 실행에서 복구"
}

/** The platform's exit reason, in the driver's words. */
private fun exitReasonLabel(reasonName: String): String = when (reasonName) {
    "LOW_MEMORY" -> "메모리 부족으로 종료"
    "ANR" -> "응답 없음(ANR)으로 종료"
    "CRASH" -> "앱 오류로 종료"
    "CRASH_NATIVE" -> "네이티브 오류로 종료"
    "SIGNALED" -> "시스템 신호로 종료"
    "FREEZER" -> "OS가 프로세스를 정지함"
    "EXCESSIVE_RESOURCE_USAGE" -> "자원 과다 사용으로 종료"
    "USER_REQUESTED" -> "사용자가 앱을 종료함"
    "USER_STOPPED" -> "사용자가 앱을 강제 종료함"
    "PERMISSION_CHANGE" -> "권한 변경으로 재시작"
    "DEPENDENCY_DIED" -> "의존 프로세스 종료"
    "OTHER" -> "OS가 종료함(사유 미기재)"
    else -> reasonName
}

@Composable
private fun StatsGrid(log: DriveLog?, summary: DriveLogSummary) {
    val spacing = LocalWeftTheme.current.spacing
    val stats = log?.stats() ?: summary.stats
    Column {
        Row {
            StatCell("주행 시간", formatDuration(stats.durationMillis), Modifier.weight(1f))
            StatCell("이동 거리", formatDistance(stats.distanceMeters), Modifier.weight(1f))
            StatCell("최고 속도", "${formatSpeed(stats.maxSpeedKph)} km/h", Modifier.weight(1f))
        }
        Spacer(Modifier.height(spacing.md))
        Row {
            StatCell("평균 속도", "${formatSpeed(stats.averageSpeedKph)} km/h", Modifier.weight(1f))
            StatCell("기록 지점", "${stats.sampleCount}", Modifier.weight(1f))
            StatCell("주행 시간(이동)", formatDuration(stats.movingDurationMillis), Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier) {
    val theme = LocalWeftTheme.current
    Column(modifier) {
        WeftText(label, role = WeftTextRole.Caption, color = theme.colors.onSurfaceVariant)
        Spacer(Modifier.height(theme.spacing.xxs))
        WeftText(value, role = WeftTextRole.Label, color = theme.colors.onSurface)
    }
}

/** Draws a north-up route with semantic Weft colors and marked start and end points. */
@Composable
public fun RouteCanvas(samples: List<DriveSample>, modifier: Modifier = Modifier) {
    val colors = LocalWeftTheme.current.colors
    val points = remember(samples) { samples.map { it.lat to it.lon } }
    Canvas(modifier = modifier.padding(LocalWeftTheme.current.spacing.lg)) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        // Subtle grid so an empty canvas still reads as a map surface.
        val gridColor = colors.outline
        for (index in 1..3) {
            val y = height * index / 4f
            drawLine(gridColor, Offset(0f, y), Offset(width, y), strokeWidth = 1f)
            val x = width * index / 4f
            drawLine(gridColor, Offset(x, 0f), Offset(x, height), strokeWidth = 1f)
        }

        if (points.isEmpty()) return@Canvas

        val minLat = points.minOf { it.first }
        val maxLat = points.maxOf { it.first }
        val minLon = points.minOf { it.second }
        val maxLon = points.maxOf { it.second }
        val midLatRad = ((minLat + maxLat) / 2.0) * kotlin.math.PI / 180.0
        val lonScale = kotlin.math.cos(midLatRad).coerceAtLeast(0.01)
        val spanX = ((maxLon - minLon) * lonScale).coerceAtLeast(1e-6)
        val spanY = (maxLat - minLat).coerceAtLeast(1e-6)
        val scale = minOf(width / spanX.toFloat(), height / spanY.toFloat()) * 0.92f
        val offsetX = (width - (spanX * scale).toFloat()) / 2f
        val offsetY = (height - (spanY * scale).toFloat()) / 2f

        fun project(point: Pair<Double, Double>): Offset {
            val x = offsetX + (((point.second - minLon) * lonScale) * scale).toFloat()
            val y = offsetY + ((maxLat - point.first) * scale).toFloat()
            return Offset(x, y)
        }

        val path = Path()
        points.forEachIndexed { index, point ->
            val projected = project(point)
            if (index == 0) path.moveTo(projected.x, projected.y) else path.lineTo(projected.x, projected.y)
        }
        drawPath(path, colors.primary.copy(alpha = 0.18f), style = Stroke(width = 10f, cap = StrokeCap.Round))
        drawPath(path, colors.primary, style = Stroke(width = 3f, cap = StrokeCap.Round))

        val start = project(points.first())
        val end = project(points.last())
        drawCircle(colors.success, radius = 5f, center = start)
        drawCircle(colors.background, radius = 2f, center = start)
        drawCircle(colors.error, radius = 6f, center = end)
        drawCircle(colors.background, radius = 2.5f, center = end)
    }
}

// ---------------------------------------------------------------------------------------------
// Previews
//
// The screens read live recorder state and the wall clock, so every preview below hands them a
// hand-built ControllerState and a fixed UTC offset. Sample timestamps are pinned, which keeps a
// rendered image identical from one run to the next.
// ---------------------------------------------------------------------------------------------

/** UTC+9, the offset the sample timestamps are written for. */
private const val PREVIEW_UTC_OFFSET_MILLIS: Long = 9L * 60L * 60L * 1_000L

/** `2026-12-02 08:12 KST`: the morning drive. */
private const val PREVIEW_MORNING_START: Long = 1_796_166_720_000L

/** `2026-12-01 19:26 KST`: the evening drive home. */
private const val PREVIEW_EVENING_START: Long = 1_796_120_760_000L

/** `2026-11-30 18:03 KST`: a session the driver started by hand. */
private const val PREVIEW_MONDAY_START: Long = 1_796_029_380_000L

private const val PREVIEW_CAR_NAME: String = "GRANDEUR IG"
private const val PREVIEW_CAR_ADDRESS: String = "34:1B:2C:0A:11:9E"
private const val PREVIEW_EARBUD_NAME: String = "무선 이어폰"
private const val PREVIEW_EARBUD_ADDRESS: String = "A4:5E:60:12:34:56"

private val previewActions: GrrActions = GrrActions()

/** The pass a fresh install would be shown: 37 sessions past the 500-file ceiling, 46 MB together. */
private fun previewRetentionNotice(): RetentionNotice = RetentionNotice(
    pendingIds = (1..37).map { index -> "preview-pending-$index" },
    pendingBytes = 48_300_000L,
)

private val previewVehicle: VehicleProfile = VehicleProfile(name = PREVIEW_CAR_NAME)

private fun previewObdAdapters(): List<ObdAdapterDevice> = listOf(
    ObdAdapterDevice(
        id = "66:1E:21:22:09:E0",
        name = "ELM327 BLE",
        rssi = -55,
        advertisesElm327Service = true,
    ),
    ObdAdapterDevice(id = "0C:8B:FD:71:24:31", name = "OBDII", rssi = -78),
)

private fun previewBondedBluetoothDevices(): List<BondedBluetoothDevice> = listOf(
    BondedBluetoothDevice(name = PREVIEW_CAR_NAME, address = PREVIEW_CAR_ADDRESS),
    BondedBluetoothDevice(name = PREVIEW_EARBUD_NAME, address = PREVIEW_EARBUD_ADDRESS),
)

private fun previewSummary(
    id: String,
    startedAtMillis: Long,
    trigger: TriggerKind,
    stats: DriveStats,
): DriveLogSummary = DriveLogSummary(
    id = id,
    startedAtMillis = startedAtMillis,
    endedAtMillis = startedAtMillis + stats.durationMillis,
    trigger = trigger,
    vehicleName = PREVIEW_CAR_NAME,
    stats = stats,
)

/** Three stored sessions, newest first, the way the home screen lists them. */
private fun previewSessions(): List<DriveLogSummary> = listOf(
    previewSummary(
        id = "20261202T081200-4f2a",
        startedAtMillis = PREVIEW_MORNING_START,
        trigger = TriggerKind.CAR_BLUETOOTH,
        stats = DriveStats(
            sampleCount = 1_120,
            durationMillis = 1_122_000L,
            distanceMeters = 9_840.0,
            maxSpeedKph = 92.0,
            averageSpeedKph = 31.6,
            movingDurationMillis = 985_000L,
        ),
    ),
    previewSummary(
        id = "20261201T192600-9b17",
        startedAtMillis = PREVIEW_EVENING_START,
        trigger = TriggerKind.CAR_BLUETOOTH,
        stats = DriveStats(
            sampleCount = 1_684,
            durationMillis = 1_746_000L,
            distanceMeters = 14_260.0,
            maxSpeedKph = 104.0,
            averageSpeedKph = 29.4,
            movingDurationMillis = 1_502_000L,
        ),
    ),
    previewSummary(
        id = "20261130T180300-c3d5",
        startedAtMillis = PREVIEW_MONDAY_START,
        trigger = TriggerKind.MANUAL,
        stats = DriveStats(
            sampleCount = 731,
            durationMillis = 748_000L,
            distanceMeters = 6_120.0,
            maxSpeedKph = 78.0,
            averageSpeedKph = 29.5,
            movingDurationMillis = 640_000L,
        ),
    ),
)

private fun previewCarLink(status: CarLinkStatus, source: String? = "a2dp"): CarLinkEvent =
    when (status) {
        CarLinkStatus.CONNECTED -> CarLinkEvent(
            status = status,
            deviceName = PREVIEW_CAR_NAME,
            deviceAddress = PREVIEW_CAR_ADDRESS,
            source = source,
        )
        CarLinkStatus.DISCONNECTED -> CarLinkEvent(status = status, source = source)
        CarLinkStatus.UNKNOWN -> CarLinkEvent(status = status)
    }

private fun previewObdTelemetry(): ObdTelemetry = ObdTelemetry(
    rpm = 1726.0,
    speedKph = 41.0,
    throttlePct = 12.5,
    coolantTempC = 83.0,
    engineLoadPct = 30.2,
    steeringAngleDeg = -18.0,
    brakePressed = false,
    accelPedalPercent = 24.0,
    gearSelector = GearSelector(GearRange.DRIVE, 3),
)

private fun previewObdConnected(): ObdStatus = ObdStatus(
    connection = ObdConnectionState.CONNECTED,
    deviceName = "ELM327 BLE",
    adapterIdentity = "ELM327 v2.2",
    telemetry = previewObdTelemetry(),
    readingAtMillis = PREVIEW_MORNING_START + 1_100_000L,
)

/** A recorded session as the home screen sees it while the car is still linked. */
private fun previewRecording(): RecorderSnapshot = RecorderSnapshot(
    session = ActiveSession(
        id = "20261202T081200-4f2a",
        trigger = TriggerInfo(
            kind = TriggerKind.CAR_BLUETOOTH,
            deviceName = PREVIEW_CAR_NAME,
            deviceAddress = PREVIEW_CAR_ADDRESS,
        ),
        startedAtMillis = PREVIEW_MORNING_START,
        sampleCount = 1_120,
        distanceMeters = 9_840.0,
        durationMillis = 1_122_000L,
        speedKph = 47.0,
        bearingDegrees = 118.0,
        latitude = 37.3947,
        longitude = 127.1112,
    ),
    gpsState = GpsState.LIVE,
)

private fun previewControllerState(
    recorder: RecorderSnapshot = RecorderSnapshot.Idle,
    carLink: CarLinkEvent = previewCarLink(CarLinkStatus.CONNECTED),
    settings: RecorderSettings = RecorderSettings(),
    sessions: List<DriveLogSummary> = previewSessions(),
    pendingStopAtMillis: Long? = null,
    message: String? = null,
    carBluetoothDevices: List<BondedBluetoothDevice> = previewBondedBluetoothDevices(),
    carBluetoothPermissionGranted: Boolean = true,
    carDevicePresence: CarDevicePresenceState = CarDevicePresenceState(
        supported = true,
        associated = true,
    ),
    obd: ObdStatus = ObdStatus(),
    obdDevices: List<ObdAdapterDevice> = previewObdAdapters(),
    obdScanning: Boolean = false,
    obdPermissionGranted: Boolean = true,
    udsProbe: UdsProbeState = UdsProbeState(),
    exhaust: ExhaustSoundState = ExhaustSoundState(),
    retention: RetentionNotice? = null,
): ControllerState = ControllerState(
    recorder = recorder,
    carLink = carLink,
    settings = settings,
    sessions = sessions,
    pendingStopAtMillis = pendingStopAtMillis,
    message = message,
    initialized = true,
    carBluetoothDevices = carBluetoothDevices,
    carBluetoothPermissionGranted = carBluetoothPermissionGranted,
    carDevicePresence = carDevicePresence,
    obd = obd,
    obdDevices = obdDevices,
    obdScanning = obdScanning,
    obdPermissionGranted = obdPermissionGranted,
    udsProbe = udsProbe,
    exhaust = exhaust,
    retention = retention,
)

/**
 * A synthetic drive around Pangyo: a closed loop with a short stop, so the route canvas has a
 * realistic track to fit, mark and scale.
 */
private fun previewRouteLog(): DriveLog {
    val waypoints = listOf(
        37.39491 to 127.11013,
        37.39612 to 127.11284,
        37.39705 to 127.11531,
        37.39611 to 127.11765,
        37.39402 to 127.11849,
        37.39212 to 127.11702,
        37.39094 to 127.11455,
        37.39123 to 127.11186,
        37.39288 to 127.10972,
        37.39491 to 127.11013,
    )
    val stepsPerLeg = 20
    val samples = ArrayList<DriveSample>(waypoints.size * stepsPerLeg)
    var index = 0
    for (leg in 0 until waypoints.lastIndex) {
        val from = waypoints[leg]
        val to = waypoints[leg + 1]
        for (step in 0 until stepsPerLeg) {
            val t = step.toDouble() / stepsPerLeg
            // Ease each leg so the track bends instead of drawing corners.
            val eased = t * t * (3 - 2 * t)
            val baseSpeed = 34.0 + 26.0 * kotlin.math.sin(index / 9.0)
            samples += DriveSample(
                offsetMillis = index * 3_000L,
                lat = from.first + (to.first - from.first) * eased,
                lon = from.second + (to.second - from.second) * eased,
                speedKph = if (index in 96..112) 0.0 else baseSpeed.coerceIn(6.0, 78.0),
                altitudeMeters = 38.0 + index % 7,
                accuracyMeters = 4.5,
            )
            index++
        }
    }
    val startedAt = PREVIEW_MORNING_START
    return DriveLog(
        session = SessionMeta(
            id = "20261202T081200-4f2a",
            startedAtMillis = startedAt,
            endedAtMillis = startedAt + samples.last().offsetMillis,
            vehicle = previewVehicle,
            trigger = TriggerInfo(TriggerKind.CAR_BLUETOOTH, PREVIEW_CAR_NAME, PREVIEW_CAR_ADDRESS),
        ),
        samples = samples,
    )
}

@Preview(name = "주행 유지 설정 · 위치·배터리 미적용", showBackground = true, widthDp = 412)
@Composable
private fun DriveHealthRowPreview() {
    WeftApp(previewWeft) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            DriveHealthRow(
                battery = BatteryOptimizationState(exempt = false, backgroundLocation = false),
                presence = CarDevicePresenceState(supported = true, associated = false),
                onRequestExemption = {},
            )
        }
    }
}

@Preview(name = "HomeScreen · 대기 (연결됨)", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun HomeScreenStandbyPreview() {
    WeftApp(previewWeft) {
        HomeScreen(
            state = previewControllerState(),
            offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            actions = previewActions,
        )
    }
}

@Preview(name = "HomeScreen · 연결 끊김 (자동 종료 대기)", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun HomeScreenAutoStopPreview() {
    WeftApp(previewWeft) {
        HomeScreen(
            state = previewControllerState(
                recorder = previewRecording().copy(
                    gpsState = GpsState.WAITING_FOR_FIX,
                    gpsMessage = "GPS 신호를 다시 잡는 중입니다",
                ),
                carLink = previewCarLink(CarLinkStatus.DISCONNECTED, source = "headset"),
                pendingStopAtMillis = PREVIEW_MORNING_START + 1_122_000L + 45_000L,
                message = "짧은 세션은 저장하지 않았습니다",
            ),
            offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            actions = previewActions,
        )
    }
}

@Preview(name = "HomeScreen · 첫 실행 (권한 필요)", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun HomeScreenFirstRunPreview() {
    WeftApp(previewWeft) {
        HomeScreen(
            state = previewControllerState(
                recorder = RecorderSnapshot(
                    gpsState = GpsState.PERMISSION_REQUIRED,
                    gpsMessage = "위치 권한을 허용하면 주행 기록을 시작할 수 있습니다",
                ),
                carLink = previewCarLink(CarLinkStatus.UNKNOWN),
                settings = RecorderSettings(
                    autoStartOnCarBluetooth = false,
                    autoStopOnCarDisconnect = false,
                ),
                sessions = emptyList(),
            ),
            offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            actions = previewActions,
        )
    }
}

@Preview(name = "SessionDetailScreen · 경로", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun SessionDetailScreenPreview() {
    val log = previewRouteLog()
    WeftApp(previewWeft) {
        SessionDetailScreen(
            summary = log.summary(),
            log = log,
            offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            actions = previewActions,
        )
    }
}

@Preview(name = "SessionDetailScreen · 경로 로딩", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun SessionDetailScreenLoadingPreview() {
    WeftApp(previewWeft) {
        SessionDetailScreen(
            summary = previewSessions().first(),
            log = null,
            offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            actions = previewActions,
        )
    }
}

@Preview(name = "장치 상태 · 연결됨", showBackground = true, widthDp = 372)
@Composable
private fun DeviceStatusBadgePreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                DeviceStatusBadge(
                    DriveStatusRules.of(
                        previewControllerState(),
                    ),
                )
            }
        }
    }
}

@Preview(name = "RecordingCard · 기록 중", showBackground = true, widthDp = 372)
@Composable
private fun RecordingCardPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                RecordingCard(
                    state = previewControllerState(
                        recorder = previewRecording(),
                        pendingStopAtMillis = PREVIEW_MORNING_START + 1_122_000L + 45_000L,
                        obd = previewObdConnected(),
                    ),
                    offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
                )
            }
        }
    }
}

@Preview(name = "PulsingDot · 기록 표시", showBackground = true, widthDp = 372)
@Composable
private fun PulsingDotPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot()
                    Spacer(Modifier.width(LocalWeftTheme.current.spacing.sm))
                    WeftText(
                        "RECORDING",
                        role = WeftTextRole.Label,
                        color = LocalWeftTheme.current.colors.primary,
                    )
                }
            }
        }
    }
}

@Preview(name = "GpsBadge · 상태별", showBackground = true, widthDp = 372)
@Composable
private fun GpsBadgePreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                GpsState.entries.forEach { state ->
                    GpsBadge(state)
                    Spacer(Modifier.height(LocalWeftTheme.current.spacing.xs))
                }
            }
        }
    }
}

@Preview(name = "Metric · 주행 지표", showBackground = true, widthDp = 372)
@Composable
private fun MetricPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                Row {
                    Metric("시간", "18:42")
                    Spacer(Modifier.width(LocalWeftTheme.current.spacing.xl))
                    Metric("거리", "9.8 km")
                    Spacer(Modifier.width(LocalWeftTheme.current.spacing.xl))
                    Metric("지점", "1,120")
                }
            }
        }
    }
}

@Preview(name = "InlineTextAction · 텍스트 액션", showBackground = true, widthDp = 372)
@Composable
private fun InlineTextActionPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WeftText(
                        "이 기기가 연결될 때만 자동 기록합니다",
                        modifier = Modifier.weight(1f),
                        role = WeftTextRole.Caption,
                        color = LocalWeftTheme.current.colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(LocalWeftTheme.current.spacing.sm))
                    InlineTextAction(label = "기기 선택", onClick = {})
                }
                Spacer(Modifier.height(LocalWeftTheme.current.spacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    InlineTextAction(label = "UDS 프로브", onClick = {})
                    Spacer(Modifier.width(LocalWeftTheme.current.spacing.sm))
                    InlineTextAction(label = "프로브 결과 공유", onClick = {}, enabled = false)
                }
            }
        }
    }
}

@Preview(name = "PrimaryButton · 시작/정지", showBackground = true, widthDp = 372)
@Composable
private fun PrimaryButtonPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                PrimaryButton(isRecording = false, onStart = {}, onStop = {})
                Spacer(Modifier.height(LocalWeftTheme.current.spacing.md))
                PrimaryButton(isRecording = true, onStart = {}, onStop = {})
            }
        }
    }
}

@Preview(name = "HomeBottomBar · 대기/기록 중", showBackground = true, widthDp = 412)
@Composable
private fun HomeBottomBarPreview() {
    WeftApp(previewWeft) {
        Column {
            WeftSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                    WeftText(
                        "목록이 이 위로 스크롤되고, 시작/정지 버튼은 하단에 고정됩니다",
                        role = WeftTextRole.Caption,
                        color = LocalWeftTheme.current.colors.onSurfaceVariant,
                    )
                }
            }
            HomeBottomBar(isRecording = false, onStart = {}, onStop = {})
            Spacer(Modifier.height(LocalWeftTheme.current.spacing.md))
            HomeBottomBar(isRecording = true, onStart = {}, onStop = {})
        }
    }
}

@Preview(name = "RetentionCard · 보관 정리 보류", showBackground = true, widthDp = 372)
@Composable
private fun RetentionNoticeCardPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                RetentionNoticeCard(
                    notice = previewRetentionNotice(),
                    onApprove = {},
                    onExport = {},
                    onDismiss = {},
                )
            }
        }
    }
}

@Preview(name = "SettingsCard · 자동 기록 설정", showBackground = true, widthDp = 372)
@Composable
private fun SettingsCardPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                SettingsCard(state = previewControllerState(), actions = previewActions)
            }
        }
    }
}

@Preview(name = "SettingsCard · 가상 배기음 재생 중", showBackground = true, widthDp = 372)
@Composable
private fun SettingsCardExhaustPlayingPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                SettingsCard(
                    state = previewControllerState(
                        exhaust = ExhaustSoundState(
                            enabled = true,
                            preset = ExhaustPreset.BMW_M52B28,
                            playing = true,
                            rpm = 2450.0,
                        ),
                    ),
                    actions = previewActions,
                )
            }
        }
    }
}

@Preview(name = "가상 배기음 · 대기", showBackground = true, widthDp = 372)
@Composable
private fun ExhaustSectionIdlePreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ExhaustSection(
                    exhaust = ExhaustSoundState(enabled = true),
                    onOpenPicker = {},
                    onPlayTest = {},
                )
            }
        }
    }
}

@Preview(name = "가상 배기음 · 재생 중", showBackground = true, widthDp = 372)
@Composable
private fun ExhaustSectionPlayingPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ExhaustSection(
                    exhaust = ExhaustSoundState(
                        enabled = true,
                        preset = ExhaustPreset.V8_MUSCLE_620,
                        playing = true,
                        testing = true,
                        rpm = 3120.0,
                    ),
                    onOpenPicker = {},
                    onPlayTest = {},
                )
            }
        }
    }
}

@Preview(name = "엔진 선택 시트", showBackground = true, widthDp = 412, heightDp = 440)
@Composable
private fun ExhaustPresetSheetPreview() {
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            ExhaustPresetSheetContent(
                state = previewControllerState(
                    exhaust = ExhaustSoundState(
                        enabled = true,
                        preset = ExhaustPreset.BMW_M52B28,
                    ),
                ),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "엔진 프리셋 행 · 선택됨", showBackground = true, widthDp = 372)
@Composable
private fun ExhaustPresetRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ExhaustPresetRow(preset = ExhaustPreset.BMW_M52B28, selected = true, onClick = {})
                ExhaustPresetRow(preset = ExhaustPreset.HONDA_B18C5, selected = false, onClick = {})
            }
        }
    }
}

@Preview(name = "차량 블루투스 기기 · 선택됨", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothSectionSelectedPreview() {
    val car = previewBondedBluetoothDevices().first()
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(theme.spacing.lg)) {
                WeftSurface(
                    modifier = Modifier.fillMaxWidth(),
                    color = theme.colors.surfaceVariant,
                    shape = theme.shapes.large,
                ) {
                    Column(Modifier.padding(horizontal = theme.spacing.lg, vertical = theme.spacing.sm)) {
                        CarBluetoothSection(
                            state = previewControllerState(
                                settings = RecorderSettings(
                                    selectedCarBluetoothAddress = car.address,
                                    selectedCarBluetoothName = car.name,
                                ),
                            ),
                            onOpenPicker = {},
                            actions = previewActions,
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "차량 블루투스 기기 · 연결되지 않음", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothSectionUnassociatedPreview() {
    val car = previewBondedBluetoothDevices().first()
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(theme.spacing.lg)) {
                CarBluetoothSection(
                    state = previewControllerState(
                        settings = RecorderSettings(
                            selectedCarBluetoothAddress = car.address,
                            selectedCarBluetoothName = car.name,
                        ),
                        carDevicePresence = CarDevicePresenceState(
                            supported = true,
                            associated = false,
                            message = "앱이 Android에 기기 연결 기능을 선언하지 않아 거부되었습니다",
                        ),
                    ),
                    onOpenPicker = {},
                    actions = previewActions,
                )
            }
        }
    }
}

@Preview(name = "차량 블루투스 기기 · 여는 중", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothSectionRequestingPreview() {
    val car = previewBondedBluetoothDevices().first()
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(theme.spacing.lg)) {
                CarBluetoothSection(
                    state = previewControllerState(
                        settings = RecorderSettings(
                            selectedCarBluetoothAddress = car.address,
                            selectedCarBluetoothName = car.name,
                        ),
                        carDevicePresence = CarDevicePresenceState(
                            supported = true,
                            associated = false,
                            requesting = true,
                        ),
                    ),
                    onOpenPicker = {},
                    actions = previewActions,
                )
            }
        }
    }
}

@Preview(name = "차량 블루투스 시트 · 선택됨", showBackground = true, widthDp = 412, heightDp = 520)
@Composable
private fun CarBluetoothPickerSheetSelectedPreview() {
    val car = previewBondedBluetoothDevices().first()
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            CarBluetoothPickerSheetContent(
                state = previewControllerState(
                    settings = RecorderSettings(
                        selectedCarBluetoothAddress = car.address,
                        selectedCarBluetoothName = car.name,
                    ),
                ),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "차량 블루투스 시트 · 권한 필요", showBackground = true, widthDp = 412, heightDp = 360)
@Composable
private fun CarBluetoothPickerSheetPermissionPreview() {
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            CarBluetoothPickerSheetContent(
                state = previewControllerState(carBluetoothPermissionGranted = false),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "차량 블루투스 시트 · 페어링 기기 없음", showBackground = true, widthDp = 412, heightDp = 360)
@Composable
private fun CarBluetoothPickerSheetEmptyPreview() {
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            CarBluetoothPickerSheetContent(
                state = previewControllerState(carBluetoothDevices = emptyList()),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "페어링된 블루투스 기기 · 선택됨", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothDeviceRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                CarBluetoothDeviceRow(
                    device = previewBondedBluetoothDevices().first(),
                    selected = true,
                    onClick = {},
                )
            }
        }
    }
}

@Preview(name = "ELM327 어댑터 · 연결됨", showBackground = true, widthDp = 372)
@Composable
private fun ObdAdapterSectionConnectedPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ObdAdapterSection(
                    state = previewControllerState(
                        settings = RecorderSettings(
                            selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                            selectedObdAdapterName = "ELM327 BLE",
                        ),
                        obd = previewObdConnected(),
                    ),
                    actions = previewActions,
                    onOpenPicker = {},
                )
            }
        }
    }
}

@Preview(name = "ELM327 어댑터 · 연결 안 됨", showBackground = true, widthDp = 372)
@Composable
private fun ObdAdapterSectionIdlePreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ObdAdapterSection(
                    state = previewControllerState(),
                    actions = previewActions,
                    onOpenPicker = {},
                )
            }
        }
    }
}

@Preview(name = "UDS 프로브 · 연결됨", showBackground = true, widthDp = 372)
@Composable
private fun UdsProbeRowIdleConnectedPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                UdsProbeRow(
                    probe = UdsProbeState(),
                    connected = true,
                    onRun = {},
                    onShare = {},
                )
            }
        }
    }
}

@Preview(name = "UDS 프로브 · 진행 중", showBackground = true, widthDp = 372)
@Composable
private fun UdsProbeRowRunningWithReportPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                UdsProbeRow(
                    probe = UdsProbeState(
                        running = true,
                        completed = 7,
                        answered = 2,
                        total = UdsProbePlan.queries.size,
                        reportJson = "{}",
                        reportFileName = "uds-probe-20261204T131155.json",
                    ),
                    connected = true,
                    onRun = {},
                    onShare = {},
                )
            }
        }
    }
}

@Preview(name = "비교 스캔 · 대기", showBackground = true, widthDp = 372)
@Composable
private fun UdsDiffRowIdlePreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                UdsDiffRow(
                    diff = UdsDiffState(),
                    connected = true,
                    onCaptureBaseline = {},
                    onCaptureAction = {},
                    onShare = {},
                )
            }
        }
    }
}

@Preview(name = "비교 스캔 · 변경 감지", showBackground = true, widthDp = 372)
@Composable
private fun UdsDiffRowComparedPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                UdsDiffRow(
                    diff = UdsDiffState(
                        phase = UdsDiffPhase.COMPARED,
                        completed = 11,
                        total = 11,
                        baselineAnswered = 6,
                        compared = 6,
                        changedBytes = 7,
                        changedEntries = 3,
                        reportJson = "{}",
                        reportFileName = "uds-diff-20261204T131512.json",
                    ),
                    connected = true,
                    onCaptureBaseline = {},
                    onCaptureAction = {},
                    onShare = {},
                )
            }
        }
    }
}

@Preview(name = "ELM327 어댑터 시트 · 연결됨", showBackground = true, widthDp = 412, heightDp = 520)
@Composable
private fun ObdAdapterPickerSheetConnectedPreview() {
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            ObdAdapterPickerSheetContent(
                state = previewControllerState(
                    settings = RecorderSettings(
                        selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                        selectedObdAdapterName = "ELM327 BLE",
                    ),
                    obd = previewObdConnected(),
                ),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "ELM327 어댑터 시트 · 권한 필요", showBackground = true, widthDp = 412, heightDp = 360)
@Composable
private fun ObdAdapterPickerSheetPermissionPreview() {
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            ObdAdapterPickerSheetContent(
                state = previewControllerState(obdPermissionGranted = false),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "ELM327 어댑터 시트 · 검색 결과 없음", showBackground = true, widthDp = 412, heightDp = 400)
@Composable
private fun ObdAdapterPickerSheetEmptyPreview() {
    WeftApp(previewWeft) {
        WeftBottomSheet(visible = true, onDismissRequest = {}) {
            ObdAdapterPickerSheetContent(
                state = previewControllerState(obdDevices = emptyList()),
                actions = previewActions,
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "ELM327 어댑터 행 · OBD 표시", showBackground = true, widthDp = 372)
@Composable
private fun ObdAdapterRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ObdAdapterRow(device = previewObdAdapters().first(), selected = true, onClick = {})
                ObdAdapterRow(device = previewObdAdapters().last(), selected = false, onClick = {})
            }
        }
    }
}

@Preview(name = "OBD 텔레메트리 · 기록 중", showBackground = true, widthDp = 372)
@Composable
private fun ObdTelemetryRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ObdTelemetryRow(previewObdTelemetry())
            }
        }
    }
}

@Preview(name = "ToggleRow · 켜짐/꺼짐", showBackground = true, widthDp = 372)
@Composable
private fun ToggleRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                ToggleRow(
                    title = "차량 블루투스 연결 시 자동 기록",
                    subtitle = "그랜저에 시동이 걸려 블루투스가 붙으면 바로 시작합니다",
                    checked = true,
                    onCheckedChange = {},
                )
                WeftDivider()
                ToggleRow(
                    title = "연결이 끊기면 자동 종료",
                    subtitle = "45초 안에 다시 연결되면 기록을 이어갑니다",
                    checked = false,
                    onCheckedChange = {},
                )
            }
        }
    }
}

@Preview(name = "EmptySessions · 기록 없음", showBackground = true, widthDp = 372)
@Composable
private fun EmptySessionsPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                EmptySessions()
            }
        }
    }
}

@Preview(name = "SessionRow · 최근 주행 목록", showBackground = true, widthDp = 372)
@Composable
private fun SessionRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                previewSessions().forEach { summary ->
                    SessionRow(summary = summary, offsetMillis = PREVIEW_UTC_OFFSET_MILLIS, onClick = {})
                    Spacer(Modifier.height(LocalWeftTheme.current.spacing.sm))
                }
            }
        }
    }
}

@Preview(name = "TriggerBadge · 수동/자동", showBackground = true, widthDp = 372)
@Composable
private fun TriggerBadgePreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TriggerBadge(TriggerKind.CAR_BLUETOOTH)
                    Spacer(Modifier.width(LocalWeftTheme.current.spacing.sm))
                    TriggerBadge(TriggerKind.MANUAL)
                }
            }
        }
    }
}

@Preview(name = "StatsGrid · 세션 통계", showBackground = true, widthDp = 372)
@Composable
private fun StatsGridPreview() {
    val log = previewRouteLog()
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                StatsGrid(log = log, summary = log.summary())
            }
        }
    }
}

@Preview(name = "StatCell · 통계 한 칸", showBackground = true, widthDp = 372)
@Composable
private fun StatCellPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                Row {
                    StatCell("주행 시간", "18:42", Modifier.weight(1f))
                    StatCell("이동 거리", "9.8 km", Modifier.weight(1f))
                    StatCell("최고 속도", "92 km/h", Modifier.weight(1f))
                }
            }
        }
    }
}

@Preview(name = "RouteCanvas · 판교 루프", showBackground = true, widthDp = 372, heightDp = 300)
@Composable
private fun RouteCanvasPreview() {
    WeftApp(previewWeft) {
        WeftSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(LocalWeftTheme.current.spacing.lg)) {
                WeftSurface(
                    modifier = Modifier.fillMaxWidth().aspectRatio(1.4f),
                    color = LocalWeftTheme.current.colors.surfaceVariant,
                    shape = LocalWeftTheme.current.shapes.large,
                ) {
                    RouteCanvas(
                        samples = previewRouteLog().samples,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Preview(name = "SimulatorEntryRow · HUD 시뮬레이터 진입", showBackground = true, widthDp = 372)
@Composable
private fun SimulatorEntryRowPreview() {
    WeftApp(previewWeft) {
        WeftSurface(
            modifier = Modifier.fillMaxWidth(),
            color = LocalWeftTheme.current.colors.surfaceVariant,
        ) {
            Column(Modifier.padding(horizontal = LocalWeftTheme.current.spacing.lg)) {
                SimulatorEntryRow(onOpen = {})
            }
        }
    }
}
