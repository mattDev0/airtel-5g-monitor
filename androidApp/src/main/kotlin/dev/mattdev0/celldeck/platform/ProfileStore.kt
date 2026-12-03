package dev.mattdev0.celldeck.platform

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.mattdev0.celldeck.domain.ProfilePersistence
import dev.mattdev0.celldeck.model.RouterProfile
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.cellDeckStore: DataStore<Preferences> by preferencesDataStore(name = "celldeck_profiles")

class ProfileStore(
    private val context: Context,
) : ProfilePersistence {
    private val json = Json { ignoreUnknownKeys = true }
    private val keyProfiles = stringPreferencesKey("profiles_json")
    private val keyActiveId = stringPreferencesKey("active_profile_id")

    override suspend fun loadProfiles(): Pair<List<RouterProfile>, String?> {
        val prefs = context.cellDeckStore.data.first()
        val raw = prefs[keyProfiles].orEmpty()
        val list = if (raw.isBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString<List<RouterProfile>>(raw) }.getOrElse { emptyList() }
        }
        val activeId = prefs[keyActiveId]
        return list to activeId
    }

    override suspend fun saveProfiles(profiles: List<RouterProfile>, activeId: String?) {
        context.cellDeckStore.edit { prefs ->
            prefs[keyProfiles] = json.encodeToString(profiles)
            if (activeId != null) {
                prefs[keyActiveId] = activeId
            } else {
                prefs.remove(keyActiveId)
            }
        }
    }
}
