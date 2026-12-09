package dev.fujitransfer.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

enum class SubfolderMode(val label: String) {
    FLAT("Single folder"),
    BY_DATE("By date"),
    BY_CAMERA("By camera"),
}

enum class DefaultPairChoice(val label: String) {
    JPEG_ONLY("JPEG"),
    RAW_ONLY("RAW"),
    BOTH("JPEG + RAW"),
}

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val skipDuplicates: Boolean = true,
    val subfolderMode: SubfolderMode = SubfolderMode.FLAT,
    val defaultPairChoice: DefaultPairChoice = DefaultPairChoice.JPEG_ONLY,
)

private val Context.dataStore by preferencesDataStore(name = "fuji_transfer_prefs")

class UserPreferencesStore(private val context: Context) {
    val preferences: Flow<AppPreferences> = context.dataStore.data.map(::mapPreferences)

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[KEY_DYNAMIC_COLOR] = enabled }
    }

    suspend fun setSkipDuplicates(enabled: Boolean) {
        context.dataStore.edit { it[KEY_SKIP_DUPLICATES] = enabled }
    }

    suspend fun setSubfolderMode(mode: SubfolderMode) {
        context.dataStore.edit { it[KEY_SUBFOLDER_MODE] = mode.name }
    }

    suspend fun setDefaultPairChoice(choice: DefaultPairChoice) {
        context.dataStore.edit { it[KEY_PAIR_CHOICE] = choice.name }
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val KEY_SKIP_DUPLICATES = booleanPreferencesKey("skip_duplicates")
        private val KEY_SUBFOLDER_MODE = stringPreferencesKey("subfolder_mode")
        private val KEY_PAIR_CHOICE = stringPreferencesKey("default_pair_choice")

        private fun mapPreferences(prefs: Preferences): AppPreferences = AppPreferences(
            themeMode = prefs[KEY_THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: true,
            skipDuplicates = prefs[KEY_SKIP_DUPLICATES] ?: true,
            subfolderMode = prefs[KEY_SUBFOLDER_MODE]?.let { runCatching { SubfolderMode.valueOf(it) }.getOrNull() }
                ?: SubfolderMode.FLAT,
            defaultPairChoice = prefs[KEY_PAIR_CHOICE]?.let { runCatching { DefaultPairChoice.valueOf(it) }.getOrNull() }
                ?: DefaultPairChoice.JPEG_ONLY,
        )
    }
}
