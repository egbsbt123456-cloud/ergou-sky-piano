package dev.skypiano.app.ui.calibration

import android.content.res.Configuration
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import dev.skypiano.app.overlay.OverlayPermission
import dev.skypiano.app.overlay.OverlayService
import dev.skypiano.app.overlay.CalibrationEditPhase
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import dev.skypiano.app.ui.theme.skyPianoLightColors
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skypiano.app.calibration.*
import dev.skypiano.app.storage.CalibrationRepository
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * 校准配置的管理与编辑入口;只操作 calibration/storage 包,不接触 PlaybackEngine 或悬浮窗,
 * 与 TouchTestActivity、OverlayService 完全解耦——TouchTestActivity 只在需要时读取仓库里
 * 选中的配置并映射成 KeyLayout,不依赖本 Activity 是否打开。
 *
 * R6 修复(docs/P2_CODEX_REVIEW.md):旧版本每次拖动/缩放都从 `repository.profiles.collectAsState()`
 * 读一份(这是异步从 DataStore Flow 收集来的,可能滞后),算出完整的 next 再异步 upsert;
 * 连续的拖动事件很可能都基于同一份旧值,等于后面的增量被前面的覆盖。现在改为维护一份
 * [draft](内存态,随手势同步更新,显示与命中测试都读它),只有在 [persistDraft] 被显式调用
 * (松手时节流持久化 + 点"保存"按钮)时才写入仓库,且写入时机对 draft 本身不会再丢失——
 * 因为 draft 的每一次 mutate 都是同步的 state 更新,不依赖任何异步 Flow 快照。
 *
 * R7 修复:upsert/rename/select 失败时在 errorText 里呈现,且新建失败后不会继续 select 一个
 * 不存在的 id(select 本身现在也会校验 id 存在性,呼应 Repository 的改动)。
 *
 * F02 修复(docs/P2_SHARED_ACCEPTANCE.md,对应 R6):
 * - 同一个已选中的配置改名(id不变,仅name变化)时,原来的draft同步逻辑只在selectedId或id列表变化时
 *   刷新,不会感知到"同id但name变了"这种情况,导致下次保存可能把旧名字写回去覆盖掉刚才的改名。现在
 *   单独追踪仓库侧的最新name,一旦变化立即同步到draft.name,但不触碰draft正在编辑的几何字段。
 * - 引入 [CoalescingSaveScheduler] 合并连续的保存请求,避免拖动风暴下并发启动大量persistDraft协程。
 */
class CalibrationActivity : ComponentActivity() {
    private lateinit var repository: CalibrationRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        repository = CalibrationRepository.create(applicationContext)
        val (screenWidth, screenHeight) = currentScreenSize()
        val orientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT
        val densityDpi = resources.displayMetrics.densityDpi

        setContent {
            val colors = skyPianoLightColors()
            val scope = rememberCoroutineScope()
            val readState by repository.readState.collectAsState(
                initial = CalibrationRepository.ReadState(emptyList(), 0, 0, null)
            )
            val profiles = readState.profiles
            val selectedId by repository.selectedProfileId.collectAsState(initial = null)
            var errorText by remember { mutableStateOf<String?>(null) }
            var saveFeedback by remember { mutableStateOf<String?>(null) }

            val saveScheduler = remember { CoalescingSaveScheduler(scope) }
            val editPhase by OverlayService.editGate.phase.collectAsState()
            val overlayEditing = editPhase != CalibrationEditPhase.CLOSED
            var refreshAfterOverlay by remember { mutableStateOf(false) }
            // R6:内存态草稿,随手势/按钮同步更新;只有 persistDraft() 才写回仓库。
            var draft by remember { mutableStateOf<CalibrationProfile?>(null) }
            // 选中的配置变化时(而不是每次 profiles 列表刷新)才用仓库值重置草稿,
            // 避免持久化成功后 Flow 回推的新值把用户正在编辑的草稿打断。
            LaunchedEffect(selectedId, profiles.map { it.id }) {
                val fromRepo = profiles.firstOrNull { it.id == selectedId }
                if (fromRepo != null && draft?.id != fromRepo.id) draft = fromRepo
                if (fromRepo == null) draft = null
            }

            // F02 修复:同一个已选中的配置如果改名(id不变,仅name变化),上面那个LaunchedEffect不会
            // 触发(selectedId和id列表都没变),draft.name可能仍是改名前的旧值。这里单独追踪仓库侧
            // 真实持久化的name,一旦变化立即同步到draft.name,不触碰draft正在编辑的几何字段
            // (activeArea/basePoints/keyOffsets),避免覆盖用户正在做的手势/缩放草稿。
            val repoName = profiles.firstOrNull { it.id == selectedId }?.name
            LaunchedEffect(repoName) {
                if (repoName != null && draft != null && draft?.name != repoName) {
                    draft = draft?.copy(name = repoName)
                }
            }

            LaunchedEffect(overlayEditing) {
                if(!overlayEditing && refreshAfterOverlay) {
                    draft=repository.loadAllOnce().firstOrNull { it.id==selectedId }
                    refreshAfterOverlay=false
                }
            }

            readState.fatalError?.let {
                errorText = "本地存储读取失败,文件可能已损坏,不会清空原内容:$it"
            }

            suspend fun persistDraft() {
                val target = draft ?: return
                when (val result = repository.upsert(target)) {
                    is CalibrationRepository.Result.Failure -> { errorText = result.message; saveFeedback = null }
                    CalibrationRepository.Result.Success -> { errorText = null; saveFeedback = "已保存" }
                }
            }

            fun mutateDraft(transform: (CalibrationProfile) -> CalibrationProfile) {
                val target = draft ?: return
                draft = transform(target).copy(updatedAtMs = System.currentTimeMillis())
                saveFeedback = null
                // F02:用CoalescingSaveScheduler合并连续的保存请求,拖动风暴下只有最后一次真正落盘,
                // 避免并发启动大量persistDraft协程,同时仍保证写入的是触发时刻最新的draft。
                saveScheduler.schedule { persistDraft() }
            }

            MaterialTheme(colorScheme = colors) {
                Scaffold { insets ->
                    Column(Modifier.fillMaxSize().padding(insets).padding(12.dp)) {
                        if (readState.skippedFutureSchema > 0 || readState.skippedCorrupted > 0) {
                            androidx.compose.material3.Text(
                                "检测到 ${readState.skippedFutureSchema} 条未来版本配置、" +
                                    "${readState.skippedCorrupted} 条损坏配置,已原样保留在存储中但不在此列表显示。",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        CalibrationProfileList(
                            profiles = profiles,
                            selectedId = selectedId,
                            onSelect = { id -> scope.launch {
                                when (val result = repository.select(id)) {
                                    is CalibrationRepository.Result.Failure -> errorText = result.message
                                    CalibrationRepository.Result.Success -> errorText = null
                                }
                            } },
                            onRename = { id, name -> scope.launch {
                                when (val result = repository.rename(id, name)) {
                                    is CalibrationRepository.Result.Failure -> errorText = result.message
                                    CalibrationRepository.Result.Success -> errorText = null
                                }
                            } },
                            onDelete = { id -> scope.launch {
                                when (val result = repository.delete(id)) {
                                    is CalibrationRepository.Result.Failure -> errorText = result.message
                                    CalibrationRepository.Result.Success -> errorText = null
                                }
                            } },
                            onCreate = {
                                val fresh = CalibrationMapper.createDefaultProfile(
                                    id = UUID.randomUUID().toString(),
                                    name = "配置${profiles.size + 1}",
                                    screenWidthPx = screenWidth,
                                    screenHeightPx = screenHeight,
                                    densityDpi = densityDpi,
                                    orientation = orientation,
                                    nowMs = System.currentTimeMillis()
                                )
                                scope.launch {
                                    // R7:新建失败就不要继续 select 一个还没真正写进去的 id。
                                    when (val result = repository.upsert(fresh)) {
                                        is CalibrationRepository.Result.Failure -> errorText = result.message
                                        CalibrationRepository.Result.Success -> {
                                            errorText = null
                                            when (val selectResult = repository.select(fresh.id)) {
                                                is CalibrationRepository.Result.Failure -> errorText = selectResult.message
                                                CalibrationRepository.Result.Success -> {}
                                            }
                                        }
                                    }
                                }
                            }
                        )
                        errorText?.let {
                            androidx.compose.material3.Text(it, color = MaterialTheme.colorScheme.error)
                        }
                        Button(enabled=draft!=null && !overlayEditing, onClick={ scope.launch {
                            if(!OverlayPermission.hasOverlayPermission(this@CalibrationActivity)) {
                                startActivity(OverlayPermission.buildPermissionSettingsIntent(this@CalibrationActivity))
                                return@launch
                            }
                            saveScheduler.cancelAndJoin()
                            val target=draft ?: return@launch
                            when(val result=repository.upsert(target)) {
                                is CalibrationRepository.Result.Failure -> errorText=result.message
                                CalibrationRepository.Result.Success -> {
                                    refreshAfterOverlay=OverlayService.requestEdit(this@CalibrationActivity,target.id)
                                    if(!refreshAfterOverlay) errorText="无法进入悬浮校准，请检查权限或关闭已有编辑窗口"
                                }
                            }
                        } }) { Text(if(overlayEditing) "悬浮校准中" else "在屏幕上悬浮校准") }
                        CalibrationEditorScreen(
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            densityDpi = densityDpi,
                            orientation = orientation,
                            profile = if(overlayEditing) null else draft,
                            onTranslate = { dx, dy -> mutateDraft { CalibrationMapper.translate(it, dx, dy) } },
                            onScale = { sx, sy -> mutateDraft { CalibrationMapper.scale(it, sx, sy) } },
                            onNudge = { key, dnx, dny -> mutateDraft { CalibrationMapper.nudgeKey(it, key, dnx, dny) } },
                            onResetKey = { key -> mutateDraft { CalibrationMapper.resetKey(it, key) } },
                            onResetAll = { mutateDraft { CalibrationMapper.resetAll(it) } },
                            onSave = { saveScheduler.schedule { persistDraft() } },
                            saveFeedback = saveFeedback
                        )
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun currentScreenSize(): Pair<Int, Int> {
        val manager = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            manager.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics = DisplayMetrics()
            manager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }
}
