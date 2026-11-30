package dev.skypiano.app.overlay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Owned by the overlay's main-thread scope. Song selection never starts playback. */
internal class OverlaySongPicker<T : Any>(
    private val scope: CoroutineScope,
    private val gameWithPickerFocus: () -> T?,
    private val loadChoices: suspend () -> List<OverlaySongChoice>,
    private val saveSelection: suspend (String?) -> Unit,
    private val onChanged: () -> Unit,
    private val showMessage: (String) -> Unit
) {
    private class Session<T>(val target: T) {
        var choices: List<OverlaySongChoice>? = null
        var isChoosing = false
        var operation: Job? = null
        var focusCheck: Job? = null
    }

    private var session: Session<T>? = null
    val isOpen: Boolean get() = session != null
    val choices: List<OverlaySongChoice>? get() = session?.choices
    val isChoosing: Boolean get() = session?.isChoosing == true

    fun open(target: T) {
        if (session != null) return
        val active = Session(target)
        session = active
        onChanged()
        launchOperation(active) {
            try {
                val loaded = loadChoices()
                if (session !== active) return@launchOperation
                if (gameWithPickerFocus() != active.target) {
                    dismiss()
                    showMessage("光遇窗口焦点变化，请重新点选曲")
                    return@launchOperation
                }
                active.choices = loaded
                onChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (session !== active) return@launchOperation
                dismiss()
                showMessage("读取曲库失败，请返回 SkyPiano 检查")
            }
        }
    }

    fun choose(id: String?) {
        val active = session ?: return
        if (active.isChoosing || active.choices?.any { it.id == id } != true ||
            gameWithPickerFocus() != active.target) return
        active.isChoosing = true
        onChanged()
        launchOperation(active) {
            try {
                saveSelection(id)
                if (session === active) dismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (session !== active) return@launchOperation
                active.isChoosing = false
                onChanged()
                showMessage("选曲失败，请重试")
            }
        }
    }

    fun windowChanged(focusedGame: T?) {
        val active = session ?: return
        if (active.target == focusedGame || active.target == gameWithPickerFocus()) {
            active.focusCheck?.cancel()
        } else if (active.focusCheck?.isActive != true) {
            // Window and keyboard focus notifications arrive on separate queues.
            active.focusCheck = scope.launch {
                delay(120)
                if (session === active && gameWithPickerFocus() != active.target) dismiss()
            }
        }
    }

    fun dismiss() {
        val active = session ?: return
        session = null
        active.focusCheck?.cancel()
        active.operation?.cancel()
        onChanged()
    }

    private fun launchOperation(active: Session<T>, operation: suspend () -> Unit) {
        // Store the job before a Main.immediate coroutine can finish or dismiss its session.
        active.operation = scope.launch(start = CoroutineStart.LAZY) { operation() }
        active.operation?.start()
    }
}
