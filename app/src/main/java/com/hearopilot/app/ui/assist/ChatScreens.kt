package com.hearopilot.app.ui.assist

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hearopilot.app.assist.ChatRunner
import com.hearopilot.app.assist.ImagePrep
import com.hearopilot.app.assist.StoredImage
import com.hearopilot.app.data.assist.AssistDao
import com.hearopilot.app.data.assist.ChatMessageEntity
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChatListViewModel @Inject constructor(
    dao: AssistDao,
    private val runner: ChatRunner
) : ViewModel() {
    val threads = dao.threads()

    fun newChat(onReady: (String) -> Unit) {
        viewModelScope.launch { onReady(runner.newThread()) }
    }

    fun delete(id: String) {
        viewModelScope.launch { runner.delete(id) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatListScreen(onBack: () -> Unit, onOpen: (String) -> Unit, viewModel: ChatListViewModel = hiltViewModel()) {
    val threads by viewModel.threads.collectAsStateWithLifecycle(emptyList())
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.chat_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = null) } }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { viewModel.newChat(onOpen) }) {
                Icon(AppIcons.Add, contentDescription = stringResource(R.string.chat_new))
            }
        }
    ) { padding ->
        if (threads.isEmpty()) {
            Text(stringResource(R.string.chat_empty), modifier = Modifier.padding(padding).padding(16.dp))
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(threads, key = { it.id }) { thread ->
                Card(modifier = Modifier.fillMaxWidth().clickable { onOpen(thread.id) }) {
                    Row(modifier = Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(thread.title, modifier = Modifier.weight(1f), maxLines = 2)
                        IconButton(onClick = { viewModel.delete(thread.id) }) {
                            Icon(AppIcons.Delete, contentDescription = stringResource(R.string.session_delete))
                        }
                    }
                }
            }
        }
    }
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    dao: AssistDao,
    private val runner: ChatRunner
) : ViewModel() {
    private val threadId: String = checkNotNull(savedState["threadId"])
    val messages = dao.messages(threadId)
    val streaming = runner.streaming.map { it[threadId] }

    fun send(text: String, image: StoredImage?, fromCamera: Boolean) = runner.send(threadId, text, image, fromCamera)

    fun stop() = runner.stop(threadId)

    fun prepareImage(uri: Uri, onReady: (StoredImage) -> Unit) {
        viewModelScope.launch {
            runCatching { ImagePrep.fromUri(context, uri) }
                .onSuccess(onReady)
                .onFailure { Toast.makeText(context, R.string.snap_failed, Toast.LENGTH_SHORT).show() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onBack: () -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val messages by viewModel.messages.collectAsStateWithLifecycle(emptyList())
    val streaming by viewModel.streaming.collectAsStateWithLifecycle(null)
    var text by remember { mutableStateOf("") }
    var attached by remember { mutableStateOf<StoredImage?>(null) }
    var attachedFromCamera by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val picker = rememberImagePicker { uri, fromCamera ->
        attachedFromCamera = fromCamera
        viewModel.prepareImage(uri) { attached = it }
    }

    LaunchedEffect(messages.size, streaming?.length) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.scrollToItem(count - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.chat_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = null) } }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages, key = { it.id }) { MessageBubble(it) }
                streaming?.let { reply ->
                    item {
                        if (reply.isEmpty()) Text(stringResource(R.string.interview_thinking)) else AnswerBlocks(reply)
                    }
                }
            }
            attached?.let {
                Row(modifier = Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.chat_image_attached), modifier = Modifier.weight(1f))
                    TextButton(onClick = { attached = null }) { Text(stringResource(R.string.chat_remove_image)) }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = picker.openCamera) {
                    Icon(Icons.Outlined.PhotoCamera, contentDescription = stringResource(R.string.chat_attach_camera))
                }
                IconButton(onClick = picker.openGallery) {
                    Icon(Icons.Outlined.Image, contentDescription = stringResource(R.string.chat_attach_gallery))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(stringResource(R.string.chat_hint)) },
                    maxLines = 4,
                    modifier = Modifier.weight(1f)
                )
                if (streaming != null) {
                    IconButton(onClick = viewModel::stop) {
                        Icon(AppIcons.Stop, contentDescription = stringResource(R.string.chat_stop))
                    }
                } else {
                    IconButton(
                        onClick = {
                            viewModel.send(text, attached, attachedFromCamera)
                            text = ""
                            attached = null
                        },
                        enabled = text.isNotBlank() || attached != null
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = stringResource(R.string.interview_send))
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: ChatMessageEntity) {
    val clipboard = LocalClipboardManager.current
    if (message.role == ChatRunner.ROLE_USER) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                message.imagePath?.let { ImageThumb(it, Modifier.fillMaxWidth()) }
                if (message.text.isNotEmpty()) {
                    Text(message.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
            }
        }
    } else {
        Column {
            AnswerBlocks(message.text)
            IconButton(onClick = { clipboard.setText(AnnotatedString(message.text)) }) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.interview_copy))
            }
        }
    }
}
