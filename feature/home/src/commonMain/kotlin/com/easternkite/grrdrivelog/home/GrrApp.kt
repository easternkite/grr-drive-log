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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.stats
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.ControllerState
import com.easternkite.grrdrivelog.recording.GpsState
import com.wanted.android.wanted.design.actions.button.WantedOutlinedButton
import com.wanted.android.wanted.design.actions.button.WantedSolidButton
import com.wanted.android.wanted.design.actions.button.config.WantedButtonDefaults
import com.wanted.android.wanted.design.actions.button.textbutton.WantedTextButton
import com.wanted.android.wanted.design.util.ButtonSize
import com.wanted.android.wanted.design.util.ButtonType
import com.wanted.android.wanted.design.util.ButtonVariant

/** Callbacks the app shell provides to the shared UI. */
public data class GrrActions(
    public val onStart: () -> Unit = {},
    public val onStop: () -> Unit = {},
    public val onToggleAutoStart: (Boolean) -> Unit = {},
    public val onToggleAutoStop: (Boolean) -> Unit = {},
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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF12141A), GrrColors.Background, Color(0xFF08090B)),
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
            GrrText("최근 주행", style = grrType().sectionTitle, color = GrrColors.TextPrimary)
            Spacer(Modifier.weight(1f))
            WantedTextButton(
                text = "새로고침",
                size = ButtonSize.SMALL,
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column {
            GrrText(
                "GRR",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                color = GrrColors.Amber,
            )
            GrrText(
                "DRIVE LOG",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 3.sp,
                color = GrrColors.TextSecondary,
            )
        }
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier
                .background(GrrColors.Surface, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (label, color) = when (carLink) {
                CarLinkStatus.CONNECTED -> (deviceName ?: "차량 연결됨") to GrrColors.Green
                CarLinkStatus.DISCONNECTED -> "차량 연결 없음" to GrrColors.TextSecondary
                CarLinkStatus.UNKNOWN -> "연결 확인 중" to GrrColors.TextSecondary
            }
            Box(Modifier.size(7.dp).background(color, CircleShape))
            Spacer(Modifier.width(7.dp))
            GrrText(label, fontSize = 11.sp, color = GrrColors.TextSecondary, maxLines = 1)
        }
    }
}

@Composable
private fun RecordingCard(state: ControllerState, offsetMillis: Long) {
    val session = state.recorder.session
    val recording = session != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(GrrColors.Surface, RoundedCornerShape(24.dp))
            .then(
                if (recording) {
                    Modifier.background(GrrColors.AmberDim, RoundedCornerShape(24.dp))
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
                    color = GrrColors.Amber,
                )
            } else {
                GrrText(
                    "STANDBY",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    letterSpacing = 2.sp,
                    color = GrrColors.TextSecondary,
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
                color = if (recording) GrrColors.TextPrimary else GrrColors.Outline,
            )
            Spacer(Modifier.width(8.dp))
            GrrText(
                "km/h",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = GrrColors.TextSecondary,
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
                color = GrrColors.Amber,
            )
        }
        state.recorder.gpsMessage?.takeIf { state.recorder.gpsState != GpsState.LIVE }?.let { message ->
            Spacer(Modifier.height(10.dp))
            GrrText(message, fontSize = 11.sp, color = GrrColors.TextSecondary)
        }
        state.recorder.lastDiscardReason?.let { reason ->
            Spacer(Modifier.height(10.dp))
            GrrText(
                when (reason) {
                    com.easternkite.grrdrivelog.recording.DiscardReason.TOO_SHORT -> "짧은 세션은 저장하지 않았습니다"
                    com.easternkite.grrdrivelog.recording.DiscardReason.TOO_LITTLE_MOVEMENT -> "이동이 없어 저장하지 않았습니다"
                },
                fontSize = 11.sp,
                color = GrrColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun PulsingDot() {
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
    )
    Box(Modifier.size(8.dp).background(GrrColors.Red.copy(alpha = alpha), CircleShape))
}

@Composable
private fun GpsBadge(state: GpsState) {
    val (label, color) = when (state) {
        GpsState.LIVE -> "GPS 수신" to GrrColors.Green
        GpsState.WAITING_FOR_FIX -> "GPS 대기" to GrrColors.Amber
        GpsState.IDLE -> "GPS 대기" to GrrColors.TextSecondary
        GpsState.PERMISSION_REQUIRED -> "위치 권한 필요" to GrrColors.Red
        GpsState.UNAVAILABLE -> "위치 사용 불가" to GrrColors.Red
        GpsState.ERROR -> "GPS 오류" to GrrColors.Red
    }
    GrrText(label, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = color)
}

@Composable
private fun Metric(label: String, value: String) {
    Column {
        GrrText(label, fontSize = 10.sp, color = GrrColors.TextSecondary)
        Spacer(Modifier.height(2.dp))
        GrrText(
            value,
            fontFamily = FontFamily.Monospace,
            fontSize = 17.sp,
            color = GrrColors.TextPrimary,
        )
    }
}

@Composable
private fun PrimaryButton(isRecording: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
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
            backgroundColor = if (isRecording) GrrColors.SurfaceHigh else GrrColors.Amber,
            contentColor = if (isRecording) GrrColors.TextPrimary else GrrColors.AmberInk,
            borderShape = RoundedCornerShape(18.dp),
        ),
    )
}

@Composable
private fun MessageBar(message: String, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(GrrColors.SurfaceHigh, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GrrText(message, fontSize = 12.sp, color = GrrColors.TextSecondary, modifier = Modifier.weight(1f))
        WantedTextButton(
            text = "확인",
            size = ButtonSize.SMALL,
            onClick = onDismiss,
        )
    }
}

@Composable
private fun SettingsCard(state: ControllerState, actions: GrrActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(GrrColors.Surface, RoundedCornerShape(20.dp))
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        ToggleRow(
            title = "차량 블루투스 연결 시 자동 기록",
            subtitle = "그랜저에 시동이 걸려 블루투스가 붙으면 바로 시작합니다",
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
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            GrrText(title, fontSize = 14.sp, color = GrrColors.TextPrimary)
            Spacer(Modifier.height(2.dp))
            GrrText(subtitle, fontSize = 11.sp, color = GrrColors.TextSecondary)
        }
        GrrSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun EmptySessions() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(GrrColors.Surface, RoundedCornerShape(20.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GrrText("아직 기록이 없습니다", fontSize = 14.sp, color = GrrColors.TextPrimary)
        Spacer(Modifier.height(4.dp))
        GrrText(
            "시동을 걸고 블루투스가 연결되면 자동으로 시작합니다",
            fontSize = 11.sp,
            color = GrrColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SessionRow(summary: DriveLogSummary, offsetMillis: Long, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(GrrColors.Surface, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GrrText(
                    formatSessionDate(summary.startedAtMillis, offsetMillis),
                    fontSize = 14.sp,
                    color = GrrColors.TextPrimary,
                )
                Spacer(Modifier.width(8.dp))
                TriggerBadge(summary.trigger)
            }
            Spacer(Modifier.height(6.dp))
            GrrText(
                "${formatLocalStamp(summary.startedAtMillis, offsetMillis)} · ${formatDuration(summary.stats.durationMillis)} · ${formatDistance(summary.stats.distanceMeters)}",
                fontSize = 11.sp,
                color = GrrColors.TextSecondary,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            GrrText(
                formatSpeed(summary.stats.maxSpeedKph),
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                color = GrrColors.TextPrimary,
            )
            GrrText("최고 km/h", fontSize = 9.sp, color = GrrColors.TextSecondary)
        }
    }
}

@Composable
private fun TriggerBadge(trigger: TriggerKind) {
    val (label, color) = when (trigger) {
        TriggerKind.CAR_BLUETOOTH -> "자동" to GrrColors.Green
        TriggerKind.MANUAL -> "수동" to GrrColors.TextSecondary
    }
    GrrText(
        label,
        fontSize = 9.sp,
        color = color,
        modifier = Modifier
            .background(GrrColors.SurfaceHigh, RoundedCornerShape(50))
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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GrrColors.Background)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WantedTextButton(
                text = "← 목록",
                size = ButtonSize.SMALL,
                color = ButtonType.ASSISTIVE,
                onClick = actions.onCloseSession,
            )
            Spacer(Modifier.weight(1f))
            TriggerBadge(summary.trigger)
        }
        Spacer(Modifier.height(8.dp))
        GrrText(
            formatSessionDate(summary.startedAtMillis, offsetMillis),
            style = grrType().screenTitle,
            color = GrrColors.TextPrimary,
        )
        GrrText(
            "${formatLocalStamp(summary.startedAtMillis, offsetMillis)} 시작 · ${summary.vehicleName}",
            fontSize = 12.sp,
            color = GrrColors.TextSecondary,
        )
        Spacer(Modifier.height(18.dp))
        RouteCanvas(
            samples = log?.samples.orEmpty(),
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(GrrColors.Surface, RoundedCornerShape(20.dp)),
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
                    backgroundColor = GrrColors.Amber,
                    contentColor = GrrColors.AmberInk,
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
                    contentColor = GrrColors.Red,
                    borderColor = GrrColors.Outline,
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
    Column(modifier) {
        GrrText(label, fontSize = 10.sp, color = GrrColors.TextSecondary)
        Spacer(Modifier.height(3.dp))
        GrrText(value, fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = GrrColors.TextPrimary)
    }
}

/** North-up route preview: the whole track fitted to the canvas, start and end marked. */
@Composable
public fun RouteCanvas(samples: List<DriveSample>, modifier: Modifier = Modifier) {
    val points = remember(samples) { samples.map { it.lat to it.lon } }
    Canvas(modifier = modifier.padding(18.dp)) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        // Subtle grid so an empty canvas still reads as a map surface.
        val gridColor = GrrColors.Grid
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
        drawPath(path, GrrColors.Amber.copy(alpha = 0.18f), style = Stroke(width = 10f, cap = StrokeCap.Round))
        drawPath(path, GrrColors.Amber, style = Stroke(width = 3f, cap = StrokeCap.Round))

        val start = project(points.first())
        val end = project(points.last())
        drawCircle(GrrColors.Green, radius = 5f, center = start)
        drawCircle(GrrColors.Background, radius = 2f, center = start)
        drawCircle(GrrColors.Red, radius = 6f, center = end)
        drawCircle(GrrColors.Background, radius = 2.5f, center = end)
    }
}
