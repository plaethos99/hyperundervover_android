package com.hearopilot.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.NameMention
import com.hearopilot.app.domain.model.TranscriptionProvider
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons
import java.util.concurrent.TimeUnit

/**
 * Live Assist tab: meeting brief, the Answer button and the reply history.
 */
@Composable
fun LiveAssistSection(
    brief: MeetingBrief,
    settings: LiveAssistSettings,
    replies: List<LiveAssistReply>,
    isAnswering: Boolean,
    hasTranscript: Boolean,
    onAnswer: () -> Unit,
    onEditBrief: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { BriefCard(brief = brief, onEdit = onEditBrief) }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onAnswer,
                    enabled = hasTranscript,
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    Icon(AppIcons.Answer, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(if (isAnswering) R.string.live_assist_answer_again else R.string.live_assist_answer),
                        fontWeight = FontWeight.Bold
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = backendDescription(settings),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onOpenSettings) {
                        Icon(AppIcons.Settings, stringResource(R.string.live_assist_settings_title))
                    }
                }
            }
        }

        if (replies.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.live_assist_no_replies),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else {
            // Newest first: the reply the user needs right now sits under the button.
            items(replies.asReversed(), key = { it.id }) { reply -> ReplyCard(reply) }
        }
    }
}

@Composable
private fun backendDescription(settings: LiveAssistSettings): String {
    if (!settings.cloudEnabled) return stringResource(R.string.live_assist_using_local)
    val steps = settings.runnableCloudSteps()
    if (steps.isEmpty()) return stringResource(R.string.live_assist_cloud_missing_keys)
    val names = steps.joinToString(" → ") { it.label }
    return if (settings.localFallback) stringResource(R.string.live_assist_using_cloud, names)
    else stringResource(R.string.live_assist_using_cloud_no_fallback, names)
}

@Composable
private fun BriefCard(brief: MeetingBrief, onEdit: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(AppIcons.Brief, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.brief_title), style = MaterialTheme.typography.titleSmall)
                if (brief.isEmpty()) {
                    Text(
                        stringResource(R.string.brief_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val summary = listOfNotNull(
                        brief.names().joinToString(" / ").takeIf { it.isNotEmpty() },
                        brief.agendaItems().size.takeIf { it > 0 }?.let {
                            pluralAgenda(it)
                        }
                    ).joinToString(" · ")
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            TextButton(onClick = onEdit) {
                Text(stringResource(if (brief.isEmpty()) R.string.brief_add else R.string.brief_edit))
            }
        }
    }
}

@Composable
private fun pluralAgenda(count: Int): String = stringResource(R.string.brief_agenda_count, count)

@Composable
private fun ReplyCard(reply: LiveAssistReply) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copiedMessage = stringResource(R.string.live_assist_reply_copied)
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (reply.error != null) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = listOfNotNull(
                        stringResource(R.string.live_assist_reply_at, formatOffset(reply.atMillis)),
                        reply.source
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (reply.isStreaming) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else if (reply.error == null && reply.text.isNotBlank()) {
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(reply.text))
                            Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(AppIcons.Description, stringResource(R.string.copy), modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (reply.text.isNotBlank()) {
                SelectionContainer {
                    Text(reply.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
            reply.error?.let { error ->
                Text(
                    stringResource(R.string.live_assist_reply_failed),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

private fun formatOffset(millis: Long): String {
    val hours = TimeUnit.MILLISECONDS.toHours(millis)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(millis) % 60
    val seconds = TimeUnit.MILLISECONDS.toSeconds(millis) % 60
    return if (hours > 0) String.format("%d:%02d:%02d", hours, minutes, seconds)
    else String.format("%02d:%02d", minutes, seconds)
}

/** Banner shown when someone says the user's name; Answer is one tap away. */
@Composable
fun NameMentionBanner(
    mention: NameMention,
    onAnswer: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(AppIcons.NameAlert, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.live_assist_mention_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Text(
                    stringResource(R.string.live_assist_mention_body, mention.text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(onClick = onAnswer) { Text(stringResource(R.string.live_assist_answer)) }
            IconButton(onClick = onDismiss) {
                Icon(AppIcons.Close, stringResource(R.string.dismiss), tint = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
    }
}

/** Full-height editor for the meeting brief. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BriefEditorSheet(
    brief: MeetingBrief,
    onSave: (MeetingBrief) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(brief.name) }
    var nicknames by remember { mutableStateOf(brief.nicknames.joinToString(", ")) }
    var role by remember { mutableStateOf(brief.role) }
    var agenda by remember { mutableStateOf(brief.agenda) }
    var workStatus by remember { mutableStateOf(brief.workStatus) }
    var notes by remember { mutableStateOf(brief.notes) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.brief_title), style = MaterialTheme.typography.titleLarge)
            BriefField(name, { name = it }, R.string.brief_name, R.string.brief_name_hint, singleLine = true)
            BriefField(nicknames, { nicknames = it }, R.string.brief_nicknames, R.string.brief_nicknames_hint, singleLine = true)
            BriefField(role, { role = it }, R.string.brief_role, R.string.brief_role_hint, singleLine = true)
            BriefField(agenda, { agenda = it }, R.string.brief_agenda, R.string.brief_agenda_hint)
            BriefField(workStatus, { workStatus = it }, R.string.brief_work_status, R.string.brief_work_status_hint)
            BriefField(notes, { notes = it }, R.string.brief_notes, R.string.brief_notes_hint)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Button(onClick = {
                    onSave(
                        MeetingBrief(
                            name = name,
                            nicknames = nicknames.split(',', ';', '\n'),
                            role = role,
                            agenda = agenda,
                            workStatus = workStatus,
                            notes = notes
                        ).normalized()
                    )
                }) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
private fun BriefField(
    value: String,
    onValueChange: (String) -> Unit,
    label: Int,
    hint: Int,
    singleLine: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(label)) },
        supportingText = { Text(stringResource(hint)) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        modifier = Modifier.fillMaxWidth()
    )
}

/** Cloud chain, API keys and fallback options for the Answer button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveAssistSettingsSheet(
    settings: LiveAssistSettings,
    onSave: (LiveAssistSettings) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf(settings) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.settings_cloud_title), style = MaterialTheme.typography.titleLarge)

            Text(stringResource(R.string.cloud_transcription_title), style = MaterialTheme.typography.titleMedium)
            TranscriptionProvider.entries.forEach { provider ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    RadioButton(
                        selected = draft.transcriptionProvider == provider,
                        onClick = { draft = draft.copy(transcriptionProvider = provider) }
                    )
                    Text(
                        stringResource(
                            when (provider) {
                                TranscriptionProvider.GROQ -> R.string.cloud_transcription_groq
                                TranscriptionProvider.CARTESIA -> R.string.cloud_transcription_cartesia
                                TranscriptionProvider.ON_DEVICE -> R.string.cloud_transcription_on_device
                            }
                        ),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
            if (draft.transcriptionProvider != TranscriptionProvider.ON_DEVICE) {
                Text(
                    stringResource(R.string.cloud_transcription_backup),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ApiKeyField(
                    value = draft.groqApiKey,
                    onValueChange = { draft = draft.copy(groqApiKey = it) },
                    label = stringResource(R.string.cloud_groq_key)
                )
                ApiKeyField(
                    value = draft.cartesiaApiKey,
                    onValueChange = { draft = draft.copy(cartesiaApiKey = it) },
                    label = stringResource(R.string.cloud_cartesia_key)
                )
            }

            HorizontalDivider()

            SwitchRow(
                title = stringResource(R.string.live_assist_cloud_toggle_ai),
                description = stringResource(R.string.live_assist_cloud_desc_ai),
                checked = draft.cloudEnabled,
                onCheckedChange = { draft = draft.copy(cloudEnabled = it) }
            )

            if (draft.cloudEnabled) {
                ApiKeyField(
                    value = draft.openRouterApiKey,
                    onValueChange = { draft = draft.copy(openRouterApiKey = it) },
                    label = stringResource(R.string.live_assist_openrouter_key)
                )
                ApiKeyField(
                    value = draft.deepSeekApiKey,
                    onValueChange = { draft = draft.copy(deepSeekApiKey = it) },
                    label = stringResource(R.string.live_assist_deepseek_key)
                )

                Text(stringResource(R.string.live_assist_chain_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.live_assist_chain_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                draft.chain.forEachIndexed { index, step ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = step.enabled,
                            onCheckedChange = { checked ->
                                draft = draft.copy(chain = draft.chain.toMutableList().also {
                                    it[index] = step.copy(enabled = checked)
                                })
                            }
                        )
                        OutlinedTextField(
                            value = step.model,
                            onValueChange = { model ->
                                draft = draft.copy(chain = draft.chain.toMutableList().also {
                                    it[index] = step.copy(model = model)
                                })
                            },
                            label = { Text(step.provider.label) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                draft = draft.copy(chain = draft.chain.toMutableList().also {
                                    it.add(index - 1, it.removeAt(index))
                                })
                            },
                            enabled = index > 0
                        ) {
                            Icon(AppIcons.MoveUp, stringResource(R.string.live_assist_move_up))
                        }
                    }
                }
            }

            SwitchRow(
                title = stringResource(R.string.live_assist_local_fallback),
                description = stringResource(R.string.live_assist_local_fallback_desc),
                checked = draft.localFallback,
                onCheckedChange = { draft = draft.copy(localFallback = it) }
            )
            SwitchRow(
                title = stringResource(R.string.live_assist_alert_sound),
                description = stringResource(R.string.live_assist_alert_sound_desc),
                checked = draft.nameAlertSound,
                onCheckedChange = { draft = draft.copy(nameAlertSound = it) }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Button(onClick = { onSave(draft) }) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ApiKeyField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        leadingIcon = { Icon(AppIcons.Cloud, contentDescription = null) },
        modifier = Modifier.fillMaxWidth()
    )
}
