package tedwester.convo.features.chat.state

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tedwester.convo.core.network.model.ChatMessageDto
import tedwester.convo.core.network.model.FilePayload
import tedwester.convo.core.network.model.OpenRouterModel
import tedwester.convo.core.network.model.ProviderPreferences
import tedwester.convo.core.network.model.ReasoningRequest
import tedwester.convo.features.chat.data.AttachmentLimits
import tedwester.convo.features.chat.data.CompletionRequest
import tedwester.convo.features.chat.model.ChatAttachment
import tedwester.convo.features.chat.model.ChatMessage
import tedwester.convo.features.chat.model.MessageAuthor
import java.io.ByteArrayOutputStream
import java.io.File

internal fun ChatState.withSystemMessage(
    history: List<ChatMessageDto>,
    additionalSystem: String = "",
): List<ChatMessageDto> {
    val system = listOf(systemMessage.trim(), additionalSystem.trim())
        .filter { it.isNotEmpty() }
        .joinToString("\n\n")
    if (system.isEmpty()) return history
    return listOf(ChatMessageDto(role = "system", content = system)) + history
}

internal fun ChatState.textHistory(): List<ChatMessageDto> =
    messages.map {
        ChatMessageDto(
            role = if (it.author == MessageAuthor.User) "user" else "assistant",
            content = if (it.author == MessageAuthor.Assistant) it.apiContent() else it.content,
        )
    }

internal suspend fun ChatState.buildApiHistory(beforeAssistantIndex: Int? = null): List<ChatMessageDto> =
    buildApiHistoryFrom(messages.toList(), beforeAssistantIndex)

internal suspend fun ChatState.buildApiHistoryFrom(
    source: List<ChatMessage>,
    beforeAssistantIndex: Int? = null,
    additionalSystemMessage: String = "",
): List<ChatMessageDto> =
    withContext(Dispatchers.IO) {
        val slice = beforeAssistantIndex?.let { source.take(it) } ?: source
        val turns = slice.map { message ->
            if (message.author == MessageAuthor.Assistant) {
                ChatMessageDto(role = "assistant", content = message.apiContent())
            } else {
                val images = message.attachments.filter { it.isImage }
                val videos = message.attachments.filter { it.isVideo }
                val media = message.attachments.filter { it.isAudio || it.isVideo }
                val documents = message.attachments.filter {
                    !it.isImage && !it.isAudio && !it.isVideo
                }
                val inlineBlocks = mutableListOf<String>()
                val partDocs = mutableListOf<ChatAttachment>()
                documents.forEach { doc ->
                    val inline = if (isInlineTextFile(doc)) readInlineText(doc) else null
                    if (inline != null) {
                        inlineBlocks.add("Attached file ${inline.first}:\n${inline.second}")
                    } else {
                        partDocs.add(doc)
                    }
                }
                val contentWithInline = buildString {
                    append(message.content)
                    inlineBlocks.forEach { append("\n\n$it") }
                }
                val encoded = partDocs.mapNotNull { doc ->
                    encodeFilePayload(doc)?.let { doc to it }
                }
                val encodedDocs = encoded.map { it.first }.toSet()
                val notedDocs = partDocs.filter { it !in encodedDocs }
                ChatMessageDto(
                    role = "user",
                    content = apiPromptForUserMessage(
                        contentWithInline,
                        media + notedDocs,
                        images.isNotEmpty(),
                    ),
                    imageDataUrls = images.mapNotNull { encodeImageDataUrl(it) },
                    videoUrls = videos.mapNotNull { encodeVideoDataUrl(it) },
                    fileParts = encoded.map { it.second },
                )
            }
        }
        withSystemMessage(turns, additionalSystemMessage)
    }

internal fun ChatState.apiPromptForUserMessage(
    displayContent: String,
    files: List<ChatAttachment>,
    hasImages: Boolean,
): String {
    val text = displayContent
        .lineSequence()
        .filterNot { line -> line.trimStart().startsWith("📎") }
        .joinToString("\n")
        .trim()
    val fileNote = if (files.isNotEmpty()) {
        files.joinToString(separator = "\n") { "📎 ${it.displayName}" }
    } else {
        ""
    }
    return when {
        text.isNotBlank() && fileNote.isNotBlank() -> "$text\n\nAttached files:\n$fileNote"
        text.isNotBlank() -> text
        fileNote.isNotBlank() -> "The user attached these files:\n$fileNote"
        hasImages -> "Describe or respond to the attached image(s)."
        else -> displayContent
    }
}

internal fun ChatState.encodeImageDataUrl(attachment: ChatAttachment): String? {
    val file = File(attachment.path)
    if (!file.exists() || !file.isFile) return null
    if (file.length() <= 0L || file.length() > AttachmentLimits.MAX_IMAGE_BYTES) return null
    val prepared = prepareImageBytes(file, attachment.mimeType) ?: return null
    val b64 = Base64.encodeToString(prepared.bytes, Base64.NO_WRAP)
    return "data:${prepared.mime};base64,$b64"
}

internal fun ChatState.encodeVideoDataUrl(attachment: ChatAttachment): String? {
    val file = File(attachment.path)
    if (!file.exists() || !file.isFile) return null
    if (file.length() <= 0L || file.length() > AttachmentLimits.MAX_VIDEO_BYTES) return null
    val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
    if (bytes.isEmpty()) return null
    val mime = attachment.mimeType?.takeIf { it.startsWith("video/") } ?: "video/mp4"
    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
    return "data:$mime;base64,$b64"
}

private data class PreparedImage(val bytes: ByteArray, val mime: String)

private fun prepareImageBytes(file: File, mimeType: String?): PreparedImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    val storedMime = mimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
    val canSendStored = file.length() <= AttachmentLimits.IMAGE_ENCODE_AS_STORED_BYTES &&
        (longest <= 0 || longest <= AttachmentLimits.MAX_IMAGE_EDGE_PX)
    if (canSendStored) {
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: return null
        return PreparedImage(bytes, storedMime)
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        if (file.length() > AttachmentLimits.IMAGE_ENCODE_AS_STORED_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: return null
        return PreparedImage(bytes, storedMime)
    }
    var sample = 1
    while (
        bounds.outWidth / sample > AttachmentLimits.MAX_IMAGE_EDGE_PX ||
        bounds.outHeight / sample > AttachmentLimits.MAX_IMAGE_EDGE_PX
    ) {
        sample *= 2
    }
    val decoded = BitmapFactory.decodeFile(
        file.path,
        BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null
    val scaled = scaleToMaxEdge(decoded, AttachmentLimits.MAX_IMAGE_EDGE_PX)
    val stream = ByteArrayOutputStream()
    val compressed = scaled.compress(Bitmap.CompressFormat.JPEG, 85, stream)
    if (scaled !== decoded) scaled.recycle()
    decoded.recycle()
    if (!compressed) return null
    val bytes = stream.toByteArray().takeIf { it.isNotEmpty() } ?: return null
    return PreparedImage(bytes, "image/jpeg")
}

private fun scaleToMaxEdge(bitmap: Bitmap, maxEdge: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxEdge) return bitmap
    val scale = maxEdge.toFloat() / longest.toFloat()
    val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
    val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, width, height, true)
}

private const val MaxFilePartBytes = 10 * 1024 * 1024
private const val MaxInlineTextChars = 20_000
private const val MaxInlineTextBytes = 256 * 1024

private val InlineTextExtensions = setOf(
    "txt", "md", "markdown", "csv", "json", "xml", "yaml", "yml", "log",
    "html", "htm", "java", "kt", "kts", "py", "js", "ts", "tsx", "c", "h",
    "cpp", "hpp", "cs", "css", "scss", "sql", "sh", "r", "rb", "go", "rs",
    "swift", "php", "ini", "cfg", "conf", "toml", "tex",
)

internal fun isInlineTextFile(attachment: ChatAttachment): Boolean {
    if (attachment.mimeType?.startsWith("text/") == true) return true
    return attachment.displayName.substringAfterLast('.', "")
        .ifBlank { attachment.path.substringAfterLast('.', "") }
        .lowercase() in InlineTextExtensions
}

internal fun readInlineText(attachment: ChatAttachment): Pair<String, String>? {
    val file = File(attachment.path)
    if (!file.exists() || !file.isFile) return null
    if (file.length() > MaxInlineTextBytes || file.length() == 0L) return null
    val text = runCatching {
        file.readBytes().toString(Charsets.UTF_8)
    }.getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val name = attachment.displayName.ifBlank { file.name }
    return name to text.take(MaxInlineTextChars)
}

internal fun ChatState.encodeFilePayload(attachment: ChatAttachment): FilePayload? {
    val file = File(attachment.path)
    if (!file.exists() || !file.isFile) return null
    if (file.length() > MaxFilePartBytes || file.length() == 0L) return null
    val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
        ?: return null
    val mime = attachment.mimeType?.takeIf { it.contains('/') }
        ?: mimeForFileName(attachment.displayName.ifBlank { attachment.path })
    val name = attachment.displayName.ifBlank { file.name }
    return FilePayload(
        filename = name,
        dataUrl = "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}",
    )
}

private fun mimeForFileName(name: String): String = when (
    name.substringAfterLast('.', "").lowercase()
) {
    "pdf" -> "application/pdf"
    "txt", "md", "markdown", "csv", "json", "xml", "yaml", "yml", "log" -> "text/plain"
    "doc" -> "application/msword"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xls" -> "application/vnd.ms-excel"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "ppt" -> "application/vnd.ms-powerpoint"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "html", "htm" -> "text/html"
    else -> "application/octet-stream"
}

internal fun ChatState.runCompletion(
    model: OpenRouterModel,
    history: List<ChatMessageDto>,
    assistantId: Long? = null,
    appendVariant: Boolean = false,
) {
    val chatId = currentChatId ?: return
    val id = assistantId ?: ++currentId
    val enableWebSearch = isSearchEnabled && model.supportsWebSearch
    val searchPrefs = searchStore.load()
    if (enableWebSearch && !searchPrefs.persistAfterPrompt) {
        isSearchEnabled = false
    }
    val apiPrefs = apiPreferencesStore.load()
    val expectThinking = snapshotExpectStreamedThinking(model)
    if (assistantId == null) {
        messages += ChatMessage(
            id = id,
            author = MessageAuthor.Assistant,
            content = "",
            timestamp = System.currentTimeMillis(),
            isStreaming = true,
            expectStreamedThinking = expectThinking,
            expectWebSearch = enableWebSearch,
            thinkingStartedAtElapsed = SystemClock.elapsedRealtime(),
        )
    } else {
        val index = messages.indexOfFirst { it.id == id }
        if (index >= 0) {
            messages[index] = messages[index].copy(
                expectStreamedThinking = expectThinking,
                expectWebSearch = enableWebSearch,
            )
        }
    }
    isRunning = true
    completions.viewingChatId = chatId
    val reasoning = ReasoningRequest.from(model, reasoningPreferences)
    activeCompletionSessionId = completions.start(
        CompletionRequest(
            chatId = chatId,
            apiKey = apiKey,
            model = model,
            history = trimHistoryToContext(history, model, apiPrefs.maxTokens),
            messages = messages.toList(),
            assistantId = id,
            appendVariant = appendVariant,
            enableWebSearch = enableWebSearch,
            systemMessage = systemMessage,
            reasoning = reasoning,
            maxTokens = apiPrefs.maxTokens,
            providerPreferences = ProviderPreferences(
                sort = apiPrefs.providerSort,
                zdr = apiPrefs.providerZdr,
                denyDataCollection = apiPrefs.providerDenyDataCollection,
            ),
            webSearchMaxResults = if (enableWebSearch) searchPrefs.maxResults else null,
            maxToolCalls = if (enableWebSearch) searchPrefs.maxToolCalls else null,
        ),
    )
}

internal fun trimHistoryToContext(
    history: List<ChatMessageDto>,
    model: OpenRouterModel,
    maxTokens: Int?,
): List<ChatMessageDto> {
    val contextLength = model.contextLength ?: return history
    if (contextLength <= 0) return history
    val budget = (contextLength - (maxTokens ?: 0) - contextLength / 10)
        .coerceAtLeast(1024)
    fun estimate(dto: ChatMessageDto): Int =
        dto.content.length / 4 +
            dto.imageDataUrls.size * 1200 +
            dto.videoUrls.size * 4000 +
            dto.fileParts.size * 1500 +
            (dto.audioBase64?.length ?: 0) / 16
    var estimated = history.sumOf(::estimate)
    if (estimated <= budget) return history
    val systemPrefix = history.takeWhile { it.role == "system" }
    val rest = history.drop(systemPrefix.size).toMutableList()
    while (rest.size > 1 && estimated > budget) {
        estimated -= estimate(rest.removeAt(0))
    }
    return systemPrefix + rest
}
