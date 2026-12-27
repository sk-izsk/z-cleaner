package com.zsk.zcleaner

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.data by preferencesDataStore("settings")

enum class Brightness(val title: String) { AUTO("Auto"), LIGHT("Light"), DARK("Dark") }

enum class Hue(val title: String, val degrees: Float) { SOAP("Soap", 355f), SKY("Sky", 255f), LEAF("Leaf", 140f), SAND("Sand", 65f) }

enum class Schedule(val title: String, val days: Long) { OFF("Off", 0), DAILY("Every day", 1), WEEKLY("Every week", 7) }

data class Settings(
    val brightness: Brightness = Brightness.AUTO,
    val black: Boolean = false,
    val wallpaper: Boolean = false,
    val hue: Hue = Hue.SOAP,
    val never: Set<String> = emptySet(),
    val schedule: Schedule = Schedule.OFF,
    val autoClean: Boolean = false,
    val root: Boolean = false,
    /** What the last scan found in the safe group, for the widgets. */
    val safeBytes: Long = -1,
    val files: Long = 0,
)

class Store(private val context: Context) {
    private val brightness = stringPreferencesKey("brightness")
    private val black = booleanPreferencesKey("black")
    private val wallpaper = booleanPreferencesKey("wallpaper")
    private val hue = stringPreferencesKey("hue")
    private val never = stringSetPreferencesKey("never")
    private val schedule = stringPreferencesKey("schedule")
    private val autoClean = booleanPreferencesKey("autoClean")
    private val root = booleanPreferencesKey("root")
    private val safeBytes = longPreferencesKey("safeBytes")
    private val files = longPreferencesKey("files")

    val settings: Flow<Settings> = context.data.data.map(::read)

    private fun read(p: Preferences) = Settings(
        Brightness.entries.find { it.name == p[brightness] } ?: Brightness.AUTO,
        p[black] ?: false, p[wallpaper] ?: false,
        Hue.entries.find { it.name == p[hue] } ?: Hue.SOAP,
        p[never].orEmpty(),
        Schedule.entries.find { it.name == p[schedule] } ?: Schedule.OFF,
        p[autoClean] ?: false, p[root] ?: false, p[safeBytes] ?: -1, p[files] ?: 0,
    )

    suspend fun update(change: (Settings) -> Settings) {
        context.data.edit { p: MutablePreferences ->
            val s = change(read(p))
            p[brightness] = s.brightness.name
            p[black] = s.black
            p[wallpaper] = s.wallpaper
            p[hue] = s.hue.name
            p[never] = s.never
            p[schedule] = s.schedule.name
            p[autoClean] = s.autoClean
            p[root] = s.root
            p[safeBytes] = s.safeBytes
            p[files] = s.files
        }
    }
}
