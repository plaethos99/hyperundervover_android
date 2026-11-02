package com.hearopilot.app.ui.assist

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hearopilot.app.data.assist.AssistDao
import com.hearopilot.app.data.assist.InterviewEntryEntity
import com.hearopilot.app.data.assist.InterviewSessionEntity
import com.hearopilot.app.domain.assist.AssistResponder
import com.hearopilot.app.domain.assist.TranscriptEntry
import com.hearopilot.app.domain.assist.TranscriptKind
import com.hearopilot.app.domain.assist.TranscriptText
import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@HiltViewModel
class InterviewHistoryViewModel @Inject constructor(private val dao: AssistDao) : ViewModel() {
    val query = MutableStateFlow("")

    @OptIn(ExperimentalCoroutinesApi::class)
    val sessions = query.flatMapLatest { text ->
        if (text.isBlank()) dao.sessions() else dao.searchSessions(text.trim())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InterviewHistoryScreen(
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    viewModel: InterviewHistoryViewModel = hiltViewModel()
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle(emptyList())
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.history_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = null) } }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { viewModel.query.value = it },
                placeholder = { Text(stringResource(R.string.history_search_hint)) },
                leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (sessions.isEmpty()) {
                Text(stringResource(R.string.history_empty), modifier = Modifier.padding(top = 16.dp))
            }
            LazyColumn(
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { onOpen(session.id) }) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(session.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                DateFormat.getDateTimeInstance().format(Date(session.startedAt)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@HiltViewModel
class InterviewSessionViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val dao: AssistDao,
    private val responder: AssistResponder
) : ViewModel() {
    val sessionId: String = checkNotNull(savedState["sessionId"])
    val session = dao.session(sessionId)
    val entries = dao.entries(sessionId)

    private val _analysis = MutableStateFlow<String?>(null)

    /** The report while it streams. Null when not analyzing. */
    val analysis = _analysis.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun analyze() {
        viewModelScope.launch {
            val all = dao.entries(sessionId).first().map { it.toEntry() }
            _error.value = null
            _analysis.value = ""
            val report = StringBuilder()
            try {
                responder.analyze(all).collect { event ->
                    if (event is ChainEvent.Delta) {
                        report.append(event.text)
                        _analysis.value = report.toString()
                    }
                }
                dao.saveAnalysis(sessionId, report.toString())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = e.message ?: e.javaClass.simpleName
            }
            _analysis.value = null
        }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            dao.deleteSession(sessionId)
            onDone()
        }
    }

    /** Writes the session in the desktop's text layout and opens the share sheet. */
    fun share(context: Context) {
        viewModelScope.launch {
            val current = dao.session(sessionId).first() ?: return@launch
            val text = TranscriptText.forExport(
                current.title,
                dao.entries(sessionId).first().map { it.toEntry() },
                current.analysis
            )
            val file = withContext(Dispatchers.IO) {
                File(context.cacheDir, "exports").apply { mkdirs() }.let { dir ->
                    File(dir, "interview-${sessionId.take(8)}.txt").apply { writeText(text) }
                }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, current.title))
        }
    }
}

private fun InterviewEntryEntity.toEntry() = TranscriptEntry(
    kind = TranscriptKind.valueOf(kind),
    text = text,
    atMillis = atMillis,
    fromImage = fromImage
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InterviewSessionScreen(onBack: () -> Unit, viewModel: InterviewSessionViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val session by viewModel.session.collectAsStateWithLifecycle(null as InterviewSessionEntity?)
    val entries by viewModel.entries.collectAsStateWithLifecycle(emptyList())
    val streaming by viewModel.analysis.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    val hasQuestions = entries.any { it.kind == TranscriptKind.QUESTION.name }
    val report = streaming ?: session?.analysis

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(R.string.session_delete_confirm)) },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(onBack) }) { Text(stringResource(R.string.session_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.session_cancel)) }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(session?.title.orEmpty(), maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = null) } },
                actions = {
                    IconButton(onClick = { viewModel.share(context) }) {
                        Icon(AppIcons.Share, contentDescription = stringResource(R.string.session_export))
                    }
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(AppIcons.Delete, contentDescription = stringResource(R.string.session_delete))
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                if (hasQuestions) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::analyze, enabled = streaming == null) {
                            Text(
                                stringResource(
                                    when {
                                        streaming != null -> R.string.session_analyzing
                                        session?.analysis != null -> R.string.session_analyze_again
                                        else -> R.string.session_analyze
                                    }
                                )
                            )
                        }
                        OutlinedButton(onClick = { viewModel.share(context) }) {
                            Text(stringResource(R.string.session_export))
                        }
                    }
                } else {
                    Text(stringResource(R.string.session_no_questions))
                }
            }
            error?.let { item { NoticeBanner(it) } }
            if (!report.isNullOrEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.session_analysis_title), fontWeight = FontWeight.Bold)
                            MarkdownText(report)
                        }
                    }
                }
            }
            items(entries, key = { it.id }) { EntryRow(it) }
        }
    }
}

@Composable
private fun EntryRow(entry: InterviewEntryEntity) {
    when (TranscriptKind.valueOf(entry.kind)) {
        TranscriptKind.QUESTION -> Column {
            Text(stringResource(R.string.session_label_question), style = MaterialTheme.typography.labelMedium)
            Text(entry.text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        TranscriptKind.ANSWER -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.session_label_answer), style = MaterialTheme.typography.labelMedium)
            AnswerBlocks(entry.text)
        }
        TranscriptKind.MY_ANSWER -> Column {
            Text(stringResource(R.string.session_label_mine), style = MaterialTheme.typography.labelMedium)
            Text(entry.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
