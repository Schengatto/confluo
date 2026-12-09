package it.farnararo.confluo.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "confluo_session")

data class PushSettings(
    val enabled: Boolean = false,
    /** Gateway push Matrix scelto a mano; vuoto = ricavato dall'endpoint UnifiedPush. */
    val gatewayUrl: String = "",
    /** Endpoint UnifiedPush attuale (vuoto se nessun distributore è registrato). */
    val endpoint: String = "",
    /** Gateway con cui il pusher è registrato sul homeserver. */
    val registeredGateway: String = "",
    val pollingIntervalMinutes: Int = 15,
    val alwaysConnected: Boolean = false,
)

class SessionStore(private val context: Context) {

    companion object {
        private val KEY_ACCESS_TOKEN = stringPreferencesKey("access_token")
        private val KEY_REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        private val KEY_USER_ID = stringPreferencesKey("user_id")
        private val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        private val KEY_HOMESERVER_URL = stringPreferencesKey("homeserver_url")
        private val KEY_OAUTH_DATA = stringPreferencesKey("oauth_data")
        private val KEY_SLIDING_SYNC_VERSION = stringPreferencesKey("sliding_sync_version")
        private val KEY_PUSH_ENABLED = booleanPreferencesKey("push_enabled")
        // Chiave storica: prima conteneva l'"endpoint ntfy", ora il gateway push Matrix.
        private val KEY_GATEWAY_URL = stringPreferencesKey("ntfy_url")
        private val KEY_UP_ENDPOINT = stringPreferencesKey("unifiedpush_endpoint")
        private val KEY_REGISTERED_GATEWAY = stringPreferencesKey("pusher_gateway")
        private val KEY_LAST_NOTIFIED_EVENT = stringPreferencesKey("last_notified_event")
        private val KEY_DISCONNECTED_BRIDGES = stringSetPreferencesKey("disconnected_bridges")
        private val KEY_MERGED_CHATS_JSON = stringPreferencesKey("merged_chats_json")
        private val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val KEY_ALWAYS_CONNECTED = booleanPreferencesKey("always_connected")
    }

    val pushSettingsFlow: Flow<PushSettings> = context.dataStore.data.map { prefs ->
        PushSettings(
            enabled = prefs[KEY_PUSH_ENABLED] ?: false,
            gatewayUrl = prefs[KEY_GATEWAY_URL] ?: "",
            endpoint = prefs[KEY_UP_ENDPOINT] ?: "",
            registeredGateway = prefs[KEY_REGISTERED_GATEWAY] ?: "",
            alwaysConnected = prefs[KEY_ALWAYS_CONNECTED] ?: false,
        )
    }

    suspend fun saveSession(session: Session) {
        context.dataStore.edit { prefs ->
            prefs[KEY_ACCESS_TOKEN] = session.accessToken
            if (session.refreshToken != null) {
                prefs[KEY_REFRESH_TOKEN] = session.refreshToken!!
            } else {
                prefs.remove(KEY_REFRESH_TOKEN)
            }
            prefs[KEY_USER_ID] = session.userId
            prefs[KEY_DEVICE_ID] = session.deviceId
            prefs[KEY_HOMESERVER_URL] = session.homeserverUrl
            if (session.oauthData != null) {
                prefs[KEY_OAUTH_DATA] = session.oauthData!!
            } else {
                prefs.remove(KEY_OAUTH_DATA)
            }
            prefs[KEY_SLIDING_SYNC_VERSION] = session.slidingSyncVersion.name
        }
    }

    suspend fun loadSession(): Session? {
        val prefs = context.dataStore.data.first()
        val accessToken = prefs[KEY_ACCESS_TOKEN] ?: return null
        val userId = prefs[KEY_USER_ID] ?: return null
        val deviceId = prefs[KEY_DEVICE_ID] ?: return null
        val homeserverUrl = prefs[KEY_HOMESERVER_URL] ?: return null
        val slidingSyncVersion = prefs[KEY_SLIDING_SYNC_VERSION]?.let {
            runCatching { SlidingSyncVersion.valueOf(it) }.getOrNull()
        } ?: SlidingSyncVersion.STABLE

        return Session(
            accessToken = accessToken,
            refreshToken = prefs[KEY_REFRESH_TOKEN],
            userId = userId,
            deviceId = deviceId,
            homeserverUrl = homeserverUrl,
            oauthData = prefs[KEY_OAUTH_DATA],
            slidingSyncVersion = slidingSyncVersion,
        )
    }

    suspend fun clearSession() {
        context.dataStore.edit { prefs ->
            prefs.remove(KEY_ACCESS_TOKEN)
            prefs.remove(KEY_REFRESH_TOKEN)
            prefs.remove(KEY_USER_ID)
            prefs.remove(KEY_DEVICE_ID)
            prefs.remove(KEY_HOMESERVER_URL)
            prefs.remove(KEY_OAUTH_DATA)
            prefs.remove(KEY_SLIDING_SYNC_VERSION)
            prefs.remove(KEY_DISCONNECTED_BRIDGES)
            prefs.remove(KEY_MERGED_CHATS_JSON)
            prefs.remove(KEY_ONBOARDING_COMPLETED)
            prefs.remove(KEY_ALWAYS_CONNECTED)
        }
    }

    suspend fun pushSettings(): PushSettings = pushSettingsFlow.first()

    suspend fun updatePushSettings(enabled: Boolean, gatewayUrl: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_PUSH_ENABLED] = enabled
            prefs[KEY_GATEWAY_URL] = gatewayUrl.trim()
        }
    }

    suspend fun setPushEndpoint(endpoint: String?) {
        context.dataStore.edit { prefs ->
            if (endpoint.isNullOrBlank()) prefs.remove(KEY_UP_ENDPOINT) else prefs[KEY_UP_ENDPOINT] = endpoint
        }
    }

    suspend fun setRegisteredGateway(gateway: String?) {
        context.dataStore.edit { prefs ->
            if (gateway.isNullOrBlank()) {
                prefs.remove(KEY_REGISTERED_GATEWAY)
            } else {
                prefs[KEY_REGISTERED_GATEWAY] = gateway
            }
        }
    }

    suspend fun getLastNotifiedEventId(): String? =
        context.dataStore.data.first()[KEY_LAST_NOTIFIED_EVENT]

    suspend fun setLastNotifiedEventId(eventId: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_LAST_NOTIFIED_EVENT] = eventId
        }
    }

    suspend fun loadDisconnectedBridges(): Set<String> =
        context.dataStore.data.first()[KEY_DISCONNECTED_BRIDGES] ?: emptySet()

    suspend fun setBridgeDisconnected(networkName: String, disconnected: Boolean) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_DISCONNECTED_BRIDGES] ?: emptySet()
            val updated = if (disconnected) current + networkName else current - networkName
            if (updated.isEmpty()) {
                prefs.remove(KEY_DISCONNECTED_BRIDGES)
            } else {
                prefs[KEY_DISCONNECTED_BRIDGES] = updated
            }
        }
    }

    suspend fun loadMergedChatsJson(): String? =
        context.dataStore.data.first()[KEY_MERGED_CHATS_JSON]

    suspend fun saveMergedChatsJson(json: String?) {
        context.dataStore.edit { prefs ->
            if (json.isNullOrBlank()) {
                prefs.remove(KEY_MERGED_CHATS_JSON)
            } else {
                prefs[KEY_MERGED_CHATS_JSON] = json
            }
        }
    }

    suspend fun isOnboardingCompleted(): Boolean =
        context.dataStore.data.first()[KEY_ONBOARDING_COMPLETED] ?: false

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = completed
        }
    }

    suspend fun setAlwaysConnected(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_ALWAYS_CONNECTED] = enabled
        }
    }
}
