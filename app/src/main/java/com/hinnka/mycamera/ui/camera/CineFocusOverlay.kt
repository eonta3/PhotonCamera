package com.hinnka.mycamera.ui.camera

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CineAction
import com.hinnka.mycamera.camera.CineMode
import com.hinnka.mycamera.camera.CineProblem
import com.hinnka.mycamera.camera.CineUi
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.CineFocusOverlay(
    ui: CineUi, nativePosition: Float, eye: Pair<Float, Float>?, top: Dp,
    onAction: (CineAction) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var rackTab by remember { mutableStateOf(ui.pointA != null || ui.mode == CineMode.HOLD) }
    val continuous = ui.mode == CineMode.CONTINUOUS
    BackHandler(enabled = expanded) { expanded = false }
    if (continuous) {
        val point = ui.manualTarget ?: eye
        val ring = AccentColor
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset((point?.first ?: 0.5f) * size.width, (point?.second ?: 0.5f) * size.height)
            drawCircle(Color.Black.copy(alpha = 0.5f), 19.dp.toPx(), center, style = Stroke(3.dp.toPx()))
            drawCircle(ring, 19.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
        }
    }
    val title = when {
        ui.problem != null -> stringResource(R.string.cine_warning)
        ui.mode == CineMode.POSITIONING -> stringResource(R.string.cine_positioning)
        ui.mode == CineMode.PULL -> stringResource(R.string.cine_progress, (ui.progress * 100).roundToInt())
        ui.mode == CineMode.SETTLING -> stringResource(R.string.cine_settling)
        ui.mode == CineMode.HOLD -> stringResource(R.string.cine_hold)
        continuous -> stringResource(R.string.cine_af)
        else -> stringResource(R.string.cine_title)
    }
    fun play(forward: Boolean) {
        expanded = false
        onAction(CineAction.Play(forward))
    }
    Column(
        Modifier.align(Alignment.TopStart).padding(start = 10.dp, end = 10.dp, top = top + 8.dp)
            .widthIn(max = 348.dp).clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = if (expanded) 0.88f else 0.64f))
            .padding(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CineButton(title, selected = ui.active || expanded) { expanded = !expanded }
            if (ui.pulling || continuous) {
                CineButton(stringResource(R.string.cine_stop)) { onAction(CineAction.Stop) }
            } else if (!expanded && ui.ready) {
                CineButton(stringResource(R.string.cine_ab)) { play(true) }
                CineButton(stringResource(R.string.cine_ba)) { play(false) }
            }
            if (ui.active || ui.problem != null) {
                CineButton(stringResource(R.string.cine_back)) { onAction(CineAction.Restore) }
            }
        }
        if (!expanded || ui.pulling) return@Column
        Column(
            Modifier.fillMaxWidth().heightIn(max = 266.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (ui.problem) {
                CineProblem.LENS -> CineHint(R.string.cine_error_lens)
                CineProblem.PREVIEW -> CineHint(R.string.cine_error_preview)
                null -> Unit
            }
            if (!ui.available) {
                CineHint(R.string.cine_unsupported)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CineButton(stringResource(R.string.cine_af), selected = !rackTab) { rackTab = false }
                    CineButton(stringResource(R.string.cine_rack), selected = rackTab) { rackTab = true }
                }
                if (rackTab) {
                    RackControls(ui, nativePosition, onAction, ::play)
                } else {
                    val options = ui.options
                    CineSlider(R.string.cine_speed, options.speed, 1..100) { value ->
                        onAction(CineAction.Configure { it.copy(speed = value) })
                    }
                    CineSlider(R.string.cine_sensitivity, options.sensitivity, 0..100) { value ->
                        onAction(CineAction.Configure { it.copy(sensitivity = value) })
                    }
                    CineSlider(R.string.cine_delay, options.delayMs, 0..2000, 50, R.string.cine_time) { value ->
                        onAction(CineAction.Configure { it.copy(delayMs = value) })
                    }
                    CineSlider(R.string.cine_smoothing, options.smoothing, 0..100) { value ->
                        onAction(CineAction.Configure { it.copy(smoothing = value) })
                    }
                    if (!continuous) {
                        CineButton(stringResource(R.string.cine_start), selected = true) {
                            onAction(CineAction.Continuous)
                            expanded = false
                        }
                    } else if (ui.manualTarget != null) {
                        CineButton(stringResource(R.string.cine_reset)) { onAction(CineAction.Target(null)) }
                    } else if (eye != null) {
                        CineHint(R.string.cine_tracking)
                    }
                    CineHint(R.string.cine_hint)
                }
            }
        }
    }
}

@Composable
private fun RackControls(
    ui: CineUi, nativePosition: Float, onAction: (CineAction) -> Unit, play: (Boolean) -> Unit,
) {
    val settings = ui.options
    val position = ui.position ?: nativePosition
    CineSlider(R.string.cine_focus, (position * 1000).roundToInt(), 0..1000) {
        onAction(CineAction.Seek(it / 1000f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        CineButton(stringResource(R.string.cine_set_a)) { onAction(CineAction.Mark(true)) }
        CineButton(stringResource(R.string.cine_set_b)) { onAction(CineAction.Mark(false)) }
        ui.pointA?.let { a ->
            CineButton(stringResource(R.string.cine_a, (a * 100).roundToInt())) { onAction(CineAction.Seek(a)) }
        }
        ui.pointB?.let { b ->
            CineButton(stringResource(R.string.cine_b, (b * 100).roundToInt())) { onAction(CineAction.Seek(b)) }
        }
    }
    CineSlider(R.string.cine_duration, settings.durationMs, 200..15000, 100, R.string.cine_seconds) { value ->
        onAction(CineAction.Configure { it.copy(durationMs = value) })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        CineButton(stringResource(if (settings.ease) R.string.cine_ease else R.string.cine_linear), selected = true) {
            onAction(CineAction.Configure { it.copy(ease = !it.ease) })
        }
        CineButton(stringResource(if (settings.holdEnd) R.string.cine_lock else R.string.cine_release),
            selected = settings.holdEnd) {
            onAction(CineAction.Configure { it.copy(holdEnd = !it.holdEnd) })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CineButton(stringResource(R.string.cine_ab), enabled = ui.ready, selected = ui.ready) { play(true) }
        CineButton(stringResource(R.string.cine_ba), enabled = ui.ready, selected = ui.ready) { play(false) }
    }
    CineHint(R.string.cine_rack_hint)
}

@Composable
private fun CineHint(resource: Int) {
    Text(stringResource(resource), color = Color.LightGray, fontSize = 12.sp, lineHeight = 15.sp)
}

@Composable
private fun CineButton(label: String, selected: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    Box(
        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) AccentColor else Color.White.copy(alpha = 0.12f))
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            color = if (!enabled) Color.Gray else if (selected) Color.Black else Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CineSlider(
    title: Int, value: Int, range: IntRange, step: Int = 1, format: Int = R.string.cine_pct,
    onValue: (Int) -> Unit,
) {
    val label = stringResource(title)
    var dragging by remember(title) { mutableStateOf<Int?>(null) }
    val current = (dragging ?: value).coerceIn(range)
    val detail = when {
        format == R.string.cine_seconds -> stringResource(format, current / 1000f)
        title == R.string.cine_focus -> stringResource(format, (current / 10f).roundToInt())
        else -> stringResource(format, current)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Color.White, fontSize = 12.sp)
        Slider(
            value = current.toFloat(),
            valueRange = range.first.toFloat()..range.last.toFloat(),
            onValueChange = {
                val next = ((it / step).roundToInt() * step).coerceIn(range)
                if (next != dragging) {
                    dragging = next
                    onValue(next)
                }
            },
            onValueChangeFinished = { dragging = null },
            modifier = Modifier.weight(1.65f).height(34.dp).semantics { contentDescription = label },
            colors = SliderDefaults.colors(thumbColor = AccentColor, activeTrackColor = AccentColor),
        )
        Text(detail, color = Color.White, fontSize = 12.sp, modifier = Modifier.widthIn(min = 54.dp))
    }
}
