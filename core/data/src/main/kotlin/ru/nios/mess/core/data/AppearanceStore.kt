package ru.nios.mess.core.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.appearancePrefs by preferencesDataStore(name = "nios_appearance")

data class AppearanceSettings(
    val dynamicColor: Boolean = false,
    val palette: String = "NIOS",
    val themeMode: String = "SYSTEM",
    val amoledBlack: Boolean = false,
    val animateMesh: Boolean = true,
)

class AppearanceStore(private val context: Context) {
    private val paletteKey = stringPreferencesKey("palette")
    private val dynamicKey = booleanPreferencesKey("dynamic_color")
    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val motionKey = booleanPreferencesKey("animate_mesh")
    private val amoledKey = booleanPreferencesKey("amoled_black")

    val settings: Flow<AppearanceSettings> = context.appearancePrefs.data.map { prefs ->
        AppearanceSettings(
            dynamicColor = prefs[dynamicKey] ?: false,
            palette = prefs[paletteKey] ?: "NIOS",
            themeMode = prefs[themeModeKey] ?: "SYSTEM",
            amoledBlack = prefs[amoledKey] ?: false,
            animateMesh = prefs[motionKey] ?: true,
        )
    }

    suspend fun setPalette(name: String) {
        context.appearancePrefs.edit {
            it[dynamicKey] = name == "WALLPAPER"
            it[paletteKey] = name
        }
    }

    suspend fun setThemeMode(mode: String) {
        context.appearancePrefs.edit { it[themeModeKey] = mode }
    }

    suspend fun setMeshMotion(enabled: Boolean) {
        context.appearancePrefs.edit { it[motionKey] = enabled }
    }

    suspend fun setAmoledBlack(enabled: Boolean) {
        context.appearancePrefs.edit { it[amoledKey] = enabled }
    }
}
