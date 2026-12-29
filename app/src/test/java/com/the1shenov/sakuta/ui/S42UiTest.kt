package com.the1shenov.sakuta.ui

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.domain.Account
import com.the1shenov.sakuta.domain.AccountKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.Executor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorWriteRaceTest {
    @Test
    fun closeOrCancelDuringSaveCannotRecreateDraftOrReplaceEditor() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val direct = Executor { it.run() }
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), SakutaDatabase::class.java)
            .allowMainThreadQueries().setTransactionExecutor(direct).setQueryExecutor(direct).build()
        try {
            runTest(dispatcher) {
                val repo = LedgerRepository(db)
                val store = DraftStore(db)
                val date = LocalDate.of(2026, 4, 1)
                val bank = Account("bank", "MBANK", AccountKind.MBANK, openingMinor = 0L, openingOn = date)
                repo.createAccount("create", bank, repo.getDatasetMeta().generation)
                val vm = OperationEditorViewModel(repo, store, SavedStateHandle()) { date }
                vm.openNew(bank.id)
                advanceUntilIdle()
                vm.onAmountChange("17")
                var closed = false
                vm.submit()
                vm.onExplicitClose { closed = true }
                vm.onAmountChange("19")
                assertTrue(vm.state.value.isSaving)
                advanceUntilIdle()
                assertNull(store.findLatestDraft())
                val id = requireNotNull(vm.state.value.savedOperationId)
                vm.openForEdit(id)
                advanceUntilIdle()
                vm.onNoteChange("Изменено")
                vm.submit()
                vm.onExplicitClose { closed = true }
                vm.cancelEditingOperation()
                vm.openNew(bank.id)
                assertTrue(vm.state.value.isSaving)
                advanceUntilIdle()
                assertFalse(closed)
                assertEquals(id, vm.state.value.savedOperationId)
                val snapshot = repo.readLedgerSnapshot()
                assertEquals("Изменено", snapshot.operations.single().note)
                assertFalse(snapshot.operations.single().cancelled)
                assertEquals(-1700L, snapshot.postings.single().signedMinor)
                assertNull(store.findLatestDraft())
            }
        } finally {
            db.close()
            Dispatchers.resetMain()
        }
    }
}
