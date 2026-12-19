package tedwester.convo.features.chat.model

import tedwester.convo.core.network.model.ChatUsage

enum class MessageAuthor {
    User,
    Assistant,
}

data class ChatMessage(
    val id: Long,
    val author: MessageAuthor,
    val content: String,
    val timestamp: Long = 0L,

    val isVoice: Boolean = false,

    val attachments: List<ChatAttachment> = emptyList(),

    val attachmentVariants: List<List<ChatAttachment>> = emptyList(),

    val variants: List<String> = emptyList(),

    val variantIndex: Int = 0,

    val isStreaming: Boolean = false,

    val reasoning: String = "",

    val reasoningVariants: List<String> = emptyList(),

    val thoughtDurationMs: Long? = null,

    val thoughtDurationVariants: List<Long?> = emptyList(),

    val stoppedWhileThinking: Boolean = false,

    val expectStreamedThinking: Boolean = false,

    val thinkingStartedAtElapsed: Long? = null,

    val statusLabel: String? = null,

    val webSearchSteps: List<WebSearchStep> = emptyList(),

    val webSearchStepVariants: List<List<WebSearchStep>> = emptyList(),

    val segments: List<AssistantSegment> = emptyList(),

    val segmentVariants: List<List<AssistantSegment>> = emptyList(),

    val usage: ChatUsage? = null,

    val usageVariants: List<ChatUsage?> = emptyList(),

    val expectWebSearch: Boolean = false,

    val showVoiceAsTextFirst: Boolean = false,

    val voiceAutoPlayed: Boolean = false,

    val variantContinuations: List<List<ChatMessage>> = emptyList(),
) {

    fun savedVariants(): List<String> {
        if (variants.isNotEmpty()) return variants
        return content.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
    }

    fun savedAttachmentVariants(): List<List<ChatAttachment>> {
        if (attachmentVariants.isNotEmpty()) return attachmentVariants
        return attachments.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
    }

    fun activeAttachments(): List<ChatAttachment> = attachmentsAt(variantIndex)

    fun attachmentsAt(index: Int): List<ChatAttachment> {
        if (isStreaming) return attachments
        val saved = savedAttachmentVariants()
        if (saved.isNotEmpty()) return saved.getOrNull(index) ?: emptyList()
        return attachments.takeIf { index == variantIndex } ?: emptyList()
    }

    fun copyableText(): String = copyableTextAt(variantIndex)

    fun copyableTextAt(index: Int): String {
        if (isStreaming) return ""
        val text = bodyTextAt(index)
        if (isAssistantStatusContent(text)) return ""
        return text.trim()
    }

    fun copyableImages(): List<ChatAttachment> =
        activeAttachments().filter { it.isImage }

    fun hasCopyableContent(): Boolean =
        copyableText().isNotBlank() || copyableImages().isNotEmpty()

    fun activeBodyText(): String = bodyTextAt(variantIndex)

    fun bodyTextAt(index: Int): String {
        if (isStreaming) return content
        return savedVariants().getOrNull(index) ?: content
    }

    fun hasAudioAttachment(): Boolean =
        activeAttachments().any { it.isAudio }

    fun hasImageAttachment(): Boolean = activeAttachments().any { it.isImage }

    fun hasVideoAttachment(): Boolean = activeAttachments().any { it.isVideo }

    fun hasMediaAt(index: Int): Boolean =
        attachmentsAt(index).any { it.isAudio || it.isImage || it.isVideo }

    fun isAtFirstVariant(): Boolean = variantIndex <= 0

    fun isAtLastVariant(): Boolean =
        variantIndex >= (variantSlots - 1).coerceAtLeast(0)

    fun hidesGeneratedBody(): Boolean = hidesGeneratedBodyAt(variantIndex)

    fun hidesGeneratedBodyAt(index: Int): Boolean {
        if (isStreaming) return false
        val text = bodyTextAt(index)
        if (isAssistantStatusContent(text)) return false
        return hasMediaAt(index)
    }

    /**
     * Variant slots across every axis. Text replies variant along their content, image and
     * video generations along their attachments, voice along both in lockstep — but they all
     * share one index space, so every counter, pager, clamp, and continuation below reads
     * this instead of branching on kind. That is what makes switching work identically for
     * chat, voice, image, and video responses.
     */
    val variantSlots: Int
        get() = maxOf(savedVariants().size, savedAttachmentVariants().size)

    fun clampVariantIndex(index: Int): Int =
        if (variantSlots <= 0) 0 else index.coerceIn(0, variantSlots - 1)

    val variantCount: Int
        get() = when {
            isStreaming -> maxOf(variants.size + 1, savedAttachmentVariants().size + 1)
            variantSlots > 0 -> variantSlots
            content.isNotBlank() -> 1
            else -> 0
        }

    val pagerIndex: Int
        get() = when {
            isStreaming -> maxOf(variants.size + 1, savedAttachmentVariants().size + 1)
            variantSlots > 0 -> clampVariantIndex(variantIndex) + 1
            content.isNotBlank() -> 1
            else -> 0
        }

    fun activeReasoning(): String {
        if (isStreaming) return reasoning
        if (reasoningVariants.isNotEmpty()) {
            return reasoningVariants.getOrNull(variantIndex)
                ?: reasoningVariants.lastOrNull()
                ?: reasoning
        }
        return reasoning
    }

    fun activeThoughtDuration(): Long? {
        if (isStreaming) return thoughtDurationMs
        if (thoughtDurationVariants.isNotEmpty()) {
            return thoughtDurationVariants.getOrNull(variantIndex)
                ?: thoughtDurationVariants.lastOrNull()
                ?: thoughtDurationMs
        }
        return thoughtDurationMs
    }

    fun activeUsage(): ChatUsage? = usageAt(variantIndex)

    fun usageAt(index: Int): ChatUsage? {
        if (isStreaming) return usage
        if (usageVariants.isNotEmpty()) {
            return usageVariants.getOrNull(index) ?: usageVariants.lastOrNull() ?: usage
        }
        return usage
    }

    fun activeWebSearchSteps(): List<WebSearchStep> = webSearchStepsAt(variantIndex)

    fun webSearchStepsAt(index: Int): List<WebSearchStep> {
        if (isStreaming) return webSearchSteps
        if (webSearchStepVariants.isNotEmpty()) {
            return webSearchStepVariants.getOrNull(index)
                ?: webSearchStepVariants.lastOrNull()
                ?: webSearchSteps
        }
        return webSearchSteps
    }

    fun segmentsAt(index: Int): List<AssistantSegment> {
        if (isStreaming) return segments
        if (segmentVariants.isNotEmpty()) {
            return segmentVariants.getOrNull(index)
                ?: segmentVariants.lastOrNull()
                ?: segments
        }
        return segments
    }

    fun activeSegments(): List<AssistantSegment> = segmentsAt(variantIndex)

    fun resolvedSegmentsAt(index: Int): List<AssistantSegment> {
        val recorded = segmentsAt(index)
        if (recorded.isNotEmpty()) return recorded
        val steps = webSearchStepsAt(index).filter { step ->
            step.isSearching || step.query.isNotBlank() || step.citations.isNotEmpty()
        }
        val text = bodyTextAt(index)
        return buildList<AssistantSegment> {
            if (steps.isNotEmpty()) {
                add(AssistantSegment.Search(steps))
            }
            if (text.isNotBlank()) {
                add(AssistantSegment.Text(text))
            }
        }
    }

    fun activeResolvedSegments(): List<AssistantSegment> =
        resolvedSegmentsAt(variantIndex)

    fun apiContent(): String {
        val active = variants.getOrNull(variantIndex) ?: content
        if (!isAssistantStatusContent(active)) return active
        return variants.lastOrNull { !isAssistantStatusContent(it) } ?: active
    }

    fun userDisplayText(): String = userDisplayTextOf(content)

    fun withUserDisplayText(text: String): ChatMessage {
        val next = mergeUserDisplayText(content, text)
        return if (next == content) this else copy(content = next)
    }
}

internal const val STOPPED_RESPONSE_TEXT = "You stopped the response."
internal const val EMPTY_RESPONSE_TEXT = "The model returned an empty response."

internal fun ChatMessage.asStopped(): ChatMessage {
    if (!isStreaming) return this
    val isSpecial = statusLabel != null ||
        attachments.isNotEmpty() ||
        attachmentVariants.isNotEmpty()
    val appending = variants.isNotEmpty()
    if (isSpecial) {
        val resolved = STOPPED_RESPONSE_TEXT
        val prior = savedVariants()
        val priorAttachments = savedAttachmentVariants()
        return copy(
            content = resolved,
            attachments = emptyList(),
            isStreaming = false,
            statusLabel = null,
            variants = if (appending) prior + resolved else listOf(resolved),
            attachmentVariants = if (appending) {
                priorAttachments + listOf(emptyList())
            } else {
                listOf(emptyList())
            },
            variantIndex = if (appending) prior.size else 0,
            thinkingStartedAtElapsed = null,
            segments = emptyList(),
        )
    }
    val text = content.ifBlank { STOPPED_RESPONSE_TEXT }
    val nextVariants = if (appending) variants + text else listOf(text)
    val nextReasoning = reasoningVariants.appendAlignedReasoning(variants.size, appending, reasoning)
    val nextDurations = thoughtDurationVariants.appendAlignedDurations(
        variants.size,
        appending,
        thoughtDurationMs,
    )
    val finalizedSearch = webSearchSteps.map { it.copy(isSearching = false) }
    val nextSearch = webSearchStepVariants.appendAlignedSearch(variants.size, appending, finalizedSearch)
    val finalizedBase = segments.withSearchesFinalized()
    val finalizedSegments = if (
        finalizedBase.any { it is AssistantSegment.Text && it.text.isNotBlank() } ||
        text.isBlank()
    ) {
        finalizedBase
    } else {
        finalizedBase + AssistantSegment.Text(text)
    }
    val nextSegments = segmentVariants.appendAlignedSegments(
        variants.size,
        appending,
        finalizedSegments,
    )
    val nextUsage = usageVariants.appendAlignedUsage(variants.size, appending, usage)
    return copy(
        content = text,
        isStreaming = false,
        statusLabel = null,
        variants = nextVariants,
        variantIndex = nextVariants.lastIndex,
        reasoningVariants = nextReasoning,
        thoughtDurationVariants = nextDurations,
        webSearchStepVariants = nextSearch,
        segments = finalizedSegments,
        segmentVariants = nextSegments,
        usageVariants = nextUsage,
        stoppedWhileThinking = text == STOPPED_RESPONSE_TEXT && reasoning.isNotBlank(),
        thinkingStartedAtElapsed = null,
        webSearchSteps = finalizedSearch,
    )
}

internal fun isAssistantStatusContent(content: String): Boolean =
    content == STOPPED_RESPONSE_TEXT ||
        content == EMPTY_RESPONSE_TEXT ||
        content == "Stopped." ||
        content.startsWith("⚠")

internal fun userDisplayTextOf(content: String): String =
    content.lineSequence()
        .filterNot { line -> line.trimStart().startsWith("📎") }
        .joinToString("\n")
        .trim()

internal fun mergeUserDisplayText(content: String, text: String): String {
    val fileNote = content.lineSequence()
        .filter { line -> line.trimStart().startsWith("📎") }
        .joinToString("\n")
        .trim()
    return listOf(text.trim(), fileNote)
        .filter { it.isNotBlank() }
        .joinToString("\n")
}
