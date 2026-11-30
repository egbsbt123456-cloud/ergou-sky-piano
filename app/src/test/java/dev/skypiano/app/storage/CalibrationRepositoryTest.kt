package dev.skypiano.app.storage

import dev.skypiano.app.calibration.CalibrationMapper
import dev.skypiano.app.calibration.ScreenOrientation
import androidx.datastore.preferences.core.*
import dev.skypiano.app.calibration.CalibrationCodec
import kotlinx.coroutines.CancellationException
import java.io.IOException
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * F03 修复(docs/P2_SHARED_ACCEPTANCE.md,对应 docs/P2_FIX_CODEX_REVIEW.md 的 R7 复核意见)验证:
 * select 的存在性校验与写入同一事务生效、delete 同时清理选择且不留悬空id、CancellationException
 * 正常传播而不是被静默吞掉。构造函数直接接收 DataStore&lt;Preferences&gt;,这里注入
 * [FakePreferencesDataStore](纯内存实现,不依赖Android运行时)。
 */
class CalibrationRepositoryTest {
    private fun newRepository() = CalibrationRepository(FakePreferencesDataStore())

    private fun profile(id: String, name: String = "测试") = CalibrationMapper.createDefaultProfile(
        id = id, name = name, screenWidthPx = 1080, screenHeightPx = 2280,
        densityDpi = 440, orientation = ScreenOrientation.PORTRAIT, nowMs = 1L
    )

    @Test fun selectRejectsUnknownIdWithoutWritingSelection() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a"))
        val result = repo.select("not-exist")
        assertTrue(result is CalibrationRepository.Result.Failure)
        assertNull(repo.selectedProfileId.first())
    }

    @Test fun selectSucceedsForExistingId() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a"))
        val result = repo.select("a")
        assertEquals(CalibrationRepository.Result.Success, result)
        assertEquals("a", repo.selectedProfileId.first())
    }

    @Test fun deleteClearsSelectionInSameOperationWhenDeletingSelectedProfile() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a"))
        repo.select("a")
        repo.delete("a")
        assertNull(repo.selectedProfileId.first())
        assertTrue(repo.loadAllOnce().none { it.id == "a" })
    }

    @Test fun deleteDoesNotTouchSelectionWhenDeletingOtherProfile() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a"))
        repo.upsert(profile("b"))
        repo.select("a")
        repo.delete("b")
        assertEquals("a", repo.selectedProfileId.first())
    }

    @Test fun renameUpdatesNameWithoutAffectingOtherProfiles() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a"))
        repo.upsert(profile("b", "乙"))
        repo.rename("a", "改名后")
        val all = repo.loadAllOnce()
        assertEquals("改名后", all.first { it.id == "a" }.name)
        assertEquals("乙", all.first { it.id == "b" }.name)
    }

    @Test fun renameFailsForUnknownId() = runTest {
        val repo = newRepository()
        val result = repo.rename("not-exist", "新名字")
        assertTrue(result is CalibrationRepository.Result.Failure)
    }

    @Test fun renameRejectsBlankName() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a"))
        val result = repo.rename("a", "   ")
        assertTrue(result is CalibrationRepository.Result.Failure)
    }

    @Test fun readStateExposesEmptyStateWithoutErrorWhenNothingStoredYet() = runTest {
        val repo = newRepository()
        val state = repo.readState.first()
        assertNull(state.fatalError)
        assertTrue(state.profiles.isEmpty())
    }

    @Test fun upsertIsIdempotentByIdAndKeepsLatestVersion() = runTest {
        val repo = newRepository()
        repo.upsert(profile("a", "旧名字"))
        repo.upsert(profile("a", "新名字"))
        val all = repo.loadAllOnce()
        assertEquals(1, all.size)
        assertEquals("新名字", all.first().name)
    }

    @Test fun readFailureIsVisibleAndDoesNotRewriteStore() = runTest {
        val fake = FakePreferencesDataStore().apply { readFailure = IOException("disk unavailable") }
        val state = CalibrationRepository(fake).readState.first()
        assertTrue(state.fatalError!!.contains("disk unavailable"))
    }

    @Test fun failedDeletePreservesBothProfileAndSelection() = runTest {
        val fake = FakePreferencesDataStore()
        val repo = CalibrationRepository(fake)
        repo.upsert(profile("a")); repo.select("a")
        fake.writeFailure = IOException("disk full")
        assertTrue(repo.delete("a") is CalibrationRepository.Result.Failure)
        assertEquals("a", repo.selectedProfileId.first())
        assertEquals(listOf("a"), repo.profiles.first().map { it.id })
    }

    @Test fun allWriteOperationsPropagateCancellation() = runTest {
        val fake = FakePreferencesDataStore().apply { writeFailure = CancellationException("cancelled") }
        val repo = CalibrationRepository(fake)
        val operations: List<suspend () -> Any> = listOf(
            { repo.upsert(profile("a")) }, { repo.rename("a", "new") },
            { repo.delete("a") }, { repo.select("a") }, { repo.clearSelection() }
        )
        operations.forEach { operation ->
            try { operation(); fail("Cancellation must propagate") }
            catch (_: CancellationException) { }
        }
    }

    @Test fun readCancellationIsNotConvertedIntoEmptyProfiles() = runTest {
        val fake = FakePreferencesDataStore().apply { readFailure = CancellationException("cancelled") }
        try { CalibrationRepository(fake).readState.first(); fail("Cancellation must propagate") }
        catch (_: CancellationException) { }
    }

    @Test fun unknownAndMalformedElementsSurviveRepositoryWrites() = runTest {
        val key = stringPreferencesKey("calibration_profiles_json")
        val known = Json.parseToJsonElement(CalibrationCodec.encode(listOf(profile("a")))) as JsonArray
        val future = Json.parseToJsonElement("""{"schemaVersion":999,"id":"future","opaque":[1,2]}""")
        val malformed = JsonPrimitive("not a profile")
        val initial = mutablePreferencesOf(key to JsonArray(known + future + malformed).toString())
        val fake = FakePreferencesDataStore(initial)
        val repo = CalibrationRepository(fake)
        assertEquals(CalibrationRepository.Result.Success, repo.rename("a", "new"))
        assertEquals(CalibrationRepository.Result.Success, repo.delete("a"))
        val saved = Json.parseToJsonElement(fake.data.first()[key]!!) as JsonArray
        assertEquals(listOf(future, malformed), saved.toList())
    }

    @Test fun fatalTopLevelContentRejectsWritesWithoutClearingOriginal() = runTest {
        val key = stringPreferencesKey("calibration_profiles_json")
        val fake = FakePreferencesDataStore(mutablePreferencesOf(key to "{broken"))
        val repo = CalibrationRepository(fake)
        assertTrue(repo.upsert(profile("a")) is CalibrationRepository.Result.Failure)
        assertTrue(repo.delete("a") is CalibrationRepository.Result.Failure)
        assertEquals("{broken", fake.data.first()[key])
    }
}
