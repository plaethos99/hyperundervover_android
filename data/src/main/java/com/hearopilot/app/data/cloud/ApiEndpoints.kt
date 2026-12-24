package com.hearopilot.app.data.cloud

/**
 * Base URLs of the cloud services. Debug builds may point these at a local test server
 * (see the app's debug startup code); release builds never change them.
 */
object ApiEndpoints {
    @Volatile var groq = "https://api.groq.com/openai/v1"
    @Volatile var cartesia = "https://api.cartesia.ai"
    @Volatile var deepSeek = "https://api.deepseek.com"
    @Volatile var openRouter = "https://openrouter.ai/api/v1"
}
