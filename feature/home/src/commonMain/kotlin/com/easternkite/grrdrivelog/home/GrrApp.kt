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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.VehicleProfile
import com.easternkite.grrdrivelog.core.stats
import com.easternkite.grrdrivelog.core.summary
import com.easternkite.grrdrivelog.recording.ActiveSession
import com.easternkite.grrdrivelog.recording.BondedBluetoothDevice
import com.easternkite.grrdrivelog.recording.CarLinkEvent
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.ControllerState
import com.easternkite.grrdrivelog.recording.GpsState
import com.easternkite.grrdrivelog.recording.RecorderSettings
import com.easternkite.grrdrivelog.recording.RecorderSnapshot
import com.wanted.android.wanted.design.actions.button.WantedOutlinedButton
import com.wanted.android.wanted.design.actions.button.WantedSolidButton
import com.wanted.android.wanted.design.actions.button.config.WantedButtonDefaults
import com.wanted.android.wanted.design.actions.button.textbutton.WantedTextButton
import com.wanted.android.wanted.design.theme.DesignSystemTheme
import com.wanted.android.wanted.design.util.ButtonSize
import com.wanted.android.wanted.design.util.ButtonType
import com.wanted.android.wanted.design.util.ButtonVariant

/** Callbacks the app shell provides to the shared UI. */
public data class GrrActions(
    public val onStart: () -> Unit = {},
    public val onStop: () -> Unit = {},
    public val onToggleAutoStart: (Boolean) -> Unit = {},
    public val onToggleAutoStop: (Boolean) -> Unit = {},
    public val onSelectCarBluetooth: (BondedBluetoothDevice?) -> Unit = {},
    public val onRefreshCarBluetooth: () -> Unit = {},
    public val onRequestBluetoothPermission: () -> Unit = {},
    public val onOpenSession: (String) -> Unit = {},
    public val onCloseSession: () -> Unit = {},
    public val onShareSession: (String) -> Unit = {},
    public val onDeleteSession: (String) -> Unit = {},
    public val onRefresh: () -> Unit = {},
    public val onDismissMessage: () -> Unit = {},
)

/** Root composable: the home screen, or the detail of [selectedLog] when one is open. */
@Composable
public fun GrrApp(
    state: ControllerState,
    selectedSummary: DriveLogSummary?,
    selectedLog: DriveLog?,
    offsetMillis: Long,
    actions: GrrActions,
) {
    GrrTheme {
        if (selectedSummary != null) {
            SessionDetailScreen(
                summary = selectedSummary,
                log = selectedLog,
                offsetMillis = offsetMillis,
                actions = actions,
            )
        } else {
            HomeScreen(state = state, offsetMillis = offsetMillis, actions = actions)
        }
    }
}

@Composable
private fun HomeScreen(state: ControllerState, offsetMillis: Long, actions: GrrActions) {
    val colors = DesignSystemTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        colors.backgroundElevatedNormal,
                        colors.backgroundNormalNormal,
                        colors.backgroundNormalAlternative,
                    ),
                ),
            )
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Header(carLink = state.carLink.status, deviceName = state.carLink.deviceName)
        Spacer(Modifier.height(20.dp))
        RecordingCard(state = state, offsetMillis = offsetMillis)
        Spacer(Modifier.height(16.dp))
        PrimaryButton(isRecording = state.recorder.isRecording, onStart = actions.onStart, onStop = actions.onStop)
        state.message?.let { message ->
            Spacer(Modifier.height(10.dp))
            MessageBar(message = message, onDismiss = actions.onDismissMessage)
        }
        Spacer(Modifier.height(18.dp))
        SettingsCard(state = state, actions = actions)
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GrrText("최근 주행", style = grrType().sectionTitle, color = colors.labelNormal)
            Spacer(Modifier.weight(1f))
            WantedTextButton(
                text = "새로고침",
                size = ButtonSize.SMALL,
                // montage-kmp 0.0.12 lays its text button out at the largest size it is offered, so a
                // row that places one beside text has to pin both of its sides.
                modifier = Modifier.size(width = 88.dp, height = 32.dp),
                onClick = actions.onRefresh,
            )
        }
        Spacer(Modifier.height(4.dp))
        if (state.sessions.isEmpty()) {
            EmptySessions()
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.sessions, key = { it.id }) { session ->
                    SessionRow(
                        summary = session,
                        offsetMillis = offsetMillis,
                        onClick = { actions.onOpenSession(session.id) },
                    )
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun Header(carLink: CarLinkStatus, deviceName: String?) {
    val colors = DesignSystemTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column {
            GrrText(
                "GRR",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                color = colors.primaryNormal,
            )
            GrrText(
                "DRIVE LOG",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 3.sp,
                color = colors.labelAlternative,
            )
        }
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier
                .background(colors.backgroundNormalAlternative, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (label, color) = when (carLink) {
                CarLinkStatus.CONNECTED -> (deviceName ?: "차량 연결됨") to colors.statusPositive
                CarLinkStatus.DISCONNECTED -> "차량 연결 없음" to colors.labelAlternative
                CarLinkStatus.UNKNOWN -> "연결 확인 중" to colors.labelAlternative
            }
            Box(Modifier.size(7.dp).background(color, CircleShape))
            Spacer(Modifier.width(7.dp))
            GrrText(label, fontSize = 11.sp, color = colors.labelAlternative, maxLines = 1)
        }
    }
}

@Composable
private fun RecordingCard(state: ControllerState, offsetMillis: Long) {
    val colors = DesignSystemTheme.colors
    val session = state.recorder.session
    val recording = session != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundNormalAlternative, RoundedCornerShape(24.dp))
            .then(
                if (recording) {
                    Modifier.background(colors.primaryNormal.copy(alpha = 0.20f), RoundedCornerShape(24.dp))
                } else {
                    Modifier
                },
            )
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (recording) {
                PulsingDot()
                Spacer(Modifier.width(8.dp))
                GrrText(
                    "RECORDING",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    letterSpacing = 2.sp,
                    color = colors.primaryNormal,
                )
            } else {
                GrrText(
                    "STANDBY",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    letterSpacing = 2.sp,
                    color = colors.labelAlternative,
                )
            }
            Spacer(Modifier.weight(1f))
            GpsBadge(state.recorder.gpsState)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            GrrText(
                formatSpeedReadout(session?.speedKph),
                style = grrType().speedReadout,
                color = if (recording) colors.labelNormal else colors.labelDisable,
            )
            Spacer(Modifier.width(8.dp))
            GrrText(
                "km/h",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = colors.labelAlternative,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row {
            Metric("시간", formatDuration(session?.durationMillis ?: 0L))
            Spacer(Modifier.width(26.dp))
            Metric("거리", formatDistance(session?.distanceMeters ?: 0.0))
            Spacer(Modifier.width(26.dp))
            Metric("지점", "${session?.sampleCount ?: 0}")
        }
        if (state.pendingStopAtMillis != null) {
            Spacer(Modifier.height(10.dp))
            GrrText(
                "차량 연결이 끊겨 잠시 후 자동 종료합니다",
                fontSize = 12.sp,
                color = colors.primaryNormal,
            )
        }
        state.recorder.gpsMessage?.takeIf { state.recorder.gpsState != GpsState.LIVE }?.let { message ->
            Spacer(Modifier.height(10.dp))
            GrrText(message, fontSize = 11.sp, color = colors.labelAlternative)
        }
        state.recorder.lastDiscardReason?.let { reason ->
            Spacer(Modifier.height(10.dp))
            GrrText(
                when (reason) {
                    com.easternkite.grrdrivelog.recording.DiscardReason.TOO_SHORT -> "짧은 세션은 저장하지 않았습니다"
                    com.easternkite.grrdrivelog.recording.DiscardReason.TOO_LITTLE_MOVEMENT -> "이동이 없어 저장하지 않았습니다"
                },
                fontSize = 11.sp,
                color = colors.labelAlternative,
            )
        }
    }
}

@Composable
private fun PulsingDot() {
    val colors = DesignSystemTheme.colors
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
    )
    Box(Modifier.size(8.dp).background(colors.statusNegative.copy(alpha = alpha), CircleShape))
}

@Composable
private fun GpsBadge(state: GpsState) {
    val colors = DesignSystemTheme.colors
    val (label, color) = when (state) {
        GpsState.LIVE -> "GPS 수신" to colors.statusPositive
        GpsState.WAITING_FOR_FIX -> "GPS 대기" to colors.primaryNormal
        GpsState.IDLE -> "GPS 대기" to colors.labelAlternative
        GpsState.PERMISSION_REQUIRED -> "위치 권한 필요" to colors.statusNegative
        GpsState.UNAVAILABLE -> "위치 사용 불가" to colors.statusNegative
        GpsState.ERROR -> "GPS 오류" to colors.statusNegative
    }
    GrrText(label, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = color)
}

@Composable
private fun Metric(label: String, value: String) {
    val colors = DesignSystemTheme.colors
    Column {
        GrrText(label, fontSize = 10.sp, color = colors.labelAlternative)
        Spacer(Modifier.height(2.dp))
        GrrText(
            value,
            fontFamily = FontFamily.Monospace,
            fontSize = 17.sp,
            color = colors.labelNormal,
        )
    }
}

@Composable
private fun PrimaryButton(isRecording: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    val colors = DesignSystemTheme.colors
    val label = if (isRecording) "기록 정지" else "주행 기록 시작"
    val type = if (isRecording) ButtonType.ASSISTIVE else ButtonType.PRIMARY
    WantedSolidButton(
        text = label,
        modifier = Modifier.fillMaxWidth(),
        type = type,
        size = ButtonSize.LARGE,
        onClick = { if (isRecording) onStop() else onStart() },
        buttonDefault = WantedButtonDefaults.getDefault(
            variant = ButtonVariant.SOLID,
            type = type,
            size = ButtonSize.LARGE,
        ).copy(
            backgroundColor = if (isRecording) colors.fillStrong else colors.primaryNormal,
            contentColor = colors.labelNormal,
            borderShape = RoundedCornerShape(18.dp),
        ),
    )
}

@Composable
private fun MessageBar(message: String, onDismiss: () -> Unit) {
    val colors = DesignSystemTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.fillStrong, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GrrText(message, fontSize = 12.sp, color = colors.labelAlternative, modifier = Modifier.weight(1f))
        WantedTextButton(
            text = "확인",
            size = ButtonSize.SMALL,
            modifier = Modifier.size(width = 56.dp, height = 32.dp),
            onClick = onDismiss,
        )
    }
}

@Composable
private fun SettingsCard(state: ControllerState, actions: GrrActions) {
    val colors = DesignSystemTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        CarBluetoothSection(state = state, actions = actions)
        GrrDivider()
        ToggleRow(
            title = "차량 블루투스 연결 시 자동 기록",
            subtitle = "선택한 차량 블루투스가 연결되면 바로 시작합니다",
            checked = state.settings.autoStartOnCarBluetooth,
            onCheckedChange = actions.onToggleAutoStart,
        )
        GrrDivider()
        ToggleRow(
            title = "연결이 끊기면 자동 종료",
            subtitle = "45초 안에 다시 연결되면 기록을 이어갑니다",
            checked = state.settings.autoStopOnCarDisconnect,
            onCheckedChange = actions.onToggleAutoStop,
        )
    }
}

@Composable
private fun CarBluetoothSection(
    state: ControllerState,
    actions: GrrActions,
    initiallyExpanded: Boolean = false,
) {
    val colors = DesignSystemTheme.colors
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    LaunchedEffect(expanded) {
        if (expanded) actions.onRefreshCarBluetooth()
    }

    val selectedAddress = state.settings.selectedCarBluetoothAddress
    val selectedName = state.settings.selectedCarBluetoothName
    val hasSelection = !selectedAddress.isNullOrBlank() || !selectedName.isNullOrBlank()
    val selectionLabel = selectedName?.takeIf { it.isNotBlank() }
        ?: selectedAddress?.takeIf { it.isNotBlank() }
        ?: "선택 안 함"

    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GrrText(
                "차량 블루투스 기기",
                modifier = Modifier.weight(1f),
                fontSize = 14.sp,
                color = colors.labelNormal,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            GrrText(
                selectionLabel,
                fontSize = 11.sp,
                color = colors.labelAlternative,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GrrText(
                if (hasSelection) {
                    "이 기기가 연결될 때만 자동 기록합니다"
                } else {
                    "기기를 선택해야 자동 기록이 시작됩니다"
                },
                modifier = Modifier.weight(1f),
                fontSize = 11.sp,
                color = colors.labelAlternative,
            )
            Spacer(Modifier.width(8.dp))
            WantedTextButton(
                text = if (expanded) "닫기" else "기기 선택",
                size = ButtonSize.SMALL,
                modifier = Modifier.size(width = 88.dp, height = 32.dp),
                onClick = { expanded = !expanded },
            )
        }

        if (expanded) {
            Spacer(Modifier.height(8.dp))
            if (!state.carBluetoothPermissionGranted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GrrText(
                        "블루투스 권한을 허용하면 페어링된 기기를 불러옵니다",
                        modifier = Modifier.weight(1f),
                        fontSize = 11.sp,
                        color = colors.labelAlternative,
                    )
                    Spacer(Modifier.width(8.dp))
                    WantedTextButton(
                        text = "권한 허용",
                        size = ButtonSize.SMALL,
                        modifier = Modifier.size(width = 84.dp, height = 32.dp),
                        onClick = actions.onRequestBluetoothPermission,
                    )
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    CarBluetoothDeviceRow(
                        device = null,
                        selected = !hasSelection,
                        onClick = {
                            actions.onSelectCarBluetooth(null)
                            expanded = false
                        },
                    )
                    if (state.carBluetoothDevices.isEmpty()) {
                        GrrText(
                            "페어링된 기기가 없습니다. 폰 설정에서 차량 블루투스를 먼저 연결하세요.",
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            fontSize = 11.sp,
                            color = colors.labelAlternative,
                        )
                    } else {
                        state.carBluetoothDevices.forEach { device ->
                            CarBluetoothDeviceRow(
                                device = device,
                                selected = if (!selectedAddress.isNullOrBlank()) {
                                    selectedAddress.equals(device.address, ignoreCase = true)
                                } else {
                                    selectedName?.equals(device.name, ignoreCase = true) == true
                                },
                                onClick = {
                                    actions.onSelectCarBluetooth(device)
                                    expanded = false
                                },
                            )
                        }
                    }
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
    val colors = DesignSystemTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            GrrText(
                device?.name?.takeIf { it.isNotBlank() } ?: device?.address ?: "선택 안 함",
                fontSize = 12.sp,
                color = colors.labelNormal,
                maxLines = 1,
            )
            device?.let {
                Spacer(Modifier.height(2.dp))
                GrrText(
                    it.address,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    color = colors.labelAlternative,
                    maxLines = 1,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            GrrText("선택됨", fontSize = 10.sp, color = colors.primaryNormal, maxLines = 1)
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = DesignSystemTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            GrrText(title, fontSize = 14.sp, color = colors.labelNormal)
            Spacer(Modifier.height(2.dp))
            GrrText(subtitle, fontSize = 11.sp, color = colors.labelAlternative)
        }
        GrrSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun EmptySessions() {
    val colors = DesignSystemTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GrrText("아직 기록이 없습니다", fontSize = 14.sp, color = colors.labelNormal)
        Spacer(Modifier.height(4.dp))
        GrrText(
            "시동을 걸고 블루투스가 연결되면 자동으로 시작합니다",
            fontSize = 11.sp,
            color = colors.labelAlternative,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SessionRow(summary: DriveLogSummary, offsetMillis: Long, onClick: () -> Unit) {
    val colors = DesignSystemTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundNormalAlternative, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GrrText(
                    formatSessionDate(summary.startedAtMillis, offsetMillis),
                    fontSize = 14.sp,
                    color = colors.labelNormal,
                )
                Spacer(Modifier.width(8.dp))
                TriggerBadge(summary.trigger)
            }
            Spacer(Modifier.height(6.dp))
            GrrText(
                "${formatLocalStamp(summary.startedAtMillis, offsetMillis)} · ${formatDuration(summary.stats.durationMillis)} · ${formatDistance(summary.stats.distanceMeters)}",
                fontSize = 11.sp,
                color = colors.labelAlternative,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            GrrText(
                formatSpeed(summary.stats.maxSpeedKph),
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                color = colors.labelNormal,
            )
            GrrText("최고 km/h", fontSize = 9.sp, color = colors.labelAlternative)
        }
    }
}

@Composable
private fun TriggerBadge(trigger: TriggerKind) {
    val colors = DesignSystemTheme.colors
    val (label, color) = when (trigger) {
        TriggerKind.CAR_BLUETOOTH -> "자동" to colors.statusPositive
        TriggerKind.MANUAL -> "수동" to colors.labelAlternative
    }
    GrrText(
        label,
        fontSize = 9.sp,
        color = color,
        modifier = Modifier
            .background(colors.fillStrong, RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun SessionDetailScreen(
    summary: DriveLogSummary,
    log: DriveLog?,
    offsetMillis: Long,
    actions: GrrActions,
) {
    val colors = DesignSystemTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.backgroundNormalNormal)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WantedTextButton(
                text = "← 목록",
                size = ButtonSize.SMALL,
                color = ButtonType.ASSISTIVE,
                modifier = Modifier.size(width = 76.dp, height = 32.dp),
                onClick = actions.onCloseSession,
            )
            Spacer(Modifier.weight(1f))
            TriggerBadge(summary.trigger)
        }
        Spacer(Modifier.height(8.dp))
        GrrText(
            formatSessionDate(summary.startedAtMillis, offsetMillis),
            style = grrType().screenTitle,
            color = colors.labelNormal,
        )
        GrrText(
            "${formatLocalStamp(summary.startedAtMillis, offsetMillis)} 시작 · ${summary.vehicleName}",
            fontSize = 12.sp,
            color = colors.labelAlternative,
        )
        Spacer(Modifier.height(18.dp))
        RouteCanvas(
            samples = log?.samples.orEmpty(),
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp)),
        )
        Spacer(Modifier.height(16.dp))
        StatsGrid(log = log, summary = summary)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WantedSolidButton(
                text = "JSON 내보내기",
                modifier = Modifier.weight(1f),
                type = ButtonType.PRIMARY,
                size = ButtonSize.MEDIUM,
                onClick = { actions.onShareSession(summary.id) },
                buttonDefault = WantedButtonDefaults.getDefault(
                    variant = ButtonVariant.SOLID,
                    type = ButtonType.PRIMARY,
                    size = ButtonSize.MEDIUM,
                ).copy(
                    backgroundColor = colors.primaryNormal,
                    contentColor = colors.labelNormal,
                    borderShape = RoundedCornerShape(16.dp),
                ),
            )
            WantedOutlinedButton(
                text = "삭제",
                modifier = Modifier.width(110.dp),
                type = ButtonType.ASSISTIVE,
                size = ButtonSize.MEDIUM,
                onClick = { actions.onDeleteSession(summary.id) },
                buttonDefault = WantedButtonDefaults.getDefault(
                    variant = ButtonVariant.OUTLINED,
                    type = ButtonType.ASSISTIVE,
                    size = ButtonSize.MEDIUM,
                ).copy(
                    contentColor = colors.statusNegative,
                    borderColor = colors.lineNormalNormal,
                    borderShape = RoundedCornerShape(16.dp),
                ),
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StatsGrid(log: DriveLog?, summary: DriveLogSummary) {
    val stats = log?.stats() ?: summary.stats
    Column {
        Row {
            StatCell("주행 시간", formatDuration(stats.durationMillis), Modifier.weight(1f))
            StatCell("이동 거리", formatDistance(stats.distanceMeters), Modifier.weight(1f))
            StatCell("최고 속도", "${formatSpeed(stats.maxSpeedKph)} km/h", Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        Row {
            StatCell("평균 속도", "${formatSpeed(stats.averageSpeedKph)} km/h", Modifier.weight(1f))
            StatCell("기록 지점", "${stats.sampleCount}", Modifier.weight(1f))
            StatCell("주행 시간(이동)", formatDuration(stats.movingDurationMillis), Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier) {
    val colors = DesignSystemTheme.colors
    Column(modifier) {
        GrrText(label, fontSize = 10.sp, color = colors.labelAlternative)
        Spacer(Modifier.height(3.dp))
        GrrText(value, fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = colors.labelNormal)
    }
}

/** North-up route preview: the whole track fitted to the canvas, start and end marked. */
@Composable
public fun RouteCanvas(samples: List<DriveSample>, modifier: Modifier = Modifier) {
    val colors = DesignSystemTheme.colors
    val points = remember(samples) { samples.map { it.lat to it.lon } }
    Canvas(modifier = modifier.padding(18.dp)) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        // Subtle grid so an empty canvas still reads as a map surface.
        val gridColor = colors.lineSolidAlternative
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
        drawPath(path, colors.primaryNormal.copy(alpha = 0.18f), style = Stroke(width = 10f, cap = StrokeCap.Round))
        drawPath(path, colors.primaryNormal, style = Stroke(width = 3f, cap = StrokeCap.Round))

        val start = project(points.first())
        val end = project(points.last())
        drawCircle(colors.statusPositive, radius = 5f, center = start)
        drawCircle(colors.backgroundNormalNormal, radius = 2f, center = start)
        drawCircle(colors.statusNegative, radius = 6f, center = end)
        drawCircle(colors.backgroundNormalNormal, radius = 2.5f, center = end)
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

private val previewVehicle: VehicleProfile = VehicleProfile(name = PREVIEW_CAR_NAME)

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

@Preview(name = "GrrApp · 기록 중", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun GrrAppRecordingPreview() {
    GrrApp(
        state = previewControllerState(
            recorder = previewRecording(),
            message = "차량 블루투스 연결로 기록을 시작했습니다",
        ),
        selectedSummary = null,
        selectedLog = null,
        offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
        actions = previewActions,
    )
}

@Preview(name = "HomeScreen · 대기 (연결됨)", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun HomeScreenStandbyPreview() {
    GrrTheme {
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
    GrrTheme {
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
    GrrTheme {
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
    GrrTheme {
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
    GrrTheme {
        SessionDetailScreen(
            summary = previewSessions().first(),
            log = null,
            offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            actions = previewActions,
        )
    }
}

@Preview(name = "Header · 연결됨", showBackground = true, widthDp = 372)
@Composable
private fun HeaderPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Header(carLink = CarLinkStatus.CONNECTED, deviceName = PREVIEW_CAR_NAME)
        }
    }
}

@Preview(name = "RecordingCard · 기록 중", showBackground = true, widthDp = 372)
@Composable
private fun RecordingCardPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            RecordingCard(
                state = previewControllerState(
                    recorder = previewRecording(),
                    pendingStopAtMillis = PREVIEW_MORNING_START + 1_122_000L + 45_000L,
                ),
                offsetMillis = PREVIEW_UTC_OFFSET_MILLIS,
            )
        }
    }
}

@Preview(name = "PulsingDot · 기록 표시", showBackground = true, widthDp = 372)
@Composable
private fun PulsingDotPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot()
                Spacer(Modifier.width(8.dp))
                GrrText("RECORDING", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.primaryNormal)
            }
        }
    }
}

@Preview(name = "GpsBadge · 상태별", showBackground = true, widthDp = 372)
@Composable
private fun GpsBadgePreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            GpsState.entries.forEach { state ->
                GpsBadge(state)
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Preview(name = "Metric · 주행 지표", showBackground = true, widthDp = 372)
@Composable
private fun MetricPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Row {
                Metric("시간", "18:42")
                Spacer(Modifier.width(26.dp))
                Metric("거리", "9.8 km")
                Spacer(Modifier.width(26.dp))
                Metric("지점", "1,120")
            }
        }
    }
}

@Preview(name = "PrimaryButton · 시작/정지", showBackground = true, widthDp = 372)
@Composable
private fun PrimaryButtonPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            PrimaryButton(isRecording = false, onStart = {}, onStop = {})
            Spacer(Modifier.height(12.dp))
            PrimaryButton(isRecording = true, onStart = {}, onStop = {})
        }
    }
}

@Preview(name = "MessageBar · 안내", showBackground = true, widthDp = 372)
@Composable
private fun MessageBarPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            MessageBar(message = "주행 로그를 저장했습니다 · 112개 지점", onDismiss = {})
        }
    }
}

@Preview(name = "SettingsCard · 자동 기록 설정", showBackground = true, widthDp = 372)
@Composable
private fun SettingsCardPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            SettingsCard(state = previewControllerState(), actions = previewActions)
        }
    }
}

@Preview(name = "차량 블루투스 기기 · 선택됨/목록 펼침", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothSectionSelectedPreview() {
    val car = previewBondedBluetoothDevices().first()
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                CarBluetoothSection(
                    state = previewControllerState(
                        settings = RecorderSettings(
                            selectedCarBluetoothAddress = car.address,
                            selectedCarBluetoothName = car.name,
                        ),
                    ),
                    actions = previewActions,
                    initiallyExpanded = true,
                )
            }
        }
    }
}

@Preview(name = "차량 블루투스 기기 · 권한 필요", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothSectionPermissionPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                CarBluetoothSection(
                    state = previewControllerState(carBluetoothPermissionGranted = false),
                    actions = previewActions,
                    initiallyExpanded = true,
                )
            }
        }
    }
}

@Preview(name = "차량 블루투스 기기 · 페어링 기기 없음", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothSectionEmptyPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                CarBluetoothSection(
                    state = previewControllerState(carBluetoothDevices = emptyList()),
                    actions = previewActions,
                    initiallyExpanded = true,
                )
            }
        }
    }
}

@Preview(name = "페어링된 블루투스 기기 · 선택됨", showBackground = true, widthDp = 372)
@Composable
private fun CarBluetoothDeviceRowPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            CarBluetoothDeviceRow(
                device = previewBondedBluetoothDevices().first(),
                selected = true,
                onClick = {},
            )
        }
    }
}

@Preview(name = "ToggleRow · 켜짐/꺼짐", showBackground = true, widthDp = 372)
@Composable
private fun ToggleRowPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp))
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            ToggleRow(
                title = "차량 블루투스 연결 시 자동 기록",
                subtitle = "그랜저에 시동이 걸려 블루투스가 붙으면 바로 시작합니다",
                checked = true,
                onCheckedChange = {},
            )
            GrrDivider()
            ToggleRow(
                title = "연결이 끊기면 자동 종료",
                subtitle = "45초 안에 다시 연결되면 기록을 이어갑니다",
                checked = false,
                onCheckedChange = {},
            )
        }
    }
}

@Preview(name = "EmptySessions · 기록 없음", showBackground = true, widthDp = 372)
@Composable
private fun EmptySessionsPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            EmptySessions()
        }
    }
}

@Preview(name = "SessionRow · 최근 주행 목록", showBackground = true, widthDp = 372)
@Composable
private fun SessionRowPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            previewSessions().forEach { summary ->
                SessionRow(summary = summary, offsetMillis = PREVIEW_UTC_OFFSET_MILLIS, onClick = {})
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Preview(name = "TriggerBadge · 수동/자동", showBackground = true, widthDp = 372)
@Composable
private fun TriggerBadgePreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TriggerBadge(TriggerKind.CAR_BLUETOOTH)
                Spacer(Modifier.width(8.dp))
                TriggerBadge(TriggerKind.MANUAL)
            }
        }
    }
}

@Preview(name = "StatsGrid · 세션 통계", showBackground = true, widthDp = 372)
@Composable
private fun StatsGridPreview() {
    val log = previewRouteLog()
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            StatsGrid(log = log, summary = log.summary())
        }
    }
}

@Preview(name = "StatCell · 통계 한 칸", showBackground = true, widthDp = 372)
@Composable
private fun StatCellPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            Row {
                StatCell("주행 시간", "18:42", Modifier.weight(1f))
                StatCell("이동 거리", "9.8 km", Modifier.weight(1f))
                StatCell("최고 속도", "92 km/h", Modifier.weight(1f))
            }
        }
    }
}

@Preview(name = "RouteCanvas · 판교 루프", showBackground = true, widthDp = 372, heightDp = 300)
@Composable
private fun RouteCanvasPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            RouteCanvas(
                samples = previewRouteLog().samples,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(colors.backgroundNormalAlternative, RoundedCornerShape(20.dp)),
            )
        }
    }
}
