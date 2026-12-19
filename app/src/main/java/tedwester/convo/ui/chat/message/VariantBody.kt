package tedwester.convo.ui.chat.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tedwester.convo.core.network.model.ChatUsage
import tedwester.convo.features.chat.model.AssistantSegment
import tedwester.convo.features.chat.model.ChatAttachment
import tedwester.convo.features.chat.model.ChatMessage
import tedwester.convo.features.chat.model.EMPTY_RESPONSE_TEXT
import tedwester.convo.features.chat.model.WebSearchStep
import tedwester.convo.features.chat.model.allCitations
import tedwester.convo.features.chat.model.isAssistantStatusContent

@Composable
internal fun VariantBody(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    forceShow: Boolean = false,
    onViewAttachment: (ChatAttachment) -> Unit = {},
) {
    val liveText = if (message.isStreaming) {
        message.content
    } else {
        message.activeBodyText()
    }

    if (message.isStreaming && liveText.isBlank()) {
        GeneratingResponseLabel(
            text = streamingStatusLabel(message.statusLabel, message.activeWebSearchSteps()),
            modifier = modifier.fillMaxWidth(),
        )
        return
    }
    if (!forceShow && message.hidesGeneratedBody()) {
        return
    }
    val segments = message.activeResolvedSegments()
    if (segments.isNotEmpty()) {
        AssistantSegmentedBody(
            segments = segments,
            isStreaming = message.isStreaming,
            onViewAttachment = onViewAttachment,
            modifier = modifier,
        )
        return
    }
    if (liveText.isBlank()) {
        AssistantStatusText(
            text = EMPTY_RESPONSE_TEXT,
            modifier = modifier.fillMaxWidth(),
        )
        return
    }
    AssistantTurnText(
        text = liveText,
        modifier = modifier.fillMaxWidth(),
        isStreaming = message.isStreaming,
        onViewAttachment = onViewAttachment,
    )
}

@Composable
internal fun AssistantSegmentedBody(
    segments: List<AssistantSegment>,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
    onViewAttachment: (ChatAttachment) -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        segments.forEach { segment ->
            when (segment) {
                is AssistantSegment.Text -> {
                    if (segment.text.isNotBlank()) {
                        AssistantTurnText(
                            text = segment.text,
                            isStreaming = isStreaming,
                            onViewAttachment = onViewAttachment,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                is AssistantSegment.Search -> {
                    SearchSegmentBody(
                        steps = segment.steps,
                        isStreaming = isStreaming,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchSegmentBody(
    steps: List<WebSearchStep>,
    isStreaming: Boolean,
) {
    val visibleSteps = steps.filter { step ->
        step.isSearching || step.query.isNotBlank() || step.citations.isNotEmpty()
    }
    var showResultsModal by remember(visibleSteps) { mutableStateOf(false) }
    if (visibleSteps.isEmpty()) return
    if (isStreaming) {
        WebSearchTimeline(steps = visibleSteps, modifier = Modifier.fillMaxWidth())
        return
    }
    val citations = remember(visibleSteps) { visibleSteps.allCitations() }
    if (citations.isEmpty()) {
        WebSearchTimeline(steps = visibleSteps, modifier = Modifier.fillMaxWidth())
        return
    }
    WebSearchResultsPill(
        citations = citations,
        onClick = { showResultsModal = true },
    )
    if (showResultsModal) {
        WebSearchResultsModal(
            citations = citations,
            onDismiss = { showResultsModal = false },
        )
    }
}

@Composable
internal fun UsageLabel(
    usage: ChatUsage?,
    modifier: Modifier = Modifier,
) {
    if (usage == null) return
    val parts = buildList {
        val total = usage.totalTokens
            ?: listOfNotNull(usage.promptTokens, usage.completionTokens)
                .takeIf { it.isNotEmpty() }
                ?.sum()
        total?.let { add(formatTokenCount(it) + " tokens") }
        usage.reasoningTokens?.takeIf { it > 0 }?.let {
            add(formatTokenCount(it) + " reasoning")
        }
        usage.cachedTokens?.takeIf { it > 0 }?.let {
            add(formatTokenCount(it) + " cached")
        }
        usage.costUsd?.takeIf { it > 0.0 }?.let { add("$" + "%.4f".format(it)) }
    }
    if (parts.isEmpty()) return
    androidx.compose.material3.Text(
        text = parts.joinToString(" · "),
        style = TextStyle(
            fontFamily = tedwester.convo.ui.theme.AssistantSerifFamily,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = StatusLabelGrey,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

private fun formatTokenCount(value: Int): String =
    java.text.NumberFormat.getIntegerInstance().format(value)

@Composable
internal fun AssistantTurnText(
    text: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
    onViewAttachment: (ChatAttachment) -> Unit = {},
) {
    val resolved = text.ifBlank { EMPTY_RESPONSE_TEXT }
    if (isAssistantStatusContent(resolved)) {
        AssistantStatusText(text = resolved, modifier = modifier)
    } else {
        AssistantMarkdown(
            content = resolved,
            modifier = modifier,
            isStreaming = isStreaming,
            onViewAttachment = onViewAttachment,
        )
    }
}
