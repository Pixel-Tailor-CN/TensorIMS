package app.mystery0.ims.tensor.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.privilege.*
import kotlinx.serialization.json.*

private val SnapshotOverview.partial get() = simListStatus != "OK" ||
    sources.values.any { it.status !in setOf("OK", "OK_TRUNCATED") } ||
    sims.any { it.capabilityStatus != "OK" || it.configStatus != "OK" }

@Composable
internal fun AiSnapshotPanel(state: DiagnosisState, backend: BackendStatus, sims: List<SimSelection>,
    canCapture: Boolean, capture: () -> Unit, focus: (Int?) -> Unit, openBackend: () -> Unit) {
    val snapshot = state.snapshot
    val colors = MaterialTheme.colorScheme
    var details by remember { mutableStateOf(false) }
    val partial = snapshot?.partial == true
    val recovering = backend.connection == ConnectionState.RECOVERY_REQUIRED && (snapshot == null || partial)
    val title = when {
        state.capturing -> stringResource(R.string.ai_capturing)
        snapshot == null -> stringResource(R.string.ai_diag_snapshot_empty)
        partial -> stringResource(R.string.ai_diag_snapshot_partial, aiTime(snapshot.endedAt))
        else -> stringResource(R.string.ai_diag_snapshot_full, aiTime(snapshot.endedAt))
    }
    Surface(color = when {
        state.capturing -> colors.surfaceContainerHigh
        recovering -> colors.errorContainer
        partial -> colors.tertiaryContainer
        snapshot == null -> colors.surfaceContainer
        else -> colors.surfaceContainerHigh
    }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).clickable { details = true }.heightIn(min = 48.dp)
                .semantics { stateDescription = title }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    state.capturing -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    recovering -> Icon(Icons.Rounded.ErrorOutline, null)
                    partial -> Icon(Icons.Rounded.WarningAmber, null)
                    snapshot == null -> Icon(Icons.Rounded.Troubleshoot, null)
                    else -> Icon(Icons.Rounded.CheckCircleOutline, null, tint = colors.primary)
                }
                Column {
                    Text(title, style = MaterialTheme.typography.labelLarge)
                    if (!state.capturing && (partial || recovering)) Text(stringResource(when {
                        recovering -> R.string.ai_recovery
                        snapshot?.sources?.get("radio_logcat")?.status?.startsWith("SKIPPED") == true -> R.string.ai_diag_snapshot_partial_warn
                        else -> R.string.ai_partial
                    }), style = MaterialTheme.typography.labelSmall)
                }
            }
            val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
            if (snapshot == null) FilledTonalButton(onClick = capture, enabled = canCapture, contentPadding = buttonPadding) {
                Text(stringResource(R.string.ai_diag_capture_snapshot), maxLines = 1, softWrap = false)
            } else OutlinedButton(onClick = capture, enabled = canCapture, contentPadding = buttonPadding) {
                Text(stringResource(R.string.ai_diag_update_snapshot), maxLines = 1, softWrap = false)
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
    if (details) ModalBottomSheet(onDismissRequest = { details = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.ai_focus), style = MaterialTheme.typography.titleLarge)
            if (state.lockedSubId != null) {
                val label = sims.find { it.subId == state.lockedSubId }?.showTitle ?: stringResource(R.string.ai_wrong_card)
                AiNotice(stringResource(R.string.ai_locked, label), Icons.Rounded.SimCard)
                TextButton(enabled = !state.busy, onClick = { focus(null) }) { Text(stringResource(R.string.ai_unlock)) }
            } else FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(true, { focus(null) }, {
                    Text(stringResource(R.string.all_sim), Modifier.padding(vertical = 4.dp))
                }, enabled = !state.busy)
                sims.filter { it.subId >= 0 }.forEach { sim ->
                    FilterChip(false, { focus(sim.subId) }, {
                        Text(sim.showTitle, Modifier.padding(vertical = 4.dp))
                    }, enabled = !state.busy)
                }
            }
            Text(stringResource(R.string.ai_multi),
                style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (snapshot != null) {
                Text(stringResource(R.string.ai_window,
                    aiTime(snapshot.startedAt), aiTime(snapshot.endedAt), snapshot.durationMs,
                    backendModeLabel(BackendMode.valueOf(snapshot.mode)), state.epoch))
                Text(state.previous?.let { stringResource(R.string.ai_previous, aiTime(it.endedAt)) }
                    ?: stringResource(R.string.ai_no_previous))
                SourceRow(stringResource(R.string.ai_sim_read), SourceInfo(snapshot.simListStatus, 0, "NONE"))
                snapshot.sources.forEach { (name, source) -> SourceRow(sourceLabel(name), source) }
                snapshot.sims.forEach { sim ->
                    SourceRow(stringResource(R.string.ai_capability, sim.simAlias),
                        SourceInfo(sim.capabilityStatus, 0, "NONE"))
                    SourceRow("${sim.simAlias} · ${sourceLabel("carrier_config")}", SourceInfo(sim.configStatus, 0, "NONE"))
                }
            }
            if (!backend.isReady) OutlinedButton(onClick = { details = false; openBackend() }) {
                Text(stringResource(R.string.ai_backend))
            }
        }
    }
}

@Composable
private fun SourceRow(label: String, source: SourceInfo) {
    val status = when (source.status) {
        "OK" -> R.string.ai_complete
        "OK_TRUNCATED" -> if (source.truncation == "HEAD") R.string.ai_tail else R.string.ai_truncated
        "TIMEOUT" -> R.string.ai_timed_out
        "FAILED" -> R.string.ai_failed
        else -> R.string.ai_skipped
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(if (source.status == "OK") Icons.Rounded.CheckCircleOutline else Icons.Rounded.WarningAmber,
                    null, Modifier.size(16.dp))
                Text(stringResource(status), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun SnapshotGuide(state: DiagnosisState, configured: Boolean, canCapture: Boolean, capture: () -> Unit,
    settings: () -> Unit, ask: (String) -> Unit) {
    val snapshot = state.snapshot
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (snapshot == null) {
                    Text(stringResource(R.string.ai_start), style = MaterialTheme.typography.titleLarge)
                    listOf(R.string.ai_step1,
                        R.string.ai_step2,
                        R.string.ai_step3).forEachIndexed { index, label ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Surface(Modifier.sizeIn(minHeight = 28.dp, minWidth = 28.dp), shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer) {
                                Box(contentAlignment = Alignment.Center) { Text((index + 1).toString()) }
                            }
                            Text(stringResource(label))
                        }
                    }
                    Button(capture, Modifier.fillMaxWidth(), enabled = canCapture) { Text(stringResource(R.string.ai_capture_now)) }
                    if (!configured) TextButton(settings, Modifier.align(Alignment.CenterHorizontally)) {
                        Text(stringResource(R.string.ai_configure))
                    }
                } else {
                    Text(stringResource(R.string.ai_frozen), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.ai_device,
                        snapshot.device["model"].orEmpty(), snapshot.device["android"].orEmpty(),
                        snapshot.device["baseband"].orEmpty().ifBlank { stringResource(R.string.ai_unknown) }))
                    snapshot.sims.forEach { sim ->
                        val status = when {
                            sim.capability == null -> R.string.ai_unknown
                            sim.capability["isRegistered"] == JsonPrimitive(true) -> R.string.ims_status_registered
                            sim.capability["isRegistering"] == JsonPrimitive(true) -> R.string.ai_registering
                            else -> R.string.ims_status_not_registered
                        }
                        Text("${sim.simAlias} · ${stringResource(status)}")
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val labels = listOfNotNull(R.string.ai_ask_registration,
                            R.string.ai_ask_cap,
                            R.string.ai_diag_compare_changes.takeIf { state.hasPrevious })
                        labels.forEach {
                            val prompt = stringResource(it)
                            AssistChip({ ask(prompt) }, {
                                Text(prompt, Modifier.padding(vertical = 4.dp))
                            }, Modifier.heightIn(min = 48.dp), enabled = configured && !state.busy)
                        }
                    }
                }
            }
        }
    }
}
