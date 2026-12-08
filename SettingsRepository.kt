package com.amine.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.amine.app.data.model.ApiFormat
import com.amine.app.data.model.ApiSettings
import com.amine.app.data.model.DEFAULT_MAX_TOKENS
import com.amine.app.data.model.DEFAULT_MODEL
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "amine_settings")

/** حفظ إعدادات الـ API محلياً على الجهاز (DataStore). */
class SettingsRepository(context: Context) {

    private val store = context.applicationContext.settingsStore

    private object Keys {
        val API_KEY = stringPreferencesKey("api_key")
        val MODEL = stringPreferencesKey("model")
        val ENDPOINT = stringPreferencesKey("endpoint")
        val FORMAT = stringPreferencesKey("format")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
    }

    val settings: Flow<ApiSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            val format = runCatching { ApiFormat.valueOf(p[Keys.FORMAT] ?: "") }
                .getOrDefault(ApiFormat.ANTHROPIC)
            ApiSettings(
                apiKey = p[Keys.API_KEY] ?: "",
                model = p[Keys.MODEL] ?: DEFAULT_MODEL,
                endpoint = p[Keys.ENDPOINT] ?: format.defaultEndpoint,
                format = format,
                maxTokens = p[Keys.MAX_TOKENS] ?: DEFAULT_MAX_TOKENS
            )
        }

    suspend fun current(): ApiSettings = settings.first()

    suspend fun save(s: ApiSettings) {
        store.edit { p ->
            p[Keys.API_KEY] = s.apiKey
            p[Keys.MODEL] = s.model
            p[Keys.ENDPOINT] = s.endpoint
            p[Keys.FORMAT] = s.format.name
            p[Keys.MAX_TOKENS] = s.maxTokens
        }
    }
}
