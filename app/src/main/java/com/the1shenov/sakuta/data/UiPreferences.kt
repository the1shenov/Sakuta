package com.the1shenov.sakuta.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight local UI preferences (outside the Room ledger schema) for display-only toggles
 * such as balance masking (eye icon on Home).
 */
interface UiPreferences {
    fun isBalanceHidden(): Boolean
    fun setBalanceHidden(hidden: Boolean)
}

class SharedPrefsUiPreferences(context: Context) : UiPreferences {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun isBalanceHidden(): Boolean = prefs.getBoolean(KEY_HIDE_BALANCES, false)

    override fun setBalanceHidden(hidden: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_BALANCES, hidden).apply()
    }

    companion object {
        private const val PREFS_NAME = "sakuta_ui_prefs"
        private const val KEY_HIDE_BALANCES = "hide_balances"
    }
}

class InMemoryUiPreferences(initialHidden: Boolean = false) : UiPreferences {
    private var hidden: Boolean = initialHidden
    override fun isBalanceHidden(): Boolean = hidden
    override fun setBalanceHidden(hidden: Boolean) {
        this.hidden = hidden
    }
}
