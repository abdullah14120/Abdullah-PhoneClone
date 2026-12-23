package com.abdullah.phoneclone.core.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.phoneCloneDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "phone_clone_preferences"
)

data class UserPrefs(
    val isDarkTheme: Boolean = true,
    val connectionModeName: String = "WIFI",
    val skipExistingDuplicates: Boolean = true,
    val previousDefaultSmsPackage: String? = null,
    val pendingRestoreSmsApp: Boolean = false
)

class AppPreferences(context: Context) {

    private val dataStore = context.applicationContext.phoneCloneDataStore

    val prefsFlow: Flow<UserPrefs> = dataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            UserPrefs(
                isDarkTheme = prefs[KEY_DARK_THEME] ?: true,
                connectionModeName = prefs[KEY_CONNECTION_MODE] ?: "WIFI",
                skipExistingDuplicates = prefs[KEY_SKIP_DUPLICATES] ?: true,
                previousDefaultSmsPackage = prefs[KEY_PREV_SMS_PKG]?.takeIf { it.isNotBlank() },
                pendingRestoreSmsApp = prefs[KEY_PENDING_SMS_RESTORE] ?: false
            )
        }

    suspend fun setDarkTheme(enabled: Boolean) {
        dataStore.edit { it[KEY_DARK_THEME] = enabled }
    }

    suspend fun setConnectionMode(modeName: String) {
        dataStore.edit { it[KEY_CONNECTION_MODE] = modeName }
    }

    suspend fun setSkipDuplicates(enabled: Boolean) {
        dataStore.edit { it[KEY_SKIP_DUPLICATES] = enabled }
    }

    suspend fun savePreviousDefaultSmsPackage(packageName: String) {
        dataStore.edit {
            it[KEY_PREV_SMS_PKG] = packageName
            it[KEY_PENDING_SMS_RESTORE] = true
        }
    }

    suspend fun setPendingRestoreSmsApp(pending: Boolean) {
        dataStore.edit { it[KEY_PENDING_SMS_RESTORE] = pending }
    }

    companion object {
        private val KEY_DARK_THEME = booleanPreferencesKey("is_dark_theme")
        private val KEY_CONNECTION_MODE = stringPreferencesKey("connection_mode")
        private val KEY_SKIP_DUPLICATES = booleanPreferencesKey("skip_duplicates")
        private val KEY_PREV_SMS_PKG = stringPreferencesKey("previous_sms_package")
        private val KEY_PENDING_SMS_RESTORE = booleanPreferencesKey("pending_sms_restore")
    }
}
