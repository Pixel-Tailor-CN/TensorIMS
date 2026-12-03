package app.mystery0.ims.tensor.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ui.components.ScrollEndSpacer
import app.mystery0.ims.tensor.ui.components.pageContentInsets
import app.mystery0.ims.tensor.ui.components.pageContentPadding
import app.mystery0.ims.tensor.viewmodel.ApnIpv6CardItem
import app.mystery0.ims.tensor.viewmodel.ApnIpv6Notice
import app.mystery0.ims.tensor.viewmodel.ApnIpv6UiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApnIpv6Screen(
    state: ApnIpv6UiState,
    backendReady: Boolean,
    onRefresh: () -> Unit,
    onEnable: (Int) -> Unit,
    onRestore: (Int) -> Unit,
    onNoticeShown: () -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingEnable by remember { mutableStateOf<ApnIpv6CardItem?>(null) }
    var pendingRestore by remember { mutableStateOf<ApnIpv6CardItem?>(null) }

    val enabledMsg = stringResource(R.string.apn_ipv6_enabled_notice)
    val restoredMsg = stringResource(R.string.apn_ipv6_restored_notice)

    LaunchedEffect(backendReady) {
        onRefresh()
    }

    LaunchedEffect(state.notice) {
        when (state.notice) {
            ApnIpv6Notice.ENABLED -> {
                snackbarHostState.showSnackbar(enabledMsg)
                onNoticeShown()
            }
            ApnIpv6Notice.RESTORED -> {
                snackbarHostState.showSnackbar(restoredMsg)
                onNoticeShown()
            }
            ApnIpv6Notice.NONE -> Unit
        }
    }

    Scaffold(
        contentWindowInsets = pageContentInsets,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.apn_ipv6_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.loading && state.busySubId == null,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .pageContentPadding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.apn_ipv6_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.loading && state.items.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    Text(
                        text = stringResource(R.string.loading),
                        modifier = Modifier.padding(start = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else if (state.items.isEmpty() && state.error == null) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.apn_ipv6_no_sim),
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                state.items.forEach { item ->
                    ApnIpv6SimCard(
                        item = item,
                        busy = state.loading || state.busySubId != null,
                        isCardBusy = state.busySubId == item.sim.subId,
                        backendReady = backendReady,
                        onEnableClick = { pendingEnable = item },
                        onRestoreClick = { pendingRestore = item },
                    )
                }
            }

            state.error?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.apn_ipv6_footer_note),
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            ScrollEndSpacer(innerPadding)
        }
    }

    pendingEnable?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingEnable = null },
            title = { Text(stringResource(R.string.apn_ipv6_enable_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.apn_ipv6_enable_confirm_message,
                        item.sim.showTitle,
                        item.state.displayApnLabel,
                        item.state.protocol,
                        item.state.roamingProtocol,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val subId = item.sim.subId
                    pendingEnable = null
                    onEnable(subId)
                }) {
                    Text(stringResource(R.string.apn_ipv6_enable_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingEnable = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    pendingRestore?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text(stringResource(R.string.apn_ipv6_restore_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.apn_ipv6_restore_confirm_message,
                        item.sim.showTitle,
                        item.state.displayApnLabel,
                        item.state.originalProtocol ?: "IP",
                        item.state.originalRoamingProtocol ?: "IP",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val subId = item.sim.subId
                    pendingRestore = null
                    onRestore(subId)
                }) {
                    Text(stringResource(R.string.apn_ipv6_restore_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApnIpv6SimCard(
    item: ApnIpv6CardItem,
    busy: Boolean,
    isCardBusy: Boolean,
    backendReady: Boolean,
    onEnableClick: () -> Unit,
    onRestoreClick: () -> Unit,
) {
    val apnState = item.state
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = item.sim.showTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (apnState.hasTarget) {
                    val isDual = apnState.isDualStack
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isDual) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (isDual) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = stringResource(if (isDual) R.string.apn_ipv6_status_dual_stack else R.string.apn_ipv6_status_ipv4_only),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (apnState.hasTarget) {
                Text(
                    text = stringResource(R.string.apn_ipv6_target_apn, apnState.displayApnLabel),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.apn_ipv6_protocol_values, apnState.protocol, apnState.roamingProtocol),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!apnState.isDualStack) {
                        Button(
                            onClick = onEnableClick,
                            enabled = backendReady && !busy,
                        ) {
                            if (isCardBusy) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text(stringResource(R.string.apn_ipv6_enable_action))
                            }
                        }
                    }
                    if (apnState.canRestore) {
                        OutlinedButton(
                            onClick = onRestoreClick,
                            enabled = backendReady && !busy,
                        ) {
                            Text(stringResource(R.string.apn_ipv6_restore_action))
                        }
                    }
                }
            } else {
                Text(
                    text = apnState.error ?: stringResource(R.string.apn_ipv6_no_safe_apn),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
