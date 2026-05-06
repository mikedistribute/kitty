package com.kitty.agent.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.kittySettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "kitty_settings",
)

@Singleton
class WakeWordSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    val alwaysListening: Flow<Boolean> = context.kittySettingsDataStore.data.map { preferences ->
        preferences[ALWAYS_LISTENING] ?: false
    }

    suspend fun setAlwaysListening(enabled: Boolean) {
        context.kittySettingsDataStore.edit { preferences ->
            preferences[ALWAYS_LISTENING] = enabled
        }
    }

    private companion object {
        val ALWAYS_LISTENING = booleanPreferencesKey("wake_word_always_listening")
    }
}
