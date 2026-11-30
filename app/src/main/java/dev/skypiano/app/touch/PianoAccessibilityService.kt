package dev.skypiano.app.touch

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import dev.skypiano.app.player.MonotonicClock
import dev.skypiano.app.player.PlaybackEngine
import dev.skypiano.app.storage.OverlayDiagnostics
import kotlinx.coroutines.CoroutineScope

class PianoAccessibilityService : AccessibilityService() {
    private val pendingLock = Any()
    private var pending: ((TouchResult) -> Unit)? = null
    private var lostReported = false
    @Volatile private var connected = false

    override fun onServiceConnected() {
        connected = true
        active = this
        OverlayDiagnostics.record(this, "service.connected")
    }
    internal data class WindowIdentity(val packageName: String, val id: Int)

    private var gameControls: dev.skypiano.app.overlay.GamePlaybackControls? = null

    internal fun openGameControls() {
        if (gameControls == null) gameControls = dev.skypiano.app.overlay.GamePlaybackControls(this)
        gameControls?.show()
    }

    /** CLAUDE_TASK_MAIN_NAV_AND_SEEK:供 App 端(当前曲目卡片)请求跳转光遇演奏进度;
     * 悬浮控制实例不存在时(悬浮窗从未打开过)返回 false,由调用方提示用户。 */
    internal fun requestGameSeek(scoreId: String?, positionMs: Long): Boolean =
        gameControls?.requestSeek(scoreId, positionMs) == true

    /** Read a root package and window id only. Underlying app lookup is for song selection. */
    @Suppress("DEPRECATION")
    internal fun focusedApplication(
        pickerOwnsInput: Boolean = false,
        allowActiveRootForControls: Boolean = false,
        diagnose: Boolean = false
    ): WindowIdentity? {
        fun trace(detail: String) {
            if (diagnose) OverlayDiagnostics.record(this, "window.$detail")
        }
        fun result(source: String, value: WindowIdentity?): WindowIdentity? {
            if (diagnose) {
                val pkg = value?.packageName?.let { if (it in OverlayDiagnostics.gamePackages) it else "other" }
                trace("result source=$source package=${pkg ?: "none"} id=${value?.id ?: "none"}")
            }
            return value
        }
        if (!connected) return result("service-disconnected", null)
        fun identity(window: AccessibilityWindowInfo): WindowIdentity? {
            if (window.id < 0) return null
            val root = window.root ?: return null
            return try {
                root.packageName?.toString()?.let { WindowIdentity(it, window.id) }
            } finally {
                if (Build.VERSION.SDK_INT < 33) root.recycle()
            }
        }
        return try {
            val available = windows
            try {
                if (diagnose) {
                    val relevant = available.filter { it.isFocused || it.isActive }.take(8)
                    val summary = relevant.joinToString(";") { "${it.id}/${it.type}/${it.isFocused}/${it.isActive}" }
                    trace("list count=${available.size} focusedOrActive(id/type/focused/active)=$summary")
                }
                val focused = available.singleOrNull { it.isFocused }
                val application = focused?.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.let(::identity)
                val primary = if (!pickerOwnsInput || (application != null && application.packageName != packageName)) {
                    application
                } else {
                    available.asSequence().filter {
                        it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.id != focused?.id
                    }.maxByOrNull { it.layer }?.let(::identity)
                }
                if (primary != null || !allowActiveRootForControls || pickerOwnsInput) return result("window-list", primary)
                val activeRoot = if (Build.VERSION.SDK_INT >= 33) getRootInActiveWindow(0) else rootInActiveWindow
                activeRoot ?: return result("active-root-unavailable", null)
                try {
                    val rootId = activeRoot.windowId
                    fun details(window: AccessibilityWindowInfo) =
                        ControlsWindow(window.id, window.type == AccessibilityWindowInfo.TYPE_APPLICATION)
                    if (!acceptsControlsActiveRoot(rootId, available.filter { it.isFocused }.map(::details),
                            available.filter { it.isActive }.map(::details), available.isEmpty())) {
                        trace("active-root-rejected id=$rootId")
                        return null
                    }
                    result("active-root", activeRoot.packageName?.toString()?.let { WindowIdentity(it, rootId) })
                } finally {
                    if (Build.VERSION.SDK_INT < 33) activeRoot.recycle()
                }
            } finally {
                available.forEach { it.recycle() }
            }
        } catch (error: SecurityException) {
            result("permission-denied", null)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            gameControls?.windowChanged()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        gameControls?.configurationChanged()
    }
    override fun onInterrupt() {
        // Android can interrupt accessibility feedback without unbinding this service.
        gameControls?.interrupt()
    }
    override fun onUnbind(intent: Intent?): Boolean {
        disconnected()
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        disconnected()
        super.onDestroy()
    }
    private fun disconnected() {
        connected = false
        gameControls?.dispose()
        gameControls = null
        if (active === this) active = null
        val callback = synchronized(pendingLock) {
            if (lostReported) null else {
                lostReported = true
                pending
            }
        }
        callback?.invoke(TouchResult.SERVICE_LOST)
    }

    /** Synchronous platform acceptance, asynchronous results on the shared gesture callback thread. */
    internal fun inject(plan: GesturePlan, result: (TouchResult) -> Unit): Boolean {
        if (!connected || active !== this) return false
        val (width, height) = screenSize()
        if (plan.viewportWidthPx != width || plan.viewportHeightPx != height) return false
        if (plan.strokes.any { it.point.x >= width || it.point.y >= height }) return false
        if (plan.strokes.size > GestureDescription.getMaxStrokeCount() ||
            plan.durationMs > GestureDescription.getMaxGestureDuration()) return false
        val builder = GestureDescription.Builder()
        plan.strokes.forEach { stroke ->
            val path = Path().apply { moveTo(stroke.point.x, stroke.point.y) }
            builder.addStroke(GestureDescription.StrokeDescription(path, 0, stroke.durationMs))
        }
        synchronized(pendingLock) {
            if (!connected || pending != null) return false
            pending = result
            lostReported = false
        }
        fun deliver(value: TouchResult) {
            val valid = synchronized(pendingLock) {
                if (pending !== result) false else {
                    if (value.drained) pending = null
                    true
                }
            }
            if (valid) result(value)
        }
        val entered = SystemClock.elapsedRealtimeNanos()
        val accepted = dispatchGesture(builder.build(), object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Log.i("SkyPianoTouch", "COMPLETED nanos=${SystemClock.elapsedRealtimeNanos()}")
                deliver(TouchResult.COMPLETED)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.i("SkyPianoTouch", "CANCELLED nanos=${SystemClock.elapsedRealtimeNanos()}")
                deliver(TouchResult.CANCELLED)
            }
        }, callbackHandler)
        Log.i("SkyPianoTouch", "SUBMIT nanos=$entered accepted=$accepted strokes=${plan.strokes.size}")
        if (!accepted) synchronized(pendingLock) { if (pending === result) pending = null }
        return accepted
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        val manager = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            manager.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics = DisplayMetrics()
            manager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    companion object {
        // A late terminal callback must still drain the process-wide lease after service teardown.
        private val callbackHandler by lazy {
            val thread = HandlerThread("SkyPianoGestureResults").apply { start() }
            Handler(thread.looper)
        }
        @Volatile internal var active: PianoAccessibilityService? = null
            private set
    }
}

/** One process-wide lease prevents a replacement engine from bypassing in-flight gestures. */
object AndroidTouchDispatcher : TouchDispatcher {
    private val backend = object : TouchDispatcher {
        override val isAvailable: Boolean get() = PianoAccessibilityService.active != null
        override val limits: TouchLimits get() =
            TouchLimits(GestureDescription.getMaxStrokeCount(), GestureDescription.getMaxGestureDuration())
        override fun dispatch(plan: GesturePlan, onResult: (TouchResult) -> Unit): Boolean =
            PianoAccessibilityService.active?.inject(plan, onResult) ?: false
    }
    private val serialized = SerializedTouchDispatcher(backend)
    override val isAvailable: Boolean get() = serialized.isAvailable
    override val limits: TouchLimits get() = serialized.limits
    override fun dispatch(plan: GesturePlan, onResult: (TouchResult) -> Unit): Boolean =
        serialized.dispatch(plan, onResult)
}

fun createAndroidPlaybackEngine(scope: CoroutineScope): PlaybackEngine =
    PlaybackEngine(scope, MonotonicClock { SystemClock.elapsedRealtimeNanos() }, AndroidTouchDispatcher)



