package com.the1shenov.sakuta.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProbeEntryDaoAndroidTest {

    @Test
    fun insertAndRead1700TyiynPersistsAcrossReopen() = runTest {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "sakuta-s0-instrumented.db"
        context.deleteDatabase(dbName)

        val db1 = Room.databaseBuilder(context, SakutaDatabase::class.java, dbName).build()
        try {
            db1.probeEntryDao().insert(
                ProbeEntryEntity(amountMinor = 1700L, createdAtEpochMs = 1_700_000_000_000L),
            )
        } finally {
            db1.close()
        }

        val db2 = Room.databaseBuilder(context, SakutaDatabase::class.java, dbName).build()
        try {
            val rows = db2.probeEntryDao().getAll()
            assertEquals(1, rows.size)
            assertEquals(1700L, rows.first().amountMinor)
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }
}
