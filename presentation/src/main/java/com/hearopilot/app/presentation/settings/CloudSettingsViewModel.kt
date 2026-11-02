package com.hearopilot.app.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hearopilot.app.data.datasource.ModelDownloadManager
import com.hearopilot.app.data.service.AndroidDownloadManager
import com.hearopilot.app.data.service.DownloadStateManager
import com.hearopilot.app.domain.model.DownloadState
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.repository.LiveAssistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Cloud models and API keys (Groq transcription, OpenRouter/DeepSeek AI) for Settings,
 * plus the optional on-device speech model download.
 */
@HiltViewModel
class CloudSettingsViewModel @Inject constructor(
    private val liveAssistRepository: LiveAssistRepository,
    private val modelDownloadManager: ModelDownloadManager,
    private val androidDownloadManager: AndroidDownloadManager,
    downloadStateManager: DownloadStateManager
) : ViewModel() {

    val settings: StateFlow<LiveAssistSettings> = liveAssistRepository.getSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LiveAssistSettings())

    val sttDownloadState: StateFlow<DownloadState> = downloadStateManager.sttDownloadState

    /** Re-checked whenever the download state changes (e.g. after it completes). */
    val isSttDownloaded: StateFlow<Boolean> = downloadStateManager.sttDownloadState
        .map { modelDownloadManager.isSttModelDownloaded() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), modelDownloadManager.isSttModelDownloaded())

    fun save(settings: LiveAssistSettings) {
        viewModelScope.launch { liveAssistRepository.saveSettings(settings) }
    }

    fun startSttDownload() {
        androidDownloadManager.startSttDownload()
    }
}
