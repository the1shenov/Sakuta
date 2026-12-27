package com.the1shenov.sakuta.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProbeEntryDao {
    @Insert
    suspend fun insert(entry: ProbeEntryEntity): Long

    @Insert
    suspend fun insertAll(entries: List<ProbeEntryEntity>)

    @Query("DELETE FROM s0_probe_entries")
    suspend fun deleteAll()

    @Query("SELECT * FROM s0_probe_entries ORDER BY id DESC")
    fun observeAll(): Flow<List<ProbeEntryEntity>>

    @Query("SELECT * FROM s0_probe_entries ORDER BY id DESC")
    suspend fun getAll(): List<ProbeEntryEntity>
}
