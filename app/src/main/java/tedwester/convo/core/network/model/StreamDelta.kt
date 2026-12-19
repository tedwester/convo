package tedwester.convo.core.network.model

import tedwester.convo.features.chat.model.WebSearchStep

data class ChatUsage(
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val totalTokens: Int? = null,
    val costUsd: Double? = null,
    val reasoningTokens: Int? = null,
    val cachedTokens: Int? = null,
    val cacheWriteTokens: Int? = null,
    val serverToolCallsRequested: Int? = null,
    val serverToolCallsExecuted: Int? = null,
    val webSearchRequests: Int? = null,
)

data class StreamErrorInfo(
    val message: String,
    val code: Int? = null,
    val errorType: String? = null,
    val limitSource: String? = null,
    val generationId: String? = null,
)

data class StreamDelta(
    val content: String? = null,
    val reasoning: String? = null,
    val webSearchSteps: List<WebSearchStep>? = null,
    val finishReason: String? = null,
    val usage: ChatUsage? = null,
    val error: StreamErrorInfo? = null,
) {
    val isEmpty: Boolean
        get() = content.isNullOrEmpty() &&
            reasoning.isNullOrEmpty() &&
            webSearchSteps == null &&
            finishReason == null &&
            usage == null &&
            error == null
}
