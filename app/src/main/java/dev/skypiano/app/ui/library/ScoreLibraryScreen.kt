package dev.skypiano.app.ui.library

import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import dev.skypiano.app.R
import dev.skypiano.app.storage.*
import kotlinx.coroutines.CancellationException

private sealed interface LibraryDialog {
    data class RenameSong(val score: LibraryScore) : LibraryDialog
    data class DeleteSong(val score: LibraryScore) : LibraryDialog
    data class AssignCategory(val score: LibraryScore) : LibraryDialog
    data object ManageCategories : LibraryDialog
    data class ManageCategory(val category: ScoreCategory) : LibraryDialog
    data class EditCategory(val category: ScoreCategory?) : LibraryDialog
    data class DeleteCategory(val category: ScoreCategory) : LibraryDialog
    data class ImportReport(val failures: List<ScoreBatchItem.Failed>) : LibraryDialog
    // CLAUDE_TASK_LIBRARY_PLAYER_OVERLAY: 筛选卡片里的"分类"打开的是选分类用于筛选,
    // 与上面管理分类(新增/改名/删除)是两个独立入口,互不干扰。
    data object FilterByCategory : LibraryDialog
    data class ManageSelected(val score: LibraryScore) : LibraryDialog
}

private enum class LibraryFilterTab { ALL, FAVORITES, RECENT, CATEGORY }

private val sortLabels = mapOf(
    ScoreLibrarySort.NEWEST_FIRST to "最近导入",
    ScoreLibrarySort.OLDEST_FIRST to "最早导入",
    ScoreLibrarySort.TITLE_ASCENDING to "曲名升序",
    ScoreLibrarySort.TITLE_DESCENDING to "曲名降序",
    ScoreLibrarySort.SHORTEST_FIRST to "时长最短",
    ScoreLibrarySort.LONGEST_FIRST to "时长最长"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScoreLibraryScreen(
    builtInTitle: String,
    onViewScore: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(context, scope) { ScoreLibraryController(context.applicationContext, scope) }
    val state by controller.state.collectAsState()
    val revision by controller.revision.collectAsState()
    var keyword by rememberSaveable { mutableStateOf("") }
    var activeTab by rememberSaveable { mutableStateOf(LibraryFilterTab.ALL) }
    var categoryMode by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf(ScoreLibrarySort.NEWEST_FIRST) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val library = state.library
    var dialog by remember { mutableStateOf<LibraryDialog?>(null) }
    val busy = state.busy
    val loadError = state.loadError
    var retry by remember { mutableIntStateOf(0) }
    val categories = library?.categories.orEmpty()
    val categoryLabel = when (categoryMode) {
        "all" -> "全部"
        "none" -> "未分类"
        else -> categories.firstOrNull { it.id == categoryMode }?.title ?: "全部"
    }
    val favoritesOnly = activeTab == LibraryFilterTab.FAVORITES
    val recentOnly = activeTab == LibraryFilterTab.RECENT

    var selectedLibraryScore by remember { mutableStateOf<LibraryScore?>(null) }
    LaunchedEffect(revision) {
        try {
            val all = ImportedScoreStore.snapshot(context.applicationContext)
            selectedLibraryScore = all.scores.firstOrNull { it.id == all.selectedId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 选曲快照失败时保留上一次选曲，曲库列表仍由 controller 加载。
        }
    }

    LaunchedEffect(revision, keyword, activeTab, categoryMode, sort, retry) {
        val category = when {
            activeTab == LibraryFilterTab.CATEGORY -> when (categoryMode) {
                "all" -> ScoreCategoryFilter.All
                "none" -> ScoreCategoryFilter.Uncategorized
                else -> ScoreCategoryFilter.Category(categoryMode)
            }
            else -> ScoreCategoryFilter.All
        }
        val query = ScoreLibraryQuery(keyword, favoritesOnly, sort, category, recentOnly)
        if (!controller.load(query)) {
            activeTab = LibraryFilterTab.ALL
            categoryMode = "all"
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        controller.importScores(uris)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) controller.export(id, uri)
    }
    fun export(score: LibraryScore) {
        exportId = score.id
        val name = score.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80).ifBlank { "琴谱" }
        exporter.launch("$name.json")
    }

    val current = library
    val selectedScore = current?.scores?.firstOrNull { it.id == current.selectedId }
        ?: selectedLibraryScore?.takeIf { it.id == current?.selectedId }

    LazyColumn(
        modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        state.message?.let { item { Text(it) } }
        loadError?.let {
            item {
                Text(it, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { retry++ }, enabled = !busy) { Text("重新读取") }
            }
        }
        item {
            LibrarySearchField(
                value = keyword,
                onValueChange = { keyword = it },
                enabled = !busy
            )
        }
        item {
            ManagementCardsRow(
                enabled = !busy,
                hasSelectedScore = selectedScore != null,
                onImport = { importer.launch(arrayOf("*/*")) },
                onManageCategories = { dialog = LibraryDialog.ManageCategories },
                onManageSelected = { selectedScore?.let { dialog = LibraryDialog.ManageSelected(it) } },
                onExportSelected = { selectedScore?.let { export(it) } }
            )
        }
        item {
            LibraryFilterBar(
                categoryLabel = categoryLabel,
                activeTab = activeTab,
                enabled = !busy,
                onSelect = { tab ->
                    if (tab == LibraryFilterTab.CATEGORY) {
                        dialog = LibraryDialog.FilterByCategory
                    } else {
                        activeTab = tab
                    }
                }
            )
        }

        if (current == null) {
            if (loadError == null) item { Text("正在读取琴谱…") }
            return@LazyColumn
        }
        if (!recentOnly && current.scores.size > 1) {
            item {
                LibrarySortPanel(sort = sort, enabled = !busy, onSort = { sort = it })
            }
        }
        if (activeTab == LibraryFilterTab.ALL && builtInTitle.contains(keyword.trim(), ignoreCase = true)) item {
            val selected = current.selectedId == null
            SongSelectionCard(
                title = builtInTitle,
                subtitle = "内置曲",
                isSelected = selected,
                enabled = !busy && loadError == null,
                onSelect = {
                    if (!selected) controller.select(null)
                }
            ) {
                TextButton(enabled = !busy && loadError == null, onClick = { onViewScore(null) }) { Text("看谱") }
            }
        }
        val matchingBuiltIn = activeTab == LibraryFilterTab.ALL && builtInTitle.contains(keyword.trim(), ignoreCase = true)
        if (current.scores.isEmpty() && (keyword.isBlank() || !matchingBuiltIn)) {
            item {
                val filtered = keyword.isNotBlank() || activeTab != LibraryFilterTab.ALL
                Text(if (filtered) "没有符合条件的琴谱" else "暂时空空如也")
                if (!filtered) TextButton(
                    onClick = { importer.launch(arrayOf("*/*")) },
                    enabled = !busy
                ) { Text("导入琴谱") }
            }
        }
        items(current.scores, key = { it.id }) { score ->
            val selected = score.id == current.selectedId
            val rowEnabled = !busy && loadError == null
            val category = categories.firstOrNull { it.id == score.categoryId }?.title
            SongSelectionCard(
                title = score.title,
                subtitle = listOfNotNull(
                    "${score.noteCount} 音符", "约 ${(score.durationMs + 999) / 1000} 秒", category
                ).joinToString(" · "),
                isSelected = selected,
                enabled = rowEnabled,
                onSelect = {
                    if (!selected) controller.select(score.id)
                }
            ) {
                TextButton(enabled = rowEnabled, onClick = { onViewScore(score.id) }) { Text("看谱") }
                var menuOpen by remember { mutableStateOf(false) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FavoriteToggle(isFavorite = score.isFavorite, enabled = rowEnabled) {
                        controller.setFavorite(score.id, !score.isFavorite)
                    }
                    Box {
                        ManageEntryButton(enabled = rowEnabled, onClick = { menuOpen = true })
                        DropdownMenu(expanded = menuOpen && rowEnabled, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("改名") }, onClick = {
                                menuOpen = false
                                dialog = LibraryDialog.RenameSong(score)
                            })
                            DropdownMenuItem(text = { Text("调整分类") }, onClick = {
                                menuOpen = false
                                dialog = LibraryDialog.AssignCategory(score)
                            })
                            DropdownMenuItem(text = { Text("导出 JSON") }, onClick = {
                                menuOpen = false
                                export(score)
                            })
                            DropdownMenuItem(text = {
                                Text("删除琴谱", color = MaterialTheme.colorScheme.error)
                            }, onClick = {
                                menuOpen = false
                                dialog = LibraryDialog.DeleteSong(score)
                            })
                        }
                    }
                }
            }
        }
    }

    fun dismiss() { dialog = null }
    val importReport = state.importFailures.takeIf { it.isNotEmpty() }?.let { LibraryDialog.ImportReport(it) }
    when (val currentDialog = importReport ?: dialog) {
        is LibraryDialog.RenameSong -> NameDialog("琴谱改名", currentDialog.score.title, ::dismiss) { name ->
            dismiss()
            controller.renameScore(currentDialog.score.id, name)
        }
        is LibraryDialog.DeleteSong -> ConfirmDialog("删除琴谱", "从曲库删除「${currentDialog.score.title}」?", ::dismiss) {
            dismiss()
            controller.deleteScore(currentDialog.score.id)
        }
        is LibraryDialog.AssignCategory -> ChoiceDialog("选择分类", ::dismiss) {
            val options = listOf(null to "未分类") + categories.map { it.id to it.title }
            options.forEach { (id, title) ->
                Choice(if (currentDialog.score.categoryId == id) "$title · 已选中" else title) {
                    dismiss()
                    controller.assignCategory(currentDialog.score.id, id)
                }
            }
        }
        is LibraryDialog.ManageSelected -> ChoiceDialog("管理琴谱 · ${currentDialog.score.title}", ::dismiss) {
            Choice("改名") { dialog = LibraryDialog.RenameSong(currentDialog.score) }
            Choice("调整分类") { dialog = LibraryDialog.AssignCategory(currentDialog.score) }
            Choice("导出 JSON") { dismiss(); export(currentDialog.score) }
            Choice("删除琴谱") { dialog = LibraryDialog.DeleteSong(currentDialog.score) }
        }
        LibraryDialog.FilterByCategory -> ChoiceDialog("按分类筛选", ::dismiss) {
            Choice(if (categoryMode == "all") "全部分类 · 已选中" else "全部分类") {
                dismiss(); activeTab = LibraryFilterTab.CATEGORY; categoryMode = "all"
            }
            Choice(if (categoryMode == "none") "未分类 · 已选中" else "未分类") {
                dismiss(); activeTab = LibraryFilterTab.CATEGORY; categoryMode = "none"
            }
            categories.forEach { category ->
                Choice(if (categoryMode == category.id) "${category.title} · 已选中" else category.title) {
                    dismiss(); activeTab = LibraryFilterTab.CATEGORY; categoryMode = category.id
                }
            }
        }
        LibraryDialog.ManageCategories -> ChoiceDialog("管理分类", ::dismiss) {
            Choice("新建分类") { dialog = LibraryDialog.EditCategory(null) }
            categories.forEach { category ->
                Choice(category.title) { dialog = LibraryDialog.ManageCategory(category) }
            }
        }
        is LibraryDialog.ManageCategory -> ChoiceDialog(currentDialog.category.title, ::dismiss) {
            Choice("改名") { dialog = LibraryDialog.EditCategory(currentDialog.category) }
            Choice("删除分类") { dialog = LibraryDialog.DeleteCategory(currentDialog.category) }
        }
        is LibraryDialog.EditCategory -> NameDialog(
            if (currentDialog.category == null) "新建分类" else "分类改名",
            currentDialog.category?.title.orEmpty(), ::dismiss
        ) { name ->
            dismiss()
            controller.saveCategory(currentDialog.category?.id, name)
        }
        is LibraryDialog.DeleteCategory -> ConfirmDialog(
            "删除分类", "移除「${currentDialog.category.title}」分类,其中的琴谱会移到未分类。", ::dismiss
        ) {
            dismiss()
            controller.deleteCategory(currentDialog.category.id)
        }
        is LibraryDialog.ImportReport -> ChoiceDialog("导入失败的文件", controller::dismissImportReport) {
            currentDialog.failures.forEach {
                Text("第 ${it.index + 1} 个文件:${it.message}", Modifier.padding(vertical = 6.dp))
            }
        }
        null -> Unit
    }
}

/** 细长圆角搜索框,浅灰描边,左侧放大镜,有内容时右侧提供清空。 */
@Composable
private fun LibrarySearchField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(50),
        placeholder = { Text("搜索曲名") },
        leadingIcon = {
            Icon(painterResource(R.drawable.ic_library_search), contentDescription = null, modifier = Modifier.size(20.dp))
        },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onValueChange("") }) { Text("✕") }
            }
        },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
        )
    )
}

@Composable
private fun LibrarySortPanel(
    sort: ScoreLibrarySort,
    enabled: Boolean,
    onSort: (ScoreLibrarySort) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = expanded) { expanded = false }

    Column(Modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            enabled = enabled,
            modifier = Modifier
                .align(Alignment.Start)
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
            contentPadding = PaddingValues(start = 4.dp, end = 10.dp)
        ) {
            Icon(
                painterResource(R.drawable.ic_library_sort),
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(sortLabels.getValue(sort), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(4.dp))
            Icon(
                painterResource(R.drawable.ic_library_filter_chevron),
                contentDescription = null,
                modifier = Modifier.size(14.dp).rotate(if (expanded) 180f else 0f)
            )
        }
        if (expanded) {
            val colors = MaterialTheme.colorScheme
            val shape = RoundedCornerShape(12.dp)
            Column(
                Modifier.fillMaxWidth()
                    .clip(shape)
                    .background(colors.surface)
                    .border(1.dp, colors.outlineVariant, shape)
                    .selectableGroup()
                    .padding(vertical = 4.dp)
            ) {
                sortLabels.forEach { (order, label) ->
                    val active = order == sort
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = active,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = {
                                    onSort(order)
                                    expanded = false
                                }
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            label,
                            modifier = Modifier.weight(1f),
                            color = if (active) colors.primary else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                        if (active) {
                            Icon(
                                painterResource(R.drawable.ic_library_sort_check),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = colors.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryFilterBar(
    categoryLabel: String,
    activeTab: LibraryFilterTab,
    enabled: Boolean,
    onSelect: (LibraryFilterTab) -> Unit
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = dividerColor)
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            FilterTabCard("全部", activeTab == LibraryFilterTab.ALL, enabled, Modifier.weight(1f)) {
                onSelect(LibraryFilterTab.ALL)
            }
            FilterTabCard("收藏", activeTab == LibraryFilterTab.FAVORITES, enabled, Modifier.weight(1f)) {
                onSelect(LibraryFilterTab.FAVORITES)
            }
            FilterTabCard("最近", activeTab == LibraryFilterTab.RECENT, enabled, Modifier.weight(1f)) {
                onSelect(LibraryFilterTab.RECENT)
            }
            FilterTabCard(
                "分类",
                activeTab == LibraryFilterTab.CATEGORY,
                enabled,
                Modifier.weight(1.9f),
                categoryLabel = categoryLabel
            ) { onSelect(LibraryFilterTab.CATEGORY) }
        }
        HorizontalDivider(color = dividerColor)
    }
}

@Composable
private fun FilterTabCard(
    label: String,
    isActive: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    categoryLabel: String? = null,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val container = if (isActive) colors.primary else Color.Transparent
    val content = if (isActive) colors.onPrimary else colors.onSurfaceVariant
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { selected = isActive },
        shape = RoundedCornerShape(10.dp),
        border = if (categoryLabel != null) BorderStroke(1.dp, colors.outline) else null,
        colors = CardDefaults.cardColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container,
            disabledContentColor = content.copy(alpha = 0.55f)
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 5.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (categoryLabel != null) {
                Text(
                    categoryLabel,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    painterResource(R.drawable.ic_library_filter_chevron),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}

/** 筛选卡片下方四个等宽圆角小方框:导入/管理分类/管理/导出。 */
@Composable
private fun ManagementCardsRow(
    enabled: Boolean,
    hasSelectedScore: Boolean,
    onImport: () -> Unit,
    onManageCategories: () -> Unit,
    onManageSelected: () -> Unit,
    onExportSelected: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ManagementActionCard(R.drawable.ic_library_import, "导入", "琴谱", enabled, Modifier.weight(1f), onImport)
        ManagementActionCard(R.drawable.ic_library_categories, "管理", "分类", enabled, Modifier.weight(1f), onManageCategories)
        ManagementActionCard(R.drawable.ic_library_score, "管理", "琴谱", enabled && hasSelectedScore, Modifier.weight(1f), onManageSelected)
        ManagementActionCard(R.drawable.ic_library_export, "导出", "琴谱", enabled && hasSelectedScore, Modifier.weight(1f), onExportSelected)
    }
}

@Composable
private fun ManagementActionCard(
    @DrawableRes icon: Int,
    line1: String,
    line2: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = colors.surfaceVariant,
            contentColor = if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                modifier = Modifier.padding(bottom = 5.dp).size(36.dp).alpha(if (enabled) 1f else 0.45f),
                tint = Color.Unspecified
            )
            Text(line1, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            Text(line2, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun SongSelectionCard(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    actions: @Composable () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val elevation by animateDpAsState(if (isSelected) 4.dp else 0.dp, label = "cardElevation")
    Card(
        onClick = onSelect,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { selected = isSelected }
            .then(
                if (isSelected) Modifier.border(BorderStroke(1.5.dp, colors.primary), RoundedCornerShape(16.dp))
                else Modifier
            ),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) colors.primaryContainer else colors.surfaceVariant,
            contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isSelected) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.primary)
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(
                    title,
                    style = if (isSelected) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        else MaterialTheme.typography.titleMedium
                )
                Text(
                    if (isSelected) "$subtitle · 已选中" else subtitle,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            actions()
        }
    }
}

/** 收藏开关:直接显示在列表行上,实心/空心星区分状态,带轻量背景强调已收藏项。 */
@Composable
private fun FavoriteToggle(isFavorite: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val description = if (isFavorite) "取消收藏" else "收藏"
    val background = if (isFavorite) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    IconButton(
        enabled = enabled,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(50))
            .background(background)
            .semantics { contentDescription = description },
        onClick = onToggle
    ) {
        Text(
            if (isFavorite) "★" else "☆",
            style = MaterialTheme.typography.headlineSmall,
            color = if (isFavorite) MaterialTheme.colorScheme.primary else LocalContentColor.current
        )
    }
}

/** 管理入口:右侧紧凑的圆形"更多"按钮,点击展开既有的改名/分类/导出/删除菜单。 */
@Composable
private fun ManageEntryButton(enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        enabled = enabled,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(50))
            .semantics { contentDescription = "管理曲目" },
        onClick = onClick
    ) {
        Text("⋮", style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun ChoiceDialog(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), content = content) },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } }
    )
}

@Composable
private fun Choice(title: String, action: () -> Unit) {
    TextButton(onClick = action, modifier = Modifier.fillMaxWidth()) { Text(title) }
}

@Composable
private fun NameDialog(title: String, initial: String, close: () -> Unit, save: (String) -> Unit) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { save(name) }, enabled = name.isNotBlank()) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } }
    )
}

@Composable
private fun ConfirmDialog(title: String, body: String, close: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = confirm) { Text("删除") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } }
    )
}
