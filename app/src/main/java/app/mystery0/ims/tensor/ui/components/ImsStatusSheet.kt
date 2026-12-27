package app.mystery0.ims.tensor.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.model.ApnModificationState
import app.mystery0.ims.tensor.model.ImsCapabilityStatus
import app.mystery0.ims.tensor.model.ImsRegistrationTech
import app.mystery0.ims.tensor.model.SimSelection
import app.mystery0.ims.tensor.model.VoLteDisplayState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** 状态面板独立选择查看对象，不改变首页的批量配置目标。 */
@Composable
fun ImsStatusSheet(
    sims: List<SimSelection>,
    selectedSim: SimSelection?,
    ready: Boolean,
    busy: Boolean,
    onOpenAiDiagnosticsForSim: (Int) -> Unit,
    onLoad: suspend (Int) -> ImsCapabilityStatus?,
    onRestart: (SimSelection, (Boolean) -> Unit) -> Unit,
    onOpenBackend: () -> Unit,
    onDismiss: () -> Unit,
) {
    var inspectedId by remember { mutableStateOf(selectedSim?.subId?.takeIf { it >= 0 } ?: sims.firstOrNull()?.subId) }
    val target = sims.firstOrNull { it.subId == inspectedId }
    LaunchedEffect(sims) {
        if (target == null) inspectedId = sims.firstOrNull()?.subId
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nav_ims_status), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.nav_close)) }
            }
            if (selectedSim?.subId == -1 && sims.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sims.forEach { sim ->
                        FilterChip(selected = inspectedId == sim.subId, onClick = { inspectedId = sim.subId },
                            label = { Text(sim.showTitle) }, enabled = !busy)
                    }
                }
            }
            target?.let { Text(it.showTitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            // 更换卡或失去后端时销毁旧读取、确认和结果，不能把旧卡响应显示到新卡。
            key(target?.subId, ready) {
                ImsStatusContent(target, ready, busy, { id ->
                    onDismiss()
                    onOpenAiDiagnosticsForSim(id)
                }, onLoad, onRestart, onOpenBackend)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ImsStatusContent(
    target: SimSelection?,
    ready: Boolean,
    busy: Boolean,
    onOpenAiDiagnosticsForSim: (Int) -> Unit,
    onLoad: suspend (Int) -> ImsCapabilityStatus?,
    onRestart: (SimSelection, (Boolean) -> Unit) -> Unit,
    onOpenBackend: () -> Unit,
) {
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<ImsCapabilityStatus?>(null) }
    var confirmRestart by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var restartResult by remember { mutableStateOf<Boolean?>(null) }
    val latestBusy by rememberUpdatedState(busy)
    var attached by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { attached = false } }

    LaunchedEffect(refresh) {
        if (!ready || target == null) { loading = false; return@LaunchedEffect }
        loading = true
        status = null
        // 读取也遵循现有业务串行边界；忙碌结束只放行本次请求，不造成刷新循环。
        snapshotFlow { latestBusy }.first { !it }
        status = try { onLoad(target.subId) } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        loading = false
    }

    Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            !ready -> {
                Text(stringResource(R.string.backend_required))
                TextButton(onClick = onOpenBackend) { Text(stringResource(R.string.backend_settings)) }
            }
            target == null -> Text(stringResource(R.string.backend_no_sim_available))
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.loading))
            }
            status == null -> Text(stringResource(R.string.load_system_config_error), color = MaterialTheme.colorScheme.error)
            else -> status?.let { value ->
                val context = LocalContext.current
                if (value.apnState == ApnModificationState.IMS_MODIFIED) {
                    ApnModifiedWarningCard(
                        count = value.modifiedApnCount,
                        names = value.modifiedApnNames,
                        onOpenApnSettings = { openApnSettings(context, target.subId) },
                    )
                }
                StatusRow(
                    label = "IMS",
                    value = stringResource(when {
                        value.isRegistered -> R.string.ims_status_registered
                        value.isRegistering -> R.string.ai_registering
                        else -> R.string.ims_status_not_registered
                    }),
                    tone = when {
                        value.isRegistered -> StatusTone.POSITIVE
                        value.isRegistering -> StatusTone.INFO
                        else -> StatusTone.NEUTRAL
                    },
                )
                if (!value.isRegistered && !value.isRegistering) value.unregisteredReasonCode?.let { code ->
                    Text(stringResource(R.string.ai_reason, code), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val (regTechLabel, regTechTone) = when (value.registrationTech) {
                    ImsRegistrationTech.LTE -> stringResource(R.string.ims_reg_tech_lte) to StatusTone.INFO
                    ImsRegistrationTech.NR -> stringResource(R.string.ims_reg_tech_nr) to StatusTone.INFO
                    ImsRegistrationTech.IWLAN -> stringResource(R.string.ims_reg_tech_iwlan) to StatusTone.INFO
                    ImsRegistrationTech.CROSS_SIM -> stringResource(R.string.ims_reg_tech_cross_sim) to StatusTone.INFO
                    ImsRegistrationTech.THREE_G -> stringResource(R.string.ims_reg_tech_3g) to StatusTone.INFO
                    ImsRegistrationTech.NONE -> if (value.isRegistering) stringResource(R.string.ai_registering) to StatusTone.INFO
                        else stringResource(R.string.ims_status_not_registered) to StatusTone.NEUTRAL
                    ImsRegistrationTech.UNKNOWN -> stringResource(R.string.ims_reg_tech_unknown) to StatusTone.NEUTRAL
                }
                StatusRow(stringResource(R.string.ims_reg_tech), regTechLabel, regTechTone)
                val (voLteLabel, voLteTone) = when (value.voLteDisplayState) {
                    VoLteDisplayState.AVAILABLE -> stringResource(R.string.status_available) to StatusTone.POSITIVE
                    VoLteDisplayState.ACTIVE_ON_NR -> stringResource(R.string.ims_volte_active_on_nr) to StatusTone.INFO
                    VoLteDisplayState.ACTIVE_ON_WIFI -> stringResource(R.string.ims_volte_active_on_wifi) to StatusTone.INFO
                    VoLteDisplayState.STANDBY_ON_5G_SA -> stringResource(R.string.ims_volte_standby_on_5g_sa) to StatusTone.INFO
                    VoLteDisplayState.UNAVAILABLE -> stringResource(R.string.status_unavailable) to StatusTone.NEUTRAL
                }
                StatusRow("VoLTE", voLteLabel, voLteTone)
                listOf(
                    "VoNR" to value.isVoNrAvailable,
                    "VoWiFi" to value.isVoWifiAvailable,
                    stringResource(R.string.vt) to value.isVtAvailable,
                    "NR NSA" to value.isNrNsaAvailable,
                    "NR SA" to value.isNrSaAvailable,
                ).forEach { (name, available) ->
                    StatusRow(
                        label = name,
                        value = stringResource(if (available) R.string.status_available else R.string.status_unavailable),
                        tone = if (available) StatusTone.POSITIVE else StatusTone.NEUTRAL,
                    )
                }
                val (apnLabel, apnTone) = when (value.apnState) {
                    ApnModificationState.UNMODIFIED -> stringResource(R.string.ims_apn_default) to StatusTone.POSITIVE
                    ApnModificationState.IMS_MODIFIED -> stringResource(R.string.ims_apn_modified, value.modifiedApnCount) to StatusTone.WARNING
                    ApnModificationState.OTHER_MODIFIED -> stringResource(R.string.ims_apn_other_modified, value.modifiedApnCount) to StatusTone.NEUTRAL
                    ApnModificationState.UNKNOWN -> stringResource(R.string.ims_reg_tech_unknown) to StatusTone.NEUTRAL
                }
                StatusRow("APN", apnLabel, apnTone)
                if (value.voLteDisplayState == VoLteDisplayState.ACTIVE_ON_NR ||
                    value.voLteDisplayState == VoLteDisplayState.STANDBY_ON_5G_SA) {
                    Text(
                        stringResource(R.string.ims_5g_volte_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(stringResource(R.string.nav_snapshot_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        restartResult?.let { success ->
            Text(stringResource(if (success) R.string.nav_restart_done else R.string.nav_restart_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = if (success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
        }
        if (ready && target != null) {
            val canAct = !busy && !loading && !restarting
            val observed = status?.takeIf { target.subId >= 0 }
            val abnormal = observed != null && !observed.isRegistered && !observed.isRegistering
            val diagnose = { onOpenAiDiagnosticsForSim(target.subId) }
            if (abnormal) FilledTonalButton(onClick = diagnose, modifier = Modifier.fillMaxWidth()) {
                DiagnoseLabel()
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (observed != null && !abnormal) TextButton(onClick = diagnose) { DiagnoseLabel() }
                TextButton(onClick = { refresh++ }, enabled = canAct) { Text(stringResource(R.string.refresh)) }
                OutlinedButton(onClick = { confirmRestart = true }, enabled = canAct) {
                    Text(stringResource(if (restarting) R.string.nav_restarting else R.string.restart_ims))
                }
            }
            if (confirmRestart) AlertDialog(
                onDismissRequest = { confirmRestart = false },
                title = { Text(stringResource(R.string.restart_ims)) },
                text = { Text(stringResource(R.string.restart_ims_confirm, target.showTitle)) },
                confirmButton = { TextButton(enabled = canAct, onClick = {
                    confirmRestart = false
                    restarting = true
                    restartResult = null
                    onRestart(target) { success ->
                        if (attached) {
                            restarting = false
                            restartResult = success
                            if (success) refresh++
                        }
                    }
                }) { Text(stringResource(R.string.restart_ims)) } },
                dismissButton = { TextButton(onClick = { confirmRestart = false }) { Text(stringResource(android.R.string.cancel)) } },
            )
        }
    }
}

private enum class StatusTone { POSITIVE, INFO, WARNING, NEUTRAL }

@Composable
private fun DiagnoseLabel() {
    Icon(Icons.Rounded.AutoAwesome, null)
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.ai_diag_diagnose_this_sim))
}

@Composable
private fun ApnModifiedWarningCard(
    count: Int,
    names: List<String>,
    onOpenApnSettings: () -> Unit,
) {
    val detail = if (names.isNotEmpty()) {
        stringResource(R.string.ims_apn_modified_warning_with_names, count, names.joinToString(", "))
    } else {
        stringResource(R.string.ims_apn_modified_warning, count)
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.ims_apn_modified_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(text = detail, style = MaterialTheme.typography.bodySmall)
            TextButton(
                onClick = onOpenApnSettings,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(
                    text = stringResource(R.string.ims_open_apn_settings),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun openApnSettings(context: Context, subId: Int) {
    // AOSP ApnSettings 读取 "sub_id"（及 fragment args 中的 "sub_id"），仅传 Settings.EXTRA_SUB_ID 在双卡下会直接 finish()。
    val apnIntent = Intent(Settings.ACTION_APN_SETTINGS).apply {
        if (subId >= 0) {
            putExtra("sub_id", subId)
            putExtra(Settings.EXTRA_SUB_ID, subId)
            putExtra(
                ":settings:show_fragment_args",
                Bundle().apply {
                    putInt("sub_id", subId)
                    putInt(Settings.EXTRA_SUB_ID, subId)
                },
            )
        }
    }
    val operatorIntent = Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS).apply {
        if (subId >= 0) {
            putExtra("sub_id", subId)
            putExtra(Settings.EXTRA_SUB_ID, subId)
        }
    }
    val candidates = listOf(
        apnIntent,
        operatorIntent,
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )
    val pm = context.packageManager
    for (intent in candidates) {
        if (intent.resolveActivity(pm) == null) continue
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

@Composable
private fun StatusRow(label: String, value: String, tone: StatusTone) {
    val containerColor = when (tone) {
        StatusTone.POSITIVE -> MaterialTheme.colorScheme.primaryContainer
        StatusTone.INFO -> MaterialTheme.colorScheme.secondaryContainer
        StatusTone.WARNING -> MaterialTheme.colorScheme.errorContainer
        StatusTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when (tone) {
        StatusTone.POSITIVE -> MaterialTheme.colorScheme.onPrimaryContainer
        StatusTone.INFO -> MaterialTheme.colorScheme.onSecondaryContainer
        StatusTone.WARNING -> MaterialTheme.colorScheme.onErrorContainer
        StatusTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Surface(shape = MaterialTheme.shapes.small, color = containerColor, contentColor = contentColor) {
            Text(value, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
}
