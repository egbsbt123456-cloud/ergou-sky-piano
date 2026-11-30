package dev.skypiano.app

import android.content.Intent
import android.provider.Settings
import dev.skypiano.app.storage.OverlayDiagnostics
import dev.skypiano.app.player.PlaybackState
import dev.skypiano.app.touch.PianoAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import dev.skypiano.app.ui.calibration.CalibrationActivity
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.skypiano.app.music.BuiltInScore
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.music.audio.AudioMidiResult
import dev.skypiano.app.music.audio.AudioToMidiTranscriber
import dev.skypiano.app.music.midi.AppPlaybackPlayer
import dev.skypiano.app.music.midi.MidiDocument
import dev.skypiano.app.overlay.GamePlaybackControls
import dev.skypiano.app.ui.midi.MidiConversionScreen
import dev.skypiano.app.ui.practice.PracticeScreen
import dev.skypiano.app.ui.recording.RecordingDraft
import dev.skypiano.app.ui.recording.RecordingScreen
import dev.skypiano.app.ui.settings.AudioLicensesDialog
import dev.skypiano.app.storage.ImportedScoreStore
import dev.skypiano.app.storage.ScoreLibrarySnapshot
import dev.skypiano.app.ui.library.ScoreLibraryScreen
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import dev.skypiano.app.ui.theme.skyPianoLightColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val recordingDraft by viewModels<RecordingDraft>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(lifecycle, recordingDraft) }
        Log.i("SkyPiano", "ACTIVITY_CREATED version=${BuildConfig.VERSION_NAME}")
    }
}

/** CLAUDE_TASK_MAIN_NAV_AND_SEEK:四个底部页签,用极简文字符号代替图标库(项目未引入
 * material-icons-extended 依赖,避免为一个符号新增依赖),与页签文字一起显示。 */
private enum class MainTab(val label: String, val glyph: String) {
    LIBRARY("曲库", "\uD83C\uDFB5"),
    PLAY("弹琴", "\uD83C\uDFB9"),
    MIDI("MIDI转谱", "\uD83C\uDFBC"),
    SETTINGS("设置", "\u2699\uFE0F")
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
}

@Composable
private fun App(lifecycle: Lifecycle, recordingDraft: RecordingDraft) {
    val context = LocalContext.current
    MaterialTheme(colorScheme = skyPianoLightColors()) {
        val scope = rememberCoroutineScope()
        var builtInScore by remember { mutableStateOf<MusicScore?>(null) }
        var library by remember { mutableStateOf<ScoreLibrarySnapshot?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        val exportDiagnostics = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) {
                val serviceConnected = PianoAccessibilityService.active != null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { OverlayDiagnostics.export(context, uri, serviceConnected) }
                        message = "诊断日志已保存"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message = "诊断日志保存失败,请换个位置重试"
                    }
                }
            }
        }
        var midi by remember { mutableStateOf<MidiDocument?>(null) }
        var audioResult by remember { mutableStateOf<AudioMidiResult?>(null) }
        var audioJob by remember { mutableStateOf<Job?>(null) }
        val progressFlow = remember { MutableStateFlow(-1) }
        val audioProgress by progressFlow.collectAsState()
        var showAudioLicenses by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var initializing by remember { mutableStateOf(true) }
        val working = busy || initializing
        var showPractice by rememberSaveable { mutableStateOf(false) }
        var showRecording by rememberSaveable { mutableStateOf(false) }
        var currentTab by rememberSaveable { mutableStateOf(MainTab.LIBRARY) }

        suspend fun refreshLibrary() {
            library = ImportedScoreStore.snapshot(context)
        }

        LaunchedEffect(context) { builtInScore = BuiltInScore.load(context) }

        val libraryRevision by ImportedScoreStore.revision.collectAsState()
        LaunchedEffect(libraryRevision) {
            try {
                refreshLibrary()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = error.message ?: "无法读取曲库"
            } finally {
                initializing = false
            }
        }

        fun updateLibrary(failure: String, success: String? = null, action: suspend () -> Unit) {
            if (busy) return
            busy = true
            message = null
            scope.launch {
                try {
                    action()
                    library = null
                    refreshLibrary()
                    message = success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    message = "$failure:${error.message ?: "请重试"}"
                } finally {
                    busy = false
                }
            }
        }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                updateLibrary("导入失败", "琴谱已导入") { ImportedScoreStore.import(context, uri) }
            }
        }
        val midiPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && !busy) {
                busy = true
                message = null
                scope.launch {
                    try {
                        midi = ImportedScoreStore.openMidi(context, uri)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        message = "MIDI 转谱失败:${error.message ?: "请重试"}"
                    } finally {
                        busy = false
                    }
                }
            }
        }

        val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && !busy) {
                busy = true
                progressFlow.value = -1
                message = null
                audioJob = scope.launch {
                    try {
                        val result = AudioToMidiTranscriber.convert(context, uri) { progressFlow.value = it }
                        audioResult = result
                        midi = result.document
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: LinkageError) {
                        Log.w("SkyPiano", "Offline audio runtime unavailable", error)
                        message = "本机无法启动离线音频识别"
                    } catch (error: Exception) {
                        message = "音频转 MIDI 失败：" +
                            (if (error is dev.skypiano.app.music.midi.MidiConversionException) error.message
                            else "请试试本机的普通 WAV、MP3 或 M4A 文件")
                    } finally {
                        audioJob = null
                        busy = false
                    }
                }
            }
        }
        val exportMidi = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/midi")) { uri ->
            val bytes = audioResult?.midi
            if (uri != null && bytes != null && !busy) {
                busy = true
                message = null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val output = context.contentResolver.openOutputStream(uri)
                                ?: error("无法打开保存位置")
                            output.use { it.write(bytes) }
                        }
                        message = "识别出的 MIDI 已保存"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message = "MIDI 保存失败，请换个位置重试"
                    } finally {
                        busy = false
                    }
                }
            }
        }

        val overlaySnapshot by GamePlaybackControls.shared.collectAsState()
        val startPosition by GamePlaybackControls.startPosition.collectAsState()
        val selectedScore = library?.scores?.firstOrNull { it.id == library?.selectedId }
        val cardReady = library != null
        val cardTitle = when {
            working -> "正在读取琴谱…"
            !cardReady -> "曲库暂时无法读取"
            selectedScore != null -> selectedScore.title
            else -> "内置 · ${builtInScore?.name ?: "试奏曲"}"
        }
        val cardTotalMs = selectedScore?.durationMs ?: builtInScore?.durationMs ?: 0L
        val scoreId = library?.selectedId
        LaunchedEffect(cardReady, scoreId) {
            if (cardReady) GamePlaybackControls.discardStartPositionForOtherScore(scoreId)
        }

        // CLAUDE_TASK_LIBRARY_PLAYER_OVERLAY:App 内真实播放需要完整的 MusicScore(含音符
        // 事件),曲库列表只保存元数据,这里按当前选曲单独读一次完整解析结果。
        var playableScore by remember(scoreId) { mutableStateOf<MusicScore?>(null) }
        LaunchedEffect(scoreId, libraryRevision, builtInScore) {
            playableScore = try {
                if (scoreId == null) builtInScore
                else ImportedScoreStore.selectedWithId(context)?.takeIf { it.id == scoreId }?.parsed?.score
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        // 换曲时停止旧曲的 App 内播放声音,进度归零,交给用户重新点按开始。
        LaunchedEffect(scoreId) { AppPlaybackPlayer.stop() }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) AppPlaybackPlayer.pauseForBackground()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        val appPlayback by AppPlaybackPlayer.state.collectAsState()
        val appPlaybackIsCurrent = appPlayback.scoreId == scoreId
        val appPositionMs = if (appPlaybackIsCurrent) appPlayback.positionMs else 0L
        val appIsPlaying = appPlaybackIsCurrent && appPlayback.isPlaying
        LaunchedEffect(showPractice, showRecording, midi != null) {
            if (showPractice || showRecording || midi != null) AppPlaybackPlayer.stop()
        }
        var appSeekPreviewMs by remember(scoreId) { mutableStateOf<Float?>(null) }
        val canPlayInApp = cardReady && playableScore != null && cardTotalMs > 0

        val playback = overlaySnapshot?.takeIf { it.scoreReady && it.scoreId == scoreId }
        val liveGamePositionMs = startPosition?.takeIf { it.scoreId == scoreId }?.positionMs
            ?: playback?.positionMs ?: 0L
        var gameSeekPreviewMs by remember(scoreId) { mutableStateOf<Float?>(null) }
        val canSeekGameStart = cardReady && cardTotalMs > 0 && (playback?.canSeek ?: true)

        fun requestGameStartSeek(positionMs: Long) {
            if (!canSeekGameStart) return
            val target = positionMs.coerceIn(0, cardTotalMs)
            if (PianoAccessibilityService.active?.requestGameSeek(scoreId, target) == true) return
            if (playback?.hasPlaybackPosition == true &&
                playback.playbackState in setOf(PlaybackState.PLAYING, PlaybackState.PAUSING, PlaybackState.PAUSED)) {
                message = "请在光遇乐器界面调整演奏位置"
                return
            }
            GamePlaybackControls.setStartPosition(scoreId, target)
        }

        BackHandler(currentTab != MainTab.LIBRARY) {
            if (audioJob != null) audioJob?.cancel()
            else currentTab = MainTab.LIBRARY
        }
        if (showAudioLicenses) AudioLicensesDialog(onClose = { showAudioLicenses = false })
        Scaffold(
            bottomBar = {
                if (!showRecording && !showPractice && midi == null) {
                    NavigationBar {
                        MainTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentTab == tab,
                                enabled = audioJob == null || currentTab == tab,
                                onClick = { currentTab = tab },
                                icon = { Text(tab.glyph) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        ) { insets ->
            if (showRecording) {
                RecordingScreen(
                    draft = recordingDraft,
                    lifecycle = lifecycle,
                    saving = busy,
                    saveError = message,
                    onBack = { showRecording = false; message = null },
                    onSave = { score ->
                        updateLibrary("保存琴谱失败", "录谱已保存到曲库") {
                            ImportedScoreStore.saveScore(context, score)
                            recordingDraft.clear()
                            showRecording = false
                        }
                    },
                    modifier = Modifier.fillMaxSize().padding(insets).padding(16.dp)
                )
                return@Scaffold
            }
            if (showPractice) {
                PracticeScreen(
                    lifecycle = lifecycle,
                    onBack = { showPractice = false },
                    modifier = Modifier.fillMaxSize().padding(insets)
                )
                return@Scaffold
            }
            midi?.let { document ->
                MidiConversionScreen(
                    document = document,
                    lifecycle = lifecycle,
                    saving = busy,
                    saveError = message,
                    onBack = { midi = null; audioResult = null; message = null },
                    onExportMidi = audioResult?.let { result ->
                        { exportMidi.launch(result.document.fileName) }
                    },
                    onSave = { score ->
                        updateLibrary("保存琴谱失败", "MIDI 已转谱并加入曲库") {
                            ImportedScoreStore.saveScore(context, score)
                            midi = null
                            audioResult = null
                        }
                    },
                    modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp)
                )
                return@Scaffold
            }

            Column(modifier = Modifier.fillMaxSize().padding(insets)) {
                // CLAUDE_TASK_LIBRARY_PLAYER_OVERLAY:四个页面共用的顶部横向播放器——
                // 左圆形 Logo、中间曲名/时长与可拖动进度条、右侧播放/暂停图标。
                // 这里只播放 App 内的真实声音,不驱动光遇触控;与悬浮窗各自维护位置和状态。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_sky_piano_logo),
                        contentDescription = null,
                        modifier = Modifier.size(44.dp).clip(CircleShape)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (!cardReady) cardTitle
                            else "$cardTitle  ${formatDuration((appSeekPreviewMs?.toLong() ?: appPositionMs))} / ${formatDuration(cardTotalMs)}",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1
                        )
                        Slider(
                            value = (appSeekPreviewMs ?: appPositionMs.toFloat()).coerceIn(0f, cardTotalMs.toFloat().coerceAtLeast(1f)),
                            onValueChange = { appSeekPreviewMs = it },
                            onValueChangeFinished = {
                                val target = appSeekPreviewMs
                                appSeekPreviewMs = null
                                if (target != null) AppPlaybackPlayer.seek(scoreId, target.toLong(), cardTotalMs)
                            },
                            valueRange = 0f..cardTotalMs.toFloat().coerceAtLeast(1f),
                            enabled = canPlayInApp
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    IconButton(
                        enabled = canPlayInApp,
                        modifier = Modifier.semantics { contentDescription = if (appIsPlaying) "暂停" else "播放" },
                        onClick = {
                            playableScore?.let { AppPlaybackPlayer.togglePlayPause(context, it, scoreId) }
                        }
                    ) {
                        Text(if (appIsPlaying) "\u23F8" else "\u25B6", style = MaterialTheme.typography.headlineSmall)
                    }
                }
                HorizontalDivider()
                (message ?: appPlayback.error)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                when (currentTab) {
                    MainTab.LIBRARY -> ScoreLibraryScreen(
                        builtInTitle = builtInScore?.name ?: "内置试奏曲",
                        modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                    MainTab.PLAY -> Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("弹琴", style = MaterialTheme.typography.headlineSmall)
                        Button(
                            enabled = !working && library != null,
                            onClick = { GamePlaybackControls.open(context) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("打开光遇演奏悬浮窗") }
                        if (cardReady) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("开弹前预设光遇起点", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "当前位置 ${formatDuration((gameSeekPreviewMs?.toLong() ?: liveGamePositionMs))} / ${formatDuration(cardTotalMs)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Slider(
                                    value = (gameSeekPreviewMs ?: liveGamePositionMs.toFloat()).coerceIn(0f, cardTotalMs.toFloat().coerceAtLeast(1f)),
                                    onValueChange = { gameSeekPreviewMs = it },
                                    onValueChangeFinished = {
                                        val target = gameSeekPreviewMs
                                        gameSeekPreviewMs = null
                                        if (target != null) requestGameStartSeek(target.toLong())
                                    },
                                    valueRange = 0f..cardTotalMs.toFloat().coerceAtLeast(1f),
                                    enabled = canSeekGameStart
                                )
                            }
                        }
                        Button(
                            enabled = !working && library != null,
                            onClick = { showPractice = true },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("应用内跟练") }
                        Button(
                            enabled = !working,
                            onClick = { message = null; showRecording = true },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("弹奏录音") }
                    }
                    MainTab.MIDI -> Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("MIDI 转谱", style = MaterialTheme.typography.headlineSmall)
                        Text("选择一个 MIDI 文件,进入选轨、移调和试听流程。", style = MaterialTheme.typography.bodyMedium)
                        Button(enabled = !working, onClick = { midiPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Text("选择 MIDI 文件")
                        }
                        Button(enabled = !working, onClick = { audioPicker.launch(arrayOf("audio/*", "application/ogg")) },
                            modifier = Modifier.fillMaxWidth()) {
                            Text("选择音频 · 离线转 MIDI")
                        }
                        if (audioJob != null) {
                            Text(if (audioProgress < 0) "正在识别音符…" else "正在识别音符 · $audioProgress%")
                            if (audioProgress < 0) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(progress = { audioProgress / 100f }, modifier = Modifier.fillMaxWidth())
                            }
                            TextButton(onClick = { audioJob?.cancel() }) { Text("取消识别") }
                        } else {
                            Text("适合纯钢琴录音，最长 10 分钟。耳听确认后再保存。", style = MaterialTheme.typography.bodySmall)
                        }
                        Button(enabled = !working, onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Text("导入琴谱(非 MIDI)")
                        }
                    }
                    MainTab.SETTINGS -> {
                        var showAdvanced by rememberSaveable { mutableStateOf(false) }
                        Column(
                            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("设置", style = MaterialTheme.typography.headlineSmall)
                            OutlinedButton(
                                onClick = { showAudioLicenses = true },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("音频转谱开源许可") }
                            Button(
                                onClick = { context.startActivity(Intent(context, CalibrationActivity::class.java)) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("琴键校准配置") }
                            Button(
                                onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("无障碍权限设置") }
                            Button(
                                onClick = { exportDiagnostics.launch("二狗光遇弹琴助手-诊断日志.txt") },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("导出诊断日志") }
                            Text(
                                "二狗光遇弹琴助手 ${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            HorizontalDivider()
                            OutlinedButton(onClick = { showAdvanced = !showAdvanced }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (showAdvanced) "高级设置 \u25be" else "高级设置 \u25b8")
                            }
                            if (showAdvanced) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    DebugTouchTestEntry()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
