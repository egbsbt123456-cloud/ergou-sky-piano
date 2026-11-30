package dev.skypiano.app.ui.library

import android.content.Context
import android.net.Uri
import dev.skypiano.app.storage.ImportedScoreStore
import dev.skypiano.app.storage.ScoreBatchItem
import dev.skypiano.app.storage.ScoreCategoryFilter
import dev.skypiano.app.storage.ScoreLibraryQuery
import dev.skypiano.app.storage.ScoreLibrarySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class ScoreLibraryUiState(
    val library: ScoreLibrarySnapshot? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val loadError: String? = null,
    val importFailures: List<ScoreBatchItem.Failed> = emptyList()
)

/** One screen-scoped owner. Call from the UI thread and use the screen's coroutine scope. */
internal class ScoreLibraryController(private val context: Context, private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow(ScoreLibraryUiState())
    val state = mutableState.asStateFlow()
    val revision = ImportedScoreStore.revision

    /** False means the selected category was removed. The caller should reload with All. */
    suspend fun load(query: ScoreLibraryQuery): Boolean {
        try {
            val library = ImportedScoreStore.snapshot(context, query)
            val category = query.category
            if (category is ScoreCategoryFilter.Category && library.categories.none { it.id == category.id }) {
                return false
            }
            mutableState.update { it.copy(library = library, loadError = null) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutableState.update { it.copy(loadError = "曲库读取失败：${error.message ?: "请重试"}") }
        }
        return true
    }

    fun select(id: String?) = runAction("选曲") {
        ImportedScoreStore.select(context, id)
        null
    }

    fun setFavorite(id: String, favorite: Boolean) = runAction("更新收藏") {
        ImportedScoreStore.setFavorite(context, id, favorite)
        null
    }

    fun renameScore(id: String, title: String) = runAction("改名") {
        ImportedScoreStore.rename(context, id, title)
        "曲名已保存"
    }

    fun deleteScore(id: String) = runAction("删除琴谱") {
        val result = ImportedScoreStore.delete(context, id)
        if (result.privateCopiesRemoved) "琴谱已删除" else "已移出曲库，应用副本未能清理"
    }

    fun assignCategory(scoreId: String, categoryId: String?) = runAction("更改分类") {
        ImportedScoreStore.setCategory(context, scoreId, categoryId)
        null
    }

    fun saveCategory(id: String?, title: String) = runAction("保存分类") {
        if (id == null) ImportedScoreStore.createCategory(context, title)
        else ImportedScoreStore.renameCategory(context, id, title)
        "分类已保存"
    }

    fun deleteCategory(id: String) = runAction("删除分类") {
        ImportedScoreStore.deleteCategory(context, id)
        "分类已删除"
    }

    fun importScores(uris: List<Uri>) {
        if (uris.isEmpty()) return
        runAction("导入") {
            val results = ImportedScoreStore.importBatch(context, uris)
            val failures = results.filterIsInstance<ScoreBatchItem.Failed>()
            mutableState.update { it.copy(importFailures = failures) }
            "导入完成：成功 ${results.size - failures.size} 首，失败 ${failures.size} 份"
        }
    }

    fun dismissImportReport() {
        mutableState.update { it.copy(importFailures = emptyList()) }
    }

    fun export(id: String, destination: Uri) = runAction("导出") {
        ImportedScoreStore.export(context, id, destination)
        "琴谱已导出"
    }

    private fun runAction(label: String, action: suspend () -> String?) {
        if (mutableState.value.busy) return
        mutableState.update { it.copy(busy = true, message = null) }
        scope.launch {
            try {
                val message = action()
                mutableState.update { it.copy(message = message) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(message = "${label}失败：${error.message ?: "请重试"}") }
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }
}
