package app.mystery0.ims.tensor.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*

@Composable
internal fun AiConfirmation(
    title: Int, message: String, action: Int, dismiss: () -> Unit,
    icon: ImageVector = Icons.Rounded.WarningAmber,
    cancel: Int = android.R.string.cancel, secondary: () -> Unit = dismiss, confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Icon(icon, null) },
        title = { Text(stringResource(title)) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(action)) } },
        dismissButton = { TextButton(onClick = secondary) { Text(stringResource(cancel)) } },
    )
}

/** 保存用户主动发起的单次动作。拒绝后只提供设置入口，离开页面丢弃动作。 */
@Composable
internal fun rememberLanGate(): (AiEndpoint, () -> Unit) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var explanation by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val next = pending
        pending = null
        if (granted) next?.invoke() else denied = true
    }
    if (explanation) AiConfirmation(R.string.ai_lan_title,
        stringResource(R.string.ai_lan_reason),
        R.string.request_permission, { explanation = false; pending = null }, Icons.Rounded.Router) {
        explanation = false
        if (Build.VERSION.SDK_INT >= 37) launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    if (denied) AiConfirmation(R.string.ai_lan_title,
        stringResource(R.string.ai_lan_denied),
        R.string.ai_open_permissions, { denied = false }) {
        denied = false
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    return { endpoint, action ->
        if (Build.VERSION.SDK_INT >= 37 && endpoint.requiresLocalNetworkPermission(Build.VERSION.SDK_INT) &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            pending = action
            explanation = true
        } else action()
    }
}

@Composable
internal fun AiNotice(text: String, icon: ImageVector = Icons.Rounded.Info, warning: Boolean = false, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = when {
        error -> colors.errorContainer
        warning -> colors.tertiaryContainer
        else -> colors.surfaceContainerHigh
    }) {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null)
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}
