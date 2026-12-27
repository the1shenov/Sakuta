package com.the1shenov.sakuta.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ProbeEntryEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class SakutaDatabase : RoomDatabase() {
    abstract fun probeEntryDao(): ProbeEntryDao

    companion object {
        const val DB_NAME = "sakuta.db"

        fun create(context: Context): SakutaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                SakutaDatabase::class.java,
                DB_NAME,
            ).build()
    }
}
