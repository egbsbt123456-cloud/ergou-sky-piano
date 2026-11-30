package dev.skypiano.app.debug

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.player.*
import dev.skypiano.app.touch.KeyLayout
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.*

/** All model mutations are main-thread confined; a process-wide queue persists snapshots off main. */
class DebugRunRecorder(
    context: Context, val preset: TestPreset, val score: MusicScore, layout: KeyLayout, speed: Double
) {
    val id="run-${System.currentTimeMillis()}-${SystemClock.elapsedRealtimeNanos()}"
    var sessionId=0L
    private val directory=File(context.filesDir,"debug-reports").apply { mkdirs() }
    private val traces=mutableListOf<PlaybackTrace>()
    private val touches=mutableListOf<PadTouch>()
    private var overflow=false
    private var ended=false
    private val controlChecks=linkedMapOf<String,Boolean>()
    private val ioError=AtomicReference<String?>(null)
    init {
        append(buildJsonObject {
            put("type","meta"); put("schemaVersion",2); put("runId",id); put("preset",preset.name)
            put("name",score.name); put("initialSpeed",speed); put("elapsedNanos",SystemClock.elapsedRealtimeNanos())
            put("uptimeMillis",SystemClock.uptimeMillis()); put("screenWidth",layout.widthPx); put("screenHeight",layout.heightPx)
            put("manualTouchWarning","Do not touch the pad during an automated run; input origin is not reliably distinguishable.")
            put("points",buildJsonArray { layout.points.forEach { add(buildJsonObject { put("x",it.x);put("y",it.y) }) } })
            put("events",buildJsonArray { score.events.forEach { event ->
                add(buildJsonObject { put("timeMs",event.timeMs);put("keys",JsonArray(event.notes.map { JsonPrimitive(it.key) })) })
            } })
        })
    }
    fun trace(trace: PlaybackTrace) {
        if(ended || trace.sessionId!=sessionId) return
        if(traces.size>=10_000) { overflow=true; return }
        traces+=trace
        append(buildJsonObject {
            put("type","trace"); put("sessionId",trace.sessionId);put("eventIndex",trace.eventIndex)
            put("songTimeMs",trace.songTimeMs);put("kind",trace.kind.name)
            put("targetElapsedNanos",trace.targetNanos);put("actualElapsedNanos",trace.actualNanos)
            put("touchDurationMs",trace.touchDurationMs)
            trace.playedKeys?.let { put("playedKeys", JsonArray(it.map(::JsonPrimitive))) }
        })
    }
    fun touch(touch: PadTouch) {
        if(ended) return
        if(touches.size>=10_000) { overflow=true; return }
        touches+=touch
        append(buildJsonObject {
            put("type","touch");put("key",touch.key);put("x",touch.x);put("y",touch.y)
            put("pointerId",touch.pointerId);put("pointerCount",touch.pointerCount)
            put("action",touch.action.name);put("rawAction",touch.rawAction)
            put("eventUptimeNanos",touch.eventUptimeNanos);put("receivedElapsedNanos",touch.receivedElapsedNanos)
        })
    }
    fun marker(name: String,snapshot: PlaybackSnapshot) {
        if(ended) return
        append(buildJsonObject {
            put("type","control");put("name",name);put("elapsedNanos",SystemClock.elapsedRealtimeNanos())
            put("state",snapshot.state.name);put("positionMs",snapshot.positionMs)
            put("speed",snapshot.speed);put("inFlight",snapshot.inFlight)
        })
    }
    fun check(name:String,passed:Boolean,detail:String) {
        if(ended) return
        controlChecks[name]=passed
        append(buildJsonObject {
            put("type","controlCheck");put("name",name);put("passed",passed);put("detail",detail)
            put("elapsedNanos",SystemClock.elapsedRealtimeNanos())
        })
    }
    fun finish(snapshot: PlaybackSnapshot,reason: String,onSaved:(String?)->Unit): TestMetrics {
        check(!ended)
        ended=true
        val metrics=TestMeasurement.calculate(score,traces,touches,snapshot.state)
        val result=buildJsonObject {
            put("schemaVersion",2);put("runId",id);put("preset",preset.name);put("sessionId",sessionId)
            put("terminalReason",reason);put("engineState",snapshot.state.name)
            put("failure",snapshot.failure?.message?.let(::JsonPrimitive) ?: JsonNull)
            put("finishedElapsedNanos",SystemClock.elapsedRealtimeNanos())
            put("plannedKeys",metrics.plannedKeys);put("dispatchedKeys",metrics.dispatchedKeys)
            put("receivedDowns",metrics.receivedDowns);put("matchedKeys",metrics.matchedKeys)
            put("missingDispatchedKeys",metrics.missingDispatchedKeys);put("unattemptedKeys",metrics.unattemptedKeys)
            put("unexpectedDowns",metrics.unexpectedDowns);put("skippedEvents",metrics.skippedEvents)
            put("trimmedKeys",metrics.trimmedKeys)
            put("cancelledGestures",metrics.cancelledGestures);put("touchCancels",metrics.touchCancels)
            put("maxPointers",metrics.maxPointers);put("recordOverflow",overflow)
            fun metric(name:String,value:Double?) { put(name,value?.let(::JsonPrimitive) ?: JsonNull) }
            metric("averageDispatchLatenessMs",metrics.averageDispatchLatenessMs);metric("maxDispatchLatenessMs",metrics.maxDispatchLatenessMs)
            metric("averageReceiveLatenessMs",metrics.averageReceiveLatenessMs);metric("maxReceiveLatenessMs",metrics.maxReceiveLatenessMs)
            metric("medianCallbackOverheadMs",metrics.medianCallbackOverheadMs);metric("maxCallbackOverheadMs",metrics.maxCallbackOverheadMs)
            put("controlChecks",JsonObject(controlChecks.mapValues { JsonPrimitive(it.value) }))
            put("controlChecksPassed",if(controlChecks.isEmpty()) JsonNull else JsonPrimitive(controlChecks.values.all { it }))
            put("passed",metrics.passed && reason=="COMPLETED" && !overflow)
            put("latencyMeaning","Dispatch is call-entry lateness; receive is Android View callback arrival. Completion time is captured when the result callback is received. Callback overhead subtracts planned stroke duration. These are not game audio latency.")
            put("ioError",ioError.get()?.let(::JsonPrimitive) ?: JsonNull)
        }
        writer.execute {
            try {
                val persisted=JsonObject(result.toMutableMap().apply {
                    put("ioError",ioError.get()?.let(::JsonPrimitive) ?: JsonNull)
                    if(ioError.get()!=null) put("passed",JsonPrimitive(false))
                })
                File(directory,"$id.summary.json").writeText(persisted.toString())
                File(directory,"latest.json").writeText(persisted.toString())
                Log.i("SkyPianoDebug","REPORT_SAVED id=$id")
            } catch(error:Exception) { ioError.set(error.javaClass.simpleName);Log.e("SkyPianoDebug","REPORT_WRITE_FAILED",error) }
            main.post { onSaved(ioError.get()) }
        }
        return metrics
    }
    private fun append(json:JsonObject) {
        writer.execute {
            try { File(directory,"$id.jsonl").appendText(json.toString()+"\n") }
            catch(error:Exception) { ioError.set(error.javaClass.simpleName);Log.e("SkyPianoDebug","REPORT_WRITE_FAILED",error) }
        }
    }
    companion object {
        private val writer=Executors.newSingleThreadExecutor { task -> Thread(task,"SkyPianoReport").apply { isDaemon=true } }
        private val main=Handler(Looper.getMainLooper())
    }
}


