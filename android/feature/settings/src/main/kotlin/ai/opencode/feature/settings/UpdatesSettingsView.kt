package ai.opencode.feature.settings

import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.system.updates.UpdateFrequency
import ai.opencode.feature.system.updates.UpdateState
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** Settings › Updates: check, download and install the latest GitHub release; automatic check options. */
@Composable
fun UpdatesSettingsView(store: SettingsStore) {
    val updates by store.observe { it.updates }
    val send = { action: UpdatesFeature.Action -> store.send(SettingsFeature.Action.Updates(action)) }
    val status = updates.status
    val busy = status is UpdateState.Checking || status is UpdateState.Downloading || status is UpdateState.Installing
    val lastChecked = if (updates.lastCheck > 0) {
        remember(updates.lastCheck) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(updates.lastCheck)) }
    } else {
        stringResource(R.string.settings_updates_never_checked)
    }
    val daily = stringResource(R.string.settings_updates_frequency_daily)
    val weekly = stringResource(R.string.settings_updates_frequency_weekly)
    val frequencyLabel = when (updates.frequency) {
        UpdateFrequency.Daily -> daily
        UpdateFrequency.Weekly -> weekly
    }
    val sectionHeader = stringResource(R.string.settings_updates_section_header)
    val debugNote = stringResource(R.string.settings_updates_debug_note)
    val optionsHeader = stringResource(R.string.settings_updates_options_header)
    val optionsFooter = stringResource(R.string.settings_updates_options_footer)

    SettingsPageScaffold(title = stringResource(R.string.settings_updates_title), store = store) {
        settingsSection(
            key = "updates-status",
            header = sectionHeader,
            description = if (updates.supported) null else debugNote,
            footer = { UpdatesStatusFooter(status) },
        ) {
            SettingsValueRow(
                stringResource(R.string.settings_updates_version),
                stringResource(R.string.settings_updates_version_value, updates.currentVersion, AppVersion.current.build),
            )
            SettingsDivider()
            SettingsValueRow(stringResource(R.string.settings_updates_last_checked), lastChecked)
            SettingsDivider()
            SettingsButtonRow(
                title = stringResource(R.string.settings_updates_check_now),
                onClick = { send(UpdatesFeature.Action.CheckNow) },
                symbol = SFSymbol.ArrowTriangle2Circlepath,
                enabled = updates.supported && !busy,
            )
            when (status) {
                is UpdateState.Available -> {
                    SettingsDivider()
                    SettingsButtonRow(
                        title = stringResource(R.string.settings_updates_download_and_install, status.release.version),
                        onClick = { send(UpdatesFeature.Action.DownloadAndInstall(status.release)) },
                        symbol = SFSymbol.ArrowDownCircleFill,
                        enabled = updates.supported,
                    )
                }
                is UpdateState.Downloading -> {
                    SettingsDivider()
                    DownloadProgressRow(status)
                }
                is UpdateState.ReadyToInstall -> {
                    SettingsDivider()
                    SettingsButtonRow(
                        title = stringResource(R.string.settings_updates_install, status.release.version),
                        onClick = { send(UpdatesFeature.Action.InstallPrepared(status)) },
                        symbol = SFSymbol.ArrowDownCircleFill,
                        enabled = updates.supported,
                    )
                }
                is UpdateState.Installing -> {
                    SettingsDivider()
                    SettingsButtonRow(
                        title = stringResource(R.string.settings_updates_install_again),
                        onClick = { send(UpdatesFeature.Action.Reinstall(status)) },
                        symbol = SFSymbol.ArrowTriangle2Circlepath,
                        enabled = updates.supported,
                    )
                }
                is UpdateState.Failed -> {
                    SettingsDivider()
                    SettingsButtonRow(
                        title = stringResource(R.string.settings_updates_try_again),
                        onClick = { send(UpdatesFeature.Action.CheckNow) },
                        symbol = SFSymbol.ArrowTriangle2Circlepath,
                        enabled = updates.supported,
                    )
                }
                else -> Unit
            }
        }
        settingsSection(
            key = "updates-options",
            header = optionsHeader,
            footer = footerText(optionsFooter),
        ) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_updates_auto_check),
                checked = updates.autoCheck,
                onCheckedChange = { send(UpdatesFeature.Action.AutoCheckChanged(it)) },
            )
            if (updates.autoCheck) {
                SettingsDivider()
                SettingsMenuRow(
                    title = stringResource(R.string.settings_updates_frequency),
                    value = frequencyLabel,
                    selection = updates.frequency,
                    options = listOf(
                        SettingsMenuOption(UpdateFrequency.Daily, daily),
                        SettingsMenuOption(UpdateFrequency.Weekly, weekly),
                    ),
                    onSelect = { send(UpdatesFeature.Action.FrequencyChanged(it)) },
                )
                SettingsDivider()
                SettingsToggleRow(
                    title = stringResource(R.string.settings_updates_notify),
                    checked = updates.notify,
                    onCheckedChange = { send(UpdatesFeature.Action.NotifyChanged(it)) },
                )
                SettingsDivider()
                SettingsToggleRow(
                    title = stringResource(R.string.settings_updates_auto_download),
                    checked = updates.autoDownload,
                    onCheckedChange = { send(UpdatesFeature.Action.AutoDownloadChanged(it)) },
                )
            }
        }
        settingsSection(key = "updates-releases") {
            SettingsButtonRow(
                title = stringResource(R.string.settings_updates_release_notes_link),
                onClick = { send(UpdatesFeature.Action.ReleasesOpened) },
                symbol = SFSymbol.ArrowUpRightSquare,
            )
        }
    }
}

@Composable
private fun DownloadProgressRow(status: UpdateState.Downloading) {
    SettingsRowFrame {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsRowText(stringResource(R.string.settings_updates_downloading, status.release.version, (status.progress * 100).toInt()), null)
            LinearProgressIndicator(
                progress = { status.progress },
                modifier = Modifier.fillMaxWidth(),
                trackColor = OpenCodeTheme.colors.rowDivider,
            )
        }
    }
}

@Composable
private fun UpdatesStatusFooter(status: UpdateState) {
    when (status) {
        UpdateState.Idle -> Unit
        UpdateState.Checking -> SettingsFooterText(stringResource(R.string.settings_updates_checking))
        UpdateState.UpToDate -> SettingsFooterText(stringResource(R.string.settings_updates_up_to_date))
        is UpdateState.Available -> {
            val context = LocalContext.current
            val text = if (status.release.sizeBytes > 0) {
                stringResource(R.string.settings_updates_available, status.release.version, Formatter.formatShortFileSize(context, status.release.sizeBytes))
            } else {
                stringResource(R.string.settings_updates_available_unknown_size, status.release.version)
            }
            HighlightedFooterText(text)
            if (status.release.notes.isNotBlank()) SettingsFooterText(status.release.notes.take(1200))
        }
        is UpdateState.Downloading -> Unit
        is UpdateState.ReadyToInstall -> {
            status.note?.let { SettingsFooterText(it) }
            HighlightedFooterText(stringResource(R.string.settings_updates_ready, status.release.version))
        }
        is UpdateState.Installing -> SettingsFooterText(stringResource(R.string.settings_updates_installing, status.release.version))
        is UpdateState.Failed -> Text(status.message, style = SettingsText.summary, color = OpenCodeTheme.colors.destructive)
    }
}

@Composable
private fun HighlightedFooterText(text: String) {
    Text(text, style = SettingsText.summary, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
}
