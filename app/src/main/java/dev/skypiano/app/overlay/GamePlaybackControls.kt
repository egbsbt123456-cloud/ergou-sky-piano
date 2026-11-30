package dev.skypiano.app.overlay

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.app.KeyguardManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import dev.skypiano.app.calibration.CalibrationMapper
import dev.skypiano.app.calibration.CalibrationMappingException
import dev.skypiano.app.calibration.CalibrationProfile
import dev.skypiano.app.calibration.GameCalibrationDefaults
import dev.skypiano.app.calibration.ScreenOrientation
import dev.skypiano.app.music.BuiltInScore
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.player.MonotonicClock
import dev.skypiano.app.player.PlaybackEngine
import dev.skypiano.app.player.PlaybackState
import dev.skypiano.app.player.TraceKind
import dev.skypiano.app.storage.CalibrationRepository
import dev.skypiano.app.storage.ImportedScoreStore
import dev.skypiano.app.storage.OverlayDiagnostics
import dev.skypiano.app.touch.AndroidTouchDispatcher
import dev.skypiano.app.touch.GesturePlan
import dev.skypiano.app.touch.KeyLayout
import dev.skypiano.app.touch.PianoAccessibilityService
import dev.skypiano.app.touch.TouchDispatcher
import dev.skypiano.app.touch.TouchResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.asStateFlow

/** The accessibility service already stays connected when switching activities. */
internal class GamePlaybackControls(private val service: PianoAccessibilityService) : PlaybackOverlayCallbacks {
    companion object {
        private val supportedPackages = OverlayDiagnostics.gamePackages
        fun open(context: Context) {
            val service = PianoAccessibilityService.active
            val overlayAllowed = OverlayPermission.hasOverlayPermission(context)
            OverlayDiagnostics.record(context, "overlay.request serviceConnected=${service != null} permission=$overlayAllowed")
            when {
                service == null -> context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                !overlayAllowed ->
                    context.startActivity(OverlayPermission.buildPermissionSettingsIntent(context))
                else -> service.openGameControls()
            }
        }
        // CLAUDE_TASK_MAIN_NAV_AND_SEEK:供 App 端(MainActivity 当前曲目卡片)在悬浮窗已打开时
        // 观察同一份"当前曲名/位置/总时长"快照,不常驻、只在悬浮窗控制实例存在时更新。
        // 悬浮窗关闭/未开启时 App 端回退到只读 ImportedScoreStore 的选曲信息(位置显示为0)。
        private val _shared = kotlinx.coroutines.flow.MutableStateFlow<OverlayControlsSnapshot?>(null)
        val shared: kotlinx.coroutines.flow.StateFlow<OverlayControlsSnapshot?> = _shared.asStateFlow()
        data class StartPosition(val scoreId: String?, val positionMs: Long)
        private val _startPosition = kotlinx.coroutines.flow.MutableStateFlow<StartPosition?>(null)
        val startPosition = _startPosition.asStateFlow()

        fun setStartPosition(scoreId: String?, positionMs: Long) {
            _startPosition.value = StartPosition(scoreId, positionMs)
        }

        fun discardStartPositionForOtherScore(scoreId: String?) {
            if (_startPosition.value?.scoreId != scoreId) _startPosition.value = null
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windows = service.getSystemService(WindowManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val controller = OverlayWindowController(service, windows, this)
    private val repository = CalibrationRepository.create(service)
    private var armed: PianoAccessibilityService.WindowIdentity? = null
    private var editing: PianoAccessibilityService.WindowIdentity? = null
    private var pending: Job? = null
    private var opened = false
    private var minimized = true
    private var speed = 1.0
    private data class LoadedScore(val score: MusicScore, val id: String?, val revision: Long)
    private var loadedScore: LoadedScore? = null
    private data class PendingHistory(val sessionId: Long, val scoreId: String)
    private var pendingHistory: PendingHistory? = null
    private var scoreLoadError = false
    private var playingScoreName: String? = null
    private var playingScoreId: String? = null
    private var controlIssue: String? = null
    private val coveredKeysHint = "请拖动悬浮窗，让开琴键后再开始"

    private val gate = object : TouchDispatcher {
        override val isAvailable: Boolean
            get() = armed != null && armed == currentGame() &&
                !OverlayService.editGate.blocksPlayback && AndroidTouchDispatcher.isAvailable
        override val limits get() = AndroidTouchDispatcher.limits
        override fun dispatch(plan: GesturePlan, onResult: (TouchResult) -> Unit): Boolean {
            if (!isAvailable) return false
            if (plan.strokes.any { controller.controlsCover(it.point.x, it.point.y) }) {
                return rejectControl("playback", "keys-covered", coveredKeysHint)
            }
            val (width, height) = screenSize()
            if (plan.viewportWidthPx != width || plan.viewportHeightPx != height) return false
            return AndroidTouchDispatcher.dispatch(plan, onResult)
        }
    }
    private val engine = PlaybackEngine(scope, MonotonicClock { SystemClock.elapsedRealtimeNanos() },
        gate, dispatcher = Dispatchers.Main.immediate)
    private val songPicker = OverlaySongPicker(
        scope = scope,
        gameWithPickerFocus = { controlsGame(allowPickerFocus = true) },
        loadChoices = {
            val library = ImportedScoreStore.snapshot(service)
            val builtInTitle = BuiltInScore.load(service).name
            OverlayDiagnostics.record(service, "picker.library-loaded")
            listOf(OverlaySongChoice(null, "内置 · $builtInTitle", library.selectedId == null)) +
                library.scores.map { OverlaySongChoice(it.id, it.title, it.id == library.selectedId, it.isFavorite) }
        },
        saveSelection = { id ->
            val selected = currentScore()
            if (selected == null || selected.id != id) ImportedScoreStore.select(service, id)
        },
        onChanged = { controller.updateControls(snapshot()) },
        showMessage = { text ->
            val reason = when (text) {
                "光遇窗口焦点变化，请重新点选曲" -> "focus-changed"
                "读取曲库失败，请返回 SkyPiano 检查" -> "library-read-failed"
                else -> "select-failed"
            }
            OverlayDiagnostics.record(service, "picker.failed reason=$reason")
            controlFailure(text)
        }
    )

    private val practice = GamePractice(
        scope, controller, targetIsCurrent = { controlsGame() == it && !OverlayService.editGate.blocksPlayback },
        onChanged = { controller.updateControls(snapshot()) },
        message = { text -> controlFailure(text) },
        onUnavailable = { reason -> OverlayDiagnostics.record(service, "practice.unavailable reason=$reason") }
    )

    init {
        scope.launch {
            ImportedScoreStore.revision.collectLatest { revision ->
                scoreLoadError = false
                controller.updateControls(snapshot())
                try {
                    val selection = ImportedScoreStore.selectedWithId(service)
                    discardStartPositionForOtherScore(selection?.id)
                    if (playingScoreName != null && playingScoreId != selection?.id) {
                        pending?.cancel()
                        armed = null
                        pendingHistory = null
                        playingScoreName = null
                        playingScoreId = null
                        if (playbackActive()) {
                            engine.stop()
                            engine.state.first { !it.inFlight && it.state != PlaybackState.STOPPING }
                        }
                    }
                    loadedScore = LoadedScore(
                        selection?.parsed?.score ?: BuiltInScore.load(service),
                        selection?.id,
                        revision
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    scoreLoadError = true
                }
                controller.updateControls(snapshot())
            }
        }
        scope.launch {
            engine.state.collect { state ->
                controller.updateControls(snapshot())
                state.failure?.let { Log.w("SkyPianoGame", "Playback stopped: ${it.kind} ${it.message}") }
            }
        }
        scope.launch {
            engine.traces.collect { trace ->
                Log.i("SkyPianoGame", "${trace.kind} event=${trace.eventIndex} time=${trace.songTimeMs}")
                val history = pendingHistory
                if (history != null && trace.sessionId == history.sessionId && trace.kind == TraceKind.COMPLETED) {
                    pendingHistory = null
                    val playedAt = System.currentTimeMillis()
                    scope.launch {
                        try {
                            ImportedScoreStore.recordPlayed(service, history.scoreId, playedAt)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Log.w("SkyPianoGame", "Could not save playback history", error)
                        }
                    }
                }
            }
        }
    }

    fun show() {
        if (editing != null || OverlayService.editGate.blocksPlayback) return
        opened = controller.showControls(snapshot())
        OverlayDiagnostics.record(service, "overlay.show success=$opened")
        if (!opened) message(controller.lastError ?: "悬浮窗打开失败")
    }

    fun windowChanged() {
        if (editing == null && armed == null && !songPicker.isOpen && !practice.isOpen) return
        val focusedGame = currentGame()
        songPicker.windowChanged(focusedGame)
        practice.windowChanged()
        if (editing != null && editing != focusedGame && editing != controlsGame()) {
            closeEditor()
            if (editing == null && opened) controlFailure("光遇窗口焦点变化,已关闭校准")
        }
        if (armed != null && armed != focusedGame) stop("已离开演奏窗口")
    }

    fun interrupt() {
        closePracticeAndPicker()
        closeEditor()
        if (armed != null || pending?.isActive == true) stop("无障碍服务中断")
    }

    fun configurationChanged() {
        closePracticeAndPicker()
        closeEditor()
        stop("屏幕配置已改变")
        controller.repositionControls()
    }

    private fun screenReady() = power.isInteractive && !keyguard.isKeyguardLocked

    private fun currentGame(): PianoAccessibilityService.WindowIdentity? =
        service.focusedApplication()?.takeIf { it.packageName in supportedPackages && it.id >= 0 && screenReady() }

    private fun controlsWindow(allowPickerFocus: Boolean = false, diagnose: Boolean = false) = service.focusedApplication(
        pickerOwnsInput = allowPickerFocus && controller.pickerOwnsInput,
        allowActiveRootForControls = true,
        diagnose = diagnose
    )

    private fun controlsGame(allowPickerFocus: Boolean = false): PianoAccessibilityService.WindowIdentity? =
        controlsWindow(allowPickerFocus)?.takeIf { it.packageName in supportedPackages && it.id >= 0 && screenReady() }

    private fun gameForControlClick(): PianoAccessibilityService.WindowIdentity? {
        if (!screenReady()) {
            OverlayDiagnostics.record(service, "control.rejected reason=screen-not-ready")
            controlFailure("请解锁屏幕并回到光遇界面")
            return null
        }
        val active = controlsWindow(diagnose = true)
        val issue = when {
            active == null -> "未读取到活动窗口,请回到光遇界面"
            active.packageName !in supportedPackages -> "当前窗口未识别为光遇\n${active.packageName}"
            else -> null
        }
        if (issue != null) {
            controlFailure(issue)
            return null
        }
        controlIssue = null
        return active
    }

    override fun onStart() {
        controlIssue = null
        OverlayDiagnostics.record(service, "start.request")
        if (editing != null || OverlayService.editGate.blocksPlayback) {
            return controlFailure("请先退出校准")
        }
        if (!opened || songPicker.isOpen || practice.isOpen || pending?.isActive == true || playbackActive()) {
            return controlFailure("悬浮窗正在处理，请稍后再开始")
        }
        val target = currentGame() ?: return controlFailure("请回到光遇乐器界面再开始")
        val selection = currentScore()
            ?: return controlFailure(if (scoreLoadError) "无法读取当前琴谱" else "正在切换琴谱，请稍候")
        pending = scope.launch {
            val layout = loadGameKeyLayout(target, "start") ?: return@launch
            if (!opened) return@launch
            if (target != currentGame() || editing != null) {
                rejectControl("start", "focus-changed", "光遇窗口已变化，请重新点开始")
                return@launch
            }
            if (layout.points.any { controller.controlsCover(it.x, it.y) }) {
                rejectControl("start", "keys-covered", coveredKeysHint)
                return@launch
            }
            if (selection.revision != ImportedScoreStore.revision.value) {
                rejectControl("start", "score-changed", "琴谱已变化，请重新点开始")
                return@launch
            }
            playingScoreName = selection.score.name
            playingScoreId = selection.id
            armed = target
            pendingHistory = selection.id?.let { PendingHistory(engine.state.value.sessionId + 1, it) }
            val start = startPosition.value?.takeIf { it.scoreId == selection.id }
            if (engine.start(selection.score, layout, speed, start?.positionMs ?: 0)) {
                if (_startPosition.value == start) _startPosition.value = null
            } else {
                armed = null
                pendingHistory = null
            }
            controller.updateControls(snapshot())
        }
    }

    override fun onOpenSongPicker() {
        OverlayDiagnostics.record(service, "picker.click")
        if (!opened || editing != null || songPicker.isOpen || practice.isOpen || pending?.isActive == true ||
            !canPickSongDuringPlayback() || switchingSong() || OverlayService.editGate.blocksPlayback) {
            OverlayDiagnostics.record(service, "picker.rejected reason=overlay-busy")
            return
        }
        val target = gameForControlClick() ?: return
        songPicker.open(target)
    }

    override fun onSelectSong(id: String?) {
        if (practice.isOpen || pending?.isActive == true || !canPickSongDuringPlayback() ||
            OverlayService.editGate.blocksPlayback) return
        songPicker.choose(id)
    }

    override fun onDismissSongPicker() = songPicker.dismiss()

    override fun onOpenPractice() {
        OverlayDiagnostics.record(service, "practice.request")
        if (!opened || songPicker.isOpen || practice.isOpen) return
        if (editing != null || OverlayService.editGate.blocksPlayback) {
            return controlFailure("请先退出校准")
        }
        if (pending?.isActive == true || switchingSong()) {
            rejectControl("practice", "busy", "正在处理，请稍后再点跟练")
            return
        }
        val target = gameForControlClick() ?: return
        val selection = currentScore() ?: return controlFailure(
            if (scoreLoadError) "无法读取当前琴谱" else "正在读取当前琴谱"
        )
        pending = scope.launch {
            val layout = loadGameKeyLayout(target, "practice") ?: return@launch
            fun canSwitchToPractice(): Boolean =
                opened && editing == null && !OverlayService.editGate.blocksPlayback &&
                    !songPicker.isOpen && controlsGame() == target &&
                    selection.revision == ImportedScoreStore.revision.value

            if (!canSwitchToPractice()) {
                if (opened) rejectPracticeTransition(target)
                return@launch
            }
            if (playbackActive()) {
                armed = null
                pendingHistory = null
                if (!engine.stop()) {
                    rejectControl("practice", "stop-failed", "演奏尚未停止，请重试跟练")
                    return@launch
                }
                engine.state.first { !it.inFlight && it.state != PlaybackState.STOPPING }
            }
            if (canSwitchToPractice()) {
                controlIssue = null
                practice.open(target, selection.score, layout)
                OverlayDiagnostics.record(service, "practice.open success=${practice.isOpen}")
                if (!practice.isOpen) rejectPracticeTransition(target)
            } else if (opened) {
                rejectPracticeTransition(target)
            }
        }
    }

    private fun rejectPracticeTransition(target: PianoAccessibilityService.WindowIdentity) {
        if (controlsGame() != target) {
            rejectControl("practice", "focus-changed", "光遇窗口已变化，请重新点跟练")
        } else {
            rejectControl("practice", "score-or-panel-changed", "琴谱或面板状态已变化，请重新点跟练")
        }
    }

    private suspend fun loadGameKeyLayout(target: PianoAccessibilityService.WindowIdentity, action: String): KeyLayout? {
        val state = repository.readState.first()
        val profile = state.profiles.find { it.id == profileId(target) }
        if (profile == null) {
            rejectControl(action, "calibration-missing", state.fatalError ?: "请先为当前光遇版本校准")
            return null
        }
        val (width, height) = screenSize()
        return try {
            CalibrationMapper.toKeyLayout(profile, width, height, orientation())
        } catch (error: CalibrationMappingException) {
            rejectControl(action, "calibration-invalid", error.message ?: "屏幕已变化，请重新校准")
            null
        }
    }

    override fun onPracticeAction() {
        controlIssue = null
        controller.updateControls(snapshot())
        practice.action()
    }
    override fun onPracticeSpeed() = practice.speed()
    override fun onPracticeToggleLoop() = practice.toggleLoop()
    override fun onPracticeRange(edge: OverlayRangeEdge, progress: Int) = practice.setRange(edge, progress)
    override fun onExitPractice() {
        controlIssue = null
        practice.close()
    }

    override fun onSeek(positionMs: Long) {
        val selection = currentScore() ?: return
        requestSeek(selection.id, positionMs)
    }

    fun requestSeek(scoreId: String?, positionMs: Long): Boolean {
        val selection = currentScore() ?: return false
        if (selection.id != scoreId || songPicker.isOpen || practice.isOpen || editing != null ||
            OverlayService.editGate.blocksPlayback || pending?.isActive == true) return false
        val target = positionMs.coerceIn(0, selection.score.durationMs)
        val state = engine.state.value.state
        if (state in setOf(PlaybackState.PLAYING, PlaybackState.PAUSING, PlaybackState.PAUSED)) {
            if (playingScoreId != scoreId || !gate.isAvailable) return false
            scope.launch {
                engine.seek(target) {
                    opened && gate.isAvailable && currentScore()?.let { it.id == scoreId } == true
                }
            }
        } else {
            if (playbackActive()) return false
            setStartPosition(scoreId, target)
            controller.updateControls(snapshot())
        }
        return true
    }

    override fun onLogoTap() {
        if (switchingSong() || songPicker.isOpen || practice.isOpen) return
        when (engine.state.value.state.overlayPlaybackAction()) {
            OverlayPlaybackAction.START -> onStart()
            OverlayPlaybackAction.PAUSE, OverlayPlaybackAction.RESUME -> onPauseOrResume()
            null -> Unit
        }
    }

    override fun onPauseOrResume() {
        scope.launch {
            if (engine.state.value.state == PlaybackState.PAUSED && gate.isAvailable) engine.resume()
            else engine.pause()
        }
    }

    override fun onStop() {
        songPicker.dismiss()
        stop("用户停止")
    }

    private fun stop(reason: String) {
        pending?.cancel()
        armed = null
        scope.launch {
            if (reason == "用户停止") engine.stop() else engine.stopForSafety(reason)
        }
    }

    override fun onCycleSpeed() {
        speed = when (speed) { 1.0 -> 0.75; 0.75 -> 0.5; else -> 1.0 }
        scope.launch { engine.setSpeed(speed); controller.updateControls(snapshot()) }
    }

    override fun onCalibration() {
        OverlayDiagnostics.record(service, "calibration.click")
        val target = gameForControlClick() ?: return
        if (playbackActive()) {
            val action = engine.state.value.state.overlayPlaybackAction()
            val hint = when (action) {
                OverlayPlaybackAction.PAUSE, OverlayPlaybackAction.RESUME ->
                    "请长按「${action.label}」停止演奏，再点校准"
                else -> "演奏正在切换状态，请等它停止后再校准"
            }
            OverlayDiagnostics.record(service, "calibration.rejected reason=playback-active")
            return controlFailure(hint)
        }
        if (songPicker.isOpen || practice.isOpen || pending?.isActive == true || editing != null || switchingSong()) {
            OverlayDiagnostics.record(service, "calibration.rejected reason=overlay-busy")
            return controlFailure("请先退出当前面板，或等操作完成后再校准")
        }
        if (OverlayService.editGate.blocksPlayback) {
            OverlayDiagnostics.record(service, "calibration.rejected reason=edit-in-progress")
            return controlFailure("请先关闭已有校准窗口")
        }
        pending = scope.launch {
            val read = repository.readState.first()
            if (read.fatalError != null) {
                OverlayDiagnostics.record(service, "calibration.failed reason=storage-read")
                return@launch controlFailure(read.fatalError)
            }
            val (width, height) = screenSize()
            val density = service.resources.displayMetrics.densityDpi
            val orientation = orientation()
            val stored = read.profiles.find { it.id == profileId(target) }
            val draft = GameCalibrationDefaults.editorDraft(
                stored, profileId(target), width, height, density, orientation, System.currentTimeMillis()
            )
            if (!opened) return@launch
            if (target != controlsGame()) {
                OverlayDiagnostics.record(service, "calibration.failed reason=focus-changed")
                return@launch controlFailure("光遇窗口焦点变化,请重新点校准")
            }
            armed = null
            editing = target
            if (!controller.showCalibrationEdit(
                    draft, ::saveEditor, ::closeEditor, resetProfile = GameCalibrationDefaults::reset
                )) {
                editing = null
                OverlayDiagnostics.record(service, "calibration.show success=false")
                controlFailure(controller.lastError ?: "校准窗口打开失败")
            } else {
                OverlayDiagnostics.record(service, "calibration.show success=true")
            }
        }
    }

    private fun saveEditor(profile: CalibrationProfile) {
        if (editing == null || editing != controlsGame() || pending?.isActive == true) return
        CalibrationMapper.validateForMapping(profile)?.let { controller.showEditError(it); return }
        controller.setEditSaving(true)
        pending = scope.launch {
            when (val result = repository.upsert(profile)) {
                CalibrationRepository.Result.Success -> closeEditor()
                is CalibrationRepository.Result.Failure -> {
                    controller.setEditSaving(false)
                    controller.showEditError(result.message)
                }
            }
        }
    }

    private fun closeEditor() {
        if (editing == null) return
        if (!controller.hideCalibrationEdit()) {
            controller.setEditSaving(false)
            controller.showEditError(controller.lastError ?: "关闭校准失败")
            return
        }
        editing = null
        if (opened) show()
    }

    override fun onMinimizeOrRestore() {
        OverlayDiagnostics.record(service, "overlay.minimize-or-restore.click")
        practice.close()
        minimized = !minimized
        controller.updateControls(snapshot())
    }

    override fun onClose() {
        closePracticeAndPicker()
        opened = false
        stop("用户停止")
        controller.teardown()
        editing = null
        minimized = true
    }

    private fun closePracticeAndPicker() {
        practice.close()
        songPicker.dismiss()
    }

    fun dispose() {
        // CLAUDE_TASK_MAIN_NAV_AND_SEEK:悬浮控制实例销毁后清空共享快照,App端回退到只读选曲信息。
        _shared.value = null
        practice.close()
        armed = null
        opened = false
        controller.teardown()
        scope.cancel()
    }

    private fun playbackActive(): Boolean = engine.state.value.let { state ->
        state.inFlight || state.state in setOf(
            PlaybackState.PREPARING, PlaybackState.PLAYING, PlaybackState.PAUSING,
            PlaybackState.PAUSED, PlaybackState.STOPPING
        )
    }

    private fun canPickSongDuringPlayback(): Boolean =
        engine.state.value.let { it.state.allowsSongPicker(it.inFlight) }

    private fun switchingSong(): Boolean = songPicker.isChoosing ||
        (loadedScore != null && currentScore() == null && !scoreLoadError)

    private fun currentScore(): LoadedScore? =
        loadedScore?.takeIf { it.revision == ImportedScoreStore.revision.value }

    private fun snapshot(): OverlayControlsSnapshot {
        val state = engine.state.value
        val active = playbackActive()
        val selection = currentScore()
        val ready = selection != null
        val switching = switchingSong()
        val matchingPlayback = ready && playingScoreName != null && playingScoreId == selection?.id &&
            state.state !in setOf(PlaybackState.IDLE, PlaybackState.ERROR)
        val start = startPosition.value?.takeIf { ready && it.scoreId == selection?.id }
        val title = when {
            active && playingScoreName != null -> playingScoreName.orEmpty()
            selection != null -> selection.score.name
            scoreLoadError -> "琴谱读取失败,请重新导入"
            else -> "正在读取琴谱…"
        }
        return OverlayControlsSnapshot(
            mode = OverlayControlsMode.GAME,
            songName = title,
            positionMs = start?.positionMs ?: if (matchingPlayback) state.positionMs else 0,
            totalMs = selection?.score?.durationMs ?: 0,
            speed = speed,
            playbackState = state.state,
            minimized = minimized,
            canStart = ready && !switching && !active && !songPicker.isOpen && !practice.isOpen,
            statusMessage = state.failure?.message ?: state.trimmedNotes.takeIf { it > 0 }?.let {
                "和弦触点超限,已省略 $it 个低力度音"
            },
            canPickSong = canPickSongDuringPlayback() && !switching &&
                !songPicker.isOpen && !practice.isOpen && editing == null,
            songPicker = songPicker.choices?.let { OverlaySongPickerSnapshot(it, songPicker.isChoosing) },
            canOpenPractice = ready && !switching && !songPicker.isOpen && !practice.isOpen && editing == null,
            practice = practice.snapshot,
            controlMessage = controlIssue,
            canSeek = selection != null && selection.score.durationMs > 0 && !songPicker.isOpen &&
                !practice.isOpen && editing == null && !OverlayService.editGate.blocksPlayback &&
                state.state !in setOf(PlaybackState.PREPARING, PlaybackState.STOPPING),
            scoreId = selection?.id,
            scoreReady = ready,
            hasPlaybackPosition = matchingPlayback,
            switchingSong = switching
        ).also { _shared.value = it }
    }

    private fun profileId(target: PianoAccessibilityService.WindowIdentity) =
        "game:${target.packageName}:${orientation().name}"

    private fun orientation(): ScreenOrientation =
        if (service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> =
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            windows.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics = android.util.DisplayMetrics()
            windows.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }

    private fun rejectControl(action: String, reason: String, text: String): Boolean {
        OverlayDiagnostics.record(service, "$action.rejected reason=$reason")
        controlFailure(text)
        return false
    }

    private fun controlFailure(text: String) {
        controlIssue = text
        controller.updateControls(snapshot())
        message(text)
    }

    private fun message(text: String) {
        Log.i("SkyPianoGame", text)
        Toast.makeText(service, text, Toast.LENGTH_LONG).show()
    }
}
