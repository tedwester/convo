package tedwester.convo.features.chat.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import tedwester.convo.features.chat.model.Chat
import tedwester.convo.core.network.model.ChatUsage
import tedwester.convo.core.network.parseUsage
import tedwester.convo.features.chat.model.AssistantSegment
import tedwester.convo.features.chat.model.ChatAttachment
import tedwester.convo.features.chat.model.ChatMessage
import tedwester.convo.features.chat.model.MessageAuthor
import tedwester.convo.features.chat.model.Project
import tedwester.convo.core.io.AtomicFiles
import tedwester.convo.features.chat.model.WebSearchCitation
import tedwester.convo.features.chat.model.WebSearchStep
import java.io.File
import java.util.UUID

private const val TAG = "ChatRepository"

class ChatRepository(context: Context) {

    private val appContext = context.applicationContext
    private val root: File = File(appContext.filesDir, "chats").also { it.mkdirs() }
    private val indexFile = File(root, "index.json")
    private val projectsFile = File(root, "projects.json")
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getActiveChatId(): String? = prefs.getString(KEY_ACTIVE, null)

    fun setActiveChatId(id: String?) {
        prefs.edit().putString(KEY_ACTIVE, id).apply()
    }

    @Synchronized
    fun listChats(): List<Chat> {
        readChatList(indexFile)?.let { return sortChats(it) }
        readChatList(indexBackup)?.let { recovered ->
            Log.w(TAG, "Chat index was unreadable; restored the previous copy")
            writeJson(indexFile, indexBackup.readText())
            return sortChats(recovered)
        }
        if (!indexFile.exists() && !hasMessageFiles()) return emptyList()
        val rebuilt = rebuildIndexFromMessageFiles()
        if (rebuilt.isNotEmpty()) {
            Log.w(TAG, "Rebuilt chat index from ${rebuilt.size} conversations")
            writeIndex(rebuilt)
        }
        return sortChats(rebuilt)
    }

    @Synchronized
    fun loadMessages(chatId: String): List<ChatMessage> {
        val file = messageFile(chatId)
        readMessages(file)?.let { return it }
        val backup = messageBackup(chatId)
        readMessages(backup)?.let { recovered ->
            Log.w(TAG, "Messages for $chatId were unreadable; restored the previous copy")
            writeJson(file, backup.readText())
            return recovered
        }
        if (file.exists()) {
            Log.w(TAG, "Failed to read messages for $chatId")
        }
        return emptyList()
    }

    @Synchronized
    fun createChat(
        modelId: String? = null,
        modelName: String? = null,
        systemMessage: String = "",
    ): Chat {
        val now = System.currentTimeMillis()
        val chat = Chat(
            id = UUID.randomUUID().toString(),
            title = "New chat",
            createdAt = now,
            updatedAt = now,
            preview = "",
            modelId = modelId,
            modelName = modelName,
            systemMessage = systemMessage,
        )
        val chats = listChats().toMutableList()
        chats.add(0, chat)
        writeIndex(chats)
        writeMessages(chat.id, emptyList())
        setActiveChatId(chat.id)
        return chat
    }

    @Synchronized
    fun saveConversation(
        chatId: String,
        messages: List<ChatMessage>,
        title: String? = null,
        modelId: String? = null,
        modelName: String? = null,
        systemMessage: String? = null,

        setActive: Boolean = true,

        activityAt: Long? = null,
    ): Chat? {
        val chats = listChats().toMutableList()
        val index = chats.indexOfFirst { it.id == chatId }
        if (index < 0) return null

        val existing = chats[index]
        val preview = messages.lastOrNull()?.content?.take(96).orEmpty()
        val resolvedTitle = when {
            !title.isNullOrBlank() -> title
            existing.title != "New chat" -> existing.title
            else -> deriveTitle(messages) ?: existing.title
        }
        val messageActivityAt = messages.maxOfOrNull { it.timestamp }
        val updatedAt = listOfNotNull(existing.updatedAt, messageActivityAt, activityAt).max()
        val updated = existing.copy(
            title = resolvedTitle,
            updatedAt = updatedAt,
            preview = preview,
            modelId = modelId ?: existing.modelId,
            modelName = modelName ?: existing.modelName,
            systemMessage = systemMessage ?: existing.systemMessage,
        )
        chats[index] = updated
        writeIndex(chats)
        writeMessages(chatId, messages)
        if (setActive) {
            setActiveChatId(chatId)
        }
        return updated
    }

    @Synchronized
    fun deleteChat(chatId: String) {
        val chats = listChats().filterNot { it.id == chatId }
        writeIndex(chats)
        messageFile(chatId).delete()
        messageBackup(chatId).delete()
        if (getActiveChatId() == chatId) {
            setActiveChatId(chats.firstOrNull()?.id)
        }
    }

    @Synchronized
    fun renameChat(chatId: String, title: String) {
        val chats = listChats().toMutableList()
        val index = chats.indexOfFirst { it.id == chatId }
        if (index < 0) return
        chats[index] = chats[index].copy(
            title = title.trim().ifBlank { "New chat" },
        )
        writeIndex(chats)
    }

    @Synchronized
    fun setChatPinned(chatId: String, pinned: Boolean) {
        updateChat(chatId) { it.copy(pinned = pinned) }
    }

    @Synchronized
    fun setChatArchived(chatId: String, archived: Boolean) {
        updateChat(chatId) { it.copy(archived = archived) }
    }

    @Synchronized
    fun setChatProject(chatId: String, projectId: String?) {
        val validProjectId = projectId?.takeIf { id ->
            listProjects().any { it.id == id }
        }
        updateChat(chatId) { it.copy(projectId = validProjectId) }
    }

    /**
     * Bulk variants of the setters above. One index read and one write for the
     * whole set, so multi-select actions refresh the list once instead of once
     * per chat.
     */
    @Synchronized
    fun deleteChats(chatIds: Set<String>) {
        if (chatIds.isEmpty()) return
        val chats = listChats().filterNot { it.id in chatIds }
        writeIndex(chats)
        chatIds.forEach { id ->
            messageFile(id).delete()
            messageBackup(id).delete()
        }
        if (getActiveChatId() in chatIds) {
            setActiveChatId(chats.firstOrNull()?.id)
        }
    }

    @Synchronized
    fun setChatsPinned(chatIds: Set<String>, pinned: Boolean) {
        if (chatIds.isEmpty()) return
        writeIndex(
            listChats().map { chat ->
                if (chat.id in chatIds) chat.copy(pinned = pinned) else chat
            },
        )
    }

    @Synchronized
    fun setChatsArchived(chatIds: Set<String>, archived: Boolean) {
        if (chatIds.isEmpty()) return
        writeIndex(
            listChats().map { chat ->
                if (chat.id in chatIds) chat.copy(archived = archived) else chat
            },
        )
    }

    @Synchronized
    fun setChatsProject(chatIds: Set<String>, projectId: String?) {
        if (chatIds.isEmpty()) return
        val validProjectId = projectId?.takeIf { id ->
            listProjects().any { it.id == id }
        }
        writeIndex(
            listChats().map { chat ->
                if (chat.id in chatIds) chat.copy(projectId = validProjectId) else chat
            },
        )
    }

    @Synchronized
    fun setChatSystemMessage(chatId: String, systemMessage: String) {
        updateChat(chatId) { it.copy(systemMessage = systemMessage) }
    }

    @Synchronized
    fun listProjects(): List<Project> {
        readProjects(projectsFile)?.let { return it.sortedBy { project -> project.createdAt } }
        readProjects(projectsBackup)?.let { recovered ->
            Log.w(TAG, "Projects file was unreadable; restored the previous copy")
            writeJson(projectsFile, projectsBackup.readText())
            return recovered.sortedBy { project -> project.createdAt }
        }
        if (projectsFile.exists()) {
            Log.w(TAG, "Failed to read projects")
        }
        return emptyList()
    }

    @Synchronized
    fun createProject(name: String, description: String): Project? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        if (listProjects().any { it.name.equals(trimmed, ignoreCase = true) }) return null
        val project = Project(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            description = description.trim(),
            createdAt = System.currentTimeMillis(),
        )
        val projects = listProjects().toMutableList().apply { add(project) }
        writeProjects(projects)
        return project
    }

    @Synchronized
    fun deleteProject(projectId: String) {
        val projects = listProjects().filterNot { it.id == projectId }
        writeProjects(projects)
        val chats = listChats().map { chat ->
            if (chat.projectId == projectId) chat.copy(projectId = null) else chat
        }
        writeIndex(chats)
    }

    @Synchronized
    fun projectNameExists(name: String, excludingId: String? = null): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        return listProjects().any {
            it.id != excludingId && it.name.equals(trimmed, ignoreCase = true)
        }
    }

    private fun updateChat(chatId: String, transform: (Chat) -> Chat) {
        val chats = listChats().toMutableList()
        val index = chats.indexOfFirst { it.id == chatId }
        if (index < 0) return
        chats[index] = transform(chats[index])
        writeIndex(chats)
    }

    internal fun deriveTitle(messages: List<ChatMessage>): String? {
        val first = messages.firstOrNull {
            it.author == MessageAuthor.User && !it.isVoice && it.content.isNotBlank()
        } ?: return null
        val cleaned = first.content.trim().replace('\n', ' ')
        return if (cleaned.length <= 42) cleaned else cleaned.take(42).trimEnd() + "…"
    }

    private fun writeIndex(chats: List<Chat>) {
        val array = JSONArray()
        chats.forEach { array.put(chatToJson(it)) }
        writeReplacing(indexFile, indexBackup, array.toString())
    }

    private fun writeProjects(projects: List<Project>) {
        val array = JSONArray()
        projects.forEach { array.put(projectToJson(it)) }
        writeReplacing(projectsFile, projectsBackup, array.toString())
    }

    private fun writeMessages(chatId: String, messages: List<ChatMessage>) {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(messageToJson(message))
        }
        writeReplacing(messageFile(chatId), messageBackup(chatId), array.toString())
    }

    private fun writeReplacing(target: File, backup: File, contents: String) {
        if (target.exists() && target.length() > 0L) {
            runCatching { AtomicFiles.writeText(backup, target.readText()) }
        }
        writeJson(target, contents)
    }

    private fun writeJson(target: File, contents: String) {
        AtomicFiles.writeText(target, contents)
    }

    private fun readChatList(file: File): List<Chat>? {
        val array = readJsonArray(file) ?: return null
        return runCatching {
            buildList {
                for (i in 0 until array.length()) {
                    add(chatFromJson(array.getJSONObject(i)))
                }
            }
        }.getOrNull()
    }

    private fun readProjects(file: File): List<Project>? {
        val array = readJsonArray(file) ?: return null
        return runCatching {
            buildList {
                for (i in 0 until array.length()) {
                    add(projectFromJson(array.getJSONObject(i)))
                }
            }
        }.getOrNull()
    }

    private fun readMessages(file: File): List<ChatMessage>? {
        val array = readJsonArray(file) ?: return null
        return runCatching {
            buildList {
                for (i in 0 until array.length()) {
                    add(messageFromJson(array.getJSONObject(i)))
                }
            }
        }.getOrNull()
    }

    private fun readJsonArray(file: File): JSONArray? {
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { JSONArray(file.readText()) }.getOrNull()
    }

    private fun hasMessageFiles(): Boolean =
        root.listFiles().orEmpty().any { isMessageFile(it) }

    private fun rebuildIndexFromMessageFiles(): List<Chat> {
        val now = System.currentTimeMillis()
        return root.listFiles().orEmpty()
            .filter { isMessageFile(it) }
            .map { file ->
                val id = file.name.removeSuffix(".json")
                val messages = readMessages(file).orEmpty()
                Chat(
                    id = id,
                    title = deriveTitle(messages) ?: "New chat",
                    createdAt = messages.minOfOrNull { it.timestamp } ?: now,
                    updatedAt = messages.maxOfOrNull { it.timestamp } ?: file.lastModified(),
                    preview = messages.lastOrNull()?.content?.take(96).orEmpty(),
                )
            }
    }

    private fun isMessageFile(file: File): Boolean {
        if (!file.isFile || !file.name.endsWith(".json")) return false
        return file.name !in RESERVED_JSON
    }

    private fun sortChats(chats: List<Chat>): List<Chat> =
        chats.sortedWith(
            compareByDescending<Chat> { it.pinned }
                .thenByDescending { it.updatedAt },
        )

    private val indexBackup: File
        get() = File(root, "index.json.bak")

    private val projectsBackup: File
        get() = File(root, "projects.json.bak")

    private fun messageBackup(chatId: String): File = File(root, "$chatId.json.bak")

    private fun messageToJson(message: ChatMessage): JSONObject =
        JSONObject().apply {
            put("id", message.id)
            put(
                "author",
                if (message.author == MessageAuthor.Assistant) "assistant" else "user",
            )
            put("content", message.content)
            put("timestamp", message.timestamp)
            put("isVoice", message.isVoice)
            if (message.reasoning.isNotBlank()) {
                put("reasoning", message.reasoning)
            }
            if (message.reasoningVariants.isNotEmpty()) {
                put(
                    "reasoningVariants",
                    JSONArray().apply { message.reasoningVariants.forEach { put(it) } },
                )
            }
            message.thoughtDurationMs?.let { put("thoughtDurationMs", it) }
            if (message.thoughtDurationVariants.isNotEmpty()) {
                put(
                    "thoughtDurationVariants",
                    JSONArray().apply {
                        message.thoughtDurationVariants.forEach { duration ->
                            if (duration == null) {
                                put(JSONObject.NULL)
                            } else {
                                put(duration)
                            }
                        }
                    },
                )
            }
            if (message.stoppedWhileThinking) {
                put("stoppedWhileThinking", true)
            }
            if (message.showVoiceAsTextFirst) {
                put("showVoiceAsTextFirst", true)
            }
            if (message.voiceAutoPlayed) {
                put("voiceAutoPlayed", true)
            }
            if (message.webSearchSteps.isNotEmpty()) {
                put("webSearchSteps", webSearchStepsToJson(message.webSearchSteps))
            }
            if (message.webSearchStepVariants.isNotEmpty()) {
                put(
                    "webSearchStepVariants",
                    JSONArray().apply {
                        message.webSearchStepVariants.forEach { steps ->
                            put(webSearchStepsToJson(steps))
                        }
                    },
                )
            }
            message.usage?.let { put("usage", usageToJson(it)) }
            if (message.usageVariants.isNotEmpty()) {
                put(
                    "usageVariants",
                    JSONArray().apply {
                        message.usageVariants.forEach { variantUsage ->
                            if (variantUsage == null) {
                                put(JSONObject.NULL)
                            } else {
                                put(usageToJson(variantUsage))
                            }
                        }
                    },
                )
            }
            if (message.segments.any { it is AssistantSegment.Search }) {
                put("segments", segmentsToJson(message.segments))
            }
            if (message.segmentVariants.any { variant ->
                    variant.any { it is AssistantSegment.Search }
                }
            ) {
                put(
                    "segmentVariants",
                    JSONArray().apply {
                        message.segmentVariants.forEach { segments ->
                            put(segmentsToJson(segments))
                        }
                    },
                )
            }
            // The active variant index is meaningless without variants, but media
            // generations variant along attachments with no text variants at all — so the
            // index persists whenever either axis has slots, or reopening the chat would
            // silently drop back to the first image or video.
            if (message.variants.isNotEmpty()) {
                put(
                    "variants",
                    JSONArray().apply { message.variants.forEach { put(it) } },
                )
            }
            if (message.variants.isNotEmpty() || message.attachmentVariants.isNotEmpty()) {
                put("variantIndex", message.variantIndex)
            }
            if (message.attachments.isNotEmpty()) {
                put(
                    "attachments",
                    attachmentsToJson(message.attachments),
                )
            }
            if (message.attachmentVariants.isNotEmpty()) {
                put(
                    "attachmentVariants",
                    JSONArray().apply {
                        message.attachmentVariants.forEach { variant ->
                            put(attachmentsToJson(variant))
                        }
                    },
                )
            }
            if (message.variantContinuations.isNotEmpty()) {
                put(
                    "variantContinuations",
                    JSONArray().apply {
                        message.variantContinuations.forEach { branch ->
                            put(
                                JSONArray().apply {
                                    branch.forEach { continuation ->
                                        put(messageToJson(continuation))
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }

    private fun messageFromJson(obj: JSONObject): ChatMessage {
        val variants = parseVariants(obj.optJSONArray("variants"))
        val variantIndex = obj.optInt("variantIndex", 0)
        val thoughtDurationMs = if (obj.has("thoughtDurationMs") && !obj.isNull("thoughtDurationMs")) {
            obj.optLong("thoughtDurationMs")
        } else {
            null
        }
        val thoughtDurationVariants = parseLongNullableList(
            obj.optJSONArray("thoughtDurationVariants"),
        ).ifEmpty {
            if (thoughtDurationMs != null && variants.isNotEmpty()) {
                List(variants.size) { index ->
                    if (index == variantIndex) thoughtDurationMs else null
                }
            } else {
                emptyList()
            }
        }
        val attachments = parseAttachments(obj.optJSONArray("attachments"))
        val attachmentVariants = parseAttachmentVariants(
            obj.optJSONArray("attachmentVariants"),
        ).ifEmpty {
            if (attachments.isNotEmpty() && variants.isNotEmpty()) {
                List(variants.size) { index ->
                    if (index == variantIndex) attachments else emptyList()
                }
            } else {
                emptyList()
            }
        }
        return ChatMessage(
            id = obj.optLong("id"),
            author = if (obj.optString("author") == "assistant") {
                MessageAuthor.Assistant
            } else {
                MessageAuthor.User
            },
            content = obj.optString("content"),
            timestamp = obj.optLong("timestamp"),
            isVoice = obj.optBoolean("isVoice", false),
            attachments = attachments,
            attachmentVariants = attachmentVariants,
            variants = variants,
            variantIndex = variantIndex,
            reasoning = obj.optString("reasoning"),
            reasoningVariants = parseStringList(obj.optJSONArray("reasoningVariants")),
            thoughtDurationMs = thoughtDurationMs,
            thoughtDurationVariants = thoughtDurationVariants,
            webSearchSteps = parseWebSearchSteps(obj.optJSONArray("webSearchSteps")),
            webSearchStepVariants = parseWebSearchStepVariants(
                obj.optJSONArray("webSearchStepVariants"),
            ),
            usage = obj.optJSONObject("usage")?.let(::parseUsage),
            usageVariants = parseUsageVariants(obj.optJSONArray("usageVariants")),
            segments = parseSegments(obj.optJSONArray("segments")),
            segmentVariants = parseSegmentVariants(
                obj.optJSONArray("segmentVariants"),
            ),
            stoppedWhileThinking = obj.optBoolean("stoppedWhileThinking", false),
            showVoiceAsTextFirst = obj.optBoolean("showVoiceAsTextFirst", false),
            voiceAutoPlayed = obj.optBoolean("voiceAutoPlayed", false),
            variantContinuations = parseVariantContinuations(
                obj.optJSONArray("variantContinuations"),
            ),
        )
    }

    private fun messageFile(chatId: String): File = File(root, "$chatId.json")

    private fun chatToJson(chat: Chat): JSONObject =
        JSONObject().apply {
            put("id", chat.id)
            put("title", chat.title)
            put("createdAt", chat.createdAt)
            put("updatedAt", chat.updatedAt)
            put("preview", chat.preview)
            put("modelId", chat.modelId)
            put("modelName", chat.modelName)
            put("pinned", chat.pinned)
            put("archived", chat.archived)
            put("projectId", chat.projectId)
            put("systemMessage", chat.systemMessage)
        }

    private fun chatFromJson(obj: JSONObject): Chat =
        Chat(
            id = obj.optString("id"),
            title = obj.optString("title").ifBlank { "New chat" },
            createdAt = obj.optLong("createdAt"),
            updatedAt = obj.optLong("updatedAt"),
            preview = obj.optString("preview"),
            modelId = obj.optString("modelId").ifBlank { null },
            modelName = obj.optString("modelName").ifBlank { null },
            pinned = obj.optBoolean("pinned", false),
            archived = obj.optBoolean("archived", false),
            projectId = obj.optString("projectId").ifBlank { null },
            systemMessage = obj.optString("systemMessage"),
        )

    private fun projectToJson(project: Project): JSONObject =
        JSONObject().apply {
            put("id", project.id)
            put("name", project.name)
            put("description", project.description)
            put("createdAt", project.createdAt)
        }

    private fun projectFromJson(obj: JSONObject): Project =
        Project(
            id = obj.optString("id"),
            name = obj.optString("name"),
            description = obj.optString("description"),
            createdAt = obj.optLong("createdAt"),
        )

    private fun parseVariants(array: JSONArray?): List<String> =
        parseJsonList(array) { i, arr ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }

    private fun parseStringList(array: JSONArray?): List<String> =
        parseJsonList(array) { i, arr -> arr.optString(i) }

    private fun parseLongNullableList(array: JSONArray?): List<Long?> {
        if (array == null || array.length() == 0) return emptyList()
        return List(array.length()) { i ->
            if (array.isNull(i)) null else array.optLong(i)
        }
    }

    private fun parseAttachments(array: JSONArray?): List<ChatAttachment> =
        parseJsonList(array) { i, arr ->
            val obj = arr.optJSONObject(i) ?: return@parseJsonList null
            val path = obj.optString("path").takeIf { it.isNotBlank() } ?: return@parseJsonList null
            ChatAttachment(
                id = obj.optString("id").ifBlank { path },
                path = path,
                mimeType = obj.optString("mimeType").ifBlank { null },
                displayName = obj.optString("displayName").ifBlank { "file" },
            )
        }

    private fun parseAttachmentVariants(array: JSONArray?): List<List<ChatAttachment>> =
        parseNestedList(array, ::parseAttachments)

    private fun parseVariantContinuations(array: JSONArray?): List<List<ChatMessage>> {
        if (array == null || array.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val branchArray = array.optJSONArray(i) ?: continue
                add(
                    buildList {
                        for (j in 0 until branchArray.length()) {
                            add(messageFromJson(branchArray.getJSONObject(j)))
                        }
                    },
                )
            }
        }
    }

    private fun attachmentsToJson(attachments: List<ChatAttachment>): JSONArray =
        JSONArray().apply {
            attachments.forEach { attachment ->
                put(
                    JSONObject().apply {
                        put("id", attachment.id)
                        put("path", attachment.path)
                        put("mimeType", attachment.mimeType)
                        put("displayName", attachment.displayName)
                    },
                )
            }
        }

    private fun webSearchStepsToJson(steps: List<WebSearchStep>): JSONArray =
        JSONArray().apply {
            steps.forEach { step ->
                put(
                    JSONObject().apply {
                        put("id", step.id)
                        put("query", step.query)
                        put("isSearching", step.isSearching)
                        if (step.citations.isNotEmpty()) {
                            put(
                                "citations",
                                JSONArray().apply {
                                    step.citations.forEach { citation ->
                                        put(
                                            JSONObject().apply {
                                                put("url", citation.url)
                                                put("title", citation.title)
                                                if (citation.description.isNotBlank()) {
                                                    put("description", citation.description)
                                                }
                                                if (citation.publishedDate.isNotBlank()) {
                                                    put("publishedDate", citation.publishedDate)
                                                }
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }

    private fun parseWebSearchSteps(array: JSONArray?): List<WebSearchStep> =
        parseJsonList(array) { i, arr ->
            val obj = arr.optJSONObject(i) ?: return@parseJsonList null
            parseWebSearchStep(obj)
        }

    private fun parseWebSearchStepVariants(
        array: JSONArray?,
    ): List<List<WebSearchStep>> = parseNestedList(array, ::parseWebSearchSteps)

    private fun segmentsToJson(segments: List<AssistantSegment>): JSONArray =
        JSONArray().apply {
            segments.forEach { segment ->
                put(
                    JSONObject().apply {
                        when (segment) {
                            is AssistantSegment.Text -> {
                                put("type", "text")
                                put("text", segment.text)
                            }
                            is AssistantSegment.Search -> {
                                put("type", "search")
                                put("steps", webSearchStepsToJson(segment.steps))
                            }
                        }
                    },
                )
            }
        }

    private fun parseSegments(array: JSONArray?): List<AssistantSegment> {
        if (array == null || array.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                when (obj.optString("type")) {
                    "search" -> add(
                        AssistantSegment.Search(
                            parseWebSearchSteps(obj.optJSONArray("steps")),
                        ),
                    )
                    else -> obj.optString("text")
                        .takeIf { it.isNotBlank() }
                        ?.let { add(AssistantSegment.Text(it)) }
                }
            }
        }
    }

    private fun parseSegmentVariants(
        array: JSONArray?,
    ): List<List<AssistantSegment>> = parseNestedList(array, ::parseSegments)

    private fun usageToJson(usage: ChatUsage): JSONObject =
        JSONObject().apply {
            usage.promptTokens?.let { put("prompt_tokens", it) }
            usage.completionTokens?.let { put("completion_tokens", it) }
            usage.totalTokens?.let { put("total_tokens", it) }
            usage.costUsd?.let { put("cost", it) }
            usage.reasoningTokens?.let { reasoningTokens ->
                put(
                    "completion_tokens_details",
                    JSONObject().apply { put("reasoning_tokens", reasoningTokens) },
                )
            }
            if (usage.cachedTokens != null || usage.cacheWriteTokens != null) {
                put(
                    "prompt_tokens_details",
                    JSONObject().apply {
                        usage.cachedTokens?.let { put("cached_tokens", it) }
                        usage.cacheWriteTokens?.let { put("cache_write_tokens", it) }
                    },
                )
            }
            if (usage.serverToolCallsRequested != null ||
                usage.serverToolCallsExecuted != null ||
                usage.webSearchRequests != null
            ) {
                put(
                    "server_tool_use_details",
                    JSONObject().apply {
                        usage.serverToolCallsRequested?.let {
                            put("tool_calls_requested", it)
                        }
                        usage.serverToolCallsExecuted?.let {
                            put("tool_calls_executed", it)
                        }
                        usage.webSearchRequests?.let { put("web_search_requests", it) }
                    },
                )
            }
        }

    private fun parseUsageVariants(array: JSONArray?): List<ChatUsage?> {
        if (array == null || array.length() == 0) return emptyList()
        return List(array.length()) { index ->
            array.optJSONObject(index)?.let(::parseUsage)
        }
    }

    private fun parseWebSearchStep(obj: JSONObject): WebSearchStep {
        val citationsArray = obj.optJSONArray("citations")
        val citations = buildList {
            if (citationsArray != null) {
                for (i in 0 until citationsArray.length()) {
                    val citation = citationsArray.optJSONObject(i) ?: continue
                    val url = citation.optString("url")
                    if (url.isBlank()) continue
                    add(
                        WebSearchCitation(
                            url = url,
                            title = citation.optString("title").ifBlank { url },
                            description = citation.optString("description")
                                .ifBlank { citation.optString("content") },
                            publishedDate = citation.optString("publishedDate")
                                .ifBlank { citation.optString("published_date") },
                        ),
                    )
                }
            }
        }
        return WebSearchStep(
            id = obj.optString("id").ifBlank { "search_legacy" },
            query = obj.optString("query"),
            citations = citations,
            isSearching = obj.optBoolean("isSearching", false),
        )
    }

    private inline fun <T> parseJsonList(
        array: JSONArray?,
        parse: (index: Int, array: JSONArray) -> T?,
    ): List<T> {
        if (array == null || array.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = parse(i, array) ?: continue
                add(item)
            }
        }
    }

    private inline fun <T> parseNestedList(
        array: JSONArray?,
        parseInner: (JSONArray?) -> List<T>,
    ): List<List<T>> {
        if (array == null || array.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                add(parseInner(array.optJSONArray(i)))
            }
        }
    }

    private companion object {
        const val PREFS = "convo_chat_meta"
        const val KEY_ACTIVE = "active_chat_id"
        val RESERVED_JSON = setOf("index.json", "projects.json")
    }
}
