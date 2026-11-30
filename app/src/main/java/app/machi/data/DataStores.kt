package app.machi.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore

/*
 * One DataStore per file and per process. The car service and the phone UI run in the
 * same process, so settings, cache and diagnostics are shared between them.
 */

val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")
val Context.weatherDataStore: DataStore<Preferences> by preferencesDataStore(name = "weather_cache")
val Context.diagnosticsDataStore: DataStore<Preferences> by preferencesDataStore(name = "diagnostics")
val Context.debugDataStore: DataStore<Preferences> by preferencesDataStore(name = "debug_overrides")
