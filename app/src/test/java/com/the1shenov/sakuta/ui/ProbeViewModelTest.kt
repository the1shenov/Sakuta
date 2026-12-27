package com.the1shenov.sakuta.ui

import com.the1shenov.sakuta.data.ProbeEntryDao
import com.the1shenov.sakuta.data.ProbeEntryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProbeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun observeFailureShowsReadErrorAndAllowsRetry() = runTest(testDispatcher) {
        var attempt = 0
        val recoveredEntry = ProbeEntryEntity(id = 1L, amountMinor = 1700L, createdAtEpochMs = 1L)
        val dao = object : ProbeEntryDao {
            override suspend fun insert(entry: ProbeEntryEntity): Long = 1L
            override suspend fun insertAll(entries: List<ProbeEntryEntity>) = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun getAll(): List<ProbeEntryEntity> = listOf(recoveredEntry)
            override fun observeAll(): Flow<List<ProbeEntryEntity>> = flow {
                attempt += 1
                if (attempt == 1) {
                    throw IllegalStateException("Simulated SQLite read failure")
                }
                emit(listOf(recoveredEntry))
            }
        }

        val vm = ProbeViewModel(dao)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        assertEquals(EntriesLoadState.ReadError, vm.uiState.value.entriesState)

        // Input updates must still work after a read failure.
        vm.onInputChange("25,00")
        advanceUntilIdle()
        assertEquals("25,00", vm.uiState.value.input)

        // Retry reloads entries cleanly.
        vm.onRetryReadClick()
        advanceUntilIdle()
        assertEquals(EntriesLoadState.Loaded(listOf(recoveredEntry)), vm.uiState.value.entriesState)
        collector.cancel()
    }

    @Test
    fun inputUpdatesBeforeFirstDaoEmission() = runTest(testDispatcher) {
        val neverEmitted = MutableSharedFlow<List<ProbeEntryEntity>>()
        val dao = object : ProbeEntryDao {
            override suspend fun insert(entry: ProbeEntryEntity): Long = 1L
            override suspend fun insertAll(entries: List<ProbeEntryEntity>) = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun getAll(): List<ProbeEntryEntity> = emptyList()
            override fun observeAll(): Flow<List<ProbeEntryEntity>> = neverEmitted
        }

        val vm = ProbeViewModel(dao)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        assertEquals(EntriesLoadState.Loading, vm.uiState.value.entriesState)
        vm.onInputChange("17,00")
        advanceUntilIdle()
        assertEquals("17,00", vm.uiState.value.input)
        assertEquals(EntriesLoadState.Loading, vm.uiState.value.entriesState)
        collector.cancel()
    }

    @Test
    fun saveCompletionDoesNotEraseNewInput() = runTest(testDispatcher) {
        val insertGate = CompletableDeferred<Long>()
        val insertedAmounts = mutableListOf<Long>()
        val dao = object : ProbeEntryDao {
            override suspend fun insert(entry: ProbeEntryEntity): Long {
                insertedAmounts.add(entry.amountMinor)
                return insertGate.await()
            }

            override suspend fun insertAll(entries: List<ProbeEntryEntity>) = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun getAll(): List<ProbeEntryEntity> = emptyList()
            override fun observeAll(): Flow<List<ProbeEntryEntity>> = flow { emit(emptyList()) }
        }

        val vm = ProbeViewModel(dao, clockEpochMs = { 42L })
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        vm.onInputChange("17,00")
        vm.onSaveClick()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isSaving)

        // User edits input while first save is still in flight.
        vm.onInputChange("25,00")
        advanceUntilIdle()

        insertGate.complete(1L)
        advanceUntilIdle()

        assertEquals(listOf(1700L), insertedAmounts)
        assertFalse(vm.uiState.value.isSaving)
        assertEquals("25,00", vm.uiState.value.input)
        collector.cancel()
    }

    @Test
    fun cancellationDoesNotBecomeSaveFailure() = runTest(testDispatcher) {
        val dao = object : ProbeEntryDao {
            override suspend fun insert(entry: ProbeEntryEntity): Long {
                throw CancellationException("Cancelled")
            }

            override suspend fun insertAll(entries: List<ProbeEntryEntity>) = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun getAll(): List<ProbeEntryEntity> = emptyList()
            override fun observeAll(): Flow<List<ProbeEntryEntity>> = flow { emit(emptyList()) }
        }

        val vm = ProbeViewModel(dao)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        vm.onInputChange("17,00")
        vm.onSaveClick()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.uiState.value.error)
        assertEquals("17,00", vm.uiState.value.input)
        collector.cancel()
    }

    @Test
    fun failedInsertPreservesInputAndAllowsRetry() = runTest(testDispatcher) {
        var shouldFail = true
        val saved = mutableListOf<Long>()
        val dao = object : ProbeEntryDao {
            override suspend fun insert(entry: ProbeEntryEntity): Long {
                if (shouldFail) throw IllegalStateException("Disk full")
                saved.add(entry.amountMinor)
                return 1L
            }

            override suspend fun insertAll(entries: List<ProbeEntryEntity>) = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun getAll(): List<ProbeEntryEntity> = emptyList()
            override fun observeAll(): Flow<List<ProbeEntryEntity>> = flow { emit(emptyList()) }
        }

        val vm = ProbeViewModel(dao)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        vm.onInputChange("17,00")
        vm.onSaveClick()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSaving)
        assertEquals(ProbeInputError.SaveFailed, vm.uiState.value.error)
        assertEquals("17,00", vm.uiState.value.input)

        shouldFail = false
        vm.onSaveClick()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.uiState.value.error)
        assertEquals("", vm.uiState.value.input)
        assertEquals(listOf(1700L), saved)
        collector.cancel()
    }
}
