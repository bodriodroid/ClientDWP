package org.bodriodroid.clientdwp.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import org.bodriodroid.clientdwp.engine.AppLanguage
import org.bodriodroid.clientdwp.engine.ConversionOptions
import org.bodriodroid.clientdwp.engine.ExportFormat
import org.bodriodroid.clientdwp.engine.FolderMode
import org.bodriodroid.clientdwp.engine.NamePattern
import org.bodriodroid.clientdwp.engine.SplitMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

import androidx.datastore.preferences.core.stringSetPreferencesKey

private val Context.studioDataStore by preferencesDataStore(name = "clientdwp_prefs")

data class PersistedSettings(
    val darkTheme: Boolean = true,
    val language: AppLanguage = AppLanguage.ES,
    val options: ConversionOptions = ConversionOptions(),
    val favoriteKeys: Set<String> = emptySet()
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val LANGUAGE = stringPreferencesKey("language")
        val FORMAT = stringPreferencesKey("format")
        val MERGE_DRUMS = booleanPreferencesKey("merge_drums")
        val GM_NAMES = booleanPreferencesKey("gm_names")
        val SKIP_EMPTY = booleanPreferencesKey("skip_empty")
        val README = booleanPreferencesKey("include_readme")
        val WRAP_ROOT = booleanPreferencesKey("wrap_root")
        val FOLDER_MODE = stringPreferencesKey("folder_mode")
        val SPLIT_MODE = stringPreferencesKey("split_mode")
        val NAME_PATTERN = stringPreferencesKey("name_pattern")
        val TRANSPOSE = intPreferencesKey("transpose")
        val GAIN_DB = floatPreferencesKey("gain_db")
        val NORMALIZE = booleanPreferencesKey("normalize")
        val TRIM_SILENCE = booleanPreferencesKey("trim_silence")
        val TO_MONO = booleanPreferencesKey("to_mono")
        val REVERSE = booleanPreferencesKey("reverse")
        val FADE_MS = intPreferencesKey("fade_ms")
        val FAST_MODE = booleanPreferencesKey("fast_mode")
        val FAVORITES = stringSetPreferencesKey("favorite_keys")
    }

    val settings: Flow<PersistedSettings> = context.studioDataStore.data.map { p ->
        val lang = AppLanguage.entries.firstOrNull { it.code == p[Keys.LANGUAGE] } ?: AppLanguage.ES
        val fmt = ExportFormat.entries.firstOrNull { it.name == p[Keys.FORMAT] } ?: ExportFormat.DWP
        val fMode = FolderMode.entries.firstOrNull { it.name == p[Keys.FOLDER_MODE] } ?: FolderMode.PER_INSTRUMENT
        val sMode = SplitMode.entries.firstOrNull { it.name == p[Keys.SPLIT_MODE] } ?: SplitMode.PRESET
        val pat = NamePattern.entries.firstOrNull { it.name == p[Keys.NAME_PATTERN] } ?: NamePattern.BANK_PROG_NAME
        PersistedSettings(
            darkTheme = p[Keys.DARK_THEME] ?: true,
            language = lang,
            favoriteKeys = p[Keys.FAVORITES] ?: emptySet(),
            options = ConversionOptions(
                format = fmt,
                mergeDrums = p[Keys.MERGE_DRUMS] ?: true,
                useGmNames = p[Keys.GM_NAMES] ?: true,
                skipEmpty = p[Keys.SKIP_EMPTY] ?: true,
                includeReadme = p[Keys.README] ?: true,
                wrapInRootFolder = p[Keys.WRAP_ROOT] ?: false,
                folderMode = fMode,
                splitMode = sMode,
                namePattern = pat,
                transpose = p[Keys.TRANSPOSE] ?: 0,
                gainDb = p[Keys.GAIN_DB] ?: 0f,
                normalize = p[Keys.NORMALIZE] ?: false,
                trimSilence = p[Keys.TRIM_SILENCE] ?: false,
                toMono = p[Keys.TO_MONO] ?: false,
                reverse = p[Keys.REVERSE] ?: false,
                fadeMs = p[Keys.FADE_MS] ?: 0,
                fastMode = p[Keys.FAST_MODE] ?: true
            )
        )
    }

    suspend fun saveFavorites(keys: Set<String>) {
        context.studioDataStore.edit { it[Keys.FAVORITES] = keys }
    }

    suspend fun saveTheme(dark: Boolean) {
        context.studioDataStore.edit { it[Keys.DARK_THEME] = dark }
    }

    suspend fun saveLanguage(lang: AppLanguage) {
        context.studioDataStore.edit { it[Keys.LANGUAGE] = lang.code }
    }

    suspend fun saveOptions(o: ConversionOptions) {
        context.studioDataStore.edit { p ->
            p[Keys.FORMAT] = o.format.name
            p[Keys.MERGE_DRUMS] = o.mergeDrums
            p[Keys.GM_NAMES] = o.useGmNames
            p[Keys.SKIP_EMPTY] = o.skipEmpty
            p[Keys.README] = o.includeReadme
            p[Keys.WRAP_ROOT] = o.wrapInRootFolder
            p[Keys.FOLDER_MODE] = o.folderMode.name
            p[Keys.SPLIT_MODE] = o.splitMode.name
            p[Keys.NAME_PATTERN] = o.namePattern.name
            p[Keys.TRANSPOSE] = o.transpose
            p[Keys.GAIN_DB] = o.gainDb
            p[Keys.NORMALIZE] = o.normalize
            p[Keys.TRIM_SILENCE] = o.trimSilence
            p[Keys.TO_MONO] = o.toMono
            p[Keys.REVERSE] = o.reverse
            p[Keys.FADE_MS] = o.fadeMs
            p[Keys.FAST_MODE] = o.fastMode
        }
    }
}
