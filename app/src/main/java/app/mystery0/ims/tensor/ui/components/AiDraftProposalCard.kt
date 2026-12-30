package app.mystery0.ims.tensor.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.privilege.BackendStatus

@Composable
private fun featureValue(feature: Feature, value: FeatureValue?): String = when (val data = value?.data) {
    is Boolean -> stringResource(if (data) R.string.ai_on else R.string.ai_off)
    is Int -> if (feature == Feature.FIVE_G_NR_MODE && data == -1) stringResource(R.string.ai_diag_nr_mode_none)
        else carrierConfigChoiceLabel(feature, data)
    else -> stringResource(R.string.ai_unknown)
}

@Composable
internal fun AiDraftProposalCard(
    suggestion: DraftSuggestion, state: DiagnosisState, backend: BackendStatus, sims: List<SimSelection>,
    consumed: Boolean, open: (EvidenceRef) -> Unit, load: () -> Unit, navigate: (NavigationHint) -> Unit,
) {
    val request = suggestion.pending
    val cardAvailable = request.snapshotId == state.snapshot?.snapshotId &&
        backend.isReady &&
        request.backendEpoch == backend.epoch &&
        sims.any { it.subId == request.subId } &&
        state.lockedSubId?.let { it == request.subId } != false &&
        !state.busy
    val invalid = when {
        request.snapshotId != state.snapshot?.snapshotId -> R.string.ai_diag_proposal_stale
        consumed -> R.string.ai_consumed
        !backend.isReady -> R.string.ai_need_ready
        request.backendEpoch != backend.epoch -> R.string.ai_epoch_changed
        sims.none { it.subId == request.subId } || state.lockedSubId?.let { it != request.subId } == true ->
            R.string.ai_wrong_card
        state.busy -> R.string.ai_wait
        else -> null
    }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().alpha(if (invalid == null) 1f else 0.6f), shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerHighest, border = if (invalid == null) BorderStroke(1.5.dp, colors.primary.copy(alpha = 0.55f))
        else BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.VerifiedUser, null, tint = colors.primary)
                Text(stringResource(R.string.ai_diag_proposal_header), style = MaterialTheme.typography.titleMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.SimCard, null)
                Text(stringResource(R.string.ai_target, suggestion.targetLabel))
            }
            ProposalComparisonTable(suggestion)
            Text(stringResource(R.string.ai_explanation, suggestion.summary), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                suggestion.evidence.forEach { EvidenceChip(it, open) }
            }
            if (invalid != null) Text(stringResource(invalid), style = MaterialTheme.typography.labelLarge)
            Button(onClick = load, enabled = invalid == null, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.ai_diag_proposal_load_draft))
            }
        }
    }
    if (suggestion.navigationHint != NavigationHint.NONE) {
        AiNavigationHintCard(suggestion.navigationHint, cardAvailable, navigate)
    }
}

@Composable
private fun ProposalComparisonTable(suggestion: DraftSuggestion) {
    val request = suggestion.pending
    val stacked = LocalDensity.current.fontScale >= 1.35f
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Column(Modifier.fillMaxWidth()) {
        if (!stacked) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Text(stringResource(R.string.ai_feature), Modifier.weight(1f),
                style = typography.labelMedium, color = colors.onSurfaceVariant)
            Text(stringResource(R.string.ai_diag_proposal_col_snapshot), textAlign = TextAlign.End,
                style = typography.labelMedium, color = colors.onSurfaceVariant)
        }
        request.targets.entries.forEachIndexed { index, (feature, target) ->
            if (index > 0) HorizontalDivider(color = colors.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) {}) {
                val title = stringResource(feature.showTitleRes)
                val old = featureValue(feature, request.baselineValues[feature])
                val next = featureValue(feature, target)
                if (stacked) {
                    Text(title, style = typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text("${stringResource(R.string.ai_diag_snapshot_value)}  $old",
                        style = typography.bodyMedium, color = colors.onSurfaceVariant)
                    Text("${stringResource(R.string.ai_diag_suggested_value)}  $next",
                        style = typography.bodyMedium, color = colors.primary, fontWeight = FontWeight.SemiBold)
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.width(12.dp))
                        FlowRow(
                            Modifier.weight(1.15f),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(old, style = typography.bodyMedium, color = colors.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp),
                                    tint = colors.onSurfaceVariant)
                                Text(next, style = typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                                    color = colors.primary, softWrap = feature != Feature.FIVE_G_NR_MODE)
                            }
                        }
                    }
                }
                val count = when (target.data) {
                    true -> TargetConfigMapper.enabledValues(feature).size
                    false -> TargetConfigMapper.disabledValues(feature).size
                    else -> 1
                }
                val note = Modifier.fillMaxWidth().padding(top = 4.dp)
                if (count > 1) Text(stringResource(R.string.ai_linked, count), note,
                    style = typography.labelMedium, color = colors.onSurfaceVariant)
                if (feature == Feature.FIVE_G_NR_MODE && suggestion.preservedMode) {
                    Text(stringResource(R.string.ai_diag_nr_mode_preserved, next), note,
                        style = typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun AiNavigationHintCard(hint: NavigationHint, enabled: Boolean, navigate: (NavigationHint) -> Unit) {
    val label = when (hint) {
        NavigationHint.OPEN_APN_IPV6 -> R.string.ai_go_apn
        NavigationHint.OPEN_PERSISTENT_VOLTE -> R.string.ai_go_volte
        NavigationHint.OPEN_IMS_CONFIG_FOR_RESET -> R.string.ai_go_reset
        NavigationHint.NONE -> return
    }
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                Text(stringResource(R.string.ai_only_nav), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            OutlinedButton(enabled = enabled, onClick = { navigate(hint) },
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Text(stringResource(label), textAlign = TextAlign.Center)
            }
        }
    }
}
