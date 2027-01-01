package dev.vpsdeck.store

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dev.vpsdeck.ui.DeckThemeId
import kotlinx.coroutines.flow.map

private val Context.optionsStore by preferencesDataStore("appearance")

data class Options(
    val black: Boolean = false,
    val font: Int = 14,
    val lockSeconds: Int = 30,
    val refresh: Int = 5,
    val auto: Boolean = true,
    val keepAwake: Boolean = false,
    val theme: String = DeckThemeId.TOKYO_NIGHT.id,
)

class OptionStore(context: Context) {
    private val storage = context.optionsStore
    private val oled = booleanPreferencesKey("oled")
    private val size = intPreferencesKey("font")
    private val lock = intPreferencesKey("lock")
    private val poll = intPreferencesKey("refresh")
    private val start = booleanPreferencesKey("auto")
    private val awake = booleanPreferencesKey("awake")
    private val themeKey = stringPreferencesKey("theme")
    val values =
        storage.data.map { p ->
            Options(
                p[oled] ?: false,
                (p[size] ?: 14).coerceIn(9, 30),
                (p[lock] ?: 30).coerceIn(0, 300),
                (p[poll] ?: 5).coerceIn(2, 60),
                p[start] ?: true,
                p[awake] ?: false,
                DeckThemeId.fromId(p[themeKey]).id,
            )
        }

    suspend fun update(value: Options) {
        storage.edit {
            it[oled] = value.black
            it[size] = value.font
            it[lock] = value.lockSeconds
            it[poll] = value.refresh
            it[start] = value.auto
            it[awake] = value.keepAwake
            it[themeKey] = DeckThemeId.fromId(value.theme).id
        }
    }
}
