package dev.skypiano.app.music

import java.io.IOException
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object SkyStudioWriter {
    fun encode(score: MusicScore, prefix: String = "0"): ByteArray {
        val json = buildJsonObject {
            put("name", score.name)
            score.author?.let { put("author", it) }
            put("songNotes", buildJsonArray {
                score.events.forEach { event ->
                    event.notes.forEach { note ->
                        add(buildJsonObject {
                            put("key", "${prefix}Key${note.key}")
                            put("time", event.timeMs)
                            put("durationMs", note.durationMs)
                            put("velocity", note.velocity)
                        })
                    }
                }
            })
        }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > ParseOptions().maxFileBytes) throw IOException("导出后的琴谱超过 8 MB")
        return bytes
    }

}
