package tedwester.convo.core.network

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import tedwester.convo.core.network.model.ChatCompletionResult
import tedwester.convo.core.network.model.ChatMessageDto
import tedwester.convo.core.network.model.GeneratedImage
import tedwester.convo.core.network.model.ImageRequest
import tedwester.convo.core.network.model.ImageResult
import tedwester.convo.core.network.model.ModelListQuery
import tedwester.convo.core.network.model.ModelPricing
import tedwester.convo.core.network.model.ModelReasoningConfig
import tedwester.convo.core.network.model.OpenRouterKeyInfo
import tedwester.convo.core.network.model.OpenRouterModel
import tedwester.convo.core.network.model.ProviderPreferences
import tedwester.convo.core.network.model.ReasoningRequest
import tedwester.convo.core.network.model.SpeechRequest
import tedwester.convo.core.network.model.SpeechResult
import tedwester.convo.core.network.model.StreamDelta
import tedwester.convo.core.network.model.TranscriptionRequest
import tedwester.convo.core.network.model.GeneratedVideo
import tedwester.convo.core.network.model.VideoRequest
import tedwester.convo.core.network.model.VideoResult
import tedwester.convo.core.AppMetadata
import tedwester.convo.features.chat.model.ReasoningEffort
import java.util.concurrent.TimeUnit

class OpenRouterClient(
    initialReadTimeoutMinutes: Int = DEFAULT_READ_TIMEOUT_MINUTES,
) : OpenRouterApi {

    @Volatile
    private var readTimeoutMinutes: Int =
        initialReadTimeoutMinutes.coerceIn(MIN_READ_TIMEOUT_MINUTES, MAX_READ_TIMEOUT_MINUTES)

    @Volatile
    private var client: OkHttpClient = buildClient(readTimeoutMinutes)

    override fun updateRequestTimeoutMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(MIN_READ_TIMEOUT_MINUTES, MAX_READ_TIMEOUT_MINUTES)
        if (clamped == readTimeoutMinutes) return
        readTimeoutMinutes = clamped
        client = buildClient(clamped)
    }

    private val modelCache = linkedMapOf<String, CachedModels>()
    private val modelCacheLock = Any()

    private fun Response.apiException(body: String): OpenRouterApiException =
        parseApiException(
            body = body,
            code = code(),
            retryAfterSeconds = parseRetryAfterSeconds(header("Retry-After")),
            generationId = header("X-Generation-Id"),
        )

    private suspend fun <T> withApiRetry(
        retryable: (OpenRouterApiException) -> Boolean = { it.isRetryable },
        block: suspend () -> T,
    ): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: OpenRouterApiException) {
                if (!retryable(e) || attempt >= MAX_RETRY_ATTEMPTS) throw e
                attempt++
                val backoffMs = e.retryAfterSeconds?.times(1000)
                    ?: (RETRY_BASE_DELAY_MS shl (attempt - 1))
                delay(backoffMs.coerceIn(500L, MAX_RETRY_DELAY_MS))
            }
        }
    }

    override suspend fun fetchModels(
        apiKey: String,
        query: ModelListQuery,
    ): List<OpenRouterModel> {
        val now = System.currentTimeMillis()
        val key = query.cacheKey
        val cached = synchronized(modelCacheLock) { modelCache[key] }
        if (cached != null && now - cached.atMillis < MODEL_CACHE_TTL_MILLIS) {
            return cached.models
        }

        val fetched = fetchModelsFromNetwork(apiKey, query)
        synchronized(modelCacheLock) {
            modelCache[key] = CachedModels(fetched, now)
            while (modelCache.size > MODEL_CACHE_MAX_ENTRIES) {
                val oldest = modelCache.keys.firstOrNull() ?: break
                modelCache.remove(oldest)
            }
        }
        return fetched
    }

    override fun findCachedModel(id: String): OpenRouterModel? {
        if (id.isBlank()) return null
        val entries = synchronized(modelCacheLock) { modelCache.values.toList() }
        for (entry in entries) {
            entry.models.find { it.id == id }?.let { return it }
        }
        return null
    }

    private suspend fun fetchModelsFromNetwork(
        apiKey: String,
        query: ModelListQuery,
    ): List<OpenRouterModel> =
        withApiRetry { fetchModelsOnce(apiKey, query) }

    private suspend fun fetchModelsOnce(
        apiKey: String,
        query: ModelListQuery,
    ): List<OpenRouterModel> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(BASE_URL + "/api/v1/models" + query.toUrlSuffix())
                .header("Authorization", "Bearer $apiKey")
                .build()

            val response = client.newCall(request).execute()
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw response.apiException(body)
            }

            val json = JSONObject(body)
            val data = json.optJSONArray("data") ?: JSONArray()
            buildList {
                for (i in 0 until data.length()) {
                    val item = data.getJSONObject(i)
                    val pricingJson = item.optJSONObject("pricing")
                    val arch = item.optJSONObject("architecture")
                    val inputModalities = stringListFrom(arch?.optJSONArray("input_modalities"))
                    val outputModalities = stringListFrom(arch?.optJSONArray("output_modalities"))
                    val supportedParameters = stringListFrom(item.optJSONArray("supported_parameters"))
                    val reasoningConfig = item.optJSONObject("reasoning")?.let(::parseReasoningConfig)
                    val supportedVoices = parseSupportedVoices(item.opt("supported_voices"))
                    val model = OpenRouterModel(
                        id = item.optString("id"),
                        name = item.optString("name").ifBlank { item.optString("id") },
                        contextLength = if (item.has("context_length")) {
                            item.optInt("context_length")
                        } else {
                            null
                        },
                        pricing = pricingJson?.let {
                            ModelPricing(
                                prompt = it.optString("prompt").ifBlank { null }
                                    ?.takeIf { value ->
                                        value.toDoubleOrNull()?.let { price -> price >= 0 }
                                            ?: true
                                    },
                                completion = it.optString("completion").ifBlank { null }
                                    ?.takeIf { value ->
                                        value.toDoubleOrNull()?.let { price -> price >= 0 }
                                            ?: true
                                    },
                            )
                        },
                        description = item.optString("description").ifBlank { null },
                        inputModalities = inputModalities,
                        outputModalities = outputModalities,
                        supportedParameters = supportedParameters,
                        reasoningConfig = reasoningConfig,
                        supportedVoices = supportedVoices,
                        created = if (item.has("created") && !item.isNull("created")) {
                            item.optLong("created").takeIf { it > 0 }
                        } else {
                            null
                        },
                    )
                    if (model.isEmbeddingModel || model.isRerankModel) continue
                    add(model)
                }
            }
        }

    private data class CachedModels(
        val models: List<OpenRouterModel>,
        val atMillis: Long,
    )

    override suspend fun chatCompletion(
        apiKey: String,
        model: String,
        messages: List<ChatMessageDto>,
        enableWebSearch: Boolean,
        reasoning: ReasoningRequest?,
        maxTokens: Int?,
        requestImageOutput: Boolean,
        providerPreferences: ProviderPreferences,
        sessionId: String?,
        structuredSchema: JSONObject?,
        structuredSchemaName: String?,
        requireParameters: Boolean,
    ): ChatCompletionResult = withApiRetry {
        chatCompletionOnce(
            apiKey = apiKey,
            model = model,
            messages = messages,
            enableWebSearch = enableWebSearch,
            reasoning = reasoning,
            maxTokens = maxTokens,
            requestImageOutput = requestImageOutput,
            providerPreferences = providerPreferences,
            sessionId = sessionId,
            structuredSchema = structuredSchema,
            structuredSchemaName = structuredSchemaName,
            requireParameters = requireParameters,
        )
    }

    private suspend fun chatCompletionOnce(
        apiKey: String,
        model: String,
        messages: List<ChatMessageDto>,
        enableWebSearch: Boolean,
        reasoning: ReasoningRequest?,
        maxTokens: Int?,
        requestImageOutput: Boolean,
        providerPreferences: ProviderPreferences,
        sessionId: String?,
        structuredSchema: JSONObject?,
        structuredSchemaName: String?,
        requireParameters: Boolean,
    ): ChatCompletionResult = withContext(Dispatchers.IO) {
        val request = buildChatCompletionRequest(
            apiKey = apiKey,
            model = model,
            messages = messages,
            stream = false,
            enableWebSearch = enableWebSearch,
            reasoning = reasoning,
            maxTokens = maxTokens,
            requestImageOutput = requestImageOutput,
            providerPreferences = providerPreferences,
            sessionId = sessionId,
            structuredSchema = structuredSchema,
            structuredSchemaName = structuredSchemaName,
            requireParameters = requireParameters,
        )
        val response = client.newCall(request).execute()
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            throw response.apiException(body)
        }

        val json = JSONObject(body)
        val webSearchSteps = if (enableWebSearch) {
            WebSearchStreamParser().apply { parseChunk(body) }.currentSteps()
        } else {
            emptyList()
        }
        val usage = json.optJSONObject("usage")?.let(::parseUsage)
        val choices = json.optJSONArray("choices") ?: JSONArray()
        if (choices.length() == 0) {
            return@withContext ChatCompletionResult(
                text = "",
                webSearchSteps = webSearchSteps,
                usage = usage,
            )
        }
        val message = choices.getJSONObject(0).optJSONObject("message")
        val text = extractContentText(message?.opt("content")).let { contentText ->
            val images = extractContentText(message?.optJSONArray("images"))
            val refusal = message?.optString("refusal").orEmpty()
            joinContent(contentText, images, refusal)
        }
        ChatCompletionResult(
            text = text,
            webSearchSteps = webSearchSteps,
            reasoning = message?.let(::parseReasoningDelta),
            usage = usage,
        )
    }

    override fun chatCompletionStream(
        apiKey: String,
        model: String,
        messages: List<ChatMessageDto>,
        enableWebSearch: Boolean,
        reasoning: ReasoningRequest?,
        maxTokens: Int?,
        requestImageOutput: Boolean,
        providerPreferences: ProviderPreferences,
        sessionId: String?,
        webSearchMaxResults: Int?,
        maxToolCalls: Int?,
    ): Flow<StreamDelta> = callbackFlow {
        val request = buildChatCompletionRequest(
            apiKey = apiKey,
            model = model,
            messages = messages,
            stream = true,
            enableWebSearch = enableWebSearch,
            reasoning = reasoning,
            maxTokens = maxTokens,
            requestImageOutput = requestImageOutput,
            providerPreferences = providerPreferences,
            sessionId = sessionId,
            webSearchMaxResults = webSearchMaxResults,
            maxToolCalls = maxToolCalls,
        )
        val webSearchParser = if (enableWebSearch) WebSearchStreamParser() else null
        val call = client.newCall(request)
        val readerJob = launch(Dispatchers.IO) {
            try {
                val response = call.execute()
                val body = response.body
                if (!response.isSuccessful) {
                    val err = runCatching { body.string() }.getOrDefault("")
                    throw response.apiException(err)
                }
                val source = body.source()
                while (isActive && !source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank() || !line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val parsed = parseStreamDelta(data)
                    val webSearchSteps = webSearchParser?.parseChunk(data)
                    if (parsed == null && webSearchSteps == null) continue
                    val delta = StreamDelta(
                        content = parsed?.content,
                        reasoning = parsed?.reasoning,
                        webSearchSteps = webSearchSteps,
                        finishReason = parsed?.finishReason,
                        usage = parsed?.usage,
                        error = parsed?.error,
                    )
                    val sent = trySend(delta)
                    if (sent.isFailure && isActive) {
                        launch { send(delta) }
                    }
                }
                close()
            } catch (e: Exception) {
                close(e)
            }
        }
        awaitClose {
            call.cancel()
            readerJob.cancel()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun createSpeech(
        apiKey: String,
        request: SpeechRequest,
    ): SpeechResult = withApiRetry {
        createSpeechWithFormatFallback(apiKey, request)
    }

    private suspend fun createSpeechWithFormatFallback(
        apiKey: String,
        request: SpeechRequest,
    ): SpeechResult {
        val format = request.responseFormat?.takeIf { it.isNotBlank() }
        val attempts = buildList {
            add(request.voice to format)
            if (!request.voice.isNullOrBlank()) {
                add(null to format)
            }
            if (format != null) {
                val alternate = if (format.equals("pcm", ignoreCase = true)) "mp3" else "pcm"
                add(null to alternate)
            }
        }.distinct()
        var lastError: OpenRouterApiException? = null
        for ((voice, attemptFormat) in attempts) {
            try {
                return createSpeechOnce(apiKey, request, voice, attemptFormat)
            } catch (e: OpenRouterApiException) {
                if (e.code != 400) throw e
                lastError = e
            }
        }
        throw lastError ?: OpenRouterApiException("TTS request failed.", 400)
    }

    private suspend fun createSpeechOnce(
        apiKey: String,
        request: SpeechRequest,
        voice: String?,
        format: String?,
    ): SpeechResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("model", request.model)
            put("input", request.input)
            voice?.takeIf { it.isNotBlank() }?.let { put("voice", it) }
            format?.let { put("response_format", it) }
            request.speed?.let { put("speed", it) }
        }
        val httpRequest = Request.Builder()
            .url(BASE_URL + "/api/v1/audio/speech")
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = client.newCall(httpRequest).execute()
        val bytes = response.body?.bytes() ?: ByteArray(0)
        if (!response.isSuccessful) {
            val text = runCatching { String(bytes) }.getOrDefault("")
            throw response.apiException(text)
        }
        if (bytes.isEmpty()) {
            throw OpenRouterApiException("TTS response was empty.", response.code())
        }
        SpeechResult(audioBytes = bytes, contentType = response.body?.contentType()?.toString())
    }

    override suspend fun createImage(
        apiKey: String,
        request: ImageRequest,
    ): ImageResult = withApiRetry(
        retryable = { error -> error.code == 429 || error.code == 503 || error.isRetryable },
    ) {
        createImageOnce(apiKey, request)
    }

    private suspend fun createImageOnce(
        apiKey: String,
        request: ImageRequest,
    ): ImageResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("model", request.model)
            put("prompt", request.prompt)
            put("n", request.n.coerceIn(1, 10))
            request.resolution?.takeIf { it.isNotBlank() }?.let { put("resolution", it) }
            request.aspectRatio?.takeIf { it.isNotBlank() }?.let { put("aspect_ratio", it) }
            request.outputFormat?.takeIf { it.isNotBlank() }?.let { put("output_format", it) }
            request.quality?.takeIf { it.isNotBlank() }?.let { put("quality", it) }
            request.size?.takeIf { it.isNotBlank() }?.let { put("size", it) }
            request.seed?.let { put("seed", it) }
            if (request.inputReferences.isNotEmpty()) {
                put(
                    "input_references",
                    JSONArray().apply {
                        request.inputReferences.forEach { dataUrl ->
                            put(
                                JSONObject().apply {
                                    put("type", "image_url")
                                    put(
                                        "image_url",
                                        JSONObject().apply { put("url", dataUrl) },
                                    )
                                },
                            )
                        }
                    },
                )
            }
        }
        val httpRequest = Request.Builder()
            .url(BASE_URL + "/api/v1/images")
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = client.newCall(httpRequest).execute()
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            throw response.apiException(body)
        }

        val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
        val images = buildList {
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val mediaType = item.optString("media_type").ifBlank { "image/png" }
                val b64 = item.optString("b64_json").ifBlank { item.optString("b64") }
                val decoded = if (b64.isNotBlank()) {
                    runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                } else {
                    null
                }
                if (decoded != null && decoded.isNotEmpty()) {
                    add(GeneratedImage(bytes = decoded, mediaType = mediaType))
                    continue
                }
                val url = item.optString("url").takeIf { it.isNotBlank() }
                if (url != null) {
                    val bytes = runCatching { downloadRemoteBytes(url) }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        add(GeneratedImage(bytes = bytes, mediaType = mediaType))
                    }
                }
            }
        }
        if (images.isEmpty()) {
            throw OpenRouterApiException(
                "Image response contained no image data.",
                response.code(),
            )
        }
        ImageResult(images = images)
    }

    private suspend fun downloadRemoteBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .build()
        val response = client.newCall(request).execute()
        val bytes = response.body?.bytes() ?: ByteArray(0)
        if (!response.isSuccessful) {
            throw response.apiException(runCatching { String(bytes) }.getOrDefault(""))
        }
        bytes
    }

    override suspend fun createVideo(
        apiKey: String,
        request: VideoRequest,
    ): VideoResult {
        val submitJson = withApiRetry(
            retryable = { error ->
                error.code == 429 ||
                    (error.code == 402 && error.limitSource == "openrouter_in_flight_budget")
            },
        ) {
            withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("model", request.model)
                request.prompt?.takeIf { it.isNotBlank() }?.let { put("prompt", it) }
                if (request.frameImages.isNotEmpty()) {
                    put(
                        "frame_images",
                        JSONArray().apply {
                            request.frameImages.forEach { frame ->
                                put(
                                    JSONObject().apply {
                                        put("type", "image_url")
                                        put("frame_type", frame.frameType)
                                        put(
                                            "image_url",
                                            JSONObject().apply { put("url", frame.dataUrl) },
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
                if (request.inputReferences.isNotEmpty()) {
                    put(
                        "input_references",
                        JSONArray().apply {
                            request.inputReferences.forEach { dataUrl ->
                                put(
                                    JSONObject().apply {
                                        put("type", "image_url")
                                        put(
                                            "image_url",
                                            JSONObject().apply { put("url", dataUrl) },
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
            }
            val httpRequest = Request.Builder()
                .url(BASE_URL + "/api/v1/videos")
                .header("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val response = client.newCall(httpRequest).execute()
            val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw response.apiException(body)
                }
                JSONObject(body)
            }
        }

        var status = submitJson.optString("status")
        var jobJson = submitJson
        if (status !in VIDEO_TERMINAL_STATUSES) {
            val jobId = submitJson.optString("id")
            val pollingUrl = resolveOpenRouterUrl(
                submitJson.optString("polling_url").ifBlank {
                    if (jobId.isNotBlank()) "/api/v1/videos/$jobId" else ""
                },
            )
            if (pollingUrl.isBlank()) {
                throw OpenRouterApiException("Video job did not return a polling URL.", 0)
            }
            var waitMs = VIDEO_POLL_INITIAL_DELAY_MS
            var consecutivePollFailures = 0
            val deadline = System.currentTimeMillis() + VIDEO_POLL_TIMEOUT_MS
            while (status !in VIDEO_TERMINAL_STATUSES) {
                if (System.currentTimeMillis() >= deadline) {
                    throw OpenRouterApiException("Video generation timed out.", 0)
                }
                delay(waitMs)
                waitMs = (waitMs * 3 / 2).coerceAtMost(VIDEO_POLL_MAX_DELAY_MS)
                try {
                    jobJson = withContext(Dispatchers.IO) {
                        val pollBuilder = Request.Builder()
                            .url(pollingUrl)
                            .get()
                        if (isOpenRouterUrl(pollingUrl)) {
                            pollBuilder.header("Authorization", "Bearer $apiKey")
                        }
                        val response = client.newCall(pollBuilder.build()).execute()
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throw response.apiException(body)
                        }
                        JSONObject(body)
                    }
                    consecutivePollFailures = 0
                    status = jobJson.optString("status")
                } catch (e: OpenRouterApiException) {
                    consecutivePollFailures++
                    if (consecutivePollFailures >= 3) throw e
                }
            }
        }

        when (status) {
            "failed", "cancelled", "expired" -> {
                val detail = jobJson.optJSONObject("error")
                    ?.optString("message")
                    ?.takeIf { it.isNotBlank() }
                    ?: jobJson.optString("error").ifBlank { status }
                throw OpenRouterApiException("Video generation $detail.", 0)
            }
        }

        val urls = extractVideoUrls(jobJson)
        if (urls.isEmpty()) {
            throw OpenRouterApiException("Video job completed with no video URL.", 0)
        }
        val videos = urls.mapNotNull { url ->
            runCatching { downloadGeneratedVideo(apiKey, url) }.getOrNull()
        }
        if (videos.isEmpty()) {
            throw OpenRouterApiException("Could not download the generated video.", 0)
        }
        return VideoResult(videos = videos)
    }

    override suspend fun transcribeAudio(
        apiKey: String,
        request: TranscriptionRequest,
    ): String = withApiRetry { transcribeAudioOnce(apiKey, request) }

    private suspend fun transcribeAudioOnce(
        apiKey: String,
        request: TranscriptionRequest,
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("model", request.model)
            put(
                "input_audio",
                JSONObject().apply {
                    put("data", request.audioBase64)
                    put("format", request.format)
                },
            )
            request.language?.takeIf { it.isNotBlank() }?.let { put("language", it) }
            request.responseFormat?.takeIf { it.isNotBlank() }
                ?.let { put("response_format", it) }
            if (request.timestampGranularities.isNotEmpty()) {
                put(
                    "timestamp_granularities",
                    JSONArray().apply {
                        request.timestampGranularities.forEach { put(it) }
                    },
                )
            }
        }
        val httpRequest = Request.Builder()
            .url(BASE_URL + "/api/v1/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = client.newCall(httpRequest).execute()
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            throw response.apiException(body)
        }
        JSONObject(body).optString("text").ifBlank {
            throw OpenRouterApiException("Transcription returned no text.", response.code())
        }
    }

    private fun buildChatCompletionRequest(
        apiKey: String,
        model: String,
        messages: List<ChatMessageDto>,
        stream: Boolean,
        enableWebSearch: Boolean = false,
        reasoning: ReasoningRequest? = null,
        maxTokens: Int? = null,
        requestImageOutput: Boolean = false,
        providerPreferences: ProviderPreferences = ProviderPreferences.Default,
        sessionId: String? = null,
        structuredSchema: JSONObject? = null,
        structuredSchemaName: String? = null,
        requireParameters: Boolean = false,
        webSearchMaxResults: Int? = null,
        maxToolCalls: Int? = null,
    ): Request {
        val messagesJson = JSONArray().apply {
            messages.forEach { message ->
                put(chatMessageDtoToJson(message))
            }
        }
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", messagesJson)
            put("stream", stream)
            put(
                "cache_control",
                JSONObject().apply { put("type", "ephemeral") },
            )
            sessionId?.takeIf { it.isNotBlank() }?.let {
                put("session_id", it.take(256))
            }
            put(
                "plugins",
                JSONArray().apply {
                    put(JSONObject().apply { put("id", "context-compression") })
                },
            )
            val providerJson = providerPreferences.toJson()
                ?: if (requireParameters) JSONObject() else null
            if (providerJson != null) {
                if (requireParameters) {
                    providerJson.put("require_parameters", true)
                }
                put("provider", providerJson)
            }
            if (structuredSchema != null) {
                put(
                    "response_format",
                    JSONObject().apply {
                        put("type", "json_schema")
                        put(
                            "json_schema",
                            JSONObject().apply {
                                put("name", structuredSchemaName ?: "response")
                                put("strict", true)
                                put("schema", structuredSchema)
                            },
                        )
                    },
                )
            }
            if (requestImageOutput) {
                // Chat-native image output (e.g. Gemini image-via-chat): without
                // modalities the model returns text only, even when its
                // output_modalities include "image".
                put("modalities", JSONArray().apply {
                    put("image")
                    put("text")
                })
            }
            if (enableWebSearch) {
                put(
                    "tools",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("type", "openrouter:web_search")
                                webSearchMaxResults?.let { maxResults ->
                                    put(
                                        "parameters",
                                        JSONObject().apply {
                                            put(
                                                "max_results",
                                                maxResults.coerceIn(1, 25),
                                            )
                                        },
                                    )
                                }
                            },
                        )
                        put(
                            JSONObject().apply {
                                put("type", "openrouter:datetime")
                            },
                        )
                    },
                )
                maxToolCalls?.let { put("max_tool_calls", it.coerceIn(1, 30)) }
            }
            if (reasoning != null) {
                put("reasoning", reasoning.toJson())
            }
            if (maxTokens != null && maxTokens > 0) {
                // max_tokens is deprecated in favour of max_completion_tokens, and some
                // providers reject anything below 16.
                put("max_completion_tokens", maxTokens.coerceAtLeast(16))
            }
        }
        return Request.Builder()
            .url(BASE_URL + "/api/v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun chatMessageDtoToJson(message: ChatMessageDto): JSONObject =
        JSONObject().apply {
            put("role", message.role)
            val audio = message.audioBase64
            val format = message.audioFormat
            val images = message.imageDataUrls
            val videos = message.videoUrls
            val files = message.fileParts
            val multimodal = (!audio.isNullOrBlank() && !format.isNullOrBlank()) ||
                images.isNotEmpty() || videos.isNotEmpty() || files.isNotEmpty()
            if (multimodal) {
                put(
                    "content",
                    JSONArray().apply {
                        if (message.content.isNotBlank()) {
                            put(
                                JSONObject().apply {
                                    put("type", "text")
                                    put("text", message.content)
                                },
                            )
                        }
                        images.forEach { dataUrl ->
                            put(
                                JSONObject().apply {
                                    put("type", "image_url")
                                    put(
                                        "image_url",
                                        JSONObject().apply {
                                            put("url", dataUrl)
                                        },
                                    )
                                },
                            )
                        }
                        videos.forEach { videoUrl ->
                            put(
                                JSONObject().apply {
                                    put("type", "video_url")
                                    put(
                                        "video_url",
                                        JSONObject().apply {
                                            put("url", videoUrl)
                                        },
                                    )
                                },
                            )
                        }
                        files.forEach { file ->
                            put(
                                JSONObject().apply {
                                    put("type", "file")
                                    put(
                                        "file",
                                        JSONObject().apply {
                                            put("filename", file.filename)
                                            put("file_data", file.dataUrl)
                                        },
                                    )
                                },
                            )
                        }
                        if (!audio.isNullOrBlank() && !format.isNullOrBlank()) {
                            put(
                                JSONObject().apply {
                                    put("type", "input_audio")
                                    put(
                                        "input_audio",
                                        JSONObject().apply {
                                            put("data", audio)
                                            put("format", format)
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            } else {
                put("content", message.content)
            }
        }

    override suspend fun fetchKeyInfo(apiKey: String): OpenRouterKeyInfo =
        withApiRetry { fetchKeyInfoOnce(apiKey) }

    private suspend fun fetchKeyInfoOnce(apiKey: String): OpenRouterKeyInfo =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(BASE_URL + "/api/v1/key")
                .header("Authorization", "Bearer $apiKey")
                .build()

            val response = client.newCall(request).execute()
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw response.apiException(body)
            }

            val data = JSONObject(body).optJSONObject("data")
                ?: throw OpenRouterApiException("Missing key data.", response.code)

            val (totalCredits, totalUsage) = fetchAccountCredits(apiKey)

            OpenRouterKeyInfo(
                label = data.optString("label").ifBlank { null },
                usage = data.optDouble("usage", 0.0).takeUnless { it.isNaN() } ?: 0.0,
                limit = data.optDoubleOrNull("limit"),
                limitRemaining = data.optDoubleOrNull("limit_remaining"),
                totalCredits = totalCredits,
                totalUsage = totalUsage,
            )
        }

    private fun fetchAccountCredits(apiKey: String): Pair<Double?, Double?> {
        val request = Request.Builder()
            .url(BASE_URL + "/api/v1/credits")
            .header("Authorization", "Bearer $apiKey")
            .build()

        return runCatching {
            val response = client.newCall(request).execute()
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) return@runCatching null to null

            val data = JSONObject(body).optJSONObject("data") ?: return@runCatching null to null
            data.optDoubleOrNull("total_credits") to data.optDoubleOrNull("total_usage")
        }.getOrDefault(null to null)
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        return optDouble(key).takeUnless { it.isNaN() }
    }

    private suspend fun downloadGeneratedVideo(apiKey: String, url: String): GeneratedVideo =
        withContext(Dispatchers.IO) {
            val openRouterHost = isOpenRouterUrl(url)
            if (!openRouterHost && !url.startsWith("https://", ignoreCase = true)) {
                throw OpenRouterApiException("Refusing insecure video download URL.", 0)
            }
            val requestBuilder = Request.Builder()
                .url(url)
                .get()
            if (openRouterHost) {
                requestBuilder.header("Authorization", "Bearer $apiKey")
            }
            val response = client.newCall(requestBuilder.build()).execute()
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) {
                val text = runCatching { String(bytes) }.getOrDefault("")
                throw response.apiException(text)
            }
            if (bytes.isEmpty()) {
                throw OpenRouterApiException("Downloaded video was empty.", response.code())
            }
            val mediaType = response.header("Content-Type")
                ?.substringBefore(';')
                ?.trim()
                ?.takeIf { it.startsWith("video/", ignoreCase = true) }
                ?: guessVideoMediaType(url)
            GeneratedVideo(bytes = bytes, mediaType = mediaType)
        }

    private companion object {
        const val BASE_URL = "https://openrouter.ai"
        val APP_REFERER = AppMetadata.GITHUB_REPO
        const val APP_TITLE = "Convo"
        const val MODEL_CACHE_TTL_MILLIS = 10 * 60 * 1000L // 10 minutes
        const val MODEL_CACHE_MAX_ENTRIES = 24
        const val MAX_RETRY_ATTEMPTS = 2
        const val RETRY_BASE_DELAY_MS = 1_000L
        const val MAX_RETRY_DELAY_MS = 30_000L
        const val VIDEO_POLL_INITIAL_DELAY_MS = 10_000L
        const val VIDEO_POLL_MAX_DELAY_MS = 30_000L
        const val VIDEO_POLL_TIMEOUT_MS = 12 * 60 * 1000L // 12 minutes
        val VIDEO_TERMINAL_STATUSES = setOf("completed", "failed", "cancelled", "expired")
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun isOpenRouterUrl(url: String): Boolean =
            runCatching {
                java.net.URL(url).host.equals("openrouter.ai", ignoreCase = true)
            }.getOrDefault(false)

        fun resolveOpenRouterUrl(raw: String): String {
            val url = raw.trim()
            if (url.isBlank()) return ""
            return when {
                url.startsWith("http://", ignoreCase = true) ||
                    url.startsWith("https://", ignoreCase = true) -> url
                url.startsWith("/") -> BASE_URL + url
                else -> "$BASE_URL/$url"
            }
        }

        fun extractVideoUrls(json: JSONObject): List<String> {
            val urls = linkedSetOf<String>()
            fun add(value: String?) {
                value?.trim()?.takeIf { it.isNotBlank() }?.let(urls::add)
            }
            fun addAll(array: JSONArray?) {
                if (array == null) return
                for (i in 0 until array.length()) {
                    when (val item = array.opt(i)) {
                        is String -> add(item)
                        is JSONObject -> {
                            add(item.optString("url"))
                            add(item.optString("unsigned_url"))
                            add(item.optString("signed_url"))
                        }
                    }
                }
            }
            addAll(json.optJSONArray("unsigned_urls"))
            addAll(json.optJSONArray("signed_urls"))
            addAll(json.optJSONArray("urls"))
            add(json.optString("url"))
            json.optJSONArray("data")?.let { data ->
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    add(item.optString("url"))
                    addAll(item.optJSONArray("unsigned_urls"))
                }
            }
            return urls.toList()
        }

        fun guessVideoMediaType(url: String): String {
            val path = url.substringBefore('?').lowercase()
            return when {
                path.endsWith(".webm") -> "video/webm"
                path.endsWith(".mov") -> "video/quicktime"
                path.endsWith(".mkv") -> "video/x-matroska"
                else -> "video/mp4"
            }
        }

        const val DEFAULT_READ_TIMEOUT_MINUTES = 5
        const val MIN_READ_TIMEOUT_MINUTES = 1
        const val MAX_READ_TIMEOUT_MINUTES = 45

        fun buildClient(readTimeoutMinutes: Int): OkHttpClient {
            val clamped = readTimeoutMinutes.coerceIn(MIN_READ_TIMEOUT_MINUTES, MAX_READ_TIMEOUT_MINUTES)
            return OkHttpClient.Builder()
                .addInterceptor(AppAttributionInterceptor())
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(clamped.toLong(), TimeUnit.MINUTES)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }

    private class AppAttributionInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request().newBuilder()
                .header("HTTP-Referer", APP_REFERER)
                .header("X-OpenRouter-Title", APP_TITLE)
                .build()
            return chain.proceed(request)
        }
    }
}
