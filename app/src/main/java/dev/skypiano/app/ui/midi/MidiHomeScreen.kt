package dev.skypiano.app.ui.midi

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.skypiano.app.R

private enum class MidiEntry(
    val title: String,
    val detail: String,
    @DrawableRes val icon: Int,
    val ink: Color,
    val fill: Color,
    val accent: Color
) {
    MIDI("选择 MIDI 文件", "选轨、移调，再试听", R.drawable.ic_midi_entry_file,
        Color(0xFF24558F), Color(0xFFECF4FF), Color(0xFFC9DFFB)),
    AUDIO("音频离线转 MIDI", "适合纯钢琴录音，最长 10 分钟", R.drawable.ic_midi_entry_wave,
        Color(0xFF674496), Color(0xFFF5EEFD), Color(0xFFE3D4F6)),
    SCORE("导入琴谱", "将已有的琴谱文件加入曲库", R.drawable.ic_midi_entry_import,
        Color(0xFF27644F), Color(0xFFEAF8F0), Color(0xFFCCE8D9))
}

@Composable
internal fun MidiHomeScreen(
    enabled: Boolean,
    transcriptionProgress: Int?,
    onChooseMidi: () -> Unit,
    onChooseAudio: () -> Unit,
    onChooseScore: () -> Unit,
    onCancelTranscription: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("MIDI 转谱", style = MaterialTheme.typography.headlineSmall)
        MidiEntryCard(MidiEntry.MIDI, enabled, onChooseMidi)
        MidiEntryCard(MidiEntry.AUDIO, enabled, onChooseAudio) {
            if (transcriptionProgress != null) {
                AudioProgress(transcriptionProgress, onCancelTranscription)
            }
        }
        MidiEntryCard(MidiEntry.SCORE, enabled, onChooseScore)
    }
}

@Composable
private fun MidiEntryCard(
    entry: MidiEntry,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = entry.fill, contentColor = entry.ink),
        border = BorderStroke(1.dp, entry.accent)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(48.dp).background(entry.accent, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(entry.icon), contentDescription = null, modifier = Modifier.size(28.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium)
                Text(entry.detail, style = MaterialTheme.typography.bodySmall)
            }
            Icon(
                painterResource(R.drawable.ic_library_filter_chevron),
                contentDescription = null,
                modifier = Modifier.size(16.dp).rotate(-90f),
                tint = if (enabled) entry.ink else entry.ink.copy(alpha = 0.45f)
            )
        }
        content()
    }
}

@Composable
private fun AudioProgress(progress: Int, onCancel: () -> Unit) {
    val style = MidiEntry.AUDIO
    Column(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        HorizontalDivider(color = style.accent)
        Text(
            if (progress < 0) "正在识别音符…" else "正在识别音符 · $progress%",
            style = MaterialTheme.typography.bodySmall
        )
        if (progress < 0) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = style.ink, trackColor = style.accent)
        } else {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = style.ink,
                trackColor = style.accent
            )
        }
        TextButton(
            onClick = onCancel,
            modifier = Modifier.align(Alignment.End),
            colors = ButtonDefaults.textButtonColors(contentColor = style.ink)
        ) { Text("取消识别") }
    }
}
