package it.farnararo.confluo.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import it.farnararo.confluo.model.UnifiedContact
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.contactDataStore: DataStore<Preferences> by preferencesDataStore(name = "confluo_contacts")

class ContactStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.contactDataStore)

    val contactsFlow: Flow<List<UnifiedContact>> = dataStore.data.map { preferences ->
        decode(preferences[CONTACTS_KEY])
    }

    suspend fun update(transform: (List<UnifiedContact>) -> List<UnifiedContact>) {
        dataStore.edit { preferences ->
            preferences[CONTACTS_KEY] = encode(transform(decode(preferences[CONTACTS_KEY])))
        }
    }

    private fun decode(raw: String?): List<UnifiedContact> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { jsonCodec.decodeFromString(contactListSerializer, raw) }
            .getOrDefault(emptyList())
    }

    private fun encode(contacts: List<UnifiedContact>): String =
        jsonCodec.encodeToString(contactListSerializer, contacts)

    internal companion object {
        val CONTACTS_KEY = stringPreferencesKey("unified_contacts_json")
        private val jsonCodec = Json { ignoreUnknownKeys = true }
        private val contactListSerializer = ListSerializer(UnifiedContact.serializer())
    }
}
