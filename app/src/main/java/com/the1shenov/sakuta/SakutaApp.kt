package com.the1shenov.sakuta

import android.app.Application
import com.the1shenov.sakuta.backup.FullLedgerBackupService
import com.the1shenov.sakuta.data.DraftStore
import com.the1shenov.sakuta.data.LedgerRepository
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.data.SharedPrefsUiPreferences
import com.the1shenov.sakuta.data.UiPreferences

class SakutaApp : Application() {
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
}
