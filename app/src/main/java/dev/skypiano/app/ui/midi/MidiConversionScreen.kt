package dev.skypiano.app.ui.midi

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.music.midi.MidiConversion
import dev.skypiano.app.music.midi.MidiConversionOptions
import dev.skypiano.app.music.midi.MidiDocument
import dev.skypiano.app.music.midi.MidiPreviewPlayer
import dev.skypiano.app.music.midi.MidiToSkyConverter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun MidiConversionScreen(
    document: MidiDocument,
    lifecycle: Lifecycle,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onSave: (MusicScore) -> Unit,
    modifier: Modifier = Modifier,
    onExportMidi: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val melodic = remember(document) { document.sequence.tracks.filter { it.noteCount > 0 }.map { it.index }.toSet() }
    var selectedTracks by remember(document) { mutableStateOf(melodic) }
    var automatic by remember(document) { mutableStateOf(true) }
    var transpose by remember(document) { mutableIntStateOf(0) }
    var completed by remember(document) { mutableStateOf<Pair<MidiConversionOptions, Result<MidiConversion>>?>(null) }
    var preview by remember(document) { mutableStateOf<Job?>(null) }
    var audioError by remember(document) { mutableStateOf<String?>(null) }

    val options = MidiConversionOptions(selectedTracks, if (automatic) null else transpose)
    val current = completed?.takeIf { it.first == options }?.second
    val result = current?.getOrNull()
    val range = MidiConversionOptions.TRANSPOSE_RANGE

    LaunchedEffect(document, options) {
        if (selectedTracks.isEmpty()) return@LaunchedEffect
        delay(100)
        try {
            val converted = withContext(Dispatchers.Default) { MidiToSkyConverter.convert(document, options) }
            completed = options to Result.success(converted)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            completed = options to Result.failure(error)
        }
    }

    val activePreview by rememberUpdatedState(preview)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) activePreview?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            activePreview?.cancel()
        }
    }

    fun cancelPreview() {
        preview?.cancel()
        audioError = null
    }
    fun close() {
        if (!saving) {
            cancelPreview()
            onBack()
        }
    }
    fun setManual(value: Int) {
        if (value != transpose) {
            cancelPreview()
            transpose = value
        }
    }
    BackHandler { close() }

    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !saving, onClick = { close() }) { Text("返回") }
            Text("MIDI 转谱", style = MaterialTheme.typography.titleLarge)
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(document.fileName, style = MaterialTheme.typography.titleMedium)
                Text("移调", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = automatic, enabled = !saving, onClick = {
                        if (!automatic) {
                            cancelPreview()
                            automatic = true
                        }
                    }, label = { Text("自动") })
                    FilterChip(selected = !automatic, enabled = !saving, onClick = {
                        if (automatic) {
                            cancelPreview()
                            transpose = result?.transpose ?: 0
                            automatic = false
                        }
                    }, label = { Text("手动") })
                }
                if (!automatic) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !saving && transpose > range.first, onClick = {
                            setManual(transpose - 1)
                        }) { Text("降半音") }
                        Text("${signed(transpose)} 半音", modifier = Modifier.weight(1f))
                        TextButton(enabled = !saving && transpose < range.last, onClick = {
                            setManual(transpose + 1)
                        }) { Text("升半音") }
                    }
                    Slider(
                        value = transpose.toFloat(),
                        onValueChange = { setManual(it.roundToInt()) },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        steps = range.last - range.first - 1,
                        enabled = !saving
                    )
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("音轨 · 已选 ${selectedTracks.size}/${melodic.size}", modifier = Modifier.weight(1f))
                    TextButton(enabled = !saving && selectedTracks != melodic, onClick = {
                        cancelPreview()
                        selectedTracks = melodic
                    }) { Text("全选") }
                }
                HorizontalDivider(modifier = Modifier.padding(bottom = 4.dp))
            }
            items(document.sequence.tracks, key = { it.index }) { track ->
                val checked = track.index in selectedTracks
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = checked,
                        enabled = !saving && track.noteCount > 0,
                        role = Role.Checkbox,
                        onValueChange = {
                            cancelPreview()
                            selectedTracks = if (it) selectedTracks + track.index else selectedTracks - track.index
                        }
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = checked, onCheckedChange = null, enabled = !saving && track.noteCount > 0)
                    Column(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp)) {
                        Text("音轨 ${track.index + 1}" + (track.name?.let { " · $it" } ?: ""))
                        val detail = when {
                            track.noteCount == 0 && track.drumCount == 0 -> "无旋律音符"
                            track.drumCount == 0 -> "${track.noteCount} 个旋律音符"
                            track.noteCount == 0 -> "${track.drumCount} 个鼓组音符，已跳过"
                            else -> "${track.noteCount} 个旋律音符 · 跳过 ${track.drumCount} 个鼓组音符"
                        }
                        Text(detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Column(Modifier.padding(vertical = 8.dp)) {
            val status = when {
                selectedTracks.isEmpty() -> "请至少选择一条有旋律音符的音轨"
                current == null -> "正在转换…"
                result == null -> current.exceptionOrNull()?.message ?: "MIDI 转谱失败"
                else -> "${result.sourceNoteCount} → ${result.score.noteCount} 音符 · 约 ${(result.score.durationMs + 999) / 1000} 秒" +
                    if (automatic) " · 自动移调 ${signed(result.transpose)}" else ""
            }
            // 状态反馈改造(2026-11-29):区分"需要操作"(空选中)、"失败"、"进行中"、"成功"四种状态的颜色,
            // 不再统一用默认文字颜色呈现,让用户一眼看出当前是哪种情况。
            val statusColor = when {
                selectedTracks.isEmpty() -> MaterialTheme.colorScheme.error
                current == null -> MaterialTheme.colorScheme.onSurfaceVariant
                result == null -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            }
            Text(status, style = MaterialTheme.typography.bodyMedium, color = statusColor)
            if (result != null && result.remappedNotes + result.mergedNotes + result.chordNotesRemoved > 0) {
                val skipped = result.mergedNotes + result.chordNotesRemoved
                Text("调整音高 ${result.remappedNotes} 个 · 合并或简化 $skipped 个", style = MaterialTheme.typography.bodySmall)
            }
            (audioError ?: saveError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (onExportMidi != null) {
                TextButton(enabled = !saving, onClick = onExportMidi) { Text("导出识别 MIDI") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !saving && (result != null || preview != null), onClick = {
                    if (preview != null) {
                        cancelPreview()
                    } else if (result != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        audioError = null
                        preview = scope.launch {
                            try {
                                MidiPreviewPlayer.play(context, result.score)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                audioError = "试听失败：${error.message ?: "请重试"}"
                            } finally {
                                preview = null
                            }
                        }
                    }
                }) { Text(if (preview == null) "离线试听" else "停止试听") }
                Button(enabled = !saving && result != null, onClick = {
                    result?.let {
                        cancelPreview()
                        onSave(it.score)
                    }
                }) { Text(if (saving) "保存中…" else "加入曲库") }
            }
        }
    }
}

private fun signed(semitones: Int): String =
    if (semitones > 0) "+$semitones" else semitones.toString()
