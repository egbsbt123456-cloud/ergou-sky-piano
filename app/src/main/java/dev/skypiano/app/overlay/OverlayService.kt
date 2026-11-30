package dev.skypiano.app.overlay

import android.app.Service
import android.content.Intent
import android.content.Context
import android.content.res.Configuration
import android.widget.Toast
import android.util.Log
import dev.skypiano.app.calibration.*
import dev.skypiano.app.storage.CalibrationRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import android.os.Binder
import android.os.IBinder
import android.view.WindowManager
import dev.skypiano.app.calibration.ResolvedKeyPoint

/**
 * 常驻的悬浮窗宿主 Service(绑定模式,不是前台服务——本批没有加 FOREGROUND_SERVICE 权限,
 * 这意味着系统在内存紧张时可能回收本 Service,悬浮窗因此消失;这是一个已知且未验证的限制,
 * 已在交付文档列出,不在这里假装已经解决)。
 *
 * 本 Service 自己不持有 PlaybackEngine,也不创建第二套播放器:所有播放控制点击都通过
 * [PlaybackOverlayCallbacks] 转发给调用 [attach] 的宿主(通常是 TouchTestActivity 或未来的
 * 正式播放页),由宿主决定如何操作它已有的引擎实例。
 */
class OverlayService : Service() {
    companion object {
        private const val ACTION_EDIT = "dev.skypiano.app.EDIT_CALIBRATION"
        private const val PROFILE_ID = "profile_id"
        val editGate = CalibrationEditGate()
        fun requestEdit(context: Context, profileId: String): Boolean {
            if (!OverlayPermission.hasOverlayPermission(context) || !editGate.begin()) return false
            return try {
                context.startService(Intent(context, OverlayService::class.java).setAction(ACTION_EDIT).putExtra(PROFILE_ID, profileId))
                true
            } catch (error: Exception) {
                editGate.close()
                Toast.makeText(context, "无法启动校准:${error.message}", Toast.LENGTH_LONG).show()
                false
            }
        }
    }
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository by lazy { CalibrationRepository.create(application) }
    private var editLoad: Job? = null
    private var editSave: Job? = null
    private var boundHost = false
    private val binder = LocalBinder()
    private var windowManager: WindowManager? = null
    private var controller: OverlayWindowController? = null
    private var hostCallbacks: PlaybackOverlayCallbacks? = null
    private var lastSnapshot: OverlayControlsSnapshot = OverlayControlsSnapshot(
        mode = OverlayControlsMode.TOUCH_TEST, songName = "", positionMs = 0, totalMs = 0, speed = 1.0,
        playbackState = dev.skypiano.app.player.PlaybackState.IDLE, minimized = false
    )

    inner class LocalBinder : Binder() {
        fun service(): OverlayService = this@OverlayService
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onBind(intent: Intent): IBinder { boundHost = true; return binder }
    override fun onUnbind(intent: Intent?): Boolean {
        boundHost = false
        hostCallbacks = null
        hide()
        if (!editGate.blocksPlayback) stopSelf()
        return false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EDIT && editGate.phase.value == CalibrationEditPhase.OPENING) {
            val id = intent.getStringExtra(PROFILE_ID)
            editLoad = owner.launch {
                val state = repository.readState.first()
                val profile = state.profiles.firstOrNull { it.id == id }
                if (state.fatalError != null || profile == null) {
                    Toast.makeText(this@OverlayService, state.fatalError ?: "校准配置不存在", Toast.LENGTH_LONG).show()
                    finishEdit(); return@launch
                }
                val manager = windowManager ?: return@launch
                val bounds = if (android.os.Build.VERSION.SDK_INT >= 30) manager.currentWindowMetrics.bounds else {
                    @Suppress("DEPRECATION") val metrics = android.util.DisplayMetrics().also { manager.defaultDisplay.getRealMetrics(it) }
                    android.graphics.Rect(0,0,metrics.widthPixels,metrics.heightPixels)
                }
                val orientation = if(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT
                if (!CalibrationMapper.matchesScreen(profile,bounds.width(),bounds.height(),orientation)) {
                    Toast.makeText(this@OverlayService,"屏幕状态已改变，请新建当前方向的校准配置",Toast.LENGTH_LONG).show()
                    finishEdit();return@launch
                }
                if (controller == null) createController()
                val shown = controller?.showCalibrationEdit(profile, ::saveEdit, ::finishEdit) == true
                if (shown) {
                    editGate.opened()
                    Log.i("SkyPianoOverlay","EDIT_OPEN id=$id")
                } else {
                    Toast.makeText(this@OverlayService,lastError() ?: "编辑窗口创建失败",Toast.LENGTH_LONG).show()
                    finishEdit()
                }
            }
        } else if (!editGate.blocksPlayback) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun saveEdit(profile: CalibrationProfile) {
        val validation = CalibrationMapper.validateForMapping(profile)
        if(validation != null) { controller?.showEditError(validation); return }
        if(!editGate.saving()) return
        controller?.setEditSaving(true)
        editSave = owner.launch {
            when(val result = repository.upsert(profile.copy(updatedAtMs=System.currentTimeMillis()))) {
                is CalibrationRepository.Result.Failure -> {
                    editGate.saveFailed()
                    controller?.setEditSaving(false)
                    controller?.showEditError("保存失败:${result.message}；可重试或取消")
                }
                CalibrationRepository.Result.Success -> {
                    Log.i("SkyPianoOverlay","EDIT_SAVED id=${profile.id}")
                    finishEdit()
                }
            }
        }
    }

    private fun finishEdit() {
        if(controller?.hideCalibrationEdit() == false) {
            controller?.showEditError(lastError() ?: "关闭失败，请重试")
            return
        }
        editGate.close() // Release the player fence only after the touchable window is gone.
        Log.i("SkyPianoOverlay","EDIT_CLOSED")
        if(boundHost && hostCallbacks != null) show() else stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.repositionControls()
        if(editGate.blocksPlayback) {
            editLoad?.cancel()
            editSave?.cancel()
            finishEdit()
            Toast.makeText(this,"屏幕状态改变，已退出校准编辑",Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        owner.cancel()
        controller?.teardown()
        controller = null
        hostCallbacks = null
        editGate.close()
        super.onDestroy()
    }

    /**
     * 宿主绑定后调用,传入自己的回调实现;必须在 [show] 之前调用。
     * R8 修复(docs/P2_CODEX_REVIEW.md):重复调用 attach 时先 teardown 旧的 controller/窗口,
     * 不再直接 new 一个新的覆盖掉旧引用——旧实现会让上一次创建的悬浮窗对象被遗弃但窗口仍挂在
     * WindowManager 上,未来重绑时就会遗留旧窗口。
     */
    fun attach(callbacks: PlaybackOverlayCallbacks) {
        hostCallbacks = callbacks
        if(editGate.blocksPlayback && controller != null) return
        controller?.teardown()
        createController()
    }

    private fun createController() {
        val manager = windowManager ?: return
        controller = OverlayWindowController(this, manager, object : PlaybackOverlayCallbacks {
            override fun onStart() { if(!editGate.blocksPlayback) hostCallbacks?.onStart() }
            override fun onPauseOrResume() { if(!editGate.blocksPlayback) hostCallbacks?.onPauseOrResume() }
            override fun onStop() { hostCallbacks?.onStop() }
            override fun onCycleSpeed() { hostCallbacks?.onCycleSpeed() }
            override fun onCalibration() { hostCallbacks?.onCalibration() }
            override fun onMinimizeOrRestore() { hostCallbacks?.onMinimizeOrRestore() }
            override fun onClose() { hostCallbacks?.onClose() }
            override fun onSeek(positionMs: Long) { if(!editGate.blocksPlayback) hostCallbacks?.onSeek(positionMs) }
            override fun onLogoTap() { if(!editGate.blocksPlayback) hostCallbacks?.onLogoTap() }
        })
    }

    /** R8:暴露最近一次悬浮窗操作失败的原因,供宿主呈现给用户(权限拒绝/addView失败等)。 */
    fun lastError(): String? = controller?.lastError

    fun hasOverlayPermission(): Boolean = OverlayPermission.hasOverlayPermission(this)

    /** R8:返回是否真正显示成功,调用方据此决定要不要提示用户权限问题。 */
    fun show(): Boolean = !editGate.blocksPlayback && (controller?.showControls(lastSnapshot) ?: false)

    fun updateSnapshot(snapshot: OverlayControlsSnapshot) {
        lastSnapshot = snapshot
        controller?.updateControls(snapshot)
    }

    fun showCalibrationDisplay(points: List<ResolvedKeyPoint>, widthPx: Int, heightPx: Int, leftPx: Int, topPx: Int): Boolean =
        controller?.showCalibrationDisplay(points, widthPx, heightPx, leftPx, topPx) ?: false

    fun hideCalibrationDisplay() {
        controller?.hideCalibrationDisplay()
    }

    fun hide() {
        controller?.hideControls()
        controller?.hideCalibrationDisplay()
    }
}
