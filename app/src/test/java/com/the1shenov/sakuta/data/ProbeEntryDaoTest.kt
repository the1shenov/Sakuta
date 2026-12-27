package com.the1shenov.sakuta.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProbeEntryDaoTest {

    @Test
    fun insertAndRead1700TyiynPersistsAcrossDatabaseReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "sakuta-s0-test.db"
        context.deleteDatabase(dbName)

        val db1 = Room.databaseBuilder(context, SakutaDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            val insertedId = db1.probeEntryDao().insert(
                ProbeEntryEntity(amountMinor = 1700L, createdAtEpochMs = 1_700_000_000_000L),
            )
            assertEquals(1L, insertedId)
            val observed = db1.probeEntryDao().observeAll().first()
            assertEquals(1, observed.size)
            assertEquals(1700L, observed.first().amountMinor)
        } finally {
            db1.close()
        }

        // Simulate app restart by opening a fresh RoomDatabase instance against the same file.
        val db2 = Room.databaseBuilder(context, SakutaDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            val loaded = db2.probeEntryDao().getAll()
            assertEquals(1, loaded.size)
            assertEquals(1700L, loaded.first().amountMinor)
            assertEquals(1_700_000_000_000L, loaded.first().createdAtEpochMs)
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }
}
