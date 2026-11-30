package dev.skypiano.app.debug

import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.player.*

enum class PadAction { DOWN, UP, CANCEL }
data class PadTouch(
    val key: Int, val x: Float, val y: Float, val pointerId: Int, val pointerCount: Int,
    val action: PadAction, val rawAction: Int, val eventUptimeNanos: Long, val receivedElapsedNanos: Long
)
data class TestMetrics(
    val plannedKeys: Int, val dispatchedKeys: Int, val receivedDowns: Int, val matchedKeys: Int,
    val missingDispatchedKeys: Int, val unattemptedKeys: Int, val unexpectedDowns: Int,
    val skippedEvents: Int, val cancelledGestures: Int, val touchCancels: Int, val maxPointers: Int,
    val averageDispatchLatenessMs: Double?, val maxDispatchLatenessMs: Double?,
    val averageReceiveLatenessMs: Double?, val maxReceiveLatenessMs: Double?,
    val trimmedKeys: Int, val medianCallbackOverheadMs: Double?, val maxCallbackOverheadMs: Double?, val passed: Boolean
)
object TestMeasurement {
    fun calculate(score: MusicScore, traces: List<PlaybackTrace>, touches: List<PadTouch>, terminal: PlaybackState): TestMetrics {
        val attempts=traces.filter { it.kind==TraceKind.DISPATCHED }.sortedBy { it.actualNanos }
        val downs=touches.filter { it.action==PadAction.DOWN }
        val used=mutableSetOf<Int>()
        val receiveLateness=mutableListOf<Double>()
        var expected=0
        var trimmed=0
        attempts.forEachIndexed { attemptIndex, trace ->
            val event=score.events.getOrNull(trace.eventIndex) ?: return@forEachIndexed
            val played = trace.playedKeys ?: event.notes.map { it.key }
            expected += played.size
            trimmed += event.notes.size - played.size
            val end=attempts.getOrNull(attemptIndex+1)?.actualNanos
                ?: (trace.actualNanos + maxOf(1000L,trace.touchDurationMs+500)*1_000_000)
            played.forEach { key ->
                val found=downs.indices.firstOrNull { index ->
                    index !in used && downs[index].key==key &&
                        downs[index].receivedElapsedNanos >= trace.actualNanos &&
                        downs[index].receivedElapsedNanos < end
                }
                if (found!=null) {
                    used+=found
                    receiveLateness+=(downs[found].receivedElapsedNanos-trace.targetNanos)/1_000_000.0
                }
            }
        }
        val dispatchLateness=attempts.map { (it.actualNanos-it.targetNanos)/1_000_000.0 }
        val completed = traces.filter { it.kind == TraceKind.COMPLETED }.associateBy { it.eventIndex }
        val callbackOverhead = attempts.mapNotNull { trace ->
            completed[trace.eventIndex]?.let { (it.actualNanos - trace.actualNanos) / 1_000_000.0 - trace.touchDurationMs }
        }.sorted()
        val medianOverhead = if (callbackOverhead.isEmpty()) null else {
            val middle = callbackOverhead.size / 2
            (callbackOverhead[(callbackOverhead.size - 1) / 2] + callbackOverhead[middle]) / 2
        }
        val skipped=traces.count { it.kind==TraceKind.SKIPPED }
        val cancelled=traces.count { it.kind==TraceKind.CANCELLED }
        val touchCancels=touches.count { it.action==PadAction.CANCEL }
        return TestMetrics(
            score.noteCount,expected,downs.size,used.size,expected-used.size,
            (score.noteCount-expected-trimmed).coerceAtLeast(0),downs.size-used.size,skipped,cancelled,touchCancels,
            touches.maxOfOrNull { it.pointerCount } ?: 0,
            dispatchLateness.takeIf { it.isNotEmpty() }?.average(),dispatchLateness.maxOrNull(),
            receiveLateness.takeIf { it.isNotEmpty() }?.average(),receiveLateness.maxOrNull(),
            trimmed, medianOverhead, callbackOverhead.lastOrNull(),
            terminal==PlaybackState.COMPLETED && used.size==score.noteCount-trimmed && downs.size==used.size &&
                skipped==0 && cancelled==0 && touchCancels==0
        )
    }
}

