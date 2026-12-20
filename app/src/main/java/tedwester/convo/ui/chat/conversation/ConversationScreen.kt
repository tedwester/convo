package tedwester.convo.ui.chat.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tedwester.convo.ConvoApp
import tedwester.convo.core.network.OpenRouterApi
import tedwester.convo.core.network.model.ModelKind
import tedwester.convo.core.security.KeyStorage
import tedwester.convo.features.chat.ChatState
import tedwester.convo.features.chat.data.ComposerPreferences
import tedwester.convo.features.chat.data.VoicePreferences
import tedwester.convo.features.chat.data.VoiceTtsMode
import tedwester.convo.features.chat.model.ChatAttachment
import tedwester.convo.features.chat.model.REMOTE_VIEWER_ID_PREFIX
import java.io.File
import tedwester.convo.features.chat.model.MessageAuthor
import tedwester.convo.features.chat.state.consumeSendAnimation
import tedwester.convo.ui.chat.RectAnchor
import tedwester.convo.ui.chat.attachments.ImageViewerDialog
import tedwester.convo.ui.chat.attachments.VideoViewerDialog
import tedwester.convo.ui.chat.composer.InputBar
import tedwester.convo.ui.components.ConvoIconButton
import tedwester.convo.ui.icons.ConvoIcons
import tedwester.convo.ui.chat.message.ChatBubbleBottomGap
import tedwester.convo.ui.chat.message.ChatScrollController
import tedwester.convo.ui.chat.message.MessageList
import tedwester.convo.ui.chat.message.rememberChatScrollController
import tedwester.convo.ui.chat.message.rememberConversationListState
import tedwester.convo.ui.input.rememberDismissKeyboard

@Composable
fun ConversationScreen(
    apiKey: String,
    api: OpenRouterApi,
    keyStorage: KeyStorage,
    chatState: ChatState,
    isSurfaceActive: Boolean,
    onOpenMenu: () -> Unit,
    voicePreferences: VoicePreferences = VoicePreferences(),
    composerPreferences: ComposerPreferences = ComposerPreferences(),
    showUsageLabel: Boolean = false,
) {
    val bgColor = MaterialTheme.colorScheme.background
    val context = LocalContext.current
    val app = context.applicationContext as ConvoApp
    val composerHintsStore = app.composerHintsStore
    var composerHintsPending by remember {
        mutableStateOf(!composerHintsStore.hasSeen())
    }

    var showAttachmentOptions by rememberSaveable { mutableStateOf(false) }
    var pendingAttachmentOptions by remember { mutableStateOf(false) }
    var showModelSelector by rememberSaveable { mutableStateOf(false) }
    var pendingModelSelector by remember { mutableStateOf(false) }
    var showSystemMessage by rememberSaveable { mutableStateOf(false) }
    var pendingSystemMessage by remember { mutableStateOf(false) }
    var showReasoningSettings by rememberSaveable { mutableStateOf(false) }
    var pendingReasoningSettings by remember { mutableStateOf(false) }
    var showVoiceSelector by rememberSaveable { mutableStateOf(false) }
    var pendingVoiceSelector by remember { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboard = rememberDismissKeyboard()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp

    val attachmentLaunchers = rememberConversationAttachmentLaunchers(
        chatState = chatState,
        onAttachmentIngested = { showAttachmentOptions = false },
    )

    val dictationCancelRef = remember { mutableStateOf({}) }

    val voiceRecording = rememberConversationVoiceRecording(
        chatState = chatState,
        isRunning = chatState.isRunning,
        transcriptionOnly = chatState.selectedModel?.usesTranscriptionComposer == true,
        onRecordingStarted = {
            dictationCancelRef.value()
            showAttachmentOptions = false
            showSystemMessage = false
            pendingSystemMessage = false
        },
    )

    val dictation = rememberConversationDictation(
        chatState = chatState,
        onBeforeStart = {
            if (voiceRecording.isOrbVisible) voiceRecording.cancelRecording()
            showAttachmentOptions = false
            showSystemMessage = false
            pendingSystemMessage = false
        },
    )
    SideEffect {
        dictationCancelRef.value = dictation.cancel
    }

    LaunchedEffect(composerPreferences.showDictationButton) {
        if (!composerPreferences.showDictationButton) {
            dictation.cancel()
        }
    }

    LaunchedEffect(chatState.selectedModel?.id, chatState.selectedModel?.supportsComposerAttachments) {
        if (chatState.selectedModel?.supportsComposerAttachments == false) {
            showAttachmentOptions = false
            pendingAttachmentOptions = false
        }
        if (voiceRecording.isRecording || voiceRecording.isOrbVisible) {
            voiceRecording.cancelRecording()
        }
        if (chatState.selectedModel?.usesTranscriptionComposer == true) {
            dictation.cancel()
        }
    }

    LaunchedEffect(isSurfaceActive) {
        if (isSurfaceActive) {
            chatState.reconcile()
            voiceRecording.resumeListening()
        }
    }

    // Leaving this chat ends its call: switching chats disposes this scope, and
    // navigating away drops it too. Either way the microphone and playback stop
    // here rather than leaking into the next screen.
    var lastChatId by remember { mutableStateOf(chatState.currentChatId) }
    DisposableEffect(chatState.currentChatId) {
        lastChatId = chatState.currentChatId
        onDispose {
            // A null previous id means the chat was created mid-turn, not left:
            // killing the call then would stop the very first reply.
            if (lastChatId != null) {
                voiceRecording.cancelRecording()
                dictation.cancel()
            }
        }
    }

    ConversationSurfaceInactiveEffect(
        isSurfaceActive = isSurfaceActive,
        isRecording = voiceRecording.isOrbVisible || voiceRecording.isRecording || dictation.isActive,
        cancelRecording = {
            voiceRecording.cancelRecording()
            dictation.cancel()
        },
        onDismissAllOverlays = {
            showAttachmentOptions = false
            pendingAttachmentOptions = false
            showModelSelector = false
            pendingModelSelector = false
            showSystemMessage = false
            pendingSystemMessage = false
            showReasoningSettings = false
            pendingReasoningSettings = false
            showVoiceSelector = false
            pendingVoiceSelector = false
        },
    )

    ConversationPendingModalEffects(
        isRecording = voiceRecording.isOrbVisible,
        cancelRecording = {
            voiceRecording.cancelRecording()
            dictation.cancel()
        },
        pendingModelSelector = pendingModelSelector,
        onShowModelSelector = { showModelSelector = true },
        onClearPendingModelSelector = { pendingModelSelector = false },
        pendingAttachmentOptions = pendingAttachmentOptions,
        onShowAttachmentOptions = { showAttachmentOptions = true },
        onClearPendingAttachmentOptions = { pendingAttachmentOptions = false },
        pendingSystemMessage = pendingSystemMessage,
        onShowSystemMessage = { showSystemMessage = true },
        onClearPendingSystemMessage = { pendingSystemMessage = false },
        pendingReasoningSettings = pendingReasoningSettings,
        onShowReasoningSettings = { showReasoningSettings = true },
        onClearPendingReasoningSettings = { pendingReasoningSettings = false },
        pendingVoiceSelector = pendingVoiceSelector,
        onShowVoiceSelector = { showVoiceSelector = true },
        onClearPendingVoiceSelector = { pendingVoiceSelector = false },
    )

    val requestModelSelector = {
        if (!pendingModelSelector && !showModelSelector) {
            dictation.cancel()
            showAttachmentOptions = false
            pendingAttachmentOptions = false
            showSystemMessage = false
            pendingSystemMessage = false
            pendingModelSelector = true
        }
    }

    var modelHintPending by remember {
        mutableStateOf(!composerHintsStore.hasSeenModelHint())
    }
    val showModelHint = modelHintPending &&
        !composerHintsPending &&
        chatState.selectedModel == null &&
        isSurfaceActive &&
        !showModelSelector &&
        !pendingModelSelector &&
        !showAttachmentOptions &&
        !showSystemMessage &&
        !showReasoningSettings &&
        !showVoiceSelector &&
        !voiceRecording.isOrbVisible &&
        !dictation.isActive
    fun dismissModelHint() {
        composerHintsStore.markModelHintSeen()
        modelHintPending = false
    }

    val hasMessages = chatState.messages.isNotEmpty()
    var topChromeDp by remember { mutableStateOf(64.dp) }
    var bottomChromeDp by remember { mutableStateOf(96.dp) }
    var activeScrollController by remember { mutableStateOf<ChatScrollController?>(null) }
    var viewingAttachment by remember { mutableStateOf<ChatAttachment?>(null) }
    val sendFlightOrigin = remember { RectAnchor() }
    val applyComposerImePadding = !showModelSelector &&
        !showAttachmentOptions &&
        !showSystemMessage &&
        !showReasoningSettings &&
        !showVoiceSelector
    val imeBottomPx = imeInsets.getBottom(density)
    val imeBottomDp = with(density) { imeBottomPx.toDp() }
    val isKeyboardVisible = imeBottomPx > 0
    val listBottomImeDp = if (applyComposerImePadding) imeBottomDp else 0.dp

    fun startNewChat() {
        if (voiceRecording.isOrbVisible) voiceRecording.cancelRecording()
        dictation.cancel()
        dismissKeyboard()
        chatState.newChat()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor),
    ) {
        ConversationSessionAnimatedContent(
            sessionId = chatState.conversationSessionId,
            onSessionSettled = chatState::pruneConversationFrames,
            modifier = Modifier.fillMaxSize(),
        ) { activeSession ->
            val frame = chatState.frameFor(activeSession)
            val isLiveSession = activeSession == chatState.conversationSessionId
            val displayMessages = if (isLiveSession) chatState.messages else frame.messages
            val hasFrameMessages = displayMessages.isNotEmpty()
            val conversationKey = if (isLiveSession) chatState.currentChatId else frame.chatId

            LaunchedEffect(activeSession) {
                if (isLiveSession) {
                    viewingAttachment = null
                }
            }

            if (hasFrameMessages) {
                key(activeSession, conversationKey) {
                    val initialIndex = (displayMessages.size - 1).coerceAtLeast(0)
                    val listState = rememberConversationListState(initialIndex)
                    val scrollController = rememberChatScrollController(
                        listState = listState,
                        conversationKey = conversationKey,
                        autoScrollEnabled = isLiveSession,
                        onDismissKeyboard = dismissKeyboard,
                        onPullTriggered = ::startNewChat,
                        onPullTick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onPullArmed = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        },
                        pullEnabled = isLiveSession && !chatState.isRunning,
                    )
                    SideEffect {
                        if (isLiveSession) {
                            activeScrollController = scrollController
                        }
                    }
                    MessageList(
                        messages = displayMessages,
                        listState = listState,
                        scrollController = scrollController,
                        conversationKey = conversationKey,
                        isRunning = chatState.isRunning && isLiveSession,
                        sendPulseMessageId = if (isLiveSession &&
                            chatState.currentChatId == chatState.lastSentChatId
                        ) {
                            chatState.lastSentUserMessageId
                        } else {
                            0
                        },
                        sendFlightOrigin = if (isLiveSession) sendFlightOrigin else null,
                        onSendAnimationConsumed = chatState::consumeSendAnimation,
                        onRegenerate = { id ->
                            if (!isLiveSession) return@MessageList
                            dismissKeyboard()
                            chatState.regenerate(id)
                            scrollController.scrollToEnd()
                        },
                        onResendUserMessage = { id, editedText ->
                            if (!isLiveSession) return@MessageList
                            dismissKeyboard()
                            chatState.resendUserMessage(id, editedText)
                            scrollController.scrollToEnd()
                        },
                        onStartEditUserMessage = { id ->
                            if (!isLiveSession) return@MessageList
                            chatState.startEditingMessage(id)
                        },
                        onVariantSwipe = { id, delta ->
                            if (!isLiveSession) return@MessageList
                            dismissKeyboard()
                            chatState.cancelEditingMessage()
                            chatState.selectVariant(id, delta)
                        },
                        onViewAttachment = { attachment ->
                            if (!isLiveSession) return@MessageList
                            // While the chat box is open and typing, media taps don't launch
                            // the viewer — it would open over the keyboard and break focus.
                            if (isKeyboardVisible) return@MessageList
                            viewingAttachment = attachment
                        },
                        onDismissKeyboard = dismissKeyboard,
                        autoPlayVoiceReplies = voicePreferences.autoPlayVoiceReplies && isLiveSession,
                        forceAutoPlayVoiceReplies = isLiveSession &&
                            voiceRecording.isOrbVisible &&
                            !voiceRecording.isTranscribing,
                        suppressAutoPlay = !isLiveSession || voiceRecording.isTranscribing,
                        playbackStopToken = voiceRecording.playbackStopToken,
                        onVoiceAutoPlayStarted = { id ->
                            if (isLiveSession) chatState.markVoiceAutoPlayed(id)
                        },
                        onVoicePlaybackFinished = {
                            if (isLiveSession) {
                                voiceRecording.onVoicePlaybackFinished()
                                voiceRecording.resumeListening()
                            }
                        },
                        onVoicePlaybackPaused = {
                            if (isLiveSession) {
                                voiceRecording.onVoicePlaybackPaused()
                                voiceRecording.resumeListening()
                            }
                        },
                        onAudioPlaybackStarted = {
                            if (isLiveSession) voiceRecording.pauseListening()
                        },
                        showUsageLabel = showUsageLabel,
                        contentPadding = PaddingValues(
                            start = 18.dp,
                            end = 18.dp,
                            top = topChromeDp + ConversationChromeMessageGap,
                            bottom = bottomChromeDp + ConversationChromeMessageGap +
                                listBottomImeDp,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                // Drop the controller only after the session transition has played out: when
                // a pull triggers a new chat, the old conversation keeps composing while it
                // fades and its controller still animates the pull closed. The guard keeps a
                // newer live controller from being cleared by a stale session.
                LaunchedEffect(activeSession) {
                    delay(ConversationTransitionMs.toLong() + 32L)
                    if (activeSession == chatState.conversationSessionId) {
                        activeScrollController = null
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(screenHeight),
                ) {
                    EmptyChatPlaceholder(
                        modelName = chatState.selectedModel?.name,
                        visible = !isKeyboardVisible && !voiceRecording.isOrbVisible &&
                            !dictation.isActive &&
                            (isLiveSession || !frame.hasMessages),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .pointerInput(isLiveSession, dismissKeyboard) {
                                if (!isLiveSession) return@pointerInput
                                detectTapGestures(onTap = { dismissKeyboard() })
                            },
                    )
                }
            }
        }

        ConversationTopChrome(
            background = bgColor,
            enabled = hasMessages,
            onHeightChanged = { topChromeDp = it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            ConversationTopBar(
                modelName = chatState.selectedModel?.name,
                showModelHint = showModelHint,
                onDismissModelHint = ::dismissModelHint,
                onOpenMenu = {
                    if (voiceRecording.isOrbVisible) voiceRecording.cancelRecording()
                    dictation.cancel()
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    showAttachmentOptions = false
                    pendingAttachmentOptions = false
                    showSystemMessage = false
                    pendingSystemMessage = false
                    onOpenMenu()
                },
                onOpenModelSelector = {
                    if (showModelHint) dismissModelHint()
                    requestModelSelector()
                },
                onNewChat = ::startNewChat,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ConversationBottomChrome(
            background = bgColor,
            enabled = hasMessages,
            applyImePadding = applyComposerImePadding,
            onHeightChanged = { bottomChromeDp = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            val model = chatState.selectedModel
            val isTranscriptionOnly = model?.usesTranscriptionComposer == true
            val voiceReplyModel = voicePreferences.replyModelId
                .takeIf { it.isNotBlank() }
                ?.let(api::findCachedModel)
            val showComposerHints = composerHintsPending &&
                isSurfaceActive &&
                !voiceRecording.isOrbVisible &&
                !voiceRecording.isRecording &&
                !dictation.isActive &&
                !showModelSelector &&
                !showAttachmentOptions &&
                !showSystemMessage &&
                !showReasoningSettings &&
                !showVoiceSelector
            val isQueueingFollowup = chatState.isRunning &&
                (chatState.input.isNotBlank() || chatState.pendingAttachments.isNotEmpty())
            val followupTileColor = if (isSystemInDarkTheme()) {
                Color(0xFF262524)
            } else {
                Color(0xFFD4D8E0)
            }

            Column(modifier = Modifier.fillMaxWidth()) {
            AnimatedVisibility(
                visible = chatState.followups.isNotEmpty(),
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 3 },
                exit = fadeOut(tween(140)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chatState.followups.forEachIndexed { index, followup ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(followupTileColor)
                                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = ConvoIcons.Pencil(),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(14.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Follow-up",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(
                                            alpha = 0.55f,
                                        ),
                                    ),
                                )
                                Text(
                                    text = followup.text.ifBlank { "Attached files" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ConvoIconButton(
                                painter = ConvoIcons.X(),
                                contentDescription = "Remove follow-up",
                                onClick = { chatState.removeFollowup(index) },
                                size = 28.dp,
                                iconSize = 13.dp,
                                showBorder = false,
                            )
                        }
                    }
                }
            }

            InputBar(
                value = chatState.input,
                onValueChange = chatState::onInputChange,
                placeholder = when {
                    chatState.isRunning -> "Add a follow-up..."
                    isTranscriptionOnly -> "Tap mic to record..."
                    model?.modelKind == ModelKind.VideoGen -> "Describe a video..."
                    model?.modelKind == ModelKind.ImageGen -> "Describe an image..."
                    else -> "Ask Anything..."
                },
                onSend = {
                    if (chatState.isRunning) {
                        dismissKeyboard()
                        chatState.stop()
                    } else if (chatState.selectedModel == null) {
                        requestModelSelector()
                    } else {
                        dismissKeyboard()
                        chatState.send()
                        activeScrollController?.scrollToEnd()
                    }
                },
                isEditingMessage = chatState.editingMessageId != null,
                onCancelEdit = {
                    dismissKeyboard()
                    chatState.cancelEditingMessage()
                },
                textFieldAnchor = sendFlightOrigin,
                onOpenAttachOptions = {
                    if (pendingAttachmentOptions || showAttachmentOptions) return@InputBar
                    if (model?.supportsComposerAttachments == false) return@InputBar
                    dictation.cancel()
                    showSystemMessage = false
                    pendingSystemMessage = false
                    showReasoningSettings = false
                    pendingReasoningSettings = false
                    showVoiceSelector = false
                    pendingVoiceSelector = false
                    pendingAttachmentOptions = true
                },
                isAttachOptionsOpen = showAttachmentOptions || pendingAttachmentOptions,
                showAttachButton = !isTranscriptionOnly && model?.supportsComposerAttachments != false,
                showVoiceSelector = model?.supportsVoiceSelection == true,
                voiceLabel = model?.voiceDisplayLabel(chatState.selectedTtsVoice) ?: "Default",
                isVoiceSelectorOpen = showVoiceSelector || pendingVoiceSelector,
                onOpenVoiceSelector = {
                    if (pendingVoiceSelector || showVoiceSelector) return@InputBar
                    dictation.cancel()
                    showAttachmentOptions = false
                    pendingAttachmentOptions = false
                    showSystemMessage = false
                    pendingSystemMessage = false
                    showReasoningSettings = false
                    pendingReasoningSettings = false
                    pendingVoiceSelector = true
                },
                showSearchToggle = !isTranscriptionOnly &&
                    (model?.supportsWebSearch == true || composerHintsPending ||
                        (voiceReplyModel?.supportsWebSearch == true &&
                            (voiceRecording.isOrbVisible ||
                                voicePreferences.mode == VoiceTtsMode.Conversation))),
                isSearchEnabled = chatState.isSearchEnabled,
                onToggleSearch = chatState::toggleSearch,
                showReasoningToggle = !isTranscriptionOnly &&
                    (model?.supportsReasoning == true || composerHintsPending),
                isReasoningEnabled = chatState.reasoningPreferences.enabled ||
                    model?.requiresMandatoryReasoning == true,
                canDisableReasoning = model?.canDisableReasoning != false,
                onToggleReasoning = chatState::toggleReasoning,
                onOpenReasoningSettings = {
                    if (pendingReasoningSettings || showReasoningSettings) return@InputBar
                    dictation.cancel()
                    showAttachmentOptions = false
                    pendingAttachmentOptions = false
                    showSystemMessage = false
                    pendingSystemMessage = false
                    showVoiceSelector = false
                    pendingVoiceSelector = false
                    pendingReasoningSettings = true
                },
                hasSystemMessage = chatState.systemMessage.isNotBlank(),
                onOpenSystemMessage = {
                    if (pendingSystemMessage || showSystemMessage) return@InputBar
                    dictation.cancel()
                    showAttachmentOptions = false
                    pendingAttachmentOptions = false
                    showReasoningSettings = false
                    pendingReasoningSettings = false
                    showVoiceSelector = false
                    pendingVoiceSelector = false
                    pendingSystemMessage = true
                },
                isSystemMessageOpen = showSystemMessage || pendingSystemMessage,
                isRunning = chatState.isRunning,
                isQueueingFollowup = isQueueingFollowup,
                onQueueFollowup = {
                    if (chatState.queueFollowup()) {
                        dismissKeyboard()
                        activeScrollController?.scrollToEnd()
                    }
                },
                applyImePadding = false,
                supportsVoiceInput = isTranscriptionOnly || model?.supportsConversationOrb == true,
                micOnlyMode = isTranscriptionOnly,
                isRecording = voiceRecording.isRecording,
                isVoiceTranscribing = voiceRecording.isTranscribing ||
                    (isTranscriptionOnly && chatState.isRunning),
                isVoiceSession = voiceRecording.isOrbVisible,
                isAwaitingVoicePlayback = voiceRecording.isAwaitingVoicePlayback,
                recordingAmplitudes = voiceRecording.recordingAmplitudes,
                recordingElapsedMs = voiceRecording.recordingElapsedMs,
                onMicClick = voiceRecording.onMicClick,
                onStopVoiceSession = voiceRecording.cancelRecording,
                onInterruptVoiceSession = voiceRecording.interruptResponse,
                isDictating = dictation.isActive,
                isTranscribing = dictation.isTranscribing,
                dictationAmplitudes = dictation.amplitudes,
                dictationScrollPhase = dictation.scrollPhase,
                onDictationMicClick = dictation.onMicClick,
                onCancelDictation = dictation.cancel,
                onConfirmDictation = dictation.confirm,
                showDictationButton = !isTranscriptionOnly && composerPreferences.showDictationButton,
                attachments = chatState.pendingAttachments,
                onRemoveAttachment = chatState::removeAttachment,
                showComposerHints = showComposerHints,
                onComposerHintsFinished = {
                    composerHintsStore.markSeen()
                    composerHintsPending = false
                },
            )
            }
        }

        activeScrollController?.let { controller ->
            if (composerPreferences.showScrollToTopButton ||
                composerPreferences.showScrollToBottomButton
            ) {
                ConversationScrollButtons(
                    controller = controller,
                    bottomInset = bottomChromeDp,
                    showTop = composerPreferences.showScrollToTopButton,
                    showBottom = composerPreferences.showScrollToBottomButton,
                    hasMessages = hasMessages,
                    applyImePadding = applyComposerImePadding,
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }

            // Pulling past the newest content shifts the chat up and offers a new chat.
            if (controller.pullShift > 0f) {
                val shiftDp = with(density) { controller.pullShift.toDp() }
                NewChatPullIndicator(
                    progress = controller.pullProgress,
                    // Anchor above the composer, never above the raw screen bottom.
                    bottomInset = bottomChromeDp + listBottomImeDp,
                    // Room in the gap that opens between the composer top and the newest
                    // message ink: the base spacing under the last bubble plus everything
                    // the pull itself opened up.
                    bandHeight = ConversationChromeMessageGap + ChatBubbleBottomGap + shiftDp,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        viewingAttachment?.takeIf { attachment ->
            File(attachment.path).exists() && (
                attachment.id.startsWith(REMOTE_VIEWER_ID_PREFIX) ||
                chatState.messages.any { message ->
                    message.attachments.any { it.id == attachment.id } ||
                        message.attachmentVariants.any { group ->
                            group.any { it.id == attachment.id }
                        }
                }
            )
        }?.let { attachment ->
            if (attachment.isVideo) {
                VideoViewerDialog(
                    attachment = attachment,
                    onDismiss = { viewingAttachment = null },
                )
            } else {
                ImageViewerDialog(
                    attachment = attachment,
                    onDismiss = { viewingAttachment = null },
                )
            }
        }
    }

    ConversationScreenOverlays(
        apiKey = apiKey,
        api = api,
        keyStorage = keyStorage,
        chatState = chatState,
        showAttachmentOptions = showAttachmentOptions,
        attachmentLaunchers = attachmentLaunchers,
        onDismissAttachmentOptions = { showAttachmentOptions = false },
        showSystemMessage = showSystemMessage,
        onDismissSystemMessage = { showSystemMessage = false },
        showReasoningSettings = showReasoningSettings,
        onDismissReasoningSettings = { showReasoningSettings = false },
        showVoiceSelector = showVoiceSelector,
        onDismissVoiceSelector = { showVoiceSelector = false },
        showModelSelector = showModelSelector,
        onDismissModelSelector = { showModelSelector = false },
    )
}
