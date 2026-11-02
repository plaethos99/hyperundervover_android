package com.hearopilot.app.ui.assist

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.hearopilot.app.assist.ImagePrep
import com.hearopilot.app.assist.InterviewController
import com.hearopilot.app.assist.InterviewService
import com.hearopilot.app.assist.SpeechToText
import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.data.assist.HearingSource
import com.hearopilot.app.data.assist.MeetCaptions
import com.hearopilot.app.data.assist.SystemAudio
import com.hearopilot.app.domain.assist.InteractionMode
import com.hearopilot.app.domain.assist.InterviewTurn
import com.hearopilot.app.domain.assist.VoiceMode
import com.hearopilot.app.domain.model.ThemeMode
import com.hearopilot.app.presentation.settings.SettingsViewModel
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.ui.theme.LibellulaTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Interview mode. A separate activity so it can show over the lock screen and keep the screen
 * on, while Settings, chats and history still need an unlock.
 */
@AndroidEntryPoint
class InterviewActivity : ComponentActivity() {

    @Inject lateinit var store: AssistStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        lifecycleScope.launch {
            store.blockScreenshots.collect { block ->
                if (block) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        setContent {
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
            LibellulaTheme(themeMode = settings.themeMode) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    InterviewScreen(onLeave = { finish() })
                }
            }
        }
    }
}

@HiltViewModel
class InterviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val controller: InterviewController,
    val store: AssistStore,
    speech: SpeechToText
) : ViewModel() {
    val usingBackup = speech.usingBackup

    fun setWeb(on: Boolean) = viewModelScope.launch { store.saveWebSearch(on) }

    fun sendImage(uri: Uri, instruction: String, fromCamera: Boolean) {
        viewModelScope.launch {
            runCatching { ImagePrep.fromUri(context, uri) }
                .onSuccess { controller.askImage(it, instruction, fromCamera) }
                .onFailure { Toast.makeText(context, R.string.snap_failed, Toast.LENGTH_SHORT).show() }
        }
    }
}

@Composable
fun InterviewScreen(onLeave: () -> Unit, viewModel: InterviewViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by viewModel.controller.state.collectAsStateWithLifecycle()
    val sessionId by viewModel.controller.sessionId.collectAsStateWithLifecycle()
    val source by viewModel.controller.source.collectAsStateWithLifecycle()
    val web by viewModel.store.webSearch.collectAsStateWithLifecycle(false)
    val usingBackup by viewModel.usingBackup.collectAsStateWithLifecycle()
    val heardCount by viewModel.controller.heardCount.collectAsStateWithLifecycle()
    var micRefused by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()
    var phoneAudioRefused by remember { mutableStateOf(false) }
    val phoneAudioConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            SystemAudio.setConsent(result.resultCode, data)
            InterviewService.start(context)
        } else {
            phoneAudioRefused = true
        }
    }
    fun beginSession() {
        scope.launch {
            if (viewModel.store.hearingSource.first() == HearingSource.SYSTEM_AUDIO) {
                val manager = context.getSystemService(MediaProjectionManager::class.java)
                phoneAudioConsent.launch(manager.createScreenCaptureIntent())
            } else {
                InterviewService.start(context)
            }
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) beginSession() else micRefused = true
    }
    LaunchedEffect(Unit) {
        if (viewModel.controller.isRunning) return@LaunchedEffect
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            beginSession()
        } else {
            permissions.launch(needed.toTypedArray())
        }
    }

    val picker = rememberImagePicker { uri, fromCamera -> viewModel.sendImage(uri, typed.also { typed = "" }, fromCamera) }
    val speaking = state.interaction == InteractionMode.ANSWER
    val manual = state.voiceMode == VoiceMode.MANUAL

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(R.string.home_interview_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            StatusPill(
                text = stringResource(
                    when {
                        state.muted -> R.string.interview_mic_paused
                        speaking -> R.string.interview_you_speaking
                        else -> R.string.interview_listening
                    }
                ),
                speaking = speaking
            )
            TextButton(onClick = {
                if (sessionId != null) InterviewService.end(context)
                onLeave()
            }) { Text(stringResource(R.string.interview_end)) }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = !manual,
                onClick = { viewModel.controller.setVoiceMode(VoiceMode.AUTO) },
                label = { Text(stringResource(R.string.interview_mode_auto)) }
            )
            FilterChip(
                selected = manual,
                onClick = { viewModel.controller.setVoiceMode(VoiceMode.MANUAL) },
                label = { Text(stringResource(R.string.interview_mode_manual)) }
            )
            FilterChip(
                selected = web,
                onClick = { viewModel.setWeb(!web) },
                label = { Text(stringResource(R.string.interview_web)) }
            )
            FilterChip(
                selected = state.muted,
                onClick = { viewModel.controller.setMuted(!state.muted) },
                label = { Text(stringResource(R.string.interview_pause_mic)) }
            )
        }

        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (micRefused) NoticeBanner(stringResource(R.string.interview_mic_needed))
            if (phoneAudioRefused) NoticeBanner(stringResource(R.string.hearing_system_refused))
            if (source != HearingSource.MEET_CAPTIONS && sessionId != null) {
                MicSilencedBanner()
                HearingMeter(heardCount)
            }
            if (source == HearingSource.MEET_CAPTIONS && sessionId != null) CaptionsBanner()
            state.notice?.let { NoticeBanner(it) }
            if (usingBackup) {
                Text(
                    stringResource(R.string.interview_backup_stt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Newest first, so the latest answer is on top and nothing has to scroll on its own
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.turns.isEmpty()) {
                item {
                    Text(
                        stringResource(if (manual) R.string.interview_empty_manual else R.string.interview_empty_auto),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(state.turns.asReversed(), key = { it.id }) { TurnCard(it) }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = picker.openCamera) {
                Icon(Icons.Outlined.PhotoCamera, contentDescription = stringResource(R.string.interview_camera))
            }
            IconButton(onClick = picker.openGallery) {
                Icon(Icons.Outlined.Image, contentDescription = stringResource(R.string.interview_gallery))
            }
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                placeholder = { Text(stringResource(R.string.interview_type_hint)) },
                maxLines = 3,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = {
                    viewModel.controller.askTyped(typed)
                    typed = ""
                },
                enabled = typed.isNotBlank()
            ) {
                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = stringResource(R.string.interview_send))
            }
        }

        Button(
            onClick = { if (speaking) viewModel.controller.tapDone() else viewModel.controller.tapAnswer() },
            enabled = sessionId != null,
            modifier = Modifier.fillMaxWidth().padding(12.dp).height(72.dp),
            shape = RoundedCornerShape(16.dp),
            colors = if (speaking) {
                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary)
            } else {
                ButtonDefaults.buttonColors()
            }
        ) {
            Text(
                stringResource(if (speaking) R.string.interview_done_button else R.string.interview_answer_button),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun StatusPill(text: String, speaking: Boolean) {
    val color = if (speaking) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer
    Box(modifier = Modifier.background(color, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

/** Says when no captions have arrived, so a silent session has a reason on screen. */
@Composable
private fun CaptionsBanner() {
    val seenAt by MeetCaptions.seenAt.collectAsStateWithLifecycle()
    val serviceOn by MeetCaptions.serviceOn.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(CAPTION_CHECK_MILLIS)
            value = System.currentTimeMillis()
        }
    }
    when {
        !serviceOn -> NoticeBanner(stringResource(R.string.hearing_captions_off))
        now - seenAt > CAPTION_QUIET_MILLIS -> NoticeBanner(stringResource(R.string.captions_not_seen_banner))
    }
}

@Composable
private fun TurnCard(turn: InterviewTurn) {
    val clipboard = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Row(modifier = Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    turn.question,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    style = MaterialTheme.typography.titleSmall
                )
                if (turn.answer.isNotEmpty()) {
                    IconButton(onClick = { clipboard.setText(AnnotatedString(turn.answer)) }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.interview_copy))
                    }
                }
            }
        }
        if (turn.answer.isEmpty() && turn.isStreaming) {
            Text(stringResource(R.string.interview_thinking), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (turn.answer.isNotEmpty()) AnswerBlocks(turn.answer)
        turn.error?.let { NoticeBanner(it) }
        turn.modelLabel?.takeIf { it == com.hearopilot.app.domain.assist.AssistResponder.LOCAL_LABEL }?.let {
            Text(
                stringResource(R.string.interview_answered_by, it),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        turn.myAnswer?.let {
            Card {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.interview_my_answer), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

private const val CAPTION_CHECK_MILLIS = 5_000L
private const val CAPTION_QUIET_MILLIS = 30_000L
