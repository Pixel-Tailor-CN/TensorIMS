package app.mystery0.ims.tensor.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import app.mystery0.ims.tensor.viewmodel.AiDiagnosisViewModel
import java.util.Date
import kotlinx.serialization.json.*

@Composable
internal fun aiTime(time: Long): String =
    android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(Date(time))

@Composable
internal fun UserBubble(text: String) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(Modifier.widthIn(max = maxWidth * 0.82f), shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
internal fun UpdateDivider(time: Long, enabled: Boolean, compare: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            FlowRow(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.Center) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Update, null)
                    Text(stringResource(R.string.ai_diag_snapshot_updated_divider, aiTime(time)), style = MaterialTheme.typography.labelMedium)
                }
                TextButton(enabled = enabled, onClick = compare) { Text(stringResource(R.string.ai_diag_compare_changes)) }
            }
        }
    }
}

private val inlineToken = Regex("""\*\*([^*\n]+)\*\*|`([^`\n]+)`""")
private val bullet = Regex("""^([-*+]|\d+[.)])\s+(.+)""")

/** 只渲染文字样式，不创建链接、Intent 或可执行标注。 */
@Composable
internal fun AiMessageBlocks(text: String) {
    val colors = MaterialTheme.colorScheme
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val blocks = remember(text) { text.split("```") }
            blocks.forEachIndexed { i, block ->
                if (i % 2 == 1) {
                    val first = block.substringBefore('\n')
                    val code = if ('\n' in block && first.matches(Regex("[a-zA-Z0-9_+-]*"))) block.substringAfter('\n') else block
                    CodePanel(code.trimEnd('\n'))
                } else for (line in block.lines()) {
                    if (line.isBlank()) continue
                    val heading = line.takeWhile { it == '#' }.length.takeIf { it in 1..3 && line.getOrNull(it) == ' ' }
                    val item = bullet.matchEntire(line)
                    val body = when {
                        heading != null -> line.drop(heading + 1)
                        item != null -> item.groupValues[2]
                        else -> line
                    }
                    val style = when (heading) {
                        1 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        2, 3 -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        else -> MaterialTheme.typography.bodyLarge
                    }
                    val annotated = buildAnnotatedString {
                        if (item != null) {
                            val prefix = item.groupValues[1]
                            append(if (prefix.first().isDigit()) "$prefix  " else "•  ")
                        }
                        var offset = 0
                        for (match in inlineToken.findAll(body)) {
                            append(body.substring(offset, match.range.first))
                            val bold = match.groups[1] != null
                            withStyle(if (bold) SpanStyle(fontWeight = FontWeight.Bold) else
                                SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceContainerHigh)) {
                                append(match.groupValues[if (bold) 1 else 2])
                            }
                            offset = match.range.last + 1
                        }
                        append(body.substring(offset))
                    }
                    Text(annotated, color = colors.onBackground, style = if (item == null) style
                        else style.copy(textIndent = TextIndent(restLine = 22.sp)))
                }
            }
        }
    }
}

@Composable
private fun CodePanel(code: String) {
    val clipboard = LocalClipboardManager.current
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Row {
            Text(code, Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(12.dp),
                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            IconButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                Icon(Icons.Rounded.ContentCopy, stringResource(R.string.ai_copy))
            }
        }
    }
}

@Composable
internal fun sourceLabel(source: String) = stringResource(when (source) {
    "radio_logcat" -> R.string.ai_radio
    "dumpsys_carrier_config", "carrier_config" -> R.string.ai_carrier
    "dumpsys_phone" -> R.string.ai_phone
    "dumpsys_isub" -> R.string.ai_subscription
    "dumpsys_telephony_registry" -> R.string.ai_registry
    "app_logcat" -> R.string.ai_app_log
    "app_state" -> R.string.ai_app_state
    else -> R.string.ai_sim_read
})

private const val MAX_TRACE_CHIPS = 6

@Composable
internal fun EvidenceChip(ref: EvidenceRef, open: (EvidenceRef) -> Unit) {
    AssistChip(
        onClick = { open(ref) },
        label = {
            Text("[${ref.source} ${ref.feature ?: "L${ref.lineNumber}"}]", Modifier.padding(vertical = 4.dp))
        },
        modifier = Modifier.sizeIn(minHeight = 48.dp, minWidth = 48.dp),
    )
}

@Composable
internal fun ToolTraceGroup(turn: DiagnosisTurn, running: Boolean, open: (EvidenceRef) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(if (expanded) R.string.ai_expanded else R.string.ai_collapsed)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp)
                .semantics { stateDescription = description }.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.AutoMirrored.Rounded.ManageSearch, null)
                Text(if (running) stringResource(R.string.ai_lookup, turn.traces.size + 1)
                    else stringResource(R.string.ai_diag_trace_summary, turn.traces.size), Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge)
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (expanded) turn.traces.forEach { trace ->
                var detail by remember { mutableStateOf(false) }
                val args = remember(trace) { Json.parseToJsonElement(trace.arguments).jsonObject }
                val matches = remember(trace) { runCatching {
                    Json.parseToJsonElement(trace.result).jsonObject["matches"]?.jsonArray
                }.getOrNull() }
                val label = when (trace.tool) {
                    OVERVIEW -> R.string.ai_overview
                    INSPECT -> R.string.ai_inspect
                    SEARCH -> R.string.ai_search
                    COMPARE -> R.string.ai_diag_compare_changes
                    else -> R.string.ai_suggest
                }
                HorizontalDivider()
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
                    val summary = listOfNotNull(args["sim_alias"], args["source"], args["keywords"], args["key_filter"]).joinToString(" · ")
                    if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall)
                    if (matches != null) {
                        Text(stringResource(R.string.ai_hits, matches.size))
                        if (matches.any { it.jsonObject["clipped"] == JsonPrimitive(true) } || "\"hasMore\":true" in trace.result)
                            Text(stringResource(R.string.ai_truncated))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            matches.take(MAX_TRACE_CHIPS).forEach {
                                val obj = it.jsonObject
                                EvidenceChip(EvidenceRef(turn.snapshotId, obj.getValue("source").jsonPrimitive.content,
                                    lineNumber = obj.getValue("lineNumber").jsonPrimitive.int), open)
                            }
                            val remaining = matches.size - MAX_TRACE_CHIPS
                            if (remaining > 0) {
                                Surface(
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text(stringResource(R.string.ai_more_hits, remaining),
                                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    TextButton(onClick = { detail = !detail }) {
                        Text(stringResource(if (detail) R.string.ai_hide_summary else R.string.ai_view_summary))
                    }
                    if (detail) CodePanel(trace.result)
                }
            }
        }
    }
}

@Composable
internal fun EvidenceViewerSheet(vm: AiDiagnosisViewModel, ref: EvidenceRef, alias: String?, state: DiagnosisState, dismiss: () -> Unit) {
    val valid = ref.snapshotId == state.snapshot?.snapshotId || ref.snapshotId == state.previous?.snapshotId
    var loading by remember(ref) { mutableStateOf(true) }
    var evidence by remember(ref) { mutableStateOf<Evidence?>(null) }
    LaunchedEffect(ref, valid) {
        evidence = if (valid) vm.session.evidence(ref, alias) else null
        loading = false
    }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(sourceLabel(ref.source) + " · " + (ref.feature ?: "L${ref.lineNumber}"), style = MaterialTheme.typography.titleLarge)
            val data = evidence
            if (loading) CircularProgressIndicator() else if (!valid || data == null) {
                AiNotice(stringResource(R.string.ai_gone), warning = true)
            } else {
                Text(aiTime(data.time))
                SelectionContainer {
                    Column(Modifier.horizontalScroll(rememberScrollState())) {
                        val colors = MaterialTheme.colorScheme
                        // 用当前片段的最大位数对齐等宽行号，避免固定宽度挤占代码空间。
                        val digits = data.lines.maxOf { it.first }.toString().length
                        data.lines.forEach { (n, line) ->
                            val highlight = n == (ref.lineNumber ?: 0)
                            Surface(
                                color = if (highlight) colors.tertiaryContainer else Color.Transparent,
                                contentColor = if (highlight) colors.onTertiaryContainer else colors.onSurface,
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (n > 0) Text(n.toString().padStart(digits), fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (highlight) LocalContentColor.current else colors.onSurfaceVariant)
                                    Text(line, fontFamily = FontFamily.Monospace, color = LocalContentColor.current)
                                }
                            }
                        }
                    }
                }
                val clipboard = LocalClipboardManager.current
                IconButton(onClick = { clipboard.setText(AnnotatedString(data.lines.joinToString("\n") { it.second })) }) {
                    Icon(Icons.Rounded.ContentCopy, stringResource(R.string.ai_copy))
                }
            }
        }
    }
}
