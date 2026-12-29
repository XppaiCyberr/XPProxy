package com.xpport.proxytether.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.xpport.proxytether.R
import com.xpport.proxytether.proxy.ProxyCredentials
import com.xpport.proxytether.proxy.ProxyServerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "proxy_tether_settings"
)

data class ProxySettings(
    val httpEnabled: Boolean = true,
    val httpPort: Int = DEFAULT_HTTP_PORT,
    val socksEnabled: Boolean = true,
    val socksPort: Int = DEFAULT_SOCKS_PORT,
    val authEnabled: Boolean = false,
    val username: String = "",
    val password: String = "",
) {
    fun toServerConfig(): ProxyServerConfig = ProxyServerConfig(
        httpEnabled = httpEnabled,
        httpPort = httpPort,
        socksEnabled = socksEnabled,
        socksPort = socksPort,
        credentials = ProxyCredentials(
            enabled = authEnabled,
            username = username,
            password = password,
        ),
    )

    fun validationError(): ProxySettingsError? {
        if (!httpEnabled && !socksEnabled) {
            return ProxySettingsError.NO_PROTOCOL
        }
        if (httpEnabled && !isValidPort(httpPort)) {
            return ProxySettingsError.HTTP_PORT_OUT_OF_RANGE
        }
        if (socksEnabled && !isValidPort(socksPort)) {
            return ProxySettingsError.SOCKS_PORT_OUT_OF_RANGE
        }
        if (httpEnabled && socksEnabled && httpPort == socksPort) {
            return ProxySettingsError.SAME_PORT
        }
        if (authEnabled && (username.isEmpty() || password.isEmpty())) {
            return ProxySettingsError.AUTH_INCOMPLETE
        }
        return null
    }

    override fun toString(): String =
        "ProxySettings(httpEnabled=$httpEnabled, httpPort=$httpPort, " +
            "socksEnabled=$socksEnabled, socksPort=$socksPort, " +
            "authEnabled=$authEnabled, username=$username, password=***)"

    companion object {
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        const val DEFAULT_HTTP_PORT = 8080
        const val DEFAULT_SOCKS_PORT = 1080

        fun isValidPort(port: Int): Boolean = port in MIN_PORT..MAX_PORT
    }
}

enum class ProxySettingsError {
    NO_PROTOCOL,
    HTTP_PORT_OUT_OF_RANGE,
    SOCKS_PORT_OUT_OF_RANGE,
    SAME_PORT,
    AUTH_INCOMPLETE;

    fun message(context: Context): String = when (this) {
        NO_PROTOCOL -> context.getString(R.string.error_enable_proxy)
        HTTP_PORT_OUT_OF_RANGE -> context.getString(
            R.string.error_http_port_range,
            ProxySettings.MIN_PORT,
            ProxySettings.MAX_PORT,
        )
        SOCKS_PORT_OUT_OF_RANGE -> context.getString(
            R.string.error_socks_port_range,
            ProxySettings.MIN_PORT,
            ProxySettings.MAX_PORT,
        )
        SAME_PORT -> context.getString(R.string.error_same_port)
        AUTH_INCOMPLETE -> context.getString(R.string.error_auth_incomplete)
    }
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val HTTP_ENABLED = booleanPreferencesKey("http_enabled")
        val HTTP_PORT = intPreferencesKey("http_port")
        val SOCKS_ENABLED = booleanPreferencesKey("socks_enabled")
        val SOCKS_PORT = intPreferencesKey("socks_port")
        val AUTH_ENABLED = booleanPreferencesKey("auth_enabled")
        val USERNAME = stringPreferencesKey("auth_username")
        val PASSWORD = stringPreferencesKey("auth_password")
    }

    val settingsFlow: Flow<ProxySettings> = context.settingsDataStore.data.map { prefs ->
        ProxySettings(
            httpEnabled = prefs[Keys.HTTP_ENABLED] ?: true,
            httpPort = prefs[Keys.HTTP_PORT] ?: ProxySettings.DEFAULT_HTTP_PORT,
            socksEnabled = prefs[Keys.SOCKS_ENABLED] ?: true,
            socksPort = prefs[Keys.SOCKS_PORT] ?: ProxySettings.DEFAULT_SOCKS_PORT,
            authEnabled = prefs[Keys.AUTH_ENABLED] ?: false,
            username = prefs[Keys.USERNAME] ?: "",
            password = prefs[Keys.PASSWORD] ?: "",
        )
    }

    suspend fun updateHttpEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.HTTP_ENABLED] = enabled }
    }

    suspend fun updateHttpPort(port: Int) {
        context.settingsDataStore.edit { it[Keys.HTTP_PORT] = port }
    }

    suspend fun updateSocksEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SOCKS_ENABLED] = enabled }
    }

    suspend fun updateSocksPort(port: Int) {
        context.settingsDataStore.edit { it[Keys.SOCKS_PORT] = port }
    }

    suspend fun updateAuthEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTH_ENABLED] = enabled }
    }

    suspend fun updateUsername(username: String) {
        context.settingsDataStore.edit { it[Keys.USERNAME] = username }
    }

    suspend fun updatePassword(password: String) {
        context.settingsDataStore.edit { it[Keys.PASSWORD] = password }
    }
}
