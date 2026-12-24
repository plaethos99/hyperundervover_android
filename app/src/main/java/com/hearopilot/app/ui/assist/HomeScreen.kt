package com.hearopilot.app.ui.assist

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hearopilot.app.assist.ChatRunner
import com.hearopilot.app.assist.ImagePrep
import com.hearopilot.app.assist.ScreenCaptureActivity
import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.domain.model.InsightStrategy
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.RecordingMode
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.hearopilot.app.presentation.sessions.SessionsViewModel
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: android.content.Context,
    val store: AssistStore,
    liveAssistRepository: LiveAssistRepository,
    private val chats: ChatRunner
) : ViewModel() {
    val settings = liveAssistRepository.getSettings()

    /** Prepares the image and opens it as a new chat, which answers it right away. */
    fun snap(uri: android.net.Uri, instruction: String, fromCamera: Boolean, onReady: (String) -> Unit, onFailed: () -> Unit) {
        viewModelScope.launch {
            runCatching { ImagePrep.fromUri(context, uri) }
                .onSuccess { onReady(chats.startImageChat(it, instruction, fromCamera)) }
                .onFailure { onFailed() }
        }
    }
}

/**
 * The first screen: Interview mode and Meet mode, then Snap and Chat, then what answers depend on.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigate: (String) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
    sessionsViewModel: SessionsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle(LiveAssistSettings())
    val resume by viewModel.store.resume.collectAsStateWithLifecycle("")
    val prompt by viewModel.store.customPrompt.collectAsStateWithLifecycle("")
    val jd by viewModel.store.jobDescription.collectAsStateWithLifecycle("")
    var showSnap by remember { mutableStateOf(false) }

    if (showSnap) SnapSheet(viewModel, onNavigate, onDismiss = { showSnap = false })

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { onNavigate("search") }) {
                        Icon(AppIcons.Search, contentDescription = null)
                    }
                    IconButton(onClick = { onNavigate("settings") }) {
                        Icon(AppIcons.Settings, contentDescription = stringResource(R.string.home_open_settings))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (settings.cloudSpeechOrder.isEmpty() || settings.deepSeekApiKey.isBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { onNavigate("settings") },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Text(
                        stringResource(R.string.home_keys_missing),
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            ModeCard(
                icon = Icons.Outlined.RecordVoiceOver,
                title = stringResource(R.string.home_interview_title),
                description = stringResource(R.string.home_interview_desc),
                onClick = { context.startActivity(Intent(context, InterviewActivity::class.java)) }
            )
            ModeCard(
                icon = Icons.Outlined.Groups,
                title = stringResource(R.string.home_meet_title),
                description = stringResource(R.string.home_meet_desc),
                onClick = {
                    sessionsViewModel.createSession(null, RecordingMode.SHORT_MEETING, null, InsightStrategy.REAL_TIME, null) {
                        onNavigate("recording/$it")
                    }
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ModeCard(
                    icon = Icons.Outlined.PhotoCamera,
                    title = stringResource(R.string.home_snap_title),
                    description = stringResource(R.string.home_snap_desc),
                    onClick = { showSnap = true },
                    modifier = Modifier.weight(1f)
                )
                ModeCard(
                    icon = Icons.AutoMirrored.Outlined.Chat,
                    title = stringResource(R.string.home_chat_title),
                    description = stringResource(R.string.home_chat_desc),
                    onClick = { onNavigate("chat") },
                    modifier = Modifier.weight(1f)
                )
            }

            HearingSourceCard()

            SectionTitle(stringResource(R.string.home_section_setup))
            Card(modifier = Modifier.fillMaxWidth()) {
                LinkRow(
                    title = stringResource(R.string.home_resume),
                    description = stringResource(if (resume.isBlank()) R.string.home_resume_empty else R.string.home_resume_loaded),
                    onClick = { onNavigate("document/${DocumentKind.RESUME.name}") }
                )
                HorizontalDivider()
                LinkRow(
                    title = stringResource(R.string.home_custom_prompt),
                    description = stringResource(if (prompt.isBlank()) R.string.home_custom_prompt_empty else R.string.home_custom_prompt_loaded),
                    onClick = { onNavigate("document/${DocumentKind.CUSTOM_PROMPT.name}") }
                )
                HorizontalDivider()
                LinkRow(
                    title = stringResource(R.string.home_job_description),
                    description = stringResource(if (jd.isBlank()) R.string.home_job_description_empty else R.string.home_job_description_loaded),
                    onClick = { onNavigate("document/${DocumentKind.JOB_DESCRIPTION.name}") }
                )
            }

            SectionTitle(stringResource(R.string.home_section_history))
            Card(modifier = Modifier.fillMaxWidth()) {
                LinkRow(title = stringResource(R.string.home_interview_history), description = null, onClick = { onNavigate("interview_history") })
                HorizontalDivider()
                LinkRow(title = stringResource(R.string.home_meet_history), description = null, onClick = { onNavigate("sessions") })
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
}

@Composable
private fun ModeCard(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LinkRow(title: String, description: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SnapSheet(viewModel: HomeViewModel, onNavigate: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var instruction by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val picker = rememberImagePicker { uri, fromCamera ->
        viewModel.snap(
            uri, instruction, fromCamera,
            onReady = { id ->
                onDismiss()
                onNavigate("chat/$id")
            },
            onFailed = { failed = true }
        )
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(stringResource(R.string.snap_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = instruction,
                onValueChange = { instruction = it },
                label = { Text(stringResource(R.string.snap_instruction_hint)) },
                modifier = Modifier.fillMaxWidth()
            )
            if (failed) Text(stringResource(R.string.snap_failed), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = picker.openCamera) { Text(stringResource(R.string.snap_camera)) }
            TextButton(onClick = picker.openGallery) { Text(stringResource(R.string.snap_gallery)) }
            TextButton(onClick = {
                context.startActivity(ScreenCaptureActivity.intent(context, ScreenCaptureActivity.SWITCH_DELAY_MILLIS))
                onDismiss()
            }) { Text(stringResource(R.string.snap_screen)) }
            Text(
                stringResource(R.string.snap_screen_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
