package dev.skypiano.app.ui.calibration

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import dev.skypiano.app.calibration.*
import kotlin.math.hypot
import kotlin.math.min

/**
 * 在应用内编辑校准配置的 Compose 界面(与"系统悬浮控制"是两个不同的呈现层,
 * 真正的编辑——拖动/缩放/单键微调——都发生在这里;悬浮窗只负责播放时展示只读参考框)。
 *
 * [screenWidthPx]/[screenHeightPx]/[densityDpi]/[orientation] 必须是调用方实际测得的
 * 当前屏幕状态,用来在创建新配置、以及用 CalibrationMapper.matchesScreen 判断旧配置是否仍适用。
 *
 * R2 修复(docs/P2_CODEX_REVIEW.md):旧版本的 Canvas 只占按钮/列表下方的一部分控件空间,
 * 但绘制/命中/拖动都直接拿 profile.activeArea 的全屏像素值当作 Canvas 局部坐标使用——
 * 如果配置的屏幕尺寸比预览画布大(几乎总是如此,因为预览画布远小于真实屏幕),
 * 点会落在画布可见范围外,拖动量也没有按比例还原成屏幕像素。现在统一在 [CalibrationCanvas]
 * 内部维护一个"屏幕像素 -> 画布本地像素"的仿射变换(等比缩放 + 居中偏移),
 * 绘制、命中测试、拖动量换算全部复用同一套变换的正反向函数。
 *
 * R6 修复:旧版本每次拖动都从 Activity 已经 collectAsState 出来的 profiles 里取一份,
 * 算出完整的 next 再异步 upsert;连续的拖动事件可能都基于同一份旧值,写入是异步的,
 * DataStore 事务里也没有重新执行那次计算,等于"旧快照覆盖新快照"。现在改为:拖动过程中
 * 只更新内存里的 [profile] 草稿(由调用方用 remember 维护并立即重绘/重新命中),
 * 只有松手或点"保存"时才真正调用 upsert 持久化——详见 CalibrationActivity 里的用法。
 */
@Composable
fun CalibrationEditorScreen(
    screenWidthPx: Int,
    screenHeightPx: Int,
    densityDpi: Int,
    orientation: ScreenOrientation,
    profile: CalibrationProfile?,
    onTranslate: (dxPx: Float, dyPx: Float) -> Unit,
    onScale: (scaleX: Float, scaleY: Float) -> Unit,
    onNudge: (key: Int, dnx: Float, dny: Float) -> Unit,
    onResetKey: (key: Int) -> Unit,
    onResetAll: () -> Unit,
    onSave: () -> Unit,
    saveFeedback: String? = null
) {
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("校准编辑", style = MaterialTheme.typography.titleLarge)
        if (profile == null) {
            Text("请先选择或新建一套适用于当前屏幕的校准配置。")
            return@Column
        }
        val screenMismatch = !CalibrationMapper.matchesScreen(profile, screenWidthPx, screenHeightPx, orientation)
        if (screenMismatch) {
            Text(
                "当前屏幕(${screenWidthPx}x${screenHeightPx},密度$densityDpi,$orientation)与该配置记录的屏幕状态不一致," +
                    "继续编辑前请先重新确认或重新校准,不能直接复用旧坐标。",
                color = MaterialTheme.colorScheme.error
            )
        }
        val mappingIssue = CalibrationMapper.validateForMapping(profile)
        if (mappingIssue != null) Text("警告:$mappingIssue", color = MaterialTheme.colorScheme.error)
        saveFeedback?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF14161C))
        ) {
            CalibrationCanvas(
                profile = profile,
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx,
                onTranslate = onTranslate,
                onNudge = onNudge
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { onScale(1.05f, 1.0f) }) { Text("宽+") }
            Button(onClick = { onScale(0.95f, 1.0f) }) { Text("宽-") }
            Button(onClick = { onScale(1.0f, 1.05f) }) { Text("高+") }
            Button(onClick = { onScale(1.0f, 0.95f) }) { Text("高-") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { onScale(1.05f, 1.05f) }) { Text("等比放大") }
            Button(onClick = { onScale(0.95f, 0.95f) }) { Text("等比缩小") }
            OutlinedButton(onClick = onResetAll) { Text("重置全部") }
            Button(onClick = onSave) { Text("保存") }
        }
    }
}

/**
 * 半透明可交互的15点校准框:拖动空白区域整体移动;拖动某个编号点做单键微调。
 *
 * 内部维护屏幕像素 <-> 画布本地像素的仿射变换:
 * - scale = min(canvasWidthPx / screenWidthPx, canvasHeightPx / screenHeightPx),保持宽高比,
 *   避免拉伸失真;
 * - offsetX/offsetY 把缩放后的内容在画布里居中;
 * - toCanvas(screenPx) = screenPx * scale + offset;toScreenDelta(canvasDelta) = canvasDelta / scale
 *   (增量换算不需要减偏移,偏移在差值计算里会自然抵消)。
 * 绘制、命中测试(onDragStart 的最近点搜索)、拖动量换算(onNudge/onTranslate 的回调参数)
 * 全部复用这一套变换,不再把屏幕像素直接当画布局部坐标使用。
 */
@Composable
private fun CalibrationCanvas(
    profile: CalibrationProfile,
    screenWidthPx: Int,
    screenHeightPx: Int,
    onTranslate: (Float, Float) -> Unit,
    onNudge: (Int, Float, Float) -> Unit
) {
    var draggingKey by remember(profile.id) { mutableStateOf<Int?>(null) }
    var canvasWidthPx by remember { mutableStateOf(1f) }
    var canvasHeightPx by remember { mutableStateOf(1f) }

    val latestProfile by rememberUpdatedState(profile)
    val scale = remember(canvasWidthPx, canvasHeightPx, screenWidthPx, screenHeightPx) {
        min(canvasWidthPx / screenWidthPx, canvasHeightPx / screenHeightPx).coerceAtLeast(0.0001f)
    }
    val offsetX = remember(canvasWidthPx, scale, screenWidthPx) { (canvasWidthPx - screenWidthPx * scale) / 2f }
    val offsetY = remember(canvasHeightPx, scale, screenHeightPx) { (canvasHeightPx - screenHeightPx * scale) / 2f }

    Canvas(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                canvasWidthPx = size.width.toFloat().coerceAtLeast(1f)
                canvasHeightPx = size.height.toFloat().coerceAtLeast(1f)
            }
            .pointerInput(profile.id, scale, offsetX, offsetY) {
                // 命中半径用屏幕像素表达(与业务含义一致,比如"28px 命中圈"),换算成画布像素再比较。
                val hitRadiusScreenPx = 28f
                val hitRadiusCanvasPx = hitRadiusScreenPx * scale
                detectDragGestures(
                    onDragStart = { start ->
                        // F02 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R6):这个pointerInput的key只包含
                        // profile.id/scale/offsetX/offsetY,同一id内手势协程不会重启,若直接引用参数
                        // `profile` 会捕获闭包创建时的旧值。用rememberUpdatedState包一层,保证每次手势
                        // 回调读取到的都是组合最新一次重组时的profile,不会沿用过期几何。
                        val area = latestProfile.activeArea
                        val resolved = CalibrationMapper.resolvePoints(latestProfile)
                        val hit = resolved.minByOrNull { point ->
                            val screenX = area.left + point.nx * area.width
                            val screenY = area.top + point.ny * area.height
                            val canvasX = screenX * scale + offsetX
                            val canvasY = screenY * scale + offsetY
                            hypot((canvasX - start.x).toDouble(), (canvasY - start.y).toDouble())
                        }
                        draggingKey = hit?.takeIf { point ->
                            val screenX = area.left + point.nx * area.width
                            val screenY = area.top + point.ny * area.height
                            val canvasX = screenX * scale + offsetX
                            val canvasY = screenY * scale + offsetY
                            hypot((canvasX - start.x).toDouble(), (canvasY - start.y).toDouble()) <= hitRadiusCanvasPx
                        }?.key
                    },
                    onDragEnd = { draggingKey = null },
                    onDragCancel = { draggingKey = null }
                ) { change, dragAmount ->
                    change.consume()
                    // 画布像素增量换算回屏幕像素增量:除以 scale(偏移在差值里自然抵消)。
                    val screenDx = dragAmount.x / scale
                    val screenDy = dragAmount.y / scale
                    val area = latestProfile.activeArea
                    val key = draggingKey
                    if (key != null) {
                        onNudge(key, screenDx / area.width, screenDy / area.height)
                    } else {
                        onTranslate(screenDx, screenDy)
                    }
                }
            }
    ) {
        fun toCanvasX(screenX: Float) = screenX * scale + offsetX
        fun toCanvasY(screenY: Float) = screenY * scale + offsetY

        val area = profile.activeArea
        drawRect(
            color = Color(0x66FFC400),
            topLeft = Offset(toCanvasX(area.left), toCanvasY(area.top)),
            size = androidx.compose.ui.geometry.Size(area.width * scale, area.height * scale),
            style = Stroke(width = 3f)
        )
        CalibrationMapper.resolvePoints(profile).forEach { point ->
            val screenX = area.left + point.nx * area.width
            val screenY = area.top + point.ny * area.height
            val cx = toCanvasX(screenX)
            val cy = toCanvasY(screenY)
            drawCircle(
                color = if (point.clamped) Color(0xFFFF5252) else Color(0xB3FFC400),
                radius = 18f,
                center = Offset(cx, cy)
            )
            // 显示15个编号,方便用户对照哪个点是哪个键。
            drawContext.canvas.nativeCanvas.apply {
                val paint = android.graphics.Paint().apply {
                    color = android.graphics.Color.WHITE
                    textSize = 22f
                    textAlign = android.graphics.Paint.Align.CENTER
                    isAntiAlias = true
                }
                drawText(point.key.toString(), cx, cy - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
    }
}

/** 配置列表:新增/选择/重命名/删除,供 CalibrationActivity 组合使用。 */
@Composable
fun CalibrationProfileList(
    profiles: List<CalibrationProfile>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onCreate: () -> Unit
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("校准配置", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onCreate) { Text("新建") }
        }
        LazyColumn(Modifier.heightIn(max = 180.dp)) {
            items(profiles, key = { it.id }) { profile ->
                var renaming by remember(profile.id) { mutableStateOf(false) }
                var draft by remember(profile.id) { mutableStateOf(profile.name) }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (renaming) {
                        OutlinedTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f))
                        Button(onClick = { onRename(profile.id, draft); renaming = false }) { Text("确定") }
                    } else {
                        FilterChip(
                            selected = profile.id == selectedId,
                            onClick = { onSelect(profile.id) },
                            label = { Text(profile.name) }
                        )
                        OutlinedButton(onClick = { renaming = true }) { Text("改名") }
                        OutlinedButton(onClick = { onDelete(profile.id) }) { Text("删除") }
                    }
                }
            }
        }
    }
}
