package com.hearopilot.app.data.di

import android.content.Context
import androidx.room.Room
import com.hearopilot.app.data.assist.AssistDao
import com.hearopilot.app.data.assist.AssistDatabase
import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.data.repository.WebSearchRepositoryImpl
import com.hearopilot.app.domain.repository.WebSearchRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Hilt module for interview sessions, chats, saved context and web search. */
@Module
@InstallIn(SingletonComponent::class)
object AssistDataModule {

    @Provides
    @Singleton
    fun provideAssistDatabase(@ApplicationContext context: Context): AssistDatabase =
        Room.databaseBuilder(context, AssistDatabase::class.java, AssistDatabase.NAME).build()

    @Provides
    fun provideAssistDao(database: AssistDatabase): AssistDao = database.dao()

    @Provides
    @Singleton
    fun provideAssistStore(@ApplicationContext context: Context): AssistStore = AssistStore(context)

    @Provides
    @Singleton
    fun provideWebSearchRepository(): WebSearchRepository = WebSearchRepositoryImpl()
}
