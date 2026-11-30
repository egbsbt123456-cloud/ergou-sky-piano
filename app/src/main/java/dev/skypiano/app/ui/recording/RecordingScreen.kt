package dev.skypiano.app.ui.recording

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.lifecycle.ViewModel
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.music.midi.MidiPreviewPlayer
import dev.skypiano.app.music.recording.ScoreRecorder
import dev.skypiano.app.ui.practice.PracticeKeyAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class RecordingDraft : ViewModel() {
    var recorder by mutableStateOf<ScoreRecorder?>(null)
        private set
    var score by mutableStateOf<MusicScore?>(null)
        private set
    var title by mutableStateOf("")
    var finishedEmpty by mutableStateOf(false)
        private set

    fun start() {
        clear()
        recorder = ScoreRecorder()
    }

    fun stop() {
        val active = recorder ?: return
        recorder = null
        score = active.finish(SystemClock.uptimeMillis())
        title = score?.name.orEmpty()
        finishedEmpty = score == null
    }

    fun clear() {
        recorder = null
        score = null
        title = ""
        finishedEmpty = false
    }
}

@Composable
internal fun RecordingScreen(
    draft: RecordingDraft,
    lifecycle: Lifecycle,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onSave: (MusicScore) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audio = remember(context) { PracticeKeyAudio(context) }
    var preview by remember { mutableStateOf<Job?>(null) }
    val activePreview by rememberUpdatedState(preview)
    var audioError by remember { mutableStateOf<String?>(null) }
    var confirmExit by remember { mutableStateOf(false) }
    var confirmRerecord by remember { mutableStateOf(false) }

    DisposableEffect(lifecycle, audio) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                draft.stop()
                activePreview?.cancel()
                audio.stop()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            draft.stop()
            activePreview?.cancel()
            audio.release()
        }
    }

    fun close() {
        if (saving) return
        if (draft.recorder != null || draft.score != null) {
            confirmExit = true
        } else {
            onBack()
        }
    }

    BackHandler { close() }
    val recording = draft.recorder != null
    val score = draft.score
    val previewing = preview != null
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("弹奏录谱", style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = ::close, enabled = !saving) { Text("返回") }
        }
        Text(when {
            recording -> "录制中"
            score != null -> "${score.noteCount} 个音符 · 约 ${(score.durationMs + 999) / 1000} 秒"
            draft.finishedEmpty -> "这次还没录到音符，可以再试一次。"
            else -> "点「开始录制」，然后在下方琴键弹奏。"
        })
        for (row in 0..2) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (key in row * 5 until row * 5 + 5) {
                    RecordingKey(
                        key, draft.recorder, audio, enabled = !saving && !previewing,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !saving && !previewing,
                onClick = {
                    audioError = null
                    when {
                        recording -> draft.stop()
                        score != null -> confirmRerecord = true
                        else -> draft.start()
                    }
                }
            ) { Text(if (recording) "结束录制" else if (score != null) "重录" else "开始录制") }
            if (score != null) {
                OutlinedButton(
                    enabled = !saving,
                    onClick = {
                        val playing = preview
                        if (playing != null) {
                            playing.cancel()
                        } else {
                            audio.stop()
                            audioError = null
                            preview = scope.launch {
                                try {
                                    MidiPreviewPlayer.play(context, score)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    audioError = "试听失败：${error.message ?: "请重试"}"
                                } finally {
                                    preview = null
                                }
                            }
                        }
                    }
                ) { Text(if (previewing) "停止试听" else "试听") }
            }
        }
        if (score != null) {
            OutlinedTextField(
                value = draft.title,
                onValueChange = { if (it.length <= 120 && it.none(Char::isISOControl)) draft.title = it },
                label = { Text("曲名") },
                singleLine = true,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !saving && !previewing && draft.title.isNotBlank(),
                onClick = { onSave(score.copy(name = draft.title.trim())) }
            ) { Text(if (saving) "保存中…" else "保存到曲库") }
        }
        (audioError ?: saveError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (confirmExit || confirmRerecord) {
        AlertDialog(
            onDismissRequest = { confirmExit = false; confirmRerecord = false },
            title = { Text("放弃本次录制？") },
            text = { Text("这次弹奏还没保存到曲库。") },
            confirmButton = {
                TextButton(onClick = {
                    val exit = confirmExit
                    confirmExit = false
                    confirmRerecord = false
                    preview?.cancel()
                    audio.stop()
                    if (exit) { draft.clear(); onBack() } else draft.start()
                }) { Text(if (confirmExit) "放弃并返回" else "重新录制") }
            },
            dismissButton = {
                TextButton(onClick = { confirmExit = false; confirmRerecord = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun RecordingKey(
    key: Int,
    recorder: ScoreRecorder?,
    audio: PracticeKeyAudio,
    enabled: Boolean,
    modifier: Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val currentRecorder by rememberUpdatedState(recorder)
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.height(58.dp).background(
            if (pressed) colors.primary else colors.surfaceVariant,
            RoundedCornerShape(8.dp)
        ).semantics {
            role = Role.Button
            contentDescription = "琴键 $key"
            if (enabled) onClick {
                val time = SystemClock.uptimeMillis()
                currentRecorder?.press(key, time)
                currentRecorder?.release(key, time + 80)
                audio.play(key)
                true
            }
        }.pointerInput(key, audio, enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                val active = currentRecorder
                down.consume()
                pressed = true
                active?.press(key, down.uptimeMillis)
                audio.play(key)
                try {
                    val up = waitForUpOrCancellation()
                    up?.consume()
                    active?.release(key, up?.uptimeMillis ?: SystemClock.uptimeMillis())
                } finally {
                    active?.release(key, SystemClock.uptimeMillis())
                    pressed = false
                }
            }
        },
        contentAlignment = Alignment.Center
    ) { Text(key.toString(), color = if (pressed) colors.onPrimary else colors.onSurfaceVariant) }
}
