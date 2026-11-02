package com.hearopilot.app.ui.assist

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream
import javax.inject.Inject

/** The three texts the user can give the app: the desktop's Resume, Custom prompt and JD panels. */
enum class DocumentKind(
    @StringRes val title: Int,
    @StringRes val hint: Int,
    @StringRes val note: Int
) {
    RESUME(R.string.home_resume, R.string.doc_resume_hint, R.string.doc_resume_note),
    CUSTOM_PROMPT(R.string.home_custom_prompt, R.string.doc_prompt_hint, R.string.doc_prompt_note),
    JOB_DESCRIPTION(R.string.home_job_description, R.string.doc_jd_hint, R.string.doc_jd_note)
}

@HiltViewModel
class DocumentViewModel @Inject constructor(
    savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    val store: AssistStore
) : ViewModel() {
    val kind: DocumentKind = DocumentKind.valueOf(checkNotNull(savedState["kind"]))

    suspend fun load(): String = when (kind) {
        DocumentKind.RESUME -> store.resume.first()
        DocumentKind.CUSTOM_PROMPT -> store.customPrompt.first()
        DocumentKind.JOB_DESCRIPTION -> store.jobDescription.first()
    }

    fun save(text: String, onDone: () -> Unit) {
        viewModelScope.launch {
            when (kind) {
                DocumentKind.RESUME -> store.saveResume(text)
                DocumentKind.CUSTOM_PROMPT -> store.saveCustomPrompt(text)
                DocumentKind.JOB_DESCRIPTION -> store.saveJobDescription(text)
            }
            onDone()
        }
    }

    fun setSkill(name: String) {
        viewModelScope.launch { store.saveSkill(name) }
    }

    /** Reads a text, Markdown or Word file. Returns null when it cannot be read. */
    suspend fun readFile(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val mime = context.contentResolver.getType(uri).orEmpty()
            context.contentResolver.openInputStream(uri)?.use { input ->
                if (mime.contains("wordprocessingml")) {
                    readDocx(ZipInputStream(input))
                } else {
                    input.bufferedReader().readText()
                }
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun readDocx(zip: ZipInputStream): String? {
        var entry = zip.nextEntry
        while (entry != null) {
            if (entry.name == "word/document.xml") {
                return zip.bufferedReader().readText()
                    .replace("</w:p>", "\n")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            }
            entry = zip.nextEntry
        }
        return null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentEditorScreen(onBack: () -> Unit, viewModel: DocumentViewModel = hiltViewModel()) {
    val kind = viewModel.kind
    var text by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    val activeSkill by viewModel.store.skill.collectAsStateWithLifecycle("")

    LaunchedEffect(Unit) { text = viewModel.load() }
    LaunchedEffect(pendingUri) {
        val uri = pendingUri ?: return@LaunchedEffect
        val read = viewModel.readFile(uri)
        failed = read == null
        if (read != null) text = read
        pendingUri = null
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pendingUri = it }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(kind.title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = null) } },
                actions = {
                    TextButton(onClick = { viewModel.save(text, onBack) }) { Text(stringResource(R.string.doc_save)) }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(kind.note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (kind == DocumentKind.CUSTOM_PROMPT) {
                Text(stringResource(R.string.doc_skill_title), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = activeSkill.isEmpty(),
                        onClick = { viewModel.setSkill("") },
                        label = { Text(stringResource(R.string.doc_skill_none)) }
                    )
                    viewModel.store.skillNames().forEach { name ->
                        FilterChip(
                            selected = activeSkill == name,
                            onClick = { viewModel.setSkill(name) },
                            label = { Text(name) }
                        )
                    }
                }
                Text(
                    stringResource(R.string.doc_skill_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(stringResource(kind.hint)) },
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
            Text(stringResource(R.string.doc_chars, text.length), style = MaterialTheme.typography.labelSmall)
            if (failed) Text(stringResource(R.string.doc_import_failed), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { importer.launch(arrayOf("text/*", DOCX_MIME)) }) {
                    Text(stringResource(R.string.doc_import))
                }
                OutlinedButton(onClick = { text = "" }) { Text(stringResource(R.string.doc_clear)) }
                Button(onClick = { viewModel.save(text, onBack) }) { Text(stringResource(R.string.doc_save)) }
            }
        }
    }
}

private const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
