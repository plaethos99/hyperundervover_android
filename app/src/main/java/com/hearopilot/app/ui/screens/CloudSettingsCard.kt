package com.hearopilot.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hearopilot.app.domain.model.DownloadState
import com.hearopilot.app.domain.model.TranscriptionProvider
import com.hearopilot.app.presentation.settings.CloudSettingsViewModel
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons

/**
 * Settings card for cloud models and API keys, and the optional on-device speech model.
 * Tapping the header opens the same sheet as the Assist tab's settings button.
 */
@Composable
fun CloudSettingsCard(viewModel: CloudSettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sttState by viewModel.sttDownloadState.collectAsStateWithLifecycle()
    val isSttDownloaded by viewModel.isSttDownloaded.collectAsStateWithLifecycle()
    var showSheet by remember { mutableStateOf(false) }

    if (showSheet) {
        LiveAssistSettingsSheet(
            settings = settings,
            onSave = {
                viewModel.save(it)
                showSheet = false
            },
            onDismiss = { showSheet = false }
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showSheet = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(AppIcons.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_cloud_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(R.string.settings_cloud_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

        // Optional on-device speech model (Parakeet).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.cloud_stt_model_title), style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = when {
                        isSttDownloaded -> stringResource(R.string.cloud_stt_model_ready)
                        sttState is DownloadState.Downloading ->
                            stringResource(R.string.cloud_stt_model_downloading, (sttState as DownloadState.Downloading).progress.percentage)
                        sttState is DownloadState.Error -> (sttState as DownloadState.Error).message
                        settings.transcriptionProvider == TranscriptionProvider.ON_DEVICE ->
                            stringResource(R.string.cloud_stt_model_needed)
                        else -> stringResource(R.string.cloud_stt_model_optional)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when {
                isSttDownloaded -> Icon(AppIcons.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                sttState is DownloadState.Downloading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                else -> OutlinedButton(onClick = { viewModel.startSttDownload() }) {
                    Text(stringResource(R.string.cloud_stt_model_download))
                }
            }
        }
    }
}
