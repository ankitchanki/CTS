package io.github.ankitchanki.circlet.ui.activity

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.ankitchanki.circlet.R
import io.github.ankitchanki.circlet.config.ActiveCorners
import io.github.ankitchanki.circlet.config.AppConfig
import io.github.ankitchanki.circlet.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GestureControls(
    appConfig: Map<String, Any>,
    canDrawOverlays: Boolean,
    viewModel: SettingsViewModel,
) {
    val context = LocalContext.current
    val enabled = appConfig[AppConfig.KEY_CORNER_GESTURE] as Boolean
    val paused = appConfig[AppConfig.KEY_GESTURES_PAUSED] as Boolean
    val assistantStatus by viewModel.assistantSetupStatus.collectAsState()
    val usageAccess by viewModel.usageAccess.collectAsState()
    val exclusions = (appConfig[AppConfig.KEY_EXCLUDED_APPS] as? Set<*>)
        .orEmpty().filterIsInstance<String>().toSet()
    val corners = AppConfig.activeCorners(appConfig[AppConfig.KEY_ACTIVE_CORNERS] as Int)
    var cornerMenu by remember { mutableStateOf(false) }
    var appPicker by remember { mutableStateOf(false) }

    if (enabled) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.active_corners)) },
            trailingContent = {
                Box {
                    TextButton(onClick = { cornerMenu = true }) { Text(stringResource(corners.label())) }
                    DropdownMenu(expanded = cornerMenu, onDismissRequest = { cornerMenu = false }) {
                        ActiveCorners.entries.forEach { corner ->
                            DropdownMenuItem(
                                text = { Text(stringResource(corner.label())) },
                                onClick = {
                                    viewModel.updateAppConfig(AppConfig.KEY_ACTIVE_CORNERS, corner.ordinal)
                                    cornerMenu = false
                                },
                            )
                        }
                    }
                }
            },
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.pause_gestures)) },
            supportingContent = { Text(stringResource(R.string.pause_gestures_summary)) },
            trailingContent = {
                Switch(checked = paused, onCheckedChange = {
                    viewModel.updateAppConfig(AppConfig.KEY_GESTURES_PAUSED, it)
                })
            },
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.excluded_apps)) },
            supportingContent = {
                Text(stringResource(if (usageAccess) R.string.excluded_apps_summary else R.string.excluded_apps_permission))
            },
            trailingContent = {
                TextButton(onClick = {
                    if (usageAccess) {
                        appPicker = true
                    } else {
                        runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                            .onFailure {
                                Toast.makeText(context, R.string.usage_settings_unavailable,
                                    Toast.LENGTH_LONG).show()
                            }
                    }
                }) {
                    Text(stringResource(if (usageAccess) R.string.choose_apps else R.string.grant))
                }
            },
        )
    }

    val setupMessage = when {
        !enabled -> R.string.gesture_setup_disabled
        paused -> R.string.gesture_setup_paused
        !canDrawOverlays -> R.string.overlay_permission_required
        else -> assistantStatus
    }
    ListItem(
        headlineContent = { Text(stringResource(R.string.gesture_setup_check)) },
        supportingContent = { Text(stringResource(setupMessage)) },
        trailingContent = {
            val settingsIntent = when (setupMessage) {
                R.string.gesture_setup_assistant -> Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                R.string.overlay_permission_required -> Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")
                )
                else -> null
            }
            if (settingsIntent != null) {
                TextButton(onClick = { runCatching { context.startActivity(settingsIntent) } }) {
                    Text(stringResource(R.string.open))
                }
            }
        },
    )
    if (enabled && canDrawOverlays && !paused) {
        CornerGestureGuide(onShowMe = viewModel::showCornerHint, onTest = viewModel::testSwipe)
    }
    if (appPicker) {
        ExcludedAppsDialog(exclusions, onDismiss = { appPicker = false }) { selected ->
            viewModel.updateAppConfig(AppConfig.KEY_EXCLUDED_APPS, selected)
            appPicker = false
        }
    }
}

private fun ActiveCorners.label() = when (this) {
    ActiveCorners.Both -> R.string.corners_both
    ActiveCorners.Left -> R.string.corner_left
    ActiveCorners.Right -> R.string.corner_right
}

@Composable
private fun ExcludedAppsDialog(
    exclusions: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit,
) {
    val context = LocalContext.current
    val apps by produceState<List<Pair<String, String>>?>(null) {
        value = withContext(Dispatchers.IO) {
            val manager = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            manager.queryIntentActivities(launcher, 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != context.packageName }
                .map { it.activityInfo.packageName to it.loadLabel(manager).toString() }
                .sortedBy { it.second.lowercase() }
        }
    }
    var selected by remember { mutableStateOf(exclusions) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.excluded_apps)) },
        text = {
            val installed = apps
            if (installed == null) {
                Text(stringResource(R.string.loading_apps))
            } else {
                val installedPackages = installed.map { it.first }.toSet()
                val choices = installed + (exclusions - installedPackages).sorted().map { it to it }
                LazyColumn(Modifier.height(320.dp)) {
                    items(choices, key = { it.first }) { (packageName, label) ->
                        val checked = packageName in selected
                        val onToggle: (Boolean) -> Unit = { isChecked ->
                            selected = if (isChecked) selected + packageName else selected - packageName
                        }
                        ListItem(
                            modifier = Modifier.toggleable(
                                value = checked,
                                role = Role.Checkbox,
                                onValueChange = onToggle,
                            ),
                            headlineContent = { Text(label) },
                            trailingContent = {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = null,
                                )
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = apps != null, onClick = { onSave(selected) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
