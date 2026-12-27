package com.the1shenov.sakuta

import android.app.Application
import com.the1shenov.sakuta.data.SakutaDatabase

class SakutaApp : Application() {
    val database: SakutaDatabase by lazy {
        SakutaDatabase.create(this)
    }
}
