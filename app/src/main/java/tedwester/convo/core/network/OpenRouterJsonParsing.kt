package tedwester.convo.core.network

import org.json.JSONArray
import org.json.JSONObject
import tedwester.convo.core.image.AssistantImages
import tedwester.convo.core.network.model.ChatUsage
import tedwester.convo.core.network.model.ModelReasoningConfig
import tedwester.convo.core.network.model.StreamDelta
import tedwester.convo.core.network.model.StreamErrorInfo
import tedwester.convo.features.chat.model.ReasoningEffort

internal fun extractContentText(raw: Any?): String = when (raw) {
    null, JSONObject.NULL -> ""
    is String -> raw
    is JSONArray -> buildString {
        for (i in 0 until raw.length()) {
            append(extractContentPart(raw.opt(i)))
        }
    }
    is JSONObject -> extractContentPart(raw)
    else -> raw.toString()
}

internal fun extractContentPart(part: Any?): String = when (part) {
    null, JSONObject.NULL -> ""
    is String -> {
        val trimmed = part.trim()
        // Some providers send images[] as bare URL strings instead of
        // {type: image_url} objects — wrap those so they render as images
        // rather than giant text blocks.
        if (trimmed.isNotEmpty() && AssistantImages.isBareImageUrl(trimmed)) {
            AssistantImages.encodeImageMarkdown(trimmed) ?: part
        } else {
            part
        }
    }
    is JSONArray -> extractContentText(part)
    is JSONObject -> {
        val type = part.optString("type")
        when {
            type.equals("text", ignoreCase = true) ||
                type.equals("output_text", ignoreCase = true) ->
                part.optString("text")

            type.equals("image_url", ignoreCase = true) ||
                type.equals("image", ignoreCase = true) ||
                type.equals("input_image", ignoreCase = true) ||
                type.equals("output_image", ignoreCase = true) -> {
                val url = part.optJSONObject("image_url")?.optString("url")
                    ?.takeIf { it.isNotBlank() }
                    ?: part.optJSONObject("image")?.optString("url")?.takeIf { it.isNotBlank() }
                    ?: part.optString("url").takeIf { it.isNotBlank() }
                    ?: part.optString("image_url").takeIf { it.isNotBlank() }
                AssistantImages.encodeImageMarkdown(url) ?: ""
            }

            part.has("text") && !part.isNull("text") -> part.optString("text")
            part.has("content") -> extractContentText(part.opt("content"))
            else -> ""
        }
    }
    else -> part.toString()
}

internal fun joinContent(vararg parts: String): String =
    parts.filter { it.isNotBlank() }.joinToString("\n\n")

internal fun stringListFrom(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            array.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }
}

internal fun parseSupportedVoices(raw: Any?): List<String> {
    val array = raw as? JSONArray ?: return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            when (val entry = array.opt(i)) {
                is String -> entry.takeIf { it.isNotBlank() }?.let { add(it) }
                is JSONObject -> {
                    val name = entry.optString("name").ifBlank {
                        entry.optString("voice_name").ifBlank { entry.optString("id") }
                    }
                    name.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                else -> Unit
            }
        }
    }
}

internal fun parseReasoningDelta(delta: JSONObject): String? {
    if (delta.has("reasoning") && !delta.isNull("reasoning")) {
        val asString = delta.optString("reasoning")
        if (asString.isNotEmpty()) return asString
    }
    if (delta.has("reasoning_content") && !delta.isNull("reasoning_content")) {
        val asString = delta.optString("reasoning_content")
        if (asString.isNotEmpty()) return asString
    }
    val details = delta.optJSONArray("reasoning_details") ?: return null
    if (details.length() == 0) return null
    val builder = StringBuilder()
    for (i in 0 until details.length()) {
        val item = details.optJSONObject(i) ?: continue
        val type = item.optString("type")
        if (type.isNotBlank() &&
            !type.equals("reasoning.text", ignoreCase = true) &&
            !type.equals("reasoning.summary", ignoreCase = true) &&
            !type.equals("text", ignoreCase = true)
        ) {
            continue
        }
        val text = when {
            item.has("text") && !item.isNull("text") -> item.optString("text")
            item.has("summary") && !item.isNull("summary") -> item.optString("summary")
            else -> ""
        }
        if (text.isNotEmpty()) builder.append(text)
    }
    return builder.toString().takeIf { it.isNotEmpty() }
}

internal fun parseUsage(json: JSONObject): ChatUsage = ChatUsage(
    promptTokens = json.optIntOrNull("prompt_tokens") ?: json.optIntOrNull("input_tokens"),
    completionTokens = json.optIntOrNull("completion_tokens")
        ?: json.optIntOrNull("output_tokens"),
    totalTokens = json.optIntOrNull("total_tokens"),
    costUsd = json.optDoubleOrNullValue("cost"),
    reasoningTokens = json.optJSONObject("completion_tokens_details")
        ?.optIntOrNull("reasoning_tokens")
        ?: json.optJSONObject("output_tokens_details")?.optIntOrNull("reasoning_tokens"),
    cachedTokens = json.optJSONObject("prompt_tokens_details")
        ?.optIntOrNull("cached_tokens")
        ?: json.optJSONObject("input_tokens_details")?.optIntOrNull("cached_tokens"),
    cacheWriteTokens = json.optJSONObject("prompt_tokens_details")
        ?.optIntOrNull("cache_write_tokens")
        ?: json.optJSONObject("input_tokens_details")?.optIntOrNull("cache_write_tokens"),
    serverToolCallsRequested = json.optJSONObject("server_tool_use_details")
        ?.optIntOrNull("tool_calls_requested"),
    serverToolCallsExecuted = json.optJSONObject("server_tool_use_details")
        ?.optIntOrNull("tool_calls_executed"),
    webSearchRequests = json.optJSONObject("server_tool_use_details")
        ?.optIntOrNull("web_search_requests"),
)

internal fun parseErrorInfo(error: JSONObject): StreamErrorInfo {
    val metadata = error.optJSONObject("metadata")
    return StreamErrorInfo(
        message = error.optString("message").ifBlank { "Stream failed." },
        code = error.optIntOrNull("code")
            ?: error.optString("code").toIntOrNull(),
        errorType = metadata?.optString("error_type")?.takeIf { it.isNotBlank() }
            ?: error.optString("error_type").takeIf { it.isNotBlank() },
        limitSource = metadata?.optString("limit_source")?.takeIf { it.isNotBlank() },
    )
}

internal fun parseApiException(
    body: String,
    code: Int,
    retryAfterSeconds: Long? = null,
    generationId: String? = null,
): OpenRouterApiException {
    val info = runCatching {
        val json = JSONObject(body)
        val error = json.optJSONObject("error")
        if (error != null) {
            parseErrorInfo(error)
        } else {
            StreamErrorInfo(
                message = json.optString("message").ifBlank { "Request failed ($code)." },
            )
        }
    }.getOrElse { StreamErrorInfo(message = "Request failed ($code).") }
    return OpenRouterApiException(
        message = info.message,
        code = code,
        errorType = info.errorType,
        generationId = generationId,
        retryAfterSeconds = retryAfterSeconds,
        limitSource = info.limitSource,
    )
}

internal fun parseStreamDelta(data: String): StreamDelta? {
    return runCatching {
        val json = JSONObject(data)
        json.optJSONObject("error")?.let { error ->
            val info = parseErrorInfo(error)
            val generationId = json.optString("id").takeIf { it.isNotBlank() }
            return@runCatching StreamDelta(error = info.copy(generationId = generationId))
        }
        val usage = json.optJSONObject("usage")?.let(::parseUsage)
        val choices = json.optJSONArray("choices")
        if (choices == null || choices.length() == 0) {
            return@runCatching usage?.let { StreamDelta(usage = it) }
        }
        val choice = choices.getJSONObject(0)
        choice.optJSONObject("error")?.let { error ->
            return@runCatching StreamDelta(error = parseErrorInfo(error), usage = usage)
        }
        val finishReason = choice.optString("finish_reason")
            .takeIf { it.isNotBlank() && it != "null" }
        val delta = choice.optJSONObject("delta")
            ?: return@runCatching StreamDelta(finishReason = finishReason, usage = usage)
        val content = joinContent(
            extractContentText(delta.opt("content")),
            extractContentText(delta.optJSONArray("images")),
            delta.optString("refusal"),
        ).takeIf { it.isNotEmpty() }
        val reasoning = parseReasoningDelta(delta)
        if (content == null && reasoning == null && finishReason == null && usage == null) {
            return@runCatching null
        }
        StreamDelta(
            content = content,
            reasoning = reasoning,
            finishReason = finishReason,
            usage = usage,
        )
    }.getOrNull()
}

private fun JSONObject.optIntOrNull(key: String): Int? =
    if (!has(key) || isNull(key)) null else optInt(key)

private fun JSONObject.optDoubleOrNullValue(key: String): Double? =
    if (!has(key) || isNull(key)) null else optDouble(key).takeUnless { it.isNaN() }

internal fun parseErrorMessage(body: String, code: Int): String {
    val fallback = "Request failed ($code)."
    if (body.isBlank()) return fallback
    return runCatching {
        val json = JSONObject(body)
        val error = json.optJSONObject("error")
        val msg = error?.optString("message")?.ifBlank { null }
            ?: json.optString("message").ifBlank { null }
        msg ?: fallback
    }.getOrDefault(fallback)
}

internal fun parseRetryAfterSeconds(value: String?): Long? =
    value?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

internal fun parseReasoningConfig(json: JSONObject): ModelReasoningConfig {
    val supportedEfforts: List<ReasoningEffort>? = when {
        !json.has("supported_efforts") || json.isNull("supported_efforts") -> null
        else -> {
            val array = json.optJSONArray("supported_efforts") ?: JSONArray()
            buildList {
                for (i in 0 until array.length()) {
                    val apiValue = array.optString(i)
                    if (apiValue.isBlank() || apiValue.equals("none", ignoreCase = true)) continue
                    add(ReasoningEffort.fromApiValue(apiValue))
                }
            }
        }
    }
    val defaultEffort = json.optString("default_effort")
        .takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
        ?.let { ReasoningEffort.fromApiValue(it) }
    return ModelReasoningConfig(
        supportedEfforts = supportedEfforts,
        defaultEffort = defaultEffort,
        defaultEnabled = if (json.has("default_enabled")) {
            json.optBoolean("default_enabled")
        } else {
            null
        },
        mandatory = json.optBoolean("mandatory", false),
        supportsMaxTokens = json.optBoolean("supports_max_tokens", false),
    )
}
