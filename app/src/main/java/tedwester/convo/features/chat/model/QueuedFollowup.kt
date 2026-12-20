package tedwester.convo.features.chat.model

data class QueuedFollowup(
    val text: String,
    val attachments: List<ChatAttachment> = emptyList(),
)
