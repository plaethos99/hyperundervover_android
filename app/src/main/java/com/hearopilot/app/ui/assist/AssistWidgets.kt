package com.hearopilot.app.ui.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.halilibo.richtext.commonmark.Markdown
import com.halilibo.richtext.ui.material3.RichText
import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.data.assist.HearingSource
import com.hearopilot.app.data.assist.MeetCaptions
import com.hearopilot.app.data.assist.MicProbe
import com.hearopilot.app.data.assist.MicStatus
import com.hearopilot.app.domain.assist.AnswerSections
import com.hearopilot.app.ui.BuildConfig
import com.hearopilot.app.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

/** An answer shown as blocks, one card per labelled part, like the desktop response window. */
@Composable
fun AnswerBlocks(answer: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AnswerSections.split(answer).forEach { section ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    section.title?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (section.body.isNotEmpty()) MarkdownText(section.body)
                }
            }
        }
    }
}

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    RichText(modifier = modifier) { Markdown(text) }
}

/** A banner in an alert color. */
@Composable
fun NoticeBanner(text: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Text(
            text,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}

/** Says what is blocking the audio, so a silent session is never a mystery. */
@Composable
fun MicSilencedBanner(modifier: Modifier = Modifier, viewModel: AssistSettingsViewModel = hiltViewModel()) {
    val silenced by MicStatus.silenced.collectAsStateWithLifecycle()
    val source by viewModel.store.hearingSource.collectAsStateWithLifecycle(HearingSource.MIC)
    val serviceOn by MeetCaptions.serviceOn.collectAsStateWithLifecycle()
    if (!silenced || source == HearingSource.MEET_CAPTIONS) return
    val message = when {
        source == HearingSource.SYSTEM_AUDIO -> R.string.phone_audio_silent_banner
        !BuildConfig.MEET_CAPTIONS -> R.string.mic_silenced_no_permission_banner
        !serviceOn -> R.string.mic_silenced_turn_on_banner
        else -> R.string.mic_silenced_with_permission_banner
    }
    NoticeBanner(stringResource(message), modifier)
}

/** A live meter, so the user can see whether any sound is reaching the app. */
@Composable
fun HearingMeter(heardCount: Int, modifier: Modifier = Modifier) {
    val level by MicStatus.level.collectAsStateWithLifecycle()
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(stringResource(R.string.meter_sound), style = MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(
            progress = { (level / METER_FULL_SCALE).coerceIn(0f, 1f) },
            modifier = Modifier.weight(1f)
        )
        Text(stringResource(R.string.meter_heard, heardCount), style = MaterialTheme.typography.labelSmall)
    }
}

private const val METER_FULL_SCALE = 12_000f

@HiltViewModel
class AssistSettingsViewModel @Inject constructor(val store: AssistStore) : ViewModel() {
    private val _probeStatus = MutableStateFlow<String?>(null)

    /** The mic test's progress, or its result. Null before it has run. */
    val probeStatus = _probeStatus.asStateFlow()

    private val _probing = MutableStateFlow(false)
    val probing = _probing.asStateFlow()

    fun runMicProbe(context: Context) {
        if (_probing.value) return
        _probing.value = true
        viewModelScope.launch {
            val results = MicProbe.run(context) { name ->
                _probeStatus.value = context.getString(R.string.mic_probe_trying, name)
            }
            val winner = results.lastOrNull { it.heard }
            _probeStatus.value = if (winner != null) {
                context.getString(R.string.mic_probe_found, winner.source.name)
            } else {
                context.getString(R.string.mic_probe_none)
            }
            _probing.value = false
        }
    }

    fun setHearing(source: HearingSource) = viewModelScope.launch { store.saveHearingSource(source) }
    fun setWeb(on: Boolean) = viewModelScope.launch { store.saveWebSearch(on) }
    fun setBlockScreenshots(on: Boolean) = viewModelScope.launch { store.saveBlockScreenshots(on) }
}

/** Chooses the phone mic, or Meet's captions for a call on this phone. */
@Composable
fun HearingSourceCard(viewModel: AssistSettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val source by viewModel.store.hearingSource.collectAsStateWithLifecycle(HearingSource.MIC)
    val serviceOn by MeetCaptions.serviceOn.collectAsStateWithLifecycle()

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.hearing_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            HearingRow(
                title = stringResource(R.string.hearing_mic),
                description = stringResource(
                    if (BuildConfig.MEET_CAPTIONS) R.string.hearing_mic_desc else R.string.hearing_mic_desc_no_permission
                ),
                selected = source == HearingSource.MIC,
                onClick = { viewModel.setHearing(HearingSource.MIC) }
            )
            HearingRow(
                title = stringResource(R.string.hearing_system),
                description = stringResource(R.string.hearing_system_desc),
                selected = source == HearingSource.SYSTEM_AUDIO,
                onClick = { viewModel.setHearing(HearingSource.SYSTEM_AUDIO) }
            )
            // A build without the accessibility service cannot do the rest
            if (BuildConfig.MEET_CAPTIONS) {
                HearingRow(
                    title = stringResource(R.string.hearing_captions),
                    description = stringResource(R.string.hearing_captions_desc),
                    selected = source == HearingSource.MEET_CAPTIONS,
                    onClick = { viewModel.setHearing(HearingSource.MEET_CAPTIONS) }
                )
            }
            if (BuildConfig.MEET_CAPTIONS && source != HearingSource.SYSTEM_AUDIO) {
                Text(
                    stringResource(if (serviceOn) R.string.hearing_captions_on else R.string.hearing_captions_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (serviceOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                if (!serviceOn) {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }) { Text(stringResource(R.string.hearing_turn_on)) }
                }
                if (source == HearingSource.MIC) {
                    val probing by viewModel.probing.collectAsStateWithLifecycle()
                    val probeStatus by viewModel.probeStatus.collectAsStateWithLifecycle()
                    OutlinedButton(enabled = !probing, onClick = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        if (granted) viewModel.runMicProbe(context)
                    }) { Text(stringResource(R.string.mic_probe_button)) }
                    Text(
                        probeStatus ?: stringResource(R.string.mic_probe_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HearingRow(title: String, description: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The new switches on the Settings screen. */
@Composable
fun AssistSettingsCard(viewModel: AssistSettingsViewModel = hiltViewModel()) {
    val web by viewModel.store.webSearch.collectAsStateWithLifecycle(false)
    val block by viewModel.store.blockScreenshots.collectAsStateWithLifecycle(false)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.assist_settings_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            SwitchRow(
                title = stringResource(R.string.assist_settings_web),
                description = stringResource(R.string.assist_settings_web_desc),
                checked = web,
                onChange = { viewModel.setWeb(it) }
            )
            SwitchRow(
                title = stringResource(R.string.assist_settings_block_screenshots),
                description = stringResource(R.string.assist_settings_block_screenshots_desc),
                checked = block,
                onChange = { viewModel.setBlockScreenshots(it) }
            )
        }
    }
    HearingSourceCard(viewModel)
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Opens the camera or the photo picker and returns a content Uri. */
class ImagePicker(val openCamera: () -> Unit, val openGallery: () -> Unit)

@Composable
fun rememberImagePicker(onImage: (uri: Uri, fromCamera: Boolean) -> Unit): ImagePicker {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val uri = pending
        if (saved && uri != null) onImage(uri, true)
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onImage(uri, false)
    }
    return remember {
        ImagePicker(
            openCamera = {
                val uri = cameraUri(context)
                pending = uri
                camera.launch(uri)
            },
            openGallery = {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        )
    }
}

private fun cameraUri(context: Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "${UUID.randomUUID()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}

/** A small picture from app-private storage. */
@Composable
fun ImageThumb(path: String, modifier: Modifier = Modifier) {
    val bitmap by produceState<Bitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            val options = BitmapFactory.Options().apply { inSampleSize = 4 }
            BitmapFactory.decodeFile(path, options)
        }
    }
    bitmap?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier.heightIn(max = 220.dp)
        )
    }
}
