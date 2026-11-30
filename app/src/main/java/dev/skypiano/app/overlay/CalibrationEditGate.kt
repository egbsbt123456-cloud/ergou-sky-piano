package dev.skypiano.app.overlay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CalibrationEditPhase { CLOSED, OPENING, EDITING, SAVING }

/** Main-thread session fence shared by both entry points and the test player. */
class CalibrationEditGate {
    private val mutablePhase = MutableStateFlow(CalibrationEditPhase.CLOSED)
    val phase = mutablePhase.asStateFlow()
    val blocksPlayback: Boolean get() = phase.value != CalibrationEditPhase.CLOSED
    fun begin(): Boolean {
        if (blocksPlayback) return false
        mutablePhase.value = CalibrationEditPhase.OPENING
        return true
    }
    fun opened() { check(phase.value == CalibrationEditPhase.OPENING); mutablePhase.value = CalibrationEditPhase.EDITING }
    fun saving(): Boolean {
        if (phase.value != CalibrationEditPhase.EDITING) return false
        mutablePhase.value = CalibrationEditPhase.SAVING
        return true
    }
    fun saveFailed() { if (phase.value == CalibrationEditPhase.SAVING) mutablePhase.value = CalibrationEditPhase.EDITING }
    fun close() { mutablePhase.value = CalibrationEditPhase.CLOSED }
}
