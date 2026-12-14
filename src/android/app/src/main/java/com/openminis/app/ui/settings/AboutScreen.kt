package com.openminis.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.BuildConfig
import com.openminis.app.R
import com.openminis.app.data.AppUpdateManager
import com.openminis.app.data.UpdateChecker
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** 关于页只管展示和检查。下载交给 Releases 页面，安装必须由用户亲手确认。 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val state by AppUpdateManager.state.collectAsState()
    val scope = rememberCoroutineScope()

    SettingsScaffold(
        title = stringResource(R.string.about_title),
        onBack = onBack,
        navigation = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.about_back))
            }
        },
    ) {
        SettingsSection {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                }
                Text(
                    stringResource(R.string.about_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsSection(header = stringResource(R.string.about_app_info)) {
            SettingsRow(
                title = stringResource(R.string.about_version),
                subtitle = stringResource(R.string.about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                showChevron = false,
            )
            SettingsRow(
                title = stringResource(R.string.about_github),
                subtitle = UpdateChecker.REPOSITORY_URL,
                onClick = { openAboutLink(context, UpdateChecker.REPOSITORY_URL) },
                showDivider = false,
            )
        }

        SettingsSection(
            header = stringResource(R.string.about_updates),
            footer = stringResource(R.string.about_auto_check_footer),
        ) {
            SettingsRow(
                title = stringResource(if (state.isChecking) R.string.about_checking else R.string.about_check_updates),
                subtitle = stringResource(R.string.about_check_updates_subtitle),
                onClick = if (state.isChecking) null else ({ scope.launch { AppUpdateManager.check(context) }; Unit }),
                showChevron = false,
                trailing = if (state.isChecking) ({
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }) else null,
            )
            SettingsSwitchRow(
                title = stringResource(R.string.about_auto_check),
                subtitle = stringResource(R.string.about_auto_check_subtitle),
                checked = state.autoCheckEnabled,
                onCheckedChange = { enabled ->
                    AppUpdateManager.setAutoCheckEnabled(context, enabled)
                    if (enabled) scope.launch { AppUpdateManager.check(context, automatic = true) }
                },
                showDivider = false,
            )
        }
        if (state.lastCheckAtMs > 0L) {
            Text(
                text = stringResource(
                    R.string.about_last_checked,
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(state.lastCheckAtMs)),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            )
        }
        state.result?.let { result ->
            SettingsSection {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(updateResultText(result), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { openAboutLink(context, UpdateChecker.RELEASES_URL) }) {
                        Text(stringResource(R.string.about_open_releases))
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun updateResultText(result: UpdateChecker.CheckResult): String = when (result) {
    is UpdateChecker.CheckResult.UpdateAvailable -> stringResource(R.string.about_update_available, result.versionName)
    UpdateChecker.CheckResult.UpToDate -> stringResource(R.string.about_up_to_date)
    UpdateChecker.CheckResult.NoReleaseAvailable -> stringResource(R.string.about_no_release)
    is UpdateChecker.CheckResult.NoApkAsset -> stringResource(R.string.about_no_apk, result.tagName)
    UpdateChecker.CheckResult.Forbidden -> stringResource(R.string.about_check_forbidden)
    UpdateChecker.CheckResult.NetworkUnreachable -> stringResource(R.string.about_check_network_error)
    is UpdateChecker.CheckResult.Error -> stringResource(R.string.about_check_error, result.message)
}

/** 放在根主题下：从任何页面回到前台都能检查，不靠进关于页才触发。 */
@Composable
fun AppUpdateHost() {
    val context = LocalContext.current
    val state by AppUpdateManager.state.collectAsState()
    LaunchedEffect(context) { AppUpdateManager.init(context) }
    state.updatePrompt?.let { update ->
        AlertDialog(
            onDismissRequest = { AppUpdateManager.dismissPrompt() },
            title = { Text(stringResource(R.string.about_update_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.about_update_versions, BuildConfig.VERSION_NAME, update.versionName))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        update.changelog.take(4_000).ifBlank { stringResource(R.string.about_update_notes_empty) },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    AppUpdateManager.dismissPrompt()
                    openAboutLink(context, update.releaseUrl)
                }) { Text(stringResource(R.string.about_open_releases)) }
            },
            dismissButton = {
                TextButton(onClick = { AppUpdateManager.dismissPrompt() }) { Text(stringResource(R.string.about_later)) }
            },
        )
    }
}

private fun openAboutLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: android.content.ActivityNotFoundException) {
        Toast.makeText(context, R.string.about_open_link_failed, Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.about_open_link_failed, Toast.LENGTH_LONG).show()
    }
}
