package com.xpport.proxytether.ui

import android.content.ClipData
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xpport.proxytether.R
import com.xpport.proxytether.data.UsageSummary
import com.xpport.proxytether.net.ReachableInterface
import com.xpport.proxytether.proxy.ProxyServer
import com.xpport.proxytether.service.LogEntry
import com.xpport.proxytether.service.Notifications
import kotlinx.coroutines.launch

private enum class UsagePeriod(
    @StringRes val labelRes: Int,
    @StringRes val subtitleRes: Int,
) {
    DAILY(R.string.usage_period_daily, R.string.usage_today),
    WEEKLY(R.string.usage_period_weekly, R.string.usage_last_7_days),
    MONTHLY(R.string.usage_period_monthly, R.string.usage_last_30_days),
}

@Composable
fun MainScreen(
    state: MainUiState,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onHttpEnabledChange: (Boolean) -> Unit,
    onHttpPortChange: (String) -> Unit,
    onSocksEnabledChange: (Boolean) -> Unit,
    onSocksPortChange: (String) -> Unit,
    onAuthEnabledChange: (Boolean) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onRefreshInterfaces: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenAbout: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onRequestLocalNetworkPermission: () -> Unit,
    onResetUsage: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var selectedPeriod by rememberSaveable { mutableStateOf(UsagePeriod.DAILY) }
    var showResetUsageDialog by remember { mutableStateOf(false) }

    val isActive = state.serviceState.isRunning || state.serviceState.isStarting
    val editable = !isActive

    fun copyToClipboard(label: String, text: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text)))
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(context.getString(R.string.copied_snackbar, label, text))
        }
    }

    if (showResetUsageDialog) {
        AlertDialog(
            onDismissRequest = { showResetUsageDialog = false },
            title = { Text(stringResource(R.string.reset_usage_title)) },
            text = { Text(stringResource(R.string.reset_usage_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetUsageDialog = false
                        onResetUsage()
                    }
                ) {
                    Text(stringResource(R.string.reset), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetUsageDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CompactHeader(
                isRunning = state.serviceState.isRunning,
                isStarting = state.serviceState.isStarting,
                onOpenAbout = onOpenAbout,
                onOpenNetworkSettings = onOpenNetworkSettings,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!state.hasLocalNetworkPermission) {
                CompactWarningBanner(
                    icon = Icons.Default.Warning,
                    text = if (state.localNetworkPermissionDenied) {
                        stringResource(R.string.local_network_denied)
                    } else {
                        stringResource(R.string.local_network_allow_prompt)
                    },
                    actionLabel = stringResource(R.string.allow),
                    onAction = onRequestLocalNetworkPermission,
                    isError = state.localNetworkPermissionDenied,
                )
            }

            if (!state.isBatteryOptimizationIgnored) {
                CompactWarningBanner(
                    icon = Icons.Default.BatteryAlert,
                    text = stringResource(R.string.battery_optimization_active),
                    actionLabel = stringResource(R.string.exempt),
                    onAction = onRequestBatteryExemption,
                    isError = false,
                )
            }

            ControlAndSessionCard(
                state = state,
                isActive = isActive,
                onStartClick = onStartClick,
                onStopClick = onStopClick,
                onOpenHotspotSettings = onOpenHotspotSettings,
            )

            DataUsageCard(
                usage = state.usage,
                selectedPeriod = selectedPeriod,
                onSelectPeriod = { selectedPeriod = it },
                onResetClick = { showResetUsageDialog = true },
            )

            ReachableAddressesCard(
                interfaces = state.interfaces,
                httpPort = if (state.serviceState.isRunning) {
                    state.serviceState.httpPort
                } else if (state.settings.httpEnabled) {
                    state.httpPortInput.toIntOrNull()
                } else {
                    null
                },
                socksPort = if (state.serviceState.isRunning) {
                    state.serviceState.socksPort
                } else if (state.settings.socksEnabled) {
                    state.socksPortInput.toIntOrNull()
                } else {
                    null
                },
                onRefresh = onRefreshInterfaces,
                onCopy = ::copyToClipboard,
                onOpenHotspotSettings = onOpenHotspotSettings,
            )

            ConfigCard(
                httpEnabled = state.settings.httpEnabled,
                httpPortInput = state.httpPortInput,
                socksEnabled = state.settings.socksEnabled,
                socksPortInput = state.socksPortInput,
                authEnabled = state.settings.authEnabled,
                username = state.settings.username,
                password = state.settings.password,
                editable = editable,
                onHttpEnabledChange = onHttpEnabledChange,
                onHttpPortChange = onHttpPortChange,
                onSocksEnabledChange = onSocksEnabledChange,
                onSocksPortChange = onSocksPortChange,
                onAuthEnabledChange = onAuthEnabledChange,
                onUsernameChange = onUsernameChange,
                onPasswordChange = onPasswordChange,
            )

            LogsCard(
                logs = state.serviceState.logs,
                onClear = onClearLogs,
                onCopyAll = {
                    val all = state.serviceState.logs.joinToString("\n") { "${it.timestamp} ${it.message}" }
                    if (all.isNotEmpty()) {
                        copyToClipboard(context.getString(R.string.logs_label), all)
                    }
                },
            )

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun CompactHeader(
    isRunning: Boolean,
    isStarting: Boolean,
    onOpenAbout: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "XPProxy",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    StatusPill(isRunning = isRunning, isStarting = isStarting)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(
                        onClick = onOpenAbout,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.about),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    IconButton(onClick = onOpenNetworkSettings, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.network_settings),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun StatusPill(isRunning: Boolean, isStarting: Boolean) {
    val bgColor = when {
        isRunning -> MaterialTheme.colorScheme.secondaryContainer
        isStarting -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fgColor = when {
        isRunning -> MaterialTheme.colorScheme.onSecondaryContainer
        isStarting -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dotColor = when {
        isRunning -> MaterialTheme.colorScheme.secondary
        isStarting -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.outline
    }
    val label = when {
        isRunning -> stringResource(R.string.status_active)
        isStarting -> stringResource(R.string.status_starting)
        else -> stringResource(R.string.status_idle)
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bgColor)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            color = fgColor,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun CompactPanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun CompactWarningBanner(
    icon: ImageVector,
    text: String,
    actionLabel: String,
    onAction: () -> Unit,
    isError: Boolean,
) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = container,
        border = BorderStroke(1.dp, content.copy(alpha = 0.25f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = content,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = content,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun ControlAndSessionCard(
    state: MainUiState,
    isActive: Boolean,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
) {
    CompactPanel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isActive) {
                Button(
                    onClick = onStopClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.stop), style = MaterialTheme.typography.titleMedium)
                }
            } else {
                Button(
                    onClick = onStartClick,
                    enabled = state.validationError == null,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.start), style = MaterialTheme.typography.titleMedium)
                }
            }

            OutlinedButton(
                onClick = onOpenHotspotSettings,
                modifier = Modifier.height(38.dp),
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.WifiTethering,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.hotspot), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            }
        }

        val errorBanner = state.serviceState.lastError ?: state.validationError
        if (errorBanner != null) {
            Text(
                text = errorBanner,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CompactMetric(
                label = stringResource(R.string.metric_connections),
                value = "${state.serviceState.activeConnections}/${ProxyServer.MAX_CONNECTIONS}",
                modifier = Modifier.weight(1f),
            )
            CompactMetric(
                label = stringResource(R.string.metric_session_up),
                value = Notifications.formatBytes(state.serviceState.bytesUp),
                modifier = Modifier.weight(1f),
            )
            CompactMetric(
                label = stringResource(R.string.metric_session_down),
                value = Notifications.formatBytes(state.serviceState.bytesDown),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CompactMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.5.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DataUsageCard(
    usage: UsageSummary,
    selectedPeriod: UsagePeriod,
    onSelectPeriod: (UsagePeriod) -> Unit,
    onResetClick: () -> Unit,
) {
    val activeTotals = when (selectedPeriod) {
        UsagePeriod.DAILY -> usage.daily
        UsagePeriod.WEEKLY -> usage.weekly
        UsagePeriod.MONTHLY -> usage.monthly
    }

    val total = activeTotals.totalBytes
    val upFraction = if (total > 0L) {
        (activeTotals.bytesUp.toFloat() / total.toFloat()).coerceIn(0.03f, 0.97f)
    } else {
        0f
    }

    CompactPanel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.data_usage), style = MaterialTheme.typography.titleMedium)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    UsagePeriod.entries.forEach { period ->
                        val selected = period == selectedPeriod
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .clickable { onSelectPeriod(period) }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = stringResource(period.labelRes),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }

                IconButton(
                    onClick = onResetClick,
                    enabled = usage.monthly.totalBytes > 0L,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = stringResource(R.string.reset_data_usage),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = stringResource(selectedPeriod.subtitleRes).uppercase(),
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = Notifications.formatBytes(total),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 20.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = stringResource(R.string.upload),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.5.sp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = Notifications.formatBytes(activeTotals.bytesUp),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = stringResource(R.string.download),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.5.sp),
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text(
                        text = Notifications.formatBytes(activeTotals.bytesDown),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Upload vs Download proportion bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (total > 0L) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (activeTotals.bytesUp > 0L) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight(upFraction)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                    if (activeTotals.bytesDown > 0L) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight((1f - upFraction).coerceAtLeast(0.03f))
                                .background(MaterialTheme.colorScheme.secondary)
                        )
                    }
                }
            }
        }

        // At-a-glance Daily / Weekly / Monthly strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PeriodMiniTotal(
                label = stringResource(R.string.usage_total_daily),
                total = Notifications.formatBytes(usage.daily.totalBytes),
                highlighted = selectedPeriod == UsagePeriod.DAILY,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSelectPeriod(UsagePeriod.DAILY) },
            )
            PeriodMiniTotal(
                label = stringResource(R.string.usage_total_weekly),
                total = Notifications.formatBytes(usage.weekly.totalBytes),
                highlighted = selectedPeriod == UsagePeriod.WEEKLY,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSelectPeriod(UsagePeriod.WEEKLY) },
            )
            PeriodMiniTotal(
                label = stringResource(R.string.usage_total_monthly),
                total = Notifications.formatBytes(usage.monthly.totalBytes),
                highlighted = selectedPeriod == UsagePeriod.MONTHLY,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSelectPeriod(UsagePeriod.MONTHLY) },
            )
        }
    }
}

@Composable
private fun PeriodMiniTotal(
    label: String,
    total: String,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.sp),
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = total,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
            fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ReachableAddressesCard(
    interfaces: List<ReachableInterface>,
    httpPort: Int?,
    socksPort: Int?,
    onRefresh: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onOpenHotspotSettings: () -> Unit,
) {
    CompactPanel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.endpoints), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = onRefresh, modifier = Modifier.size(26.dp)) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.refresh_ip_addresses),
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        if (interfaces.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.no_interfaces),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenHotspotSettings,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Text(stringResource(R.string.open_hotspot), style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            interfaces.forEachIndexed { idx, iface ->
                if (idx > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
                }
                val formattedIp = if (iface.isIpv6) "[${iface.ipAddress}]" else iface.ipAddress
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val interfaceLabel = iface.labelRes?.let { stringResource(it) } ?: iface.interfaceName
                    Text(
                        text = "$interfaceLabel · ${iface.interfaceName}",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (httpPort != null) {
                        CompactAddressRow(
                            protocol = "HTTP",
                            endpoint = "$formattedIp:$httpPort",
                            onCopy = { onCopy("HTTP", "$formattedIp:$httpPort") },
                        )
                    }
                    if (socksPort != null) {
                        CompactAddressRow(
                            protocol = "SOCKS5",
                            endpoint = "$formattedIp:$socksPort",
                            onCopy = { onCopy("SOCKS5", "$formattedIp:$socksPort") },
                        )
                    }
                    if (httpPort == null && socksPort == null) {
                        CompactAddressRow(
                            protocol = "IP",
                            endpoint = iface.ipAddress,
                            onCopy = { onCopy("IP", iface.ipAddress) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactAddressRow(protocol: String, endpoint: String, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onCopy)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = protocol,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.width(48.dp),
            )
            Text(
                text = endpoint,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Default.ContentCopy,
            contentDescription = stringResource(R.string.copy_endpoint, endpoint),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
private fun ConfigCard(
    httpEnabled: Boolean,
    httpPortInput: String,
    socksEnabled: Boolean,
    socksPortInput: String,
    authEnabled: Boolean,
    username: String,
    password: String,
    editable: Boolean,
    onHttpEnabledChange: (Boolean) -> Unit,
    onHttpPortChange: (String) -> Unit,
    onSocksEnabledChange: (Boolean) -> Unit,
    onSocksPortChange: (String) -> Unit,
    onAuthEnabledChange: (Boolean) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
) {
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    CompactPanel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.configuration), style = MaterialTheme.typography.titleMedium)
            if (!editable) {
                Text(
                    text = stringResource(R.string.stop_proxy_to_edit),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // HTTP & SOCKS5 side-by-side compact listener rows
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompactPortTile(
                label = "HTTP",
                checked = httpEnabled,
                portValue = httpPortInput,
                editable = editable,
                onCheckedChange = onHttpEnabledChange,
                onPortChange = onHttpPortChange,
                modifier = Modifier.weight(1f),
            )
            CompactPortTile(
                label = "SOCKS5",
                checked = socksEnabled,
                portValue = socksPortInput,
                editable = editable,
                onCheckedChange = onSocksEnabledChange,
                onPortChange = onSocksPortChange,
                modifier = Modifier.weight(1f),
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(stringResource(R.string.authentication), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(
                checked = authEnabled,
                onCheckedChange = onAuthEnabledChange,
                enabled = editable,
                modifier = Modifier
                    .scale(0.8f)
                    .height(26.dp),
            )
        }

        if (authEnabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompactInputField(
                    value = username,
                    onValueChange = onUsernameChange,
                    placeholder = stringResource(R.string.username),
                    enabled = editable,
                    modifier = Modifier.weight(1f),
                )
                CompactInputField(
                    value = password,
                    onValueChange = onPasswordChange,
                    placeholder = stringResource(R.string.password),
                    enabled = editable,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailing = {
                        Icon(
                            imageVector = if (passwordVisible) {
                                Icons.Default.VisibilityOff
                            } else {
                                Icons.Default.Visibility
                            },
                            contentDescription = if (passwordVisible) {
                                stringResource(R.string.hide_password)
                            } else {
                                stringResource(R.string.show_password)
                            },
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { passwordVisible = !passwordVisible },
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = stringResource(R.string.socks_password_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CompactPortTile(
    label: String,
    checked: Boolean,
    portValue: String,
    editable: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onPortChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = editable,
                modifier = Modifier
                    .scale(0.76f)
                    .height(22.dp),
            )
        }
        CompactInputField(
            value = portValue,
            onValueChange = onPortChange,
            placeholder = stringResource(R.string.port),
            enabled = editable && checked,
            keyboardType = KeyboardType.Number,
            monospace = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CompactInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    monospace: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    val bgColor = if (enabled) {
        MaterialTheme.colorScheme.background
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)
    }
    val textColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(bgColor)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(5.dp))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                visualTransformation = visualTransformation,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                textStyle = TextStyle(
                    color = textColor,
                    fontSize = 12.sp,
                    fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(6.dp))
            trailing()
        }
    }
}

@Composable
private fun LogsCard(
    logs: List<LogEntry>,
    onClear: () -> Unit,
    onCopyAll: () -> Unit,
) {
    CompactPanel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.logs_title, logs.size), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onCopyAll, enabled = logs.isNotEmpty(), modifier = Modifier.size(26.dp)) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.copy_logs),
                        modifier = Modifier.size(14.dp),
                    )
                }
                IconButton(onClick = onClear, enabled = logs.isNotEmpty(), modifier = Modifier.size(26.dp)) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.clear_logs),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        if (logs.isEmpty()) {
            Text(
                text = stringResource(R.string.no_events),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                logs.forEach { entry ->
                    Text(
                        text = "${entry.timestamp}  ${entry.message}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
