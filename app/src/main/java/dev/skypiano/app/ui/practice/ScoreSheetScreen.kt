package dev.skypiano.app.ui.practice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import dev.skypiano.app.music.BuiltInScore
import dev.skypiano.app.music.MusicEvent
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.storage.ImportedScoreStore
import kotlinx.coroutines.CancellationException

@Composable
internal fun ScoreSheetScreen(
    scoreId: String?,
    lifecycle: Lifecycle,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var score by remember(scoreId) { mutableStateOf<MusicScore?>(null) }
    var error by remember(scoreId) { mutableStateOf<String?>(null) }
    var practiceStep by rememberSaveable(scoreId) { mutableStateOf<Int?>(null) }
    val grid = rememberLazyGridState()
    BackHandler(onBack = onBack)
    LaunchedEffect(context, scoreId) {
        try {
            score = if (scoreId == null) BuiltInScore.load(context) else ImportedScoreStore.readScore(context, scoreId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "无法读取这首琴谱，请返回曲库后重试。"
        }
    }

    val loaded = score
    val start = practiceStep?.let { loaded?.events?.getOrNull(it) }
    if (loaded != null && start != null) {
        PracticeScreen(
            lifecycle = lifecycle,
            onBack = { practiceStep = null },
            modifier = modifier,
            sheetScore = loaded,
            startAtMs = start.timeMs
        )
        return
    }

    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回曲库") }
        }
        Text(loaded?.name ?: "看谱", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        if (loaded == null) {
            Text(error ?: "正在读取琴谱…", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(
                "按顺序读亮键，多键同时按。点任意一步开始跟练。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(146.dp),
                state = grid,
                contentPadding = PaddingValues(top = 14.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(loaded.events.size, key = { it }) { index ->
                    val event = loaded.events[index]
                    val waitMs = event.timeMs - (loaded.events.getOrNull(index - 1)?.timeMs ?: 0)
                    ScoreStepCard(index, event, waitMs) { practiceStep = index }
                }
            }
        }
    }
}

@Composable
private fun ScoreStepCard(index: Int, event: MusicEvent, waitMs: Long, onClick: () -> Unit) {
    val keys = event.notes.map { it.key }.sorted()
    val colors = MaterialTheme.colorScheme
    val cue = colors.primary
    val type = if (keys.size == 1) "单音" else "和弦 · ${keys.size} 键"
    val wait = if (index == 0) {
        if (waitMs == 0L) "从开头按" else "开头等 ${durationLabel(waitMs)}"
    } else "隔 ${durationLabel(waitMs)}再按"
    OutlinedCard(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surface),
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = "琴键 ${keys.joinToString("、")}，点击从这一步跟练"
        }
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("第 ${index + 1} 步", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(type, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            repeat(3) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(5) { column ->
                        val lit = row * 5 + column in keys
                        Box(
                            Modifier.weight(1f).height(18.dp)
                                .background(if (lit) cue else colors.surfaceVariant, RoundedCornerShape(4.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (lit) Box(Modifier.size(5.dp).background(colors.onPrimary, RoundedCornerShape(50)))
                        }
                    }
                }
            }
            Text(wait, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text("曲中 ${durationLabel(event.timeMs)}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

private fun durationLabel(ms: Long): String {
    if (ms < 1000) return "$ms 毫秒"
    val fraction = (ms % 1000).toString().padStart(3, '0').trimEnd('0')
    return (ms / 1000).toString() + (if (fraction.isEmpty()) "" else ".$fraction") + " 秒"
}
