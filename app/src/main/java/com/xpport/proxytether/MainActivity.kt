package com.xpport.proxytether

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xpport.proxytether.service.ProxyService
import com.xpport.proxytether.ui.MainScreen
import com.xpport.proxytether.ui.MainViewModel
import com.xpport.proxytether.ui.theme.ProxyTetherTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private var pendingStartAfterPermissions = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val localNetworkGranted = if (Build.VERSION.SDK_INT >= ProxyService.ANDROID_17_API_LEVEL) {
            results[ProxyService.PERMISSION_ACCESS_LOCAL_NETWORK]
                ?: ProxyService.hasLocalNetworkPermission(this)
        } else {
            true
        }

        viewModel.onLocalNetworkPermissionResult(localNetworkGranted)

        val shouldStart = pendingStartAfterPermissions
        pendingStartAfterPermissions = false
        if (shouldStart && localNetworkGranted) {
            viewModel.startProxyService()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            ProxyTetherTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                MainScreen(
                    state = state,
                    onStartClick = ::handleStartRequested,
                    onStopClick = { viewModel.stopProxyService() },
                    onHttpEnabledChange = viewModel::setHttpEnabled,
                    onHttpPortChange = viewModel::setHttpPortInput,
                    onSocksEnabledChange = viewModel::setSocksEnabled,
                    onSocksPortChange = viewModel::setSocksPortInput,
                    onAuthEnabledChange = viewModel::setAuthEnabled,
                    onUsernameChange = viewModel::setUsername,
                    onPasswordChange = viewModel::setPassword,
                    onRefreshInterfaces = viewModel::refreshInterfaces,
                    onOpenHotspotSettings = ::openHotspotSettings,
                    onOpenNetworkSettings = ::openNetworkSettings,
                    onOpenAbout = ::openAboutPage,
                    onRequestBatteryExemption = ::requestBatteryOptimizationExemption,
                    onRequestLocalNetworkPermission = ::requestLocalNetworkPermissionOnly,
                    onResetUsage = viewModel::resetUsage,
                    onClearLogs = viewModel::clearLogs,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemStatus()
    }

    private fun handleStartRequested() {
        if (!viewModel.canStartNow()) return

        val missing = collectMissingRuntimePermissions()
        if (missing.isEmpty()) {
            viewModel.startProxyService()
            return
        }

        pendingStartAfterPermissions = true
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun requestLocalNetworkPermissionOnly() {
        if (Build.VERSION.SDK_INT < ProxyService.ANDROID_17_API_LEVEL) {
            viewModel.refreshSystemStatus()
            return
        }
        if (ProxyService.hasLocalNetworkPermission(this)) {
            viewModel.refreshSystemStatus()
            return
        }
        val shouldShowRationale = shouldShowRequestPermissionRationale(
            ProxyService.PERMISSION_ACCESS_LOCAL_NETWORK
        )
        if (!shouldShowRationale && viewModel.uiState.value.localNetworkPermissionDenied) {
            openAppSettings()
        } else {
            pendingStartAfterPermissions = false
            permissionLauncher.launch(arrayOf(ProxyService.PERMISSION_ACCESS_LOCAL_NETWORK))
        }
    }

    private fun collectMissingRuntimePermissions(): List<String> {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= ProxyService.ANDROID_17_API_LEVEL) {
            if (!ProxyService.hasLocalNetworkPermission(this)) {
                needed.add(ProxyService.PERMISSION_ACCESS_LOCAL_NETWORK)
            }
        }
        return needed
    }

    private fun openHotspotSettings() {
        val candidates = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Intent.ACTION_MAIN).setClassName(
                "com.android.settings",
                "com.android.settings.TetherSettings",
            ),
            Intent(Intent.ACTION_MAIN).setClassName(
                "com.android.settings",
                "com.android.settings.Settings\$TetherSettingsActivity",
            ),
            Intent(Intent.ACTION_MAIN).setClassName(
                "com.android.settings",
                "com.android.settings.Settings\$WifiTetherSettingsActivity",
            ),
            Intent(Intent.ACTION_MAIN).setClassName(
                "com.android.settings",
                "com.android.settings.wifi.tether.WifiTetherSettings",
            ),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // Try next OEM/AOSP fallback.
            }
        }
    }

    private fun openAboutPage() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_URL))
        try {
            startActivity(intent)
        } catch (_: Exception) {
            // No browser installed.
        }
    }

    private fun openNetworkSettings() {
        val wirelessIntent = Intent(Settings.ACTION_WIRELESS_SETTINGS)
        try {
            startActivity(wirelessIntent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        startActivity(intent)
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    companion object {
        const val GITHUB_URL = "https://github.com/XppaiCyberr/XPProxy"
    }
}
