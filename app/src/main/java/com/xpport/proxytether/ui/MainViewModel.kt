package com.xpport.proxytether.ui

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xpport.proxytether.data.ProxySettings
import com.xpport.proxytether.data.SettingsStore
import com.xpport.proxytether.data.UsageStore
import com.xpport.proxytether.data.UsageSummary
import com.xpport.proxytether.net.Interfaces
import com.xpport.proxytether.net.ReachableInterface
import com.xpport.proxytether.service.ProxyService
import com.xpport.proxytether.service.ProxyServiceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MainUiState(
    val settings: ProxySettings = ProxySettings(),
    val httpPortInput: String = ProxySettings.DEFAULT_HTTP_PORT.toString(),
    val socksPortInput: String = ProxySettings.DEFAULT_SOCKS_PORT.toString(),
    val serviceState: ProxyServiceState = ProxyServiceState(),
    val usage: UsageSummary = UsageSummary(),
    val interfaces: List<ReachableInterface> = emptyList(),
    val hasLocalNetworkPermission: Boolean = true,
    val localNetworkPermissionDenied: Boolean = false,
    val isBatteryOptimizationIgnored: Boolean = true,
    val validationError: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsStore = SettingsStore(appContext)
    private val usageStore = UsageStore(appContext)

    private val httpPortText = MutableStateFlow(ProxySettings.DEFAULT_HTTP_PORT.toString())
    private val socksPortText = MutableStateFlow(ProxySettings.DEFAULT_SOCKS_PORT.toString())
    private val interfacesFlow = MutableStateFlow<List<ReachableInterface>>(emptyList())
    private val localNetworkGrantedFlow = MutableStateFlow(ProxyService.hasLocalNetworkPermission(appContext))
    private val localNetworkDeniedFlow = MutableStateFlow(false)
    private val batteryExemptFlow = MutableStateFlow(checkBatteryOptimizationIgnored())
    private val localErrorFlow = MutableStateFlow<String?>(null)

    private var initializedPortInputs = false

    val uiState: StateFlow<MainUiState> = combine(
        settingsStore.settingsFlow,
        httpPortText,
        socksPortText,
        ProxyService.state,
        usageStore.usageSummaryFlow,
        interfacesFlow,
        localNetworkGrantedFlow,
        localNetworkDeniedFlow,
        batteryExemptFlow,
        localErrorFlow,
    ) { values ->
        val settings = values[0] as ProxySettings
        val httpInput = values[1] as String
        val socksInput = values[2] as String
        val serviceState = values[3] as ProxyServiceState
        val persistedUsage = values[4] as UsageSummary
        @Suppress("UNCHECKED_CAST")
        val ifaces = values[5] as List<ReachableInterface>
        val hasLocalNet = values[6] as Boolean
        val localNetDenied = values[7] as Boolean
        val batteryExempt = values[8] as Boolean
        val localErr = values[9] as String?

        val effectiveSettings = settings.copy(
            httpPort = httpInput.toIntOrNull() ?: -1,
            socksPort = socksInput.toIntOrNull() ?: -1,
        )

        val liveUsage = persistedUsage.withLiveDelta(
            deltaUp = serviceState.unflushedBytesUp,
            deltaDown = serviceState.unflushedBytesDown,
        )

        MainUiState(
            settings = settings,
            httpPortInput = httpInput,
            socksPortInput = socksInput,
            serviceState = serviceState,
            usage = liveUsage,
            interfaces = ifaces,
            hasLocalNetworkPermission = hasLocalNet,
            localNetworkPermissionDenied = localNetDenied && !hasLocalNet,
            isBatteryOptimizationIgnored = batteryExempt,
            validationError = localErr ?: effectiveSettings.validationError()?.message(appContext),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState(
            hasLocalNetworkPermission = ProxyService.hasLocalNetworkPermission(appContext),
            isBatteryOptimizationIgnored = checkBatteryOptimizationIgnored(),
        ),
    )

    init {
        viewModelScope.launch {
            val initial = settingsStore.settingsFlow.first()
            if (!initializedPortInputs) {
                initializedPortInputs = true
                httpPortText.value = initial.httpPort.toString()
                socksPortText.value = initial.socksPort.toString()
            }
        }

        viewModelScope.launch {
            @Suppress("OPT_IN_USAGE")
            Interfaces.observeNetworkChanges(appContext)
                .debounce(250L)
                .collect {
                    refreshInterfaces()
                }
        }

        refreshInterfaces()
    }

    fun refreshSystemStatus() {
        val granted = ProxyService.hasLocalNetworkPermission(appContext)
        localNetworkGrantedFlow.value = granted
        if (granted) {
            localNetworkDeniedFlow.value = false
        }
        batteryExemptFlow.value = checkBatteryOptimizationIgnored()
        refreshInterfaces()
    }

    fun onLocalNetworkPermissionResult(granted: Boolean) {
        localNetworkGrantedFlow.value = granted
        localNetworkDeniedFlow.value = !granted
        if (!granted) {
            ProxyService.appendLog(
                "Local network permission denied; proxy not started (clients would time out)"
            )
        }
    }

    fun refreshInterfaces() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                Interfaces.getReachableClientAddresses()
            }
            interfacesFlow.value = list
        }
    }

    fun setHttpEnabled(enabled: Boolean) {
        localErrorFlow.value = null
        viewModelScope.launch { settingsStore.updateHttpEnabled(enabled) }
    }

    fun setHttpPortInput(raw: String) {
        val digits = raw.filter { it.isDigit() }.take(5)
        httpPortText.value = digits
        localErrorFlow.value = null
        val parsed = digits.toIntOrNull()
        if (parsed != null && ProxySettings.isValidPort(parsed)) {
            viewModelScope.launch { settingsStore.updateHttpPort(parsed) }
        }
    }

    fun setSocksEnabled(enabled: Boolean) {
        localErrorFlow.value = null
        viewModelScope.launch { settingsStore.updateSocksEnabled(enabled) }
    }

    fun setSocksPortInput(raw: String) {
        val digits = raw.filter { it.isDigit() }.take(5)
        socksPortText.value = digits
        localErrorFlow.value = null
        val parsed = digits.toIntOrNull()
        if (parsed != null && ProxySettings.isValidPort(parsed)) {
            viewModelScope.launch { settingsStore.updateSocksPort(parsed) }
        }
    }

    fun setAuthEnabled(enabled: Boolean) {
        localErrorFlow.value = null
        viewModelScope.launch { settingsStore.updateAuthEnabled(enabled) }
    }

    fun setUsername(value: String) {
        localErrorFlow.value = null
        viewModelScope.launch { settingsStore.updateUsername(value) }
    }

    fun setPassword(value: String) {
        localErrorFlow.value = null
        viewModelScope.launch { settingsStore.updatePassword(value) }
    }

    fun resetUsage() {
        viewModelScope.launch {
            usageStore.clearUsage()
            ProxyService.appendLog("Data usage history cleared")
        }
    }

    fun canStartNow(): Boolean {
        val current = uiState.value
        val error = current.validationError
        if (error != null) {
            localErrorFlow.value = error
            return false
        }
        return true
    }

    fun startProxyService() {
        if (!canStartNow()) return
        if (!ProxyService.hasLocalNetworkPermission(appContext)) {
            localNetworkGrantedFlow.value = false
            localNetworkDeniedFlow.value = true
            return
        }
        localErrorFlow.value = null
        ProxyService.start(appContext)
    }

    fun stopProxyService() {
        ProxyService.stop(appContext)
    }

    fun clearLogs() {
        ProxyService.clearLogs()
    }

    private fun checkBatteryOptimizationIgnored(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(appContext.packageName)
    }
}
