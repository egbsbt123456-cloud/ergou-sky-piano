package dev.skypiano.app.debug

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.skypiano.app.player.*
import dev.skypiano.app.touch.*
import dev.skypiano.app.calibration.CalibrationMapper
import dev.skypiano.app.calibration.CalibrationMappingException
import dev.skypiano.app.calibration.CalibrationProfile
import dev.skypiano.app.calibration.ScreenOrientation
import dev.skypiano.app.overlay.OverlayControlsMode
import dev.skypiano.app.overlay.OverlayControlsSnapshot
import dev.skypiano.app.overlay.OverlayPermission
import dev.skypiano.app.overlay.OverlayService
import dev.skypiano.app.overlay.OverlayBindCoordinator
import dev.skypiano.app.overlay.OverlayBindState
import dev.skypiano.app.overlay.PlaybackOverlayCallbacks
import dev.skypiano.app.storage.CalibrationRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.Locale

class TouchTestActivity : ComponentActivity() {
    private val owner=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val target=TestTargetDispatcher(AndroidTouchDispatcher)
    private val engine=PlaybackEngine(owner,MonotonicClock { SystemClock.elapsedRealtimeNanos() },target)
    private var snapshot by mutableStateOf(PlaybackSnapshot())
    private var permission by mutableStateOf(false)
    private var layoutReady by mutableStateOf(false)
    private var selected by mutableStateOf(TestPreset.ALL_KEYS)
    private var selectedSpeed by mutableStateOf(1.0)
    private var resultText by mutableStateOf("尚未测试。自动测试期间请勿触碰键盘。")
    private var suiteText by mutableStateOf("")
    private var liveDowns by mutableIntStateOf(0)
    private var layout:KeyLayout?=null
    private var resumed=false
    // P2 第一批新增:校准配置接入既有测试页,只读取仓库里已有配置,不在本页创建/编辑配置
    // (编辑在 CalibrationActivity 完成),离开/关闭时与原有 revoke 共用同一套安全收尾路径。
    private val calibrationRepository by lazy { CalibrationRepository.create(application) }
    private var calibrationProfiles by mutableStateOf<List<CalibrationProfile>>(emptyList())
    private var selectedCalibrationId by mutableStateOf<String?>(null)
    private var useCalibrationLayout by mutableStateOf(false)
    private var calibrationMappingError by mutableStateOf<String?>(null)
    private var calibrationStorageError by mutableStateOf<String?>(null)
    private var active:Run?=null
    private var suiteJob:Job?=null

    // F04/F05 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R8绑定部分复核意见):旧版本在异步bindService后
    // 立即调用show(),此时onServiceConnected通常还没回调,overlayService仍是null,首次点击基本看不到
    // 悬浮窗;且只按"已连接"布尔值解绑,没覆盖"绑定中就退出"/"重复点击"/"迟到回调"等情况。现在把这些
    // 纯状态判断都交给 OverlayBindCoordinator(未绑定/绑定中/已绑定三态),Activity只负责真正调用
    // bindService/unbindService/show()。
    private val overlayBind = OverlayBindCoordinator()
    private var overlayService:OverlayService?=null
    private var overlayShown by mutableStateOf(false)
    private var overlayCalibrationVisible by mutableStateOf(false)
    private var overlayMinimized by mutableStateOf(false)
    private val overlayConnection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName,binder:IBinder) {
            val service=(binder as OverlayService.LocalBinder).service()
            overlayService=service
            service.attach(object:PlaybackOverlayCallbacks {
                override fun onStart() { startSelected() }
                override fun onPauseOrResume() { owner.launch { if(engine.state.value.state==PlaybackState.PAUSED) engine.resume() else engine.pause() } }
                override fun onStop() { owner.launch { engine.stop() } }
                override fun onCycleSpeed() { changeSpeed() }
                override fun onCalibration() { toggleOverlayCalibrationDisplay() }
                override fun onMinimizeOrRestore() { toggleOverlayMinimized() }
                override fun onClose() { hideOverlay() }
            })
            // F04:连接建立后,只有用户此刻仍在本页(resumed)且确实请求过显示时,才补调用show()——
            // 避免"绑定尚未完成用户已离开页面"的迟到回调继续弹出悬浮窗。
            val shouldShow=overlayBind.onServiceConnected(hostActive=resumed)
            if(shouldShow) {
                val shown=service.show()
                overlayShown=shown
                if(!shown) toast(service.lastError() ?: "悬浮窗未能显示")
            }
        }
        override fun onServiceDisconnected(name:ComponentName) {
            overlayService=null
            overlayShown=false
            overlayBind.onServiceDisconnected()
        }
    }

    private fun toggleOverlay() {
        if(overlayShown) { hideOverlay();return }
        if(!OverlayPermission.hasOverlayPermission(this)) {
            toast("请先授予悬浮窗权限")
            startActivity(OverlayPermission.buildPermissionSettingsIntent(this))
            return
        }
        val shouldBind=overlayBind.onTogglePressed()
        if(shouldBind) {
            val bound=bindService(Intent(this,OverlayService::class.java),overlayConnection,BIND_AUTO_CREATE)
            if(!bound) { overlayBind.onBindRequestFailed();toast("悬浮窗服务绑定失败") }
        } else if(overlayBind.state==OverlayBindState.BOUND) {
            val shown=overlayService?.show() ?: false
            overlayShown=shown
            if(!shown) toast(overlayService?.lastError() ?: "悬浮窗未能显示")
        }
        // state==BINDING且shouldBind为false:已经记录了"待连接后显示"的意图,等onServiceConnected
        // 自动补show,这里不需要额外处理;也不会重复发起bindService。
    }
    private fun hideOverlay() {
        overlayService?.hide()
        overlayShown=false
        overlayCalibrationVisible=false
        overlayMinimized=false
    }
    private fun unbindOverlayIfNeeded() {
        if(overlayBind.state!=OverlayBindState.UNBOUND) {
            runCatching { unbindService(overlayConnection) }
            overlayService=null
            overlayBind.onUnbindRequested()
        }
    }
    private fun startOverlayEdit() {
        if(active!=null || snapshot.inFlight) { toast("请先停止演奏并等待结束再校准");return }
        val profile=calibrationProfiles.firstOrNull { it.id==selectedCalibrationId }
        if(profile==null) { toast("请先创建并选择校准配置");return }
        if(!OverlayPermission.hasOverlayPermission(this)) {
            startActivity(OverlayPermission.buildPermissionSettingsIntent(this));return
        }
        revoke("进入悬浮校准")
        if(!OverlayService.requestEdit(this,profile.id)) toast("无法进入校准：权限不足或已有编辑窗口")
    }

    private fun toggleOverlayCalibrationDisplay() {
        val service=overlayService ?: return
        if(overlayCalibrationVisible) { service.hideCalibrationDisplay();overlayCalibrationVisible=false;pushOverlaySnapshot();return }
        val profile=calibrationProfiles.firstOrNull { it.id==selectedCalibrationId } ?: run { toast("未选择校准配置");return }
        val resolved=CalibrationMapper.resolvePoints(profile)
        val area=profile.activeArea
        val ok=service.showCalibrationDisplay(resolved,area.width.toInt(),area.height.toInt(),area.left.toInt(),area.top.toInt())
        overlayCalibrationVisible=ok
        pushOverlaySnapshot()
        if(!ok) toast(service.lastError() ?: "校准展示层未能显示")
    }
    // F05 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R8):旧版本onMinimizeOrRestore是空回调,面板上的
    // "最小化"/"恢复"按钮点了没有任何效果。现在真正维护overlayMinimized状态并推送给悬浮控制面板,
    // OverlayControlsView.render()已经支持按minimized切换fullPanel/minimizedBar的可见性。
    private fun toggleOverlayMinimized() {
        overlayMinimized=!overlayMinimized
        pushOverlaySnapshot()
    }
    private fun pushOverlaySnapshot() {
        val value=engine.state.value
        overlayService?.updateSnapshot(OverlayControlsSnapshot(
            songName=selected.label,positionMs=value.positionMs,totalMs=value.totalMs,
            speed=value.speed,playbackState=value.state,mode=OverlayControlsMode.TOUCH_TEST,
            calibrationDisplayVisible=overlayCalibrationVisible,minimized=overlayMinimized
        ))
    }

    private data class Run(
        val recorder:DebugRunRecorder,
        val done:CompletableDeferred<TestMetrics> = CompletableDeferred(),
        var finalizing:Boolean=false,
        var lastState:PlaybackState?=null
    )

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        owner.launch(start=CoroutineStart.UNDISPATCHED) {
            engine.traces.collect { trace -> active?.recorder?.trace(trace) }
        }
        owner.launch(start=CoroutineStart.UNDISPATCHED) {
            engine.state.collect { value ->
                snapshot=value
                // F05 修复:推送快照时带上真实的overlayMinimized状态,不再硬编码false。
                pushOverlaySnapshot()
                val run=active
                if(run!=null && value.sessionId==run.recorder.sessionId) {
                    if(run.lastState!=value.state) {
                        run.lastState=value.state
                        run.recorder.marker("STATE_${value.state}",value)
                    }
                    if(!run.finalizing && value.state in setOf(PlaybackState.COMPLETED,PlaybackState.ERROR,PlaybackState.IDLE)) {
                        run.finalizing=true
                        owner.launch {
                            delay(150) // Allow queued MotionEvents and traces to arrive; never claim immediate receipt.
                            if(active===run) finishRun(value.state.name)
                        }
                    }
                }
            }
        }
        owner.launch(start=CoroutineStart.UNDISPATCHED) {
            calibrationRepository.readState.collect { value ->
                calibrationProfiles = value.profiles
                calibrationStorageError = value.fatalError
                if (value.fatalError != null && useCalibrationLayout) revoke("校准存储读取失败")
            }
        }
        owner.launch(start=CoroutineStart.UNDISPATCHED) {
            calibrationRepository.selectedProfileId.collect { value ->
                selectedCalibrationId = value ?: calibrationProfiles.firstOrNull()?.id
            }
        }
        setContent { TestPage() }
    }

    override fun onResume() {
        super.onResume()
        resumed=true
        permission=AndroidTouchDispatcher.isAvailable
    }
    override fun onPause() {
        resumed=false
        revoke("离开测试页或屏幕暂停")
        // F04:离开本页必须清理悬浮窗并撤销绑定(覆盖已绑定/绑定中两种情况),不允许悬浮窗扩展到
        // 其它页面/应用生命周期之外。
        hideOverlay()
        unbindOverlayIfNeeded()
        super.onPause()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus) revoke("测试页失去焦点")
        permission=AndroidTouchDispatcher.isAvailable
    }
    override fun onDestroy() {
        target.revoke()
        if(active!=null) finishRun("ACTIVITY_DESTROYED")
        unbindOverlayIfNeeded()
        owner.cancel()
        super.onDestroy()
    }

    private fun revoke(reason:String) {
        target.revoke() // Synchronous fence: future backend calls fail before the actor receives the stop.
        Log.i("SkyPianoDebug","TARGET_REVOKED nanos=${SystemClock.elapsedRealtimeNanos()} reason=$reason")
        suiteJob?.cancel()
        if(active!=null) {
            active?.recorder?.marker("TARGET_REVOKED:$reason",engine.state.value)
            owner.launch(start=CoroutineStart.UNDISPATCHED) { engine.stopForSafety(reason) }
        }
    }

    private suspend fun begin(preset:TestPreset,speed:Double=selectedSpeed):Run? {
        if(OverlayService.editGate.blocksPlayback) { toast("请先保存或取消悬浮校准");return null }
        if(active!=null || snapshot.inFlight) { toast("上一轮仍在结束,请稍候");return null }
        permission=AndroidTouchDispatcher.isAvailable
        val currentLayout=layout
        if(!permission) { toast("请先手动开启 SkyPiano 演奏触控权限");return null }
        if(!resumed || !hasWindowFocus() || currentLayout==null) { toast("测试页未就绪");return null }
        // R4 修复(docs/P2_CODEX_REVIEW.md):旧版本无配置/映射失败都会让 externalLayout=null,
        // TouchPadView 立刻回退默认网格,layoutReady 仍可为 true,begin 没有检查 useCalibrationLayout
        // 对应的错误状态——哪怕界面上显示了红字,用户点"开始"仍能继续,结果不能证明用的是校准坐标。
        // 现在校准模式下必须有已选中配置且映射无错误才允许开始,只有用户主动关闭校准模式才退回自动网格。
        if(useCalibrationLayout) {
            if(calibrationStorageError!=null) { toast("校准存储读取失败:$calibrationStorageError");return null }
            val calProfile=calibrationProfiles.firstOrNull { it.id==selectedCalibrationId }
            if(calProfile==null) { toast("校准模式已开启但未选择有效配置,无法开始");return null }
            if(calibrationMappingError!=null) { toast("校准映射失败:$calibrationMappingError");return null }
        }
        selected=preset
        liveDowns=0
        val recorder=DebugRunRecorder(this,preset,TestScores.create(preset),currentLayout,speed)
        val run=Run(recorder)
        active=run
        target.arm()
        resultText="测试中,请勿触碰键盘。"
        val accepted=engine.start(recorder.score,currentLayout,speed)
        recorder.sessionId=engine.state.value.sessionId
        recorder.marker("START_ACCEPTED=$accepted",engine.state.value)
        if(!accepted) {
            finishRun("START_REJECTED")
            return null
        }
        return run
    }

    private fun finishRun(reason:String) {
        val run=active ?: return
        active=null
        target.revoke()
        val state=engine.state.value
        val metrics=run.recorder.finish(state,reason) { error ->
            if(!isDestroyed) resultText += if(error==null) "\n报告已保存。" else "\n报告写入失败:$error"
        }
        val callbackText = metrics.maxCallbackOverheadMs?.let {
            "\n回执额外耗时：中位 ${metrics.medianCallbackOverheadMs?.toInt()}ms，最高 ${it.toInt()}ms。"
        }.orEmpty()
        resultText="计划${metrics.plannedKeys},收到${metrics.receivedDowns},匹配${metrics.matchedKeys};"+
            "漏键${metrics.missingDispatchedKeys},未派发${metrics.unattemptedKeys},超限省略${metrics.trimmedKeys},取消${metrics.cancelledGestures};"+
            "最高${metrics.maxPointers}指。"+(if(metrics.passed && reason=="COMPLETED") " 本轮接收通过。" else " 本轮有缺失或未完整结束。")+callbackText
        run.done.complete(metrics)
        Log.i("SkyPianoDebug","RUN_FINISHED id=${run.recorder.id} reason=$reason matched=${metrics.matchedKeys}")
    }

    private fun startSelected() {
        suiteJob?.cancel()
        owner.launch { begin(selected) }
    }
    private fun runAll() {
        if(active!=null) { toast("请先结束当前测试");return }
        suiteJob=owner.launch {
            for(preset in TestPreset.entries.filter { it!=TestPreset.CONTROLS }) {
                suiteText="基础测试:${preset.label}"
                val run=begin(preset,1.0) ?: break
                val completed=withTimeoutOrNull(25_000) { run.done.await() }
                if(completed==null) {
                    engine.stopForSafety("单轮测试超时")
                    delay(200)
                    if(active!=null) finishRun("SUITE_TIMEOUT")
                    break
                }
                delay(350)
                if(!resumed || !hasWindowFocus()) break
            }
            suiteText="基础测试结束,请查看各轮报告。"
        }
    }
    private fun runControls() {
        if(active!=null) { toast("请先结束当前测试");return }
        suiteJob=owner.launch {
            suiteText="自动控制验证中,请勿触碰键盘。"
            val run=begin(TestPreset.CONTROLS,1.0) ?: return@launch
            try {
                delay(1200)
                val pauseAccepted=engine.pause()
                withTimeout(1500) { engine.state.first { it.state==PlaybackState.PAUSED || it.state==PlaybackState.ERROR } }
                val before=engine.state.value.positionMs
                delay(350)
                run.recorder.check("PAUSE_FROZEN",pauseAccepted && engine.state.value.state==PlaybackState.PAUSED &&
                    before==engine.state.value.positionMs,"before=$before after=${engine.state.value.positionMs}")
                val changed=engine.setSpeed(0.5)
                run.recorder.check("PAUSED_SPEED_NO_JUMP",changed && before==engine.state.value.positionMs,"position=$before")
                val resumedOk=engine.resume()
                run.recorder.check("RESUMED",resumedOk,"resume=$resumedOk")
                delay(1000)
                val speedOk=engine.setSpeed(2.0)
                run.recorder.check("LIVE_SPEED_CHANGED",speedOk && engine.state.value.speed==2.0,"speed=${engine.state.value.speed}")
                delay(700)
                engine.stop()
                withTimeout(1500) { engine.state.first { it.state==PlaybackState.IDLE || it.state==PlaybackState.ERROR } }
                run.recorder.check("STOP_DRAINED",engine.state.value.state==PlaybackState.IDLE &&
                    !engine.state.value.inFlight,"state=${engine.state.value.state}")
                suiteText="控制检查已记录;本轮主动停止,音乐完整接收判定不适用。"
            } catch(error:CancellationException) { throw error }
            catch(error:Exception) {
                run.recorder.check("CONTROL_EXCEPTION",false,error.javaClass.simpleName)
                engine.stopForSafety("控制验证失败")
                suiteText="控制验证未完成,请查看报告。"
            }
        }
    }

    private fun changeSpeed() {
        val speeds=listOf(0.5,1.0,2.0)
        selectedSpeed=speeds[(speeds.indexOf(selectedSpeed)+1)%speeds.size]
        if(active!=null) owner.launch {
            val accepted=engine.setSpeed(selectedSpeed)
            active?.recorder?.marker("SPEED_ACCEPTED=$accepted",engine.state.value)
        }
    }
    private fun rotate() {
        revoke("切换屏幕方向")
        requestedOrientation=if(resources.configuration.orientation==Configuration.ORIENTATION_PORTRAIT)
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    private fun toast(message:String)=Toast.makeText(this,message,Toast.LENGTH_SHORT).show()

    @Composable private fun TestPage() {
        val colors=if(isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
        MaterialTheme(colorScheme=colors) {
            Scaffold { insets ->
                BoxWithConstraints(Modifier.fillMaxSize().padding(insets).padding(8.dp)) {
                    if(maxWidth>maxHeight) {
                        Row(Modifier.fillMaxSize()) {
                            Controls(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
                            Pad(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            Controls(Modifier.fillMaxWidth().height(340.dp).verticalScroll(rememberScrollState()))
                            Pad(Modifier.fillMaxWidth().weight(1f))
                        }
                    }
                }
            }
        }
    }
    @Composable private fun Controls(modifier:Modifier) {
        var expanded by remember { mutableStateOf(false) }
        Column(modifier,verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text("15键触控测试",style=MaterialTheme.typography.titleLarge)
            Text("仅测试本页 · 权限${if(permission) "已启用" else "未启用"} · 定位${if(layoutReady) "就绪" else "等待"}",style=MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Button(onClick={ startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("无障碍权限") }
                OutlinedButton(onClick={ rotate() }) { Text("切换方向") }
                OutlinedButton(onClick={ startActivity(Intent(this@TouchTestActivity, dev.skypiano.app.ui.calibration.CalibrationActivity::class.java)) }) { Text("校准配置") }
                OutlinedButton(onClick={ toggleOverlay() }) { Text(if(overlayShown) "隐藏悬浮面板" else "悬浮控制面板") }
                OutlinedButton(onClick={ startOverlayEdit() }) { Text("悬浮校准编辑") }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Box {
                    OutlinedButton(onClick={ if(active==null) expanded=true }) { Text("方案:${selected.label}") }
                    DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                        TestPreset.entries.forEach { preset ->
                            DropdownMenuItem(text={Text(preset.label)},onClick={selected=preset;expanded=false})
                        }
                    }
                }
                OutlinedButton(onClick={changeSpeed()}) { Text("速度 ${selectedSpeed}x") }
            }
            // P2 第一批新增:把选中的校准配置映射成 KeyLayout,在本页同一条坐标链上验证,
            // 不新建播放器或触控通路;映射失败(例如屏幕状态不匹配)时明确提示,不静默回退。
            var calibrationExpanded by remember { mutableStateOf(false) }
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Box {
                    val currentName = calibrationProfiles.firstOrNull { it.id==selectedCalibrationId }?.name ?: "无配置"
                    OutlinedButton(onClick={ if(active==null) calibrationExpanded=true }) { Text("校准:$currentName") }
                    DropdownMenu(expanded=calibrationExpanded,onDismissRequest={calibrationExpanded=false}) {
                        calibrationProfiles.forEach { profile ->
                            DropdownMenuItem(text={Text(profile.name)},onClick={
                                selectedCalibrationId=profile.id
                                owner.launch { calibrationRepository.select(profile.id) }
                                calibrationExpanded=false
                            })
                        }
                    }
                }
                FilterChip(selected=useCalibrationLayout,onClick={ if(active==null) useCalibrationLayout=!useCalibrationLayout },label={ Text("使用校准坐标") })
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                Button(onClick={startSelected()},modifier=Modifier.weight(1f)) { Text("开始") }
                OutlinedButton(onClick={owner.launch { engine.pause();active?.recorder?.marker("PAUSE",engine.state.value) }},modifier=Modifier.weight(1f)) { Text("暂停") }
                OutlinedButton(onClick={owner.launch { engine.resume();active?.recorder?.marker("RESUME",engine.state.value) }},modifier=Modifier.weight(1f)) { Text("继续") }
                OutlinedButton(onClick={suiteJob?.cancel();owner.launch { engine.stop() }},modifier=Modifier.weight(1f)) { Text("停止") }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Button(onClick={runAll()}) { Text("运行全部基础测试") }
                OutlinedButton(onClick={runControls()}) { Text("控制验证") }
            }
            Text("状态 ${snapshot.state} · ${snapshot.positionMs}/${snapshot.totalMs}ms · 收到 $liveDowns 次",
                style=MaterialTheme.typography.bodySmall)
            snapshot.failure?.let { Text(it.message,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
            calibrationStorageError?.let { Text("校准存储:$it",color=MaterialTheme.colorScheme.error) }
            calibrationMappingError?.let { Text("校准映射:$it",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
            Text(resultText,style=MaterialTheme.typography.bodySmall)
            if(suiteText.isNotEmpty()) Text(suiteText,style=MaterialTheme.typography.bodySmall)
        }
    }
    @Suppress("DEPRECATION")
    private fun currentScreenSize():Pair<Int,Int> {
        val manager=getSystemService(android.view.WindowManager::class.java)
        return if(android.os.Build.VERSION.SDK_INT>=30) {
            manager.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics=android.util.DisplayMetrics()
            manager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }
    @Composable private fun Pad(modifier:Modifier) {
        AndroidView(modifier=modifier,factory={ context ->
            TouchPadView(context).apply {
                onGeometry={ value ->
                    if(layout!=value && active!=null) revoke("键盘几何位置改变")
                    layout=value
                    layoutReady=value!=null
                }
                onSample={ sample ->
                    active?.recorder?.touch(sample)
                    if(sample.action==PadAction.DOWN) liveDowns++
                }
                // F01 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R3):TouchPadView在接受候选点前会
                // 校验是否全部落在真实测试区域内,越界/几何无效时通过这个回调上报原因;begin()已有的
                // calibrationMappingError守卫会据此阻止开始,不需要额外改动begin()本身。
                onCalibrationRejected={ reason ->
                    calibrationMappingError = reason
                    if(reason!=null && active!=null) revoke("校准几何失效:$reason")
                }
            }
        },update={ view ->
            val profile = calibrationProfiles.firstOrNull { it.id == selectedCalibrationId }
            if (!useCalibrationLayout || profile == null) {
                calibrationMappingError = null
                view.externalLayout = null
                return@AndroidView
            }
            val (screenW, screenH) = currentScreenSize()
            // 不能再用 profile 自己的字段冒充"当前状态"——这里真实读取 resources 的当前值。
            val orientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT
            try {
                val computed = CalibrationMapper.toKeyLayout(profile, screenW, screenH, orientation)
                // F01:先清空错误再赋值——赋值触发的setter会同步调用updateGeometry()做候选点越界校验,
                // 如果TouchPadView判定越界,onCalibrationRejected回调会在这行语句执行期间把
                // calibrationMappingError重新设置为具体原因,不会被这里的null覆盖掉。
                calibrationMappingError = null
                view.externalLayout = computed
            } catch (error: CalibrationMappingException) {
                calibrationMappingError = error.message
                view.externalLayout = null
            }
        })
    }
}
