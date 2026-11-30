package dev.skypiano.app.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface ScoreBatchItem {
    val index: Int

    data class Imported(override val index: Int, val score: LibraryScore) : ScoreBatchItem
    data class Failed(override val index: Int, val message: String) : ScoreBatchItem
}

/** One item at a time. Successful writes stay committed if another item fails or the batch is cancelled. */
internal suspend fun runScoreBatch(
    count: Int,
    importAt: suspend (Int) -> LibraryScore
): List<ScoreBatchItem> = buildList {
    repeat(count) { index ->
        currentCoroutineContext().ensureActive()
        val item = try {
            ScoreBatchItem.Imported(index, importAt(index))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ScoreBatchItem.Failed(index, error.message ?: "无法导入琴谱")
        }
        add(item)
    }
}
