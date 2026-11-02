package com.hearopilot.app.data.di

import javax.inject.Qualifier

/**
 * The on-device llama.cpp [com.hearopilot.app.domain.repository.LlmRepository], without the
 * cloud-first routing. Used where the local model must really be loaded, e.g. the Answer
 * button's on-device fallback.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LocalLlm
