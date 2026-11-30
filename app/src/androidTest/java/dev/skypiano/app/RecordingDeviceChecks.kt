package dev.skypiano.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.skypiano.app.storage.ScoreLibrary

internal class RecordingDeviceChecks(private val test: Instrumentation) {
    private val app = test.targetContext
    private val automation by lazy { test.uiAutomation }
    private val results = linkedMapOf<String, Boolean>()
    val checks: Map<String, Boolean> get() = results

    fun run() {
        val library = ScoreLibrary(app.filesDir)
        val before = library.snapshot()
        val title = "QA-Recording-${SystemClock.uptimeMillis()}"
        try {
            val intent = Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            test.startActivitySync(intent)
            tap("弹奏录谱", scroll = true)
            tap("开始录制")
            tap("结束录制")
            waitFor("这次还没录到音符", partial = true)
            results["empty_take_is_not_saved"] = true

            tap("开始录制")
            tap("琴键 0")
            SystemClock.sleep(800)
            chord(waitFor("琴键 4"), waitFor("琴键 8"))
            SystemClock.sleep(800)
            tap("琴键 0")
            tap("结束录制")
            waitFor("4 个音符", partial = true)
            results["four_notes_including_multitouch"] = true

            tap("试听")
            waitFor("停止试听")
            waitFor("试听")
            check(find("试听失败", partial = true) == null) { "Preview error shown" }
            results["preview_started_and_completed"] = true

            val editor = checkNotNull(nodes().firstOrNull { it.isEditable }) { "No title field" }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, title)
            }
            check(editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { "Could not set title" }
            tap("保存到曲库", scroll = true)
            waitFor("录谱已保存到曲库")
            val saved = checkNotNull(ScoreLibrary(app.filesDir).selectedWithId())
            val score = saved.parsed.score
            check(score.name == title && score.noteCount == 4 && score.events.size == 3) { "Unexpected saved take" }
            check(score.events[1].notes.map { it.key }.toSet() == setOf(4, 8)) { "Chord not saved as simultaneous" }
            check(score.events.first().timeMs == 0L && score.events.last().timeMs > score.events[1].timeMs)
            results["saved_chord_and_selected_score_round_trip"] = true

            tap("曲库")
            waitFor(title, partial = true, scroll = true)
            results["saved_title_visible_in_library"] = true
            tap("返回首页")

            tap("弹奏录谱", scroll = true)
            tap("开始录制")
            tap("琴键 2")
            check(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)) {
                "Could not move app to background"
            }
            SystemClock.sleep(500)
            val command = "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                "-f 0x10200000 -n ${app.packageName}/.MainActivity"
            val launch = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
                .bufferedReader().use { it.readText() }
            check("Error" !in launch) { "Could not resume the app: $launch" }
            waitFor("1 个音符", partial = true)
            results["background_finalizes_take"] = true
        } finally {
            val current = library.snapshot()
            val temporary = current.scores.singleOrNull { it.title == title }
            if (temporary != null) {
                library.select(before.selectedId)
                check(library.delete(temporary.id).privateCopiesRemoved) { "Test score file could not be removed" }
            }
            check(library.snapshot() == before) { "Original library snapshot was not restored" }
            results["original_library_restored"] = true
        }
    }

    private fun nodes(): Sequence<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: return emptySequence()
        if (root.packageName?.toString() != app.packageName) return emptySequence()
        return sequence {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                yield(node)
                for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
            }
        }
    }

    private fun find(label: String, partial: Boolean = false): AccessibilityNodeInfo? =
        nodes().firstOrNull { node ->
            val labels = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
            node.isVisibleToUser && labels.any { if (partial) it.contains(label) else it == label }
        }

    private fun waitFor(label: String, partial: Boolean = false, scroll: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 8_000
        var shouldScroll = scroll
        while (SystemClock.uptimeMillis() < deadline) {
            find(label, partial)?.let { return it }
            if (shouldScroll && SystemClock.uptimeMillis() + 6_000 < deadline) {
                shouldScroll = false
                nodes().firstOrNull { it.isScrollable }
                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            SystemClock.sleep(50)
        }
        error("Timed out waiting for $label")
    }

    private fun tap(label: String, scroll: Boolean = false) {
        val point = Rect().also { waitFor(label, scroll = scroll).getBoundsInScreen(it) }
        val start = SystemClock.uptimeMillis()
        val pointers = arrayOf(point)
        touch(MotionEvent.ACTION_DOWN, start, pointers)
        SystemClock.sleep(35)
        touch(MotionEvent.ACTION_UP, start, pointers)
    }

    private fun chord(first: AccessibilityNodeInfo, second: AccessibilityNodeInfo) {
        val a = Rect().also(first::getBoundsInScreen)
        val b = Rect().also(second::getBoundsInScreen)
        val start = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, start, arrayOf(a), start)
        touch(
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            start, arrayOf(a, b), start
        )
        SystemClock.sleep(120)
        touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, arrayOf(a, b))
        touch(MotionEvent.ACTION_UP, start, arrayOf(a))
    }

    private fun touch(action: Int, start: Long, bounds: Array<Rect>, time: Long = SystemClock.uptimeMillis()) {
        val pointers = Array(bounds.size) { index ->
            MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val positions = Array(bounds.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = bounds[index].exactCenterX()
                y = bounds[index].exactCenterY()
                pressure = 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(
            start, time, action, bounds.size, pointers, positions, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            check(automation.injectInputEvent(event, true)) { "Touch injection failed for action $action" }
        } finally {
            event.recycle()
        }
    }
}
