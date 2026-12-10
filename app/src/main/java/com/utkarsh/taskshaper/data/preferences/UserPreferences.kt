package com.utkarsh.taskshaper.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "taskshaper_prefs")

enum class AppThemeMode {
    SYSTEM, LIGHT, DARK
}

enum class CalendarDisplayMode {
    HEATMAP, PRODUCTIVITY
}

class UserPreferences(private val context: Context) {

    companion object {
        val KEY_THEME = stringPreferencesKey("app_theme")
        val KEY_CAL_MODE = stringPreferencesKey("calendar_mode")
    }

    val themeModeFlow: Flow<AppThemeMode> = context.dataStore.data.map { preferences ->
        val name = preferences[KEY_THEME] ?: AppThemeMode.SYSTEM.name
        try {
            AppThemeMode.valueOf(name)
        } catch (_: Exception) {
            AppThemeMode.SYSTEM
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { preferences ->
            preferences[KEY_THEME] = mode.name
        }
    }

    val calendarModeFlow: Flow<CalendarDisplayMode> = context.dataStore.data.map { preferences ->
        val name = preferences[KEY_CAL_MODE] ?: CalendarDisplayMode.HEATMAP.name
        try {
            CalendarDisplayMode.valueOf(name)
        } catch (_: Exception) {
            CalendarDisplayMode.HEATMAP
        }
    }

    suspend fun setCalendarMode(mode: CalendarDisplayMode) {
        context.dataStore.edit { preferences ->
            preferences[KEY_CAL_MODE] = mode.name
        }
    }
}
