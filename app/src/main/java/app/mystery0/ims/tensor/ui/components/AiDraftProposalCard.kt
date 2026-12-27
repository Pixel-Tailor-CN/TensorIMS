package app.mystery0.ims.tensor.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.privilege.BackendStatus

@Composable
private fun featureValue(feature: Feature, value: FeatureValue?): String = when (val data = value?.data) {
    is Boolean -> stringResource(if (data) R.string.ai_on else R.string.ai_off)
    is Int -> carrierConfigChoiceLabel(feature, data)
    else -> stringResource(R.string.ai_unknown)
}

@Composable
internal fun AiDraftProposalCard(
    suggestion: DraftSuggestion, state: DiagnosisState, backend: BackendStatus, sims: List<SimSelection>,
    consumed: Boolean, open: (EvidenceRef) -> Unit, load: () -> Unit, navigate: (NavigationHint) -> Unit,
) {
    val request = suggestion.pending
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
            Row {
                Text(stringResource(R.string.ai_feature), Modifier.weight(1f))
                Text(stringResource(R.string.ai_diag_proposal_col_snapshot), Modifier.weight(1f))
            }
            request.targets.forEach { (feature, target) ->
                HorizontalDivider()
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Row {
                        Text(stringResource(feature.showTitleRes), Modifier.weight(1f))
                        val old = featureValue(feature, request.baselineValues[feature])
                        val next = featureValue(feature, target)
                        Text("$old → $next", Modifier.weight(1f), color = colors.primary)
                    }
                    val count = when (target.data) {
                        true -> TargetConfigMapper.enabledValues(feature).size
                        false -> TargetConfigMapper.disabledValues(feature).size
                        else -> 1
                    }
                    if (count > 1) Text(stringResource(R.string.ai_linked, count),
                        style = MaterialTheme.typography.labelMedium)
                    if (feature == Feature.FIVE_G_NR_MODE && suggestion.preservedMode)
                        Text(stringResource(R.string.ai_diag_nr_mode_preserved, featureValue(feature, target)))
                }
            }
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
    if (suggestion.navigationHint != NavigationHint.NONE) AiNavigationHintCard(suggestion.navigationHint,
        invalid == null || (invalid == R.string.ai_consumed && backend.isReady && !state.busy), navigate)
}

@Composable
private fun AiNavigationHintCard(hint: NavigationHint, enabled: Boolean, navigate: (NavigationHint) -> Unit) {
    val label = when (hint) {
        NavigationHint.OPEN_APN_IPV6 -> R.string.ai_go_apn
        NavigationHint.OPEN_PERSISTENT_VOLTE -> R.string.ai_go_volte
        NavigationHint.OPEN_IMS_CONFIG_FOR_RESET -> R.string.ai_go_reset
        NavigationHint.NONE -> return
    }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null)
            Text(stringResource(R.string.ai_only_nav))
            OutlinedButton(enabled = enabled, onClick = { navigate(hint) }) { Text(stringResource(label)) }
        }
    }
}
