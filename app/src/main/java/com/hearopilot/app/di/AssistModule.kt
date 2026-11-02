package com.hearopilot.app.di

import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.data.di.LocalLlm
import com.hearopilot.app.domain.assist.AssistResponder
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.hearopilot.app.domain.repository.LlmRepository
import com.hearopilot.app.domain.repository.WebSearchRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import javax.inject.Singleton

/** Hilt module for desktop-format answers: interview, chat and screenshots. */
@Module
@InstallIn(SingletonComponent::class)
object AssistModule {

    @Provides
    @Singleton
    fun provideAssistResponder(
        cloud: CloudChatRepository,
        webSearch: WebSearchRepository,
        @LocalLlm localLlm: LlmRepository,
        liveAssistRepository: LiveAssistRepository,
        store: AssistStore
    ): AssistResponder = AssistResponder(
        cloud = cloud,
        webSearch = webSearch,
        localLlm = localLlm,
        settings = { liveAssistRepository.getSettings().first() },
        context = { store.assistContext() },
        prompts = { store.desktopPrompts() }
    )
}
