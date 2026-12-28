package com.the1shenov.sakuta

import android.app.Application
import com.the1shenov.sakuta.backup.FullLedgerBackupService
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.data.SharedPrefsUiPreferences
import com.the1shenov.sakuta.data.UiPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SakutaApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: SakutaDatabase by lazy {
        SakutaDatabase.create(this)
    }

    val repository: LedgerRepository by lazy {
        LedgerRepository(database)
    }

    val draftStore: DraftStore by lazy {
        DraftStore(database)
    }

    val uiPreferences: UiPreferences by lazy {
        SharedPrefsUiPreferences(this)
    }

    val backupService: FullLedgerBackupService by lazy {
        FullLedgerBackupService(this, database)
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            runCatching { FullLedgerBackupService.cleanupOrphanedTempFiles(cacheDir) }
        }
    }
}
