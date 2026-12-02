package dev.skypiano.app.ui.practice

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.skypiano.app.music.BuiltInScore
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.practice.PRACTICE_SPEEDS
import dev.skypiano.app.practice.PracticePhase
import dev.skypiano.app.practice.PracticeSession
import dev.skypiano.app.storage.ImportedScoreStore
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlin.math.roundToLong

@Composable
internal fun PracticeScreen(
    lifecycle: Lifecycle,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    sheetScore: MusicScore? = null,
    startAtMs: Long? = null
) {
    val context = LocalContext.current
    var score by remember(sheetScore) { mutableStateOf(sheetScore) }
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)
    LaunchedEffect(context, sheetScore) {
        if (sheetScore != null) return@LaunchedEffect
        try {
            score = ImportedScoreStore.selected(context)?.score ?: BuiltInScore.load(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "无法读取当前琴谱"
        }
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回") }
            Text("应用内跟练", style = MaterialTheme.typography.titleLarge)
        }
        val loaded = score
        if (loaded != null) {
            PracticeContent(loaded, lifecycle, startAtMs)
        } else {
            Text(error ?: "正在读取当前琴谱…")
        }
    }
}

@Composable
private fun PracticeContent(score: MusicScore, lifecycle: Lifecycle, startAtMs: Long?) {
    val context = LocalContext.current
    val session = remember(score, startAtMs) {
        PracticeSession(score, SystemClock::elapsedRealtimeNanos).apply {
            if (startAtMs != null) start(startAtMs = startAtMs)
        }
    }
    val audio = remember(context) { PracticeKeyAudio(context) }
    var frame by remember(session) { mutableStateOf(session.frame()) }
    var loop by rememberSaveable(score.name, score.durationMs) { mutableStateOf(false) }
    var from by rememberSaveable(score.name, score.durationMs, startAtMs) { mutableFloatStateOf(startAtMs?.toFloat() ?: 0f) }
    var until by rememberSaveable(score.name, score.durationMs) { mutableFloatStateOf(session.durationMs.toFloat()) }
    var speed by rememberSaveable { mutableStateOf(1.0) }
    val running = frame.phase == PracticePhase.COUNTDOWN || frame.phase == PracticePhase.PLAYING
    val ongoing = running || frame.phase == PracticePhase.PAUSED
    val startMs = from.roundToLong()
    val endMs = until.roundToLong().coerceAtMost(session.durationMs)
    val validLoop = session.canLoop(startMs, endMs)

    DisposableEffect(lifecycle, session, audio) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                session.pause()
                frame = session.frame()
                audio.stop()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.stop()
            audio.release()
        }
    }
    LaunchedEffect(running, session) {
        if (running) {
            do {
                frame = withFrameNanos { session.frame() }
            } while (frame.phase == PracticePhase.PLAYING || frame.phase == PracticePhase.COUNTDOWN)
        }
    }

    Text(score.name, style = MaterialTheme.typography.titleMedium)
    Text("亮色是当前键，淡色是下一组。", style = MaterialTheme.typography.bodySmall)
    // 状态反馈改造(2026-11-29):跟练状态按阶段区分颜色——倒计时/进行中用强调色,已暂停用中性色,
    // 结束用次要文字色,不再统一用默认颜色呈现,方便一眼看出当前处于哪个阶段。
    val phaseColor = when (frame.phase) {
        PracticePhase.COUNTDOWN, PracticePhase.PLAYING -> MaterialTheme.colorScheme.primary
        PracticePhase.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
        PracticePhase.FINISHED -> MaterialTheme.colorScheme.onSurfaceVariant
        PracticePhase.READY -> MaterialTheme.colorScheme.onSurface
    }
    Text(
        when (frame.phase) {
            PracticePhase.READY -> "准备跟练"
            PracticePhase.COUNTDOWN -> "准备  ${frame.countdownSeconds}"
            PracticePhase.PLAYING -> "跟练中  ${formatTime(frame.positionMs)}"
            PracticePhase.PAUSED -> frame.countdownSeconds?.let { "已暂停 · 倒计时 $it" }
                ?: "已暂停  ${formatTime(frame.positionMs)}"
            PracticePhase.FINISHED -> "练习结束  ${formatTime(frame.positionMs)}"
        },
        style = MaterialTheme.typography.titleMedium,
        color = phaseColor
    )
    HorizontalDivider()

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(3) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(5) { column ->
                    val key = row * 5 + column
                    PracticeKey(
                        key = key,
                        current = key in frame.currentKeys,
                        next = key in frame.nextKeys,
                        audio = audio,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = ongoing || !loop || validLoop,
            onClick = {
                when (frame.phase) {
                    PracticePhase.COUNTDOWN, PracticePhase.PLAYING -> session.pause()
                    PracticePhase.PAUSED -> session.resume()
                    PracticePhase.READY, PracticePhase.FINISHED -> {
                        session.setSpeed(speed)
                        session.start(if (loop) startMs..endMs else null, startAtMs ?: 0)
                    }
                }
                frame = session.frame()
            }
        ) {
            Text(when (frame.phase) {
                PracticePhase.COUNTDOWN, PracticePhase.PLAYING -> "暂停"
                PracticePhase.PAUSED -> "继续"
                PracticePhase.FINISHED -> "再练一遍"
                PracticePhase.READY -> "开始跟练"
            })
        }
        OutlinedButton(enabled = frame.phase != PracticePhase.READY, onClick = {
            session.stop()
            frame = session.frame()
        }) { Text("停止") }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (rate in PRACTICE_SPEEDS.asReversed()) {
            FilterChip(selected = speed == rate, onClick = {
                speed = rate
                session.setSpeed(rate)
                frame = session.frame()
            }, label = { Text("${rate}×") })
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("选段循环", modifier = Modifier.weight(1f))
        Switch(checked = loop, enabled = !ongoing, onCheckedChange = { loop = it })
    }
    if (loop) {
        Text("${formatTime(startMs)} – ${formatTime(endMs)}")
        RangeSlider(
            value = from..until,
            valueRange = 0f..session.durationMs.toFloat(),
            onValueChange = { from = it.start; until = it.endInclusive },
            enabled = !ongoing
        )
        if (!validLoop) Text("请选一段包含音符的范围。", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PracticeKey(key: Int, current: Boolean, next: Boolean, audio: PracticeKeyAudio, modifier: Modifier) {
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val background = when {
        pressed -> colors.tertiary
        current -> colors.primary
        next -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    val foreground = when {
        pressed -> colors.onTertiary
        current -> colors.onPrimary
        next -> colors.onPrimaryContainer
        else -> colors.onSurfaceVariant
    }
    Box(
        modifier.height(58.dp).background(background, RoundedCornerShape(8.dp))
            .semantics {
                role = Role.Button
                contentDescription = when {
                    current -> "当前琴键 $key"
                    next -> "下一组琴键 $key"
                    else -> "琴键 $key"
                }
                onClick { audio.play(key); true }
            }.pointerInput(audio, key) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    pressed = true
                    audio.play(key)
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(key.toString(), color = foreground, style = MaterialTheme.typography.titleMedium)
    }
}

private fun formatTime(ms: Long): String =
    String.format(Locale.ROOT, "%d:%02d.%d", ms / 60_000, ms / 1000 % 60, ms / 100 % 10)
