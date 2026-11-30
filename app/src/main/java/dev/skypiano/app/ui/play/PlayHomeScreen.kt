package dev.skypiano.app.ui.play

import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.skypiano.app.R
import dev.skypiano.app.touch.PianoAccessibilityService

private val gameInk = Color(0xFF174778)
private val gameAccent = Color(0xFF235EAA)
private val gameFill = Color(0xFFEAF3FF)
private val gameOutline = Color(0xFFC7DDF7)

@Composable
internal fun PlayHomeScreen(
    lifecycle: Lifecycle,
    ready: Boolean,
    recordingEnabled: Boolean,
    showGameStart: Boolean,
    gameStartMs: Float,
    durationMs: Long,
    positionLabel: String,
    canSeek: Boolean,
    onPreviewSeek: (Float) -> Unit,
    onCommitSeek: () -> Unit,
    onOpenOverlay: () -> Unit,
    onPractice: () -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    fun overlayAction() = when {
        PianoAccessibilityService.active == null -> "开启无障碍服务"
        !Settings.canDrawOverlays(context) -> "开启悬浮窗权限"
        else -> "打开悬浮窗"
    }
    var overlayLabel by remember(context) { mutableStateOf(overlayAction()) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) overlayLabel = overlayAction()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("弹琴", style = MaterialTheme.typography.headlineSmall)
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.outlinedCardColors(containerColor = gameFill, contentColor = gameInk),
            border = BorderStroke(1.dp, gameOutline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("光遇演奏", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Icon(
                        painterResource(R.drawable.ic_play_overlay),
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = gameAccent
                    )
                }
                Button(
                    onClick = { onOpenOverlay(); overlayLabel = overlayAction() },
                    enabled = ready,
                    colors = ButtonDefaults.buttonColors(containerColor = gameAccent, contentColor = Color.White)
                ) { Text(overlayLabel) }
                if (showGameStart) {
                    HorizontalDivider(color = gameOutline)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("光遇演奏起点", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        Text(positionLabel, style = MaterialTheme.typography.labelMedium, color = gameInk)
                    }
                    val limit = durationMs.toFloat().coerceAtLeast(1f)
                    Slider(
                        value = gameStartMs.coerceIn(0f, limit),
                        onValueChange = onPreviewSeek,
                        onValueChangeFinished = onCommitSeek,
                        modifier = Modifier.fillMaxWidth(),
                        valueRange = 0f..limit,
                        enabled = canSeek,
                        colors = SliderDefaults.colors(thumbColor = gameAccent, activeTrackColor = gameAccent, inactiveTrackColor = gameOutline)
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PlayActionCard(
                "应用内跟练", "选段、降速练习", R.drawable.ic_play_practice,
                Color(0xFF1C694D), Color(0xFFE9F8F0), Color(0xFFC6E7D6),
                ready, onPractice, Modifier.weight(1f).fillMaxHeight()
            )
            PlayActionCard(
                "弹奏录音", "弹一遍，存成琴谱", R.drawable.ic_play_record,
                Color(0xFF914918), Color(0xFFFFF1E5), Color(0xFFF2D5B9),
                recordingEnabled, onRecord, Modifier.weight(1f).fillMaxHeight()
            )
        }
    }
}

@Composable
private fun PlayActionCard(
    title: String,
    subtitle: String,
    @DrawableRes icon: Int,
    ink: Color,
    fill: Color,
    outline: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    OutlinedCard(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = fill,
            contentColor = ink,
            disabledContainerColor = fill,
            disabledContentColor = ink.copy(alpha = 0.55f)
        ),
        border = BorderStroke(1.dp, outline)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(28.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}
