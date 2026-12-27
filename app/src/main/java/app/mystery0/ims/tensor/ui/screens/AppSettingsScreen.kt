package app.mystery0.ims.tensor.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.mystery0.ims.tensor.AppTheme
import app.mystery0.ims.tensor.BuildConfig
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ui.components.GroupedSettingsItem
import app.mystery0.ims.tensor.ui.components.ScrollEndSpacer
import app.mystery0.ims.tensor.ui.components.SettingsSection
import app.mystery0.ims.tensor.ui.components.pageContentInsets
import app.mystery0.ims.tensor.ui.components.pageContentPadding
import java.util.Locale

@Composable
fun AppSettingsScreen(
    aiModel: String?,
    onOpenAiDiagnostics: () -> Unit,
    theme: AppTheme,
    backendReady: Boolean,
    exportingDiagnostics: Boolean,
    captureBusy: Boolean,
    languageTag: String,
    supportedLanguageTags: List<String>,
    onSelectTheme: (AppTheme) -> Unit,
    onExportDiagnostics: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onBack: () -> Unit,
) {
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    fun openLink(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.settings_link_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
    Scaffold(contentWindowInsets = pageContentInsets, topBar = {
        CenterAlignedTopAppBar(
            title = { Text(stringResource(R.string.app_settings)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back))
                }
            },
        )
    }) { padding ->
        Column(
            Modifier.pageContentPadding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            SettingsSection(stringResource(R.string.settings_appearance)) {
                GroupedSettingsItem(
                    title = stringResource(R.string.settings_theme), summary = themeLabel(theme),
                    first = true,
                    icon = Icons.Rounded.Palette, onClick = { dialog = "theme" },
                )
                GroupedSettingsItem(
                    title = stringResource(R.string.app_language),
                    last = true,
                    summary = languageLabel(languageTag.substringBefore(',')),
                    icon = Icons.Rounded.Language, onClick = { dialog = "language" },
                )
            }
            SettingsSection(stringResource(R.string.settings_diagnostics)) {
                GroupedSettingsItem(
                    title = stringResource(R.string.ai_diag_title),
                    summary = aiModel?.let { stringResource(R.string.ai_entry_model, it) }
                        ?: stringResource(R.string.ai_diag_entry_summary_unconfigured),
                    first = true, last = false, icon = Icons.Rounded.AutoAwesome,
                    onClick = onOpenAiDiagnostics,
                )
                GroupedSettingsItem(
                    title = stringResource(R.string.diagnostics_export_title),
                    summary = stringResource(
                        if (exportingDiagnostics) R.string.diagnostics_exporting else R.string.diagnostics_export_summary,
                    ),
                    first = false,
                    last = true,
                    icon = Icons.Rounded.BugReport,
                    trailing = if (exportingDiagnostics) {
                        { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                    } else null,
                    enabled = !captureBusy && !exportingDiagnostics,
                    onClick = if (exportingDiagnostics || captureBusy) null else {
                        { dialog = if (backendReady) "export_ready" else "export_not_ready" }
                    },
                )
            }
            SettingsSection(stringResource(R.string.settings_about)) {
                GroupedSettingsItem(
                    title = stringResource(R.string.settings_version),
                    first = true,
                    summary = stringResource(R.string.settings_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    icon = Icons.Rounded.Info,
                )
                GroupedSettingsItem(
                    title = "PixelTailorCN", summary = "pixel.mystery0.app", icon = Icons.Rounded.Public,
                    onClick = { openLink("https://pixel.mystery0.app") },
                )
                GroupedSettingsItem(
                    last = true,
                    title = stringResource(R.string.settings_telegram), summary = "@pixel_tailor_cn", icon = Icons.Rounded.Forum,
                    onClick = { openLink("https://t.me/pixel_tailor_cn") },
                )
            }
            ScrollEndSpacer(padding)
        }
    }
    when (dialog) {
        "theme" -> SettingsChoiceDialog(
            title = stringResource(R.string.settings_theme),
            values = AppTheme.entries.map { it.name },
            labels = AppTheme.entries.map { themeLabel(it) },
            selected = theme.name, onDismiss = { dialog = null },
            onConfirm = { dialog = null; onSelectTheme(AppTheme.valueOf(it)) },
        )
        "language" -> {
            val tags = listOf("") + supportedLanguageTags
            SettingsChoiceDialog(
                title = stringResource(R.string.app_language), values = tags,
                labels = tags.map { languageLabel(it) }, selected = languageTag.substringBefore(','),
                onDismiss = { dialog = null }, onConfirm = { dialog = null; onSelectLanguage(it) },
            )
        }
        "export_ready" -> AlertDialog(
            onDismissRequest = { dialog = null },
            icon = { Icon(Icons.Rounded.BugReport, contentDescription = null) },
            title = { Text(stringResource(R.string.diagnostics_confirm_title)) },
            text = { Text(stringResource(R.string.diagnostics_confirm_message)) },
            confirmButton = {
                TextButton(onClick = { dialog = null; onExportDiagnostics() }) {
                    Text(stringResource(R.string.diagnostics_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
        "export_not_ready" -> AlertDialog(
            onDismissRequest = { dialog = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.diagnostics_backend_not_ready_title)) },
            text = { Text(stringResource(R.string.diagnostics_backend_not_ready_message)) },
            confirmButton = {
                TextButton(onClick = { dialog = null; onExportDiagnostics() }) {
                    Text(stringResource(R.string.diagnostics_export_anyway_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun themeLabel(theme: AppTheme): String = stringResource(when (theme) {
    AppTheme.SYSTEM -> R.string.app_language_auto
    AppTheme.LIGHT -> R.string.settings_theme_light
    AppTheme.DARK -> R.string.settings_theme_dark
})

@Composable
private fun languageLabel(tag: String): String = when (tag) {
    "" -> stringResource(R.string.app_language_auto)
    "en" -> "English"
    "zh-CN" -> "简体中文"
    // 使用本语言名称，便于切换到陌生语言后恢复。
    else -> Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
}

@Composable
private fun SettingsChoiceDialog(
    title: String, values: List<String>, labels: List<String>, selected: String,
    onDismiss: () -> Unit, onConfirm: (String) -> Unit,
) {
    var draft by rememberSaveable(selected) { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                values.forEachIndexed { index, value ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = draft == value, role = Role.RadioButton, onClick = { draft = value })
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = draft == value, onClick = null)
                        Text(labels[index], Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = draft in values, onClick = { onConfirm(draft) }) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
