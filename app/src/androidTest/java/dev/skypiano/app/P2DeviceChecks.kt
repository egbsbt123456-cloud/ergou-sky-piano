package dev.skypiano.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.SystemClock
import dev.skypiano.app.debug.TouchPadView
import dev.skypiano.app.debug.TouchTestActivity
import dev.skypiano.app.overlay.*
import dev.skypiano.app.storage.CalibrationRepository
import dev.skypiano.app.touch.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File

/** Device-only checks of the actual View and Service; no external test framework. */
class P2DeviceChecks : Instrumentation() {
    private val checks = linkedMapOf<String,Boolean>()
    private var recordingCheck = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        recordingCheck = arguments?.getString("scenario") == "recording"
        start()
    }

    override fun onStart() {
        if (recordingCheck) {
            val recorderChecks = RecordingDeviceChecks(this)
            val outcome = runCatching { recorderChecks.run() }
            val result = JSONObject().apply {
                put("checks", JSONObject(recorderChecks.checks))
                put("error", outcome.exceptionOrNull()?.stackTraceToString() ?: JSONObject.NULL)
                put("passed", outcome.isSuccess)
            }
            finish(
                if (outcome.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                Bundle().apply { putString("stream", result.toString(2)) }
            )
            return
        }
        var error: String? = null
        try {
            runOnMainSync {
                val view = TouchPadView(targetContext)
                var reported: KeyLayout? = null
                var rejection: String? = null
                view.onGeometry = { reported=it }
                view.onCalibrationRejected = { rejection=it }
                view.layout(0,0,1000,1000)
                view.externalLayout=null
                val baseline=checkNotNull(reported)
                view.layout(0,0,0,0)
                view.externalLayout=null
                checks["zero_size_clears_previous_layout"]=reported==null && rejection!=null
                view.layout(0,0,1000,1000)
                view.externalLayout=null
                val invalid=baseline.points.toMutableList().also { it[0]=TouchPoint(1f,1f) }
                view.externalLayout=KeyLayout(baseline.widthPx,baseline.heightPx,invalid)
                checks["outside_pad_has_no_fallback_dispatch"]=reported==null && rejection!=null
                view.externalLayout=null
                checks["explicit_default_mode_recovers"]=reported!=null
            }
            val state=runBlocking { CalibrationRepository.create(targetContext).readState.first() }
            val profile=checkNotNull(state.profiles.firstOrNull()) { "Create a portrait test profile first" }
            val activity=startActivitySync(Intent(targetContext,TouchTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitForIdleSync()
            var accepted=false
            runOnMainSync { accepted=OverlayService.requestEdit(activity,profile.id) }
            check(accepted) { "Edit request not accepted; check overlay permission" }
            waitUntil { OverlayService.editGate.phase.value==CalibrationEditPhase.EDITING }
            checks["editing_blocks_playback"]=OverlayService.editGate.blocksPlayback
            runOnMainSync { activity.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitUntil { !OverlayService.editGate.blocksPlayback }
            checks["rotation_closes_editor_and_releases_gate"]=true
            waitForIdleSync()
        } catch(failure: Throwable) { error=failure.stackTraceToString() }
        val result=JSONObject().apply {
            put("checks",JSONObject(checks as Map<*,*>))
            put("error",error ?: JSONObject.NULL)
            put("passed",error==null && checks.size==5 && checks.values.all { it })
        }
        File(targetContext.filesDir,"p2-device-checks.json").writeText(result.toString(2))
        finish(if(error==null && checks.size==5 && checks.values.all { it }) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream",result.toString(2)) })
    }
    private fun waitUntil(predicate: ()->Boolean) {
        val end=SystemClock.elapsedRealtime()+8000
        while(!predicate()) {
            check(SystemClock.elapsedRealtime()<end) { "Timed out waiting for device state" }
            SystemClock.sleep(50)
        }
    }
}
