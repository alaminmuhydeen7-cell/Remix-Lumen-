package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AdviceType
import com.example.data.AiSearchRepository
import com.example.data.ChatMessage
import com.example.data.Conversation
import com.example.data.ConversationRepository
import com.example.data.LoadedDocument
import com.example.data.MemoryCategory
import com.example.data.MemoryRepository
import com.example.data.MemorySource
import com.example.data.MessageRole
import com.example.data.PlannerDraft
import com.example.data.PlannerItem
import com.example.data.PlannerKind
import com.example.data.PlannerPriority
import com.example.data.PlannerRepository
import com.example.data.PresentationDeck
import com.example.data.SearchMode
import com.example.data.StudioTab
import com.example.data.UserMemory
import com.example.data.UserMemoryContext
import com.example.data.UserPreferences
import com.example.data.buildPresentationHtml
import com.google.firebase.firestore.FirebaseFirestoreException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "LumenVM"
private const val STOP_TIMEOUT_MS = 5000L
private const val STREAM_UI_THROTTLE_MS = 28L
private const val MAX_AUTO_MEMORIES = 40

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}

data class PendingImage(
    val uri: Uri,
    val bitmap: Bitmap,
    val label: String,
)

data class TranslateSheetState(
    val isOpen: Boolean = false,
    val sourceText: String = "",
    val sourceLabel: String? = null,
    val sourceLanguage: String = "Auto-detect",
    val targetLanguage: String = "Spanish",
    val translatedText: String = "",
    val isTranslating: Boolean = false,
    val errorMessage: String? = null,
)

data class CreativeStudioState(
    val isOpen: Boolean = false,
    val activeTab: StudioTab = StudioTab.IMAGE,
    val prompt: String = "",
    val selectedImageStyle: String = "Editorial photo",
    val selectedTone: String = "Engaging",
    val isGeneratingImage: Boolean = false,
    val generatedBitmap: Bitmap? = null,
    val imageError: String? = null,
    val isStreamingText: Boolean = false,
    val videoConceptText: String = "",
    val creativeContentText: String = "",
    val textError: String? = null,
    val isGeneratingDeck: Boolean = false,
    val generatedDeck: PresentationDeck? = null,
    val deckError: String? = null,
)

data class IdeasSheetState(
    val isOpen: Boolean = false,
    val adviceType: AdviceType = AdviceType.ADVICE,
    val topic: String = "",
    val selectedCategory: String = "General",
    val selectedStyle: String = "Practical",
    val isGenerating: Boolean = false,
    val resultText: String = "",
    val errorMessage: String? = null,
)

data class LumenUiState(
    val activeConversationId: String? = null,
    val selectedMode: SearchMode = SearchMode.SEARCH,
    val sidebarQuery: String = "",
    val isWaitingFirstToken: Boolean = false,
    val isStreaming: Boolean = false,
    val streamingText: String = "",
    val pendingUserPrompt: String? = null,
    val pendingUserAttachmentLabel: String? = null,
    val pendingImage: PendingImage? = null,
    val pendingDocument: LoadedDocument? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val lastFailedPrompt: String? = null,
    val previewHtml: String? = null,
    val isMemorySheetOpen: Boolean = false,
    val isPlannerSheetOpen: Boolean = false,
    val isGeneratingPlan: Boolean = false,
    val plannerError: String? = null,
    val translateSheet: TranslateSheetState = TranslateSheetState(),
    val studio: CreativeStudioState = CreativeStudioState(),
    val ideasSheet: IdeasSheetState = IdeasSheetState(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class LumenViewModel(
    private val conversationRepository: ConversationRepository,
    private val memoryRepository: MemoryRepository,
    private val plannerRepository: PlannerRepository,
    private val aiRepository: AiSearchRepository,
    private val currentUserId: String,
) : ViewModel() {

    private val _uiState = MutableStateFlow(LumenUiState())
    val uiState: StateFlow<LumenUiState> = _uiState.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    private var activeGenerationJob: Job? = null
    private var activeTranslationJob: Job? = null
    private var activeStudioJob: Job? = null
    private var activeIdeasJob: Job? = null

    val conversationsState: StateFlow<DataState<List<Conversation>>> =
        conversationRepository.observeConversations(currentUserId)
            .map<List<Conversation>, DataState<List<Conversation>>> { DataState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing conversations", root)
                emit(DataState.Error(root.message ?: "Unable to load conversation history."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = DataState.Loading,
            )

    val messagesState: StateFlow<DataState<List<ChatMessage>>> =
        _activeConversationId
            .flatMapLatest { convId ->
                if (convId.isNullOrBlank()) {
                    flowOf<DataState<List<ChatMessage>>>(DataState.Success(emptyList()))
                } else {
                    conversationRepository.observeMessages(currentUserId, convId)
                        .map<List<ChatMessage>, DataState<List<ChatMessage>>> { DataState.Success(it) }
                        .catch { error ->
                            val firestoreError = generateSequence(error) { it.cause }
                                .filterIsInstance<FirebaseFirestoreException>()
                                .firstOrNull()
                            if (firestoreError == null && error is CancellationException) throw error
                            val root = firestoreError ?: error
                            Log.w(TAG, "Error observing messages for $convId", root)
                            emit(DataState.Error(root.message ?: "Unable to load messages."))
                        }
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = DataState.Success(emptyList()),
            )

    val memoriesState: StateFlow<DataState<List<UserMemory>>> =
        memoryRepository.observeMemories(currentUserId)
            .map<List<UserMemory>, DataState<List<UserMemory>>> { DataState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing memories", root)
                emit(DataState.Error(root.message ?: "Unable to load memories."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = DataState.Loading,
            )

    val preferencesState: StateFlow<UserPreferences> =
        memoryRepository.observePreferences(currentUserId)
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                Log.w(TAG, "Error observing preferences", firestoreError ?: error)
                emit(UserPreferences(userId = currentUserId))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = UserPreferences(userId = currentUserId),
            )

    val plannerItemsState: StateFlow<DataState<List<PlannerItem>>> =
        plannerRepository.observePlannerItems(currentUserId)
            .map<List<PlannerItem>, DataState<List<PlannerItem>>> { DataState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing planner items", root)
                emit(DataState.Error(root.message ?: "Unable to load planner."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = DataState.Loading,
            )

    private fun buildMemoryContext(): UserMemoryContext {
        val prefs = preferencesState.value
        val memories = (memoriesState.value as? DataState.Success)?.data.orEmpty()
        val recentConvs = (conversationsState.value as? DataState.Success)?.data.orEmpty()
            .filter { it.id != _activeConversationId.value }
            .take(5)
            .map { conv ->
                val snippet = conv.lastMessagePreview.take(60)
                if (snippet.isNotBlank()) "${conv.title} ($snippet)" else conv.title
            }
        return UserMemoryContext(
            preferences = prefs,
            memories = memories,
            recentConversationSummaries = recentConvs,
        )
    }

    fun setSidebarQuery(query: String) {
        _uiState.update { it.copy(sidebarQuery = query) }
    }

    fun selectMode(mode: SearchMode) {
        _uiState.update { it.copy(selectedMode = mode) }
    }

    fun setPendingImage(image: PendingImage?) {
        _uiState.update { it.copy(pendingImage = image) }
    }

    fun setPendingDocument(document: LoadedDocument?) {
        _uiState.update { it.copy(pendingDocument = document) }
    }

    fun showInfo(message: String) {
        _uiState.update { it.copy(infoMessage = message) }
    }

    fun showError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null, lastFailedPrompt = null) }
    }

    fun dismissInfo() {
        _uiState.update { it.copy(infoMessage = null) }
    }

    fun openPreview(html: String) {
        _uiState.update { it.copy(previewHtml = html) }
    }

    fun closePreview() {
        _uiState.update { it.copy(previewHtml = null) }
    }

    fun openMemorySheet() {
        _uiState.update { it.copy(isMemorySheetOpen = true) }
    }

    fun closeMemorySheet() {
        _uiState.update { it.copy(isMemorySheetOpen = false) }
    }

    fun openTranslateSheet(initialText: String = "", sourceLabel: String? = null) {
        val defaultTarget = preferencesState.value.preferredLanguage.takeIf {
            it.isNotBlank() && it != "Auto-detect" && !(initialText.isNotBlank() && it == "English")
        } ?: "Spanish"
        _uiState.update {
            it.copy(
                translateSheet = TranslateSheetState(
                    isOpen = true,
                    sourceText = initialText,
                    sourceLabel = sourceLabel,
                    sourceLanguage = "Auto-detect",
                    targetLanguage = defaultTarget,
                ),
            )
        }
    }

    fun openTranslateActiveConversation() {
        val messages = (messagesState.value as? DataState.Success)?.data.orEmpty()
        if (messages.isEmpty()) {
            openTranslateSheet()
            return
        }
        val transcript = messages.joinToString("\n\n") { msg ->
            val speaker = if (msg.roleEnum == MessageRole.USER) "User" else "Lumen"
            "**$speaker:**\n${msg.content}"
        }
        openTranslateSheet(initialText = transcript.take(24_000), sourceLabel = "Active conversation (${messages.size} messages)")
    }

    fun closeTranslateSheet() {
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        _uiState.update { it.copy(translateSheet = it.translateSheet.copy(isOpen = false, isTranslating = false)) }
    }

    fun updateTranslateSourceText(text: String) {
        _uiState.update {
            it.copy(translateSheet = it.translateSheet.copy(sourceText = text, sourceLabel = null, errorMessage = null))
        }
    }

    fun applyDocumentToTranslate(doc: LoadedDocument) {
        _uiState.update {
            val label = if (doc.wasTruncated) "${doc.name} (first 24k chars)" else doc.name
            it.copy(
                translateSheet = it.translateSheet.copy(
                    sourceText = doc.text,
                    sourceLabel = label,
                    errorMessage = null,
                ),
            )
        }
    }

    fun updateTranslateLanguages(source: String? = null, target: String? = null) {
        _uiState.update {
            val current = it.translateSheet
            it.copy(
                translateSheet = current.copy(
                    sourceLanguage = source ?: current.sourceLanguage,
                    targetLanguage = target ?: current.targetLanguage,
                ),
            )
        }
    }

    fun swapTranslateLanguages() {
        _uiState.update {
            val current = it.translateSheet
            val newSource = if (current.targetLanguage == "Auto-detect") "English" else current.targetLanguage
            val newTarget = if (current.sourceLanguage == "Auto-detect") "English" else current.sourceLanguage
            current.copy(
                sourceLanguage = newSource,
                targetLanguage = newTarget,
                sourceText = if (current.translatedText.isNotBlank()) current.translatedText else current.sourceText,
                translatedText = "",
                sourceLabel = null,
            ).let { updated -> it.copy(translateSheet = updated) }
        }
    }

    fun runSheetTranslation() {
        val state = _uiState.value.translateSheet
        val input = state.sourceText.trim()
        if (input.isEmpty() || state.isTranslating) return

        activeTranslationJob?.cancel()
        _uiState.update {
            it.copy(
                translateSheet = it.translateSheet.copy(
                    isTranslating = true,
                    translatedText = "",
                    errorMessage = null,
                ),
            )
        }

        activeTranslationJob = viewModelScope.launch {
            try {
                var lastEmitMs = 0L
                var emittedFirst = false
                val result = aiRepository.streamTranslation(
                    text = input,
                    sourceLanguage = state.sourceLanguage,
                    targetLanguage = state.targetLanguage,
                    onChunk = { accumulated ->
                        val now = SystemClock.elapsedRealtime()
                        if (!emittedFirst || now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                            emittedFirst = true
                            lastEmitMs = now
                            _uiState.update {
                                it.copy(translateSheet = it.translateSheet.copy(translatedText = accumulated))
                            }
                        }
                    },
                )
                _uiState.update {
                    it.copy(
                        translateSheet = it.translateSheet.copy(
                            translatedText = result,
                            isTranslating = false,
                        ),
                    )
                }
            } catch (e: TimeoutCancellationException) {
                _uiState.update {
                    it.copy(
                        translateSheet = it.translateSheet.copy(
                            isTranslating = false,
                            errorMessage = "Translation timed out. Please retry.",
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Translation failed", e)
                _uiState.update {
                    it.copy(
                        translateSheet = it.translateSheet.copy(
                            isTranslating = false,
                            errorMessage = e.localizedMessage ?: "Could not translate content.",
                        ),
                    )
                }
            } finally {
                activeTranslationJob = null
            }
        }
    }

    fun saveTranslationToChat() {
        val tState = _uiState.value.translateSheet
        if (tState.translatedText.isBlank()) return
        val label = tState.sourceLabel ?: "Text snippet"
        val userText = "Translate **$label** (${tState.sourceLanguage} → ${tState.targetLanguage}):\n\n${tState.sourceText.take(6000)}"
        val assistantText = tState.translatedText
        closeTranslateSheet()
        viewModelScope.launch {
            val convId = _activeConversationId.value ?: conversationRepository.allocateConversationId(currentUserId)
            val isNew = _activeConversationId.value == null
            val saveUser = if (isNew) {
                conversationRepository.createConversationWithFirstMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    title = "Translate to ${tState.targetLanguage}",
                    content = userText,
                    mode = SearchMode.TRANSLATE,
                    attachmentLabel = tState.sourceLabel,
                )
            } else {
                conversationRepository.appendMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    role = MessageRole.USER,
                    content = userText,
                    mode = SearchMode.TRANSLATE,
                    attachmentLabel = tState.sourceLabel,
                    updateMode = true,
                )
            }
            if (saveUser.isSuccess) {
                _activeConversationId.value = convId
                _uiState.update { it.copy(activeConversationId = convId, selectedMode = SearchMode.TRANSLATE) }
                conversationRepository.appendMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    role = MessageRole.ASSISTANT,
                    content = assistantText,
                    mode = SearchMode.TRANSLATE,
                )
                showInfo("Translation saved to chat")
            } else {
                showError("Could not save translation to chat.")
            }
        }
    }

    fun newChat() {
        stopStreaming()
        _activeConversationId.value = null
        _uiState.update {
            it.copy(
                activeConversationId = null,
                isWaitingFirstToken = false,
                isStreaming = false,
                streamingText = "",
                pendingUserPrompt = null,
                pendingUserAttachmentLabel = null,
                pendingImage = null,
                pendingDocument = null,
                errorMessage = null,
                lastFailedPrompt = null,
            )
        }
    }

    fun selectConversation(conversation: Conversation) {
        if (conversation.id == _activeConversationId.value) return
        stopStreaming()
        _activeConversationId.value = conversation.id
        _uiState.update {
            it.copy(
                activeConversationId = conversation.id,
                selectedMode = conversation.modeEnum,
                isWaitingFirstToken = false,
                isStreaming = false,
                streamingText = "",
                pendingUserPrompt = null,
                pendingUserAttachmentLabel = null,
                pendingImage = null,
                pendingDocument = null,
                errorMessage = null,
                lastFailedPrompt = null,
            )
        }
    }

    fun stopStreaming() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _uiState.update {
            it.copy(
                isWaitingFirstToken = false,
                isStreaming = false,
                streamingText = "",
                pendingUserPrompt = null,
                pendingUserAttachmentLabel = null,
            )
        }
    }

    fun submitQuery(rawQuery: String, overrideMode: SearchMode? = null) {
        val trimmed = rawQuery.trim()
        val currentState = _uiState.value
        val attachedImage = currentState.pendingImage
        val attachedDoc = currentState.pendingDocument
        if (trimmed.isEmpty() && attachedImage == null && attachedDoc == null) return
        if (currentState.isStreaming || currentState.isWaitingFirstToken) return

        val mode = overrideMode ?: currentState.selectedMode
        val displayPrompt = when {
            trimmed.isNotEmpty() -> trimmed
            attachedDoc != null && mode == SearchMode.TRANSLATE ->
                "Translate the attached document **${attachedDoc.name}** into ${preferencesState.value.preferredLanguage}."
            attachedDoc != null -> "Summarize and analyze the attached document **${attachedDoc.name}**."
            else -> "Describe and analyze this image."
        }
        val modelPrompt = if (attachedDoc != null) {
            "$displayPrompt\n\n---\nAttached document (${attachedDoc.name}):\n```\n${attachedDoc.text}\n```"
        } else {
            displayPrompt
        }
        val attachmentLabel = when {
            attachedDoc != null -> attachedDoc.name
            attachedImage != null -> attachedImage.label
            else -> null
        }

        val existingConvId = _activeConversationId.value
        val isNewConversation = existingConvId == null
        val convId = existingConvId ?: conversationRepository.allocateConversationId(currentUserId)
        val historySnapshot = (messagesState.value as? DataState.Success)?.data.orEmpty()
        val isFirstTurn = isNewConversation || historySnapshot.isEmpty()
        val memoryContext = buildMemoryContext()
        val prefsSnapshot = preferencesState.value
        val existingMemories = (memoriesState.value as? DataState.Success)?.data.orEmpty()

        _uiState.update {
            it.copy(
                activeConversationId = convId,
                selectedMode = mode,
                pendingImage = null,
                pendingDocument = null,
                pendingUserPrompt = displayPrompt,
                pendingUserAttachmentLabel = attachmentLabel,
                isWaitingFirstToken = true,
                isStreaming = false,
                streamingText = "",
                errorMessage = null,
                lastFailedPrompt = null,
            )
        }

        activeGenerationJob = viewModelScope.launch {
            try {
                // 1. Persist conversation + user message IN PARALLEL
                val persistUserJob = async {
                    val result = if (isNewConversation) {
                        val quickTitle = displayPrompt.replace(Regex("\\s+"), " ").take(56)
                        conversationRepository.createConversationWithFirstMessage(
                            userId = currentUserId,
                            conversationId = convId,
                            title = quickTitle,
                            content = displayPrompt,
                            mode = mode,
                            attachmentLabel = attachmentLabel,
                        )
                    } else {
                        conversationRepository.appendMessage(
                            userId = currentUserId,
                            conversationId = convId,
                            role = MessageRole.USER,
                            content = displayPrompt,
                            mode = mode,
                            attachmentLabel = attachmentLabel,
                            updateMode = true,
                        )
                    }
                    result.onFailure { err ->
                        Log.w(TAG, "Failed to persist user prompt", err)
                    }
                    if (result.isSuccess) {
                        _activeConversationId.value = convId
                        _uiState.update {
                            it.copy(
                                pendingUserPrompt = null,
                                pendingUserAttachmentLabel = null,
                            )
                        }
                    }
                    result.isSuccess
                }

                // 2. Dispatch Gemini streaming immediately at t = 0 ms
                var lastEmitMs = 0L
                var emittedFirst = false
                val fullAnswer = aiRepository.streamAnswer(
                    history = historySnapshot,
                    userPrompt = modelPrompt,
                    attachedImage = attachedImage?.bitmap,
                    mode = mode,
                    memoryContext = memoryContext,
                    onChunk = { accumulated ->
                        val now = SystemClock.elapsedRealtime()
                        if (!emittedFirst || now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                            emittedFirst = true
                            lastEmitMs = now
                            _uiState.update {
                                it.copy(
                                    isWaitingFirstToken = false,
                                    isStreaming = true,
                                    streamingText = accumulated,
                                )
                            }
                        }
                    },
                )

                if (fullAnswer.isBlank()) {
                    persistUserJob.await()
                    _uiState.update {
                        it.copy(
                            isWaitingFirstToken = false,
                            isStreaming = false,
                            streamingText = "",
                            errorMessage = "The model returned an empty response. Please try again.",
                            lastFailedPrompt = displayPrompt,
                        )
                    }
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        isWaitingFirstToken = false,
                        isStreaming = true,
                        streamingText = fullAnswer,
                    )
                }

                val userSaved = persistUserJob.await()
                val savedMsgId = if (userSaved) {
                    conversationRepository.appendMessage(
                        userId = currentUserId,
                        conversationId = convId,
                        role = MessageRole.ASSISTANT,
                        content = fullAnswer,
                        mode = mode,
                    ).getOrNull()
                } else {
                    null
                }

                _uiState.update {
                    it.copy(
                        isWaitingFirstToken = false,
                        isStreaming = false,
                        streamingText = "",
                    )
                }

                // 3. Generate title, follow-ups, and optional durable memory extraction in background
                if (userSaved) {
                    viewModelScope.launch {
                        val metadata = aiRepository.generateMetadata(
                            userPrompt = displayPrompt,
                            assistantAnswer = fullAnswer,
                            needTitle = isFirstTurn,
                        )
                        if (metadata.title != null && isFirstTurn) {
                            conversationRepository.renameConversation(currentUserId, convId, metadata.title)
                        }
                        if (savedMsgId != null && metadata.followUps.isNotEmpty()) {
                            conversationRepository.updateMessageFollowUps(
                                userId = currentUserId,
                                conversationId = convId,
                                messageId = savedMsgId,
                                followUps = metadata.followUps,
                            )
                        }
                    }

                    if (prefsSnapshot.memoryEnabled && prefsSnapshot.autoSaveMemories && existingMemories.size < MAX_AUTO_MEMORIES) {
                        viewModelScope.launch {
                            val extracted = aiRepository.extractMemories(
                                userPrompt = displayPrompt,
                                existingMemories = existingMemories,
                            )
                            extracted.forEach { item ->
                                memoryRepository.addMemory(
                                    userId = currentUserId,
                                    content = item.content,
                                    category = item.category,
                                    source = MemorySource.AUTO,
                                )
                            }
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI search timed out", e)
                _uiState.update {
                    it.copy(
                        isWaitingFirstToken = false,
                        isStreaming = false,
                        streamingText = "",
                        pendingUserPrompt = null,
                        pendingUserAttachmentLabel = null,
                        errorMessage = "Request timed out. Please check your connection and retry.",
                        lastFailedPrompt = displayPrompt,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI search failed", e)
                _uiState.update {
                    it.copy(
                        isWaitingFirstToken = false,
                        isStreaming = false,
                        streamingText = "",
                        pendingUserPrompt = null,
                        pendingUserAttachmentLabel = null,
                        errorMessage = e.localizedMessage ?: "Something went wrong while generating.",
                        lastFailedPrompt = displayPrompt,
                    )
                }
            } finally {
                activeGenerationJob = null
            }
        }
    }

    fun regenerateLastAnswer() {
        val convId = _activeConversationId.value ?: return
        val messages = (messagesState.value as? DataState.Success)?.data.orEmpty()
        val lastAssistant = messages.lastOrNull { it.roleEnum == MessageRole.ASSISTANT } ?: return
        val lastAssistantIdx = messages.indexOfLast { it.id == lastAssistant.id }
        val precedingUser = messages.take(lastAssistantIdx).lastOrNull { it.roleEnum == MessageRole.USER } ?: return
        val priorHistory = messages.take(lastAssistantIdx - 1)
        val mode = _uiState.value.selectedMode
        val memoryContext = buildMemoryContext()

        _uiState.update {
            it.copy(
                isWaitingFirstToken = true,
                isStreaming = false,
                streamingText = "",
                errorMessage = null,
            )
        }

        activeGenerationJob = viewModelScope.launch {
            try {
                var lastEmitMs = 0L
                var emittedFirst = false
                val updatedAnswer = aiRepository.streamAnswer(
                    history = priorHistory,
                    userPrompt = precedingUser.content,
                    attachedImage = null,
                    mode = mode,
                    memoryContext = memoryContext,
                    onChunk = { accumulated ->
                        val now = SystemClock.elapsedRealtime()
                        if (!emittedFirst || now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                            emittedFirst = true
                            lastEmitMs = now
                            _uiState.update {
                                it.copy(
                                    isWaitingFirstToken = false,
                                    isStreaming = true,
                                    streamingText = accumulated,
                                )
                            }
                        }
                    },
                )
                if (updatedAnswer.isNotBlank()) {
                    conversationRepository.updateMessageContent(
                        userId = currentUserId,
                        conversationId = convId,
                        messageId = lastAssistant.id,
                        content = updatedAnswer,
                        followUps = emptyList(),
                    )
                    _uiState.update {
                        it.copy(
                            isWaitingFirstToken = false,
                            isStreaming = false,
                            streamingText = "",
                        )
                    }
                    viewModelScope.launch {
                        val metadata = aiRepository.generateMetadata(
                            userPrompt = precedingUser.content,
                            assistantAnswer = updatedAnswer,
                            needTitle = false,
                        )
                        if (metadata.followUps.isNotEmpty()) {
                            conversationRepository.updateMessageFollowUps(
                                userId = currentUserId,
                                conversationId = convId,
                                messageId = lastAssistant.id,
                                followUps = metadata.followUps,
                            )
                        }
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isWaitingFirstToken = false,
                            isStreaming = false,
                            streamingText = "",
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Regenerate timed out", e)
                _uiState.update {
                    it.copy(
                        isWaitingFirstToken = false,
                        isStreaming = false,
                        streamingText = "",
                        errorMessage = "Regeneration timed out. Please try again.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Regenerate failed", e)
                _uiState.update {
                    it.copy(
                        isWaitingFirstToken = false,
                        isStreaming = false,
                        streamingText = "",
                        errorMessage = e.localizedMessage ?: "Could not regenerate response.",
                    )
                }
            } finally {
                activeGenerationJob = null
            }
        }
    }

    fun addManualMemory(content: String, category: MemoryCategory) {
        if (content.trim().isEmpty()) return
        viewModelScope.launch {
            memoryRepository.addMemory(
                userId = currentUserId,
                content = content,
                category = category,
                source = MemorySource.MANUAL,
            ).onSuccess {
                showInfo("Memory saved")
            }.onFailure { err ->
                showError(err.localizedMessage ?: "Could not save memory.")
            }
        }
    }

    fun deleteMemory(memoryId: String) {
        viewModelScope.launch {
            memoryRepository.deleteMemory(currentUserId, memoryId)
                .onFailure { err ->
                    showError(err.localizedMessage ?: "Could not delete memory.")
                }
        }
    }

    fun savePreferences(preferences: UserPreferences) {
        viewModelScope.launch {
            memoryRepository.savePreferences(currentUserId, preferences)
                .onSuccess {
                    showInfo("Preferences saved")
                }
                .onFailure { err ->
                    showError(err.localizedMessage ?: "Could not save preferences.")
                }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (newTitle.trim().isEmpty()) return
        viewModelScope.launch {
            conversationRepository.renameConversation(currentUserId, conversationId, newTitle)
                .onFailure { err ->
                    showError(err.localizedMessage ?: "Could not rename conversation.")
                }
        }
    }

    fun togglePin(conversation: Conversation) {
        viewModelScope.launch {
            conversationRepository.setPinned(currentUserId, conversation.id, !conversation.pinned)
                .onFailure { err ->
                    showError(err.localizedMessage ?: "Could not update pin state.")
                }
        }
    }

    fun deleteConversation(conversationId: String) {
        val wasActive = conversationId == _activeConversationId.value || conversationId == _uiState.value.activeConversationId
        if (wasActive) {
            stopStreaming()
            _activeConversationId.value = null
            _uiState.update { it.copy(activeConversationId = null) }
        }
        viewModelScope.launch {
            conversationRepository.deleteConversation(currentUserId, conversationId)
                .onSuccess {
                    showInfo("Conversation deleted")
                }
                .onFailure { err ->
                    showError(err.localizedMessage ?: "Could not delete conversation.")
                }
        }
    }

    // ─── Planner ─────────────────────────────────────────────────────────────

    fun openPlannerSheet() {
        _uiState.update { it.copy(isPlannerSheetOpen = true, plannerError = null) }
    }

    fun closePlannerSheet() {
        _uiState.update { it.copy(isPlannerSheetOpen = false, plannerError = null) }
    }

    private fun todayDateLabel(): String {
        val formatter = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        return formatter.format(Date())
    }

    fun addPlannerItem(
        kind: PlannerKind,
        title: String,
        notes: String,
        timeLabel: String,
        priority: PlannerPriority,
    ) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(plannerError = null) }
            plannerRepository.addItem(
                userId = currentUserId,
                draft = PlannerDraft(
                    kind = kind,
                    title = trimmed,
                    notes = notes.trim(),
                    dateLabel = todayDateLabel(),
                    timeLabel = timeLabel.trim(),
                    priority = priority,
                ),
            ).onSuccess {
                showInfo("Added to planner")
            }.onFailure { err ->
                _uiState.update {
                    it.copy(plannerError = err.localizedMessage ?: "Could not add planner item.")
                }
            }
        }
    }

    fun generateAiPlan(request: String) {
        val trimmed = request.trim()
        if (trimmed.isEmpty() || _uiState.value.isGeneratingPlan) return
        viewModelScope.launch {
            _uiState.update { it.copy(isGeneratingPlan = true, plannerError = null) }
            try {
                val drafts = aiRepository.generatePlanItems(
                    request = trimmed,
                    defaultDateLabel = todayDateLabel(),
                )
                if (drafts.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isGeneratingPlan = false,
                            plannerError = "No planner items were generated. Try adding more detail.",
                        )
                    }
                    return@launch
                }
                plannerRepository.addItemsBatch(currentUserId, drafts)
                    .onSuccess { count ->
                        _uiState.update { it.copy(isGeneratingPlan = false) }
                        showInfo("Added $count planned items")
                    }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(
                                isGeneratingPlan = false,
                                plannerError = err.localizedMessage ?: "Could not save planned items.",
                            )
                        }
                    }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI planning timed out", e)
                _uiState.update {
                    it.copy(
                        isGeneratingPlan = false,
                        plannerError = "Planning timed out. Please try a shorter prompt.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI planning failed", e)
                _uiState.update {
                    it.copy(
                        isGeneratingPlan = false,
                        plannerError = e.localizedMessage ?: "Could not generate your plan.",
                    )
                }
            }
        }
    }

    fun togglePlannerCompleted(item: PlannerItem) {
        viewModelScope.launch {
            plannerRepository.toggleCompleted(currentUserId, item)
                .onFailure { err ->
                    _uiState.update {
                        it.copy(plannerError = err.localizedMessage ?: "Could not update item.")
                    }
                }
        }
    }

    fun bumpGoalProgress(item: PlannerItem) {
        val next = if (item.progress >= 100L) 0L else (item.progress + 25L).coerceAtMost(100L)
        viewModelScope.launch {
            plannerRepository.updateProgress(currentUserId, item.id, next)
                .onFailure { err ->
                    _uiState.update {
                        it.copy(plannerError = err.localizedMessage ?: "Could not update goal progress.")
                    }
                }
        }
    }

    fun deletePlannerItem(itemId: String) {
        viewModelScope.launch {
            plannerRepository.deleteItem(currentUserId, itemId)
                .onFailure { err ->
                    _uiState.update {
                        it.copy(plannerError = err.localizedMessage ?: "Could not delete item.")
                    }
                }
        }
    }

    // ─── Creative Studio ─────────────────────────────────────────────────────

    fun openStudio(tab: StudioTab = _uiState.value.studio.activeTab, initialPrompt: String = "") {
        _uiState.update { state ->
            state.copy(
                studio = state.studio.copy(
                    isOpen = true,
                    activeTab = tab,
                    prompt = if (initialPrompt.isNotBlank()) initialPrompt else state.studio.prompt,
                    imageError = null,
                    textError = null,
                    deckError = null,
                ),
            )
        }
    }

    fun closeStudio() {
        activeStudioJob?.cancel()
        activeStudioJob = null
        _uiState.update { state ->
            state.copy(
                studio = state.studio.copy(
                    isOpen = false,
                    isGeneratingImage = false,
                    isStreamingText = false,
                    isGeneratingDeck = false,
                ),
            )
        }
    }

    fun selectStudioTab(tab: StudioTab) {
        _uiState.update { state ->
            state.copy(
                studio = state.studio.copy(
                    activeTab = tab,
                    imageError = null,
                    textError = null,
                    deckError = null,
                ),
            )
        }
    }

    fun updateStudioPrompt(prompt: String) {
        _uiState.update { state ->
            state.copy(studio = state.studio.copy(prompt = prompt.take(2000)))
        }
    }

    fun selectStudioImageStyle(style: String) {
        _uiState.update { state ->
            state.copy(studio = state.studio.copy(selectedImageStyle = style))
        }
    }

    fun selectStudioTone(tone: String) {
        _uiState.update { state ->
            state.copy(studio = state.studio.copy(selectedTone = tone))
        }
    }

    fun runStudioGeneration() {
        val studio = _uiState.value.studio
        val prompt = studio.prompt.trim()
        if (prompt.isEmpty()) return

        activeStudioJob?.cancel()
        val memoryContext = buildMemoryContext()

        when (studio.activeTab) {
            StudioTab.IMAGE -> {
                activeStudioJob = viewModelScope.launch {
                    _uiState.update { s ->
                        s.copy(
                            studio = s.studio.copy(
                                isGeneratingImage = true,
                                imageError = null,
                            ),
                        )
                    }
                    try {
                        val styledPrompt = "$prompt. Style: ${studio.selectedImageStyle}."
                        val bitmap = aiRepository.generateImage(styledPrompt)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isGeneratingImage = false,
                                    generatedBitmap = bitmap,
                                    imageError = null,
                                ),
                            )
                        }
                    } catch (e: TimeoutCancellationException) {
                        Log.e(TAG, "Image generation timed out", e)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isGeneratingImage = false,
                                    imageError = "Image generation timed out after 60 seconds. Please try a simpler prompt.",
                                ),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Image generation failed", e)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isGeneratingImage = false,
                                    imageError = e.localizedMessage ?: "Could not generate image. Please try again.",
                                ),
                            )
                        }
                    } finally {
                        activeStudioJob = null
                    }
                }
            }

            StudioTab.VIDEO -> {
                activeStudioJob = viewModelScope.launch {
                    _uiState.update { s ->
                        s.copy(
                            studio = s.studio.copy(
                                isStreamingText = true,
                                videoConceptText = "",
                                textError = null,
                            ),
                        )
                    }
                    try {
                        var lastEmitMs = 0L
                        val result = aiRepository.streamVideoConcept(
                            idea = prompt,
                            tone = studio.selectedTone,
                            memoryContext = memoryContext,
                            onChunk = { accumulated ->
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                                    lastEmitMs = now
                                    _uiState.update { s ->
                                        s.copy(studio = s.studio.copy(videoConceptText = accumulated))
                                    }
                                }
                            },
                        )
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isStreamingText = false,
                                    videoConceptText = result,
                                ),
                            )
                        }
                    } catch (e: TimeoutCancellationException) {
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isStreamingText = false,
                                    textError = "Video concept generation timed out. Please try again.",
                                ),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Video concept generation failed", e)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isStreamingText = false,
                                    textError = e.localizedMessage ?: "Could not create video concept.",
                                ),
                            )
                        }
                    } finally {
                        activeStudioJob = null
                    }
                }
            }

            StudioTab.SLIDES -> {
                activeStudioJob = viewModelScope.launch {
                    _uiState.update { s ->
                        s.copy(
                            studio = s.studio.copy(
                                isGeneratingDeck = true,
                                deckError = null,
                            ),
                        )
                    }
                    try {
                        val deck = aiRepository.generatePresentation(prompt)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isGeneratingDeck = false,
                                    generatedDeck = deck,
                                    deckError = null,
                                ),
                            )
                        }
                    } catch (e: TimeoutCancellationException) {
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isGeneratingDeck = false,
                                    deckError = "Presentation generation timed out. Please try again.",
                                ),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Presentation generation failed", e)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isGeneratingDeck = false,
                                    deckError = e.localizedMessage ?: "Could not build presentation.",
                                ),
                            )
                        }
                    } finally {
                        activeStudioJob = null
                    }
                }
            }

            StudioTab.WRITE -> {
                activeStudioJob = viewModelScope.launch {
                    _uiState.update { s ->
                        s.copy(
                            studio = s.studio.copy(
                                isStreamingText = true,
                                creativeContentText = "",
                                textError = null,
                            ),
                        )
                    }
                    try {
                        var lastEmitMs = 0L
                        val result = aiRepository.streamCreativeContent(
                            brief = prompt,
                            tone = studio.selectedTone,
                            memoryContext = memoryContext,
                            onChunk = { accumulated ->
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                                    lastEmitMs = now
                                    _uiState.update { s ->
                                        s.copy(studio = s.studio.copy(creativeContentText = accumulated))
                                    }
                                }
                            },
                        )
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isStreamingText = false,
                                    creativeContentText = result,
                                ),
                            )
                        }
                    } catch (e: TimeoutCancellationException) {
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isStreamingText = false,
                                    textError = "Content generation timed out. Please try again.",
                                ),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Creative content generation failed", e)
                        _uiState.update { s ->
                            s.copy(
                                studio = s.studio.copy(
                                    isStreamingText = false,
                                    textError = e.localizedMessage ?: "Could not write creative content.",
                                ),
                            )
                        }
                    } finally {
                        activeStudioJob = null
                    }
                }
            }
        }
    }

    fun openPresentationPreview() {
        val deck = _uiState.value.studio.generatedDeck ?: return
        val html = buildPresentationHtml(deck)
        openPreview(html)
    }

    fun saveStudioTextToChat(title: String, body: String) {
        if (body.isBlank()) return
        val userPrompt = title.trim().ifEmpty { "Creative Studio output" }
        closeStudio()
        viewModelScope.launch {
            val convId = _activeConversationId.value ?: conversationRepository.allocateConversationId(currentUserId)
            val isNew = _activeConversationId.value == null
            val saveUser = if (isNew) {
                conversationRepository.createConversationWithFirstMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    title = userPrompt.take(60),
                    content = userPrompt,
                    mode = SearchMode.CREATE,
                )
            } else {
                conversationRepository.appendMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    role = MessageRole.USER,
                    content = userPrompt,
                    mode = SearchMode.CREATE,
                    updateMode = true,
                )
            }
            if (saveUser.isSuccess) {
                _activeConversationId.value = convId
                _uiState.update { it.copy(activeConversationId = convId, selectedMode = SearchMode.CREATE) }
                conversationRepository.appendMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    role = MessageRole.ASSISTANT,
                    content = body,
                    mode = SearchMode.CREATE,
                ).onSuccess {
                    showInfo("Saved to chat")
                }.onFailure { err ->
                    showError(err.localizedMessage ?: "Could not save studio result.")
                }
            } else {
                showError(saveUser.exceptionOrNull()?.localizedMessage ?: "Could not save to chat.")
            }
        }
    }

    // ─── Advice & Ideas ──────────────────────────────────────────────────────

    fun openIdeasSheet(
        type: AdviceType = _uiState.value.ideasSheet.adviceType,
        category: String = _uiState.value.ideasSheet.selectedCategory,
        initialTopic: String = "",
    ) {
        _uiState.update { state ->
            state.copy(
                ideasSheet = state.ideasSheet.copy(
                    isOpen = true,
                    adviceType = type,
                    selectedCategory = category,
                    topic = if (initialTopic.isNotBlank()) initialTopic else state.ideasSheet.topic,
                    errorMessage = null,
                ),
            )
        }
    }

    fun closeIdeasSheet() {
        activeIdeasJob?.cancel()
        activeIdeasJob = null
        _uiState.update { state ->
            state.copy(ideasSheet = state.ideasSheet.copy(isOpen = false, isGenerating = false))
        }
    }

    fun selectAdviceType(type: AdviceType) {
        _uiState.update { state ->
            state.copy(ideasSheet = state.ideasSheet.copy(adviceType = type, errorMessage = null))
        }
    }

    fun updateIdeasTopic(topic: String) {
        _uiState.update { state ->
            state.copy(ideasSheet = state.ideasSheet.copy(topic = topic.take(2000)))
        }
    }

    fun selectIdeaCategory(category: String) {
        _uiState.update { state ->
            state.copy(ideasSheet = state.ideasSheet.copy(selectedCategory = category))
        }
    }

    fun selectIdeaStyle(style: String) {
        _uiState.update { state ->
            state.copy(ideasSheet = state.ideasSheet.copy(selectedStyle = style))
        }
    }

    fun runIdeasGeneration() {
        val sheet = _uiState.value.ideasSheet
        val topic = sheet.topic.trim()
        if (topic.isEmpty()) return

        activeIdeasJob?.cancel()
        val memoryContext = buildMemoryContext()
        activeIdeasJob = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    ideasSheet = state.ideasSheet.copy(
                        isGenerating = true,
                        resultText = "",
                        errorMessage = null,
                    ),
                )
            }
            try {
                var lastEmitMs = 0L
                val result = aiRepository.streamAdviceOrIdeas(
                    type = sheet.adviceType,
                    topic = topic,
                    category = sheet.selectedCategory,
                    style = sheet.selectedStyle,
                    memoryContext = memoryContext,
                    onChunk = { accumulated ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                            lastEmitMs = now
                            _uiState.update { state ->
                                state.copy(ideasSheet = state.ideasSheet.copy(resultText = accumulated))
                            }
                        }
                    },
                )
                _uiState.update { state ->
                    state.copy(
                        ideasSheet = state.ideasSheet.copy(
                            isGenerating = false,
                            resultText = result,
                        ),
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Advice & Ideas timed out", e)
                _uiState.update { state ->
                    state.copy(
                        ideasSheet = state.ideasSheet.copy(
                            isGenerating = false,
                            errorMessage = "Request timed out. Please try again.",
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Advice & Ideas failed", e)
                _uiState.update { state ->
                    state.copy(
                        ideasSheet = state.ideasSheet.copy(
                            isGenerating = false,
                            errorMessage = e.localizedMessage ?: "Could not generate advice or ideas.",
                        ),
                    )
                }
            } finally {
                activeIdeasJob = null
            }
        }
    }

    fun saveIdeasToChat() {
        val sheet = _uiState.value.ideasSheet
        if (sheet.resultText.isBlank()) return
        val label = if (sheet.adviceType == AdviceType.ADVICE) "Advice" else "Ideas"
        val userPrompt = "$label (${sheet.selectedCategory} · ${sheet.selectedStyle}):\n\n${sheet.topic.trim()}"
        val assistantText = sheet.resultText
        closeIdeasSheet()
        viewModelScope.launch {
            val convId = _activeConversationId.value ?: conversationRepository.allocateConversationId(currentUserId)
            val isNew = _activeConversationId.value == null
            val saveUser = if (isNew) {
                conversationRepository.createConversationWithFirstMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    title = sheet.topic.trim().take(60).ifEmpty { "$label: ${sheet.selectedCategory}" },
                    content = userPrompt,
                    mode = SearchMode.IDEAS,
                )
            } else {
                conversationRepository.appendMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    role = MessageRole.USER,
                    content = userPrompt,
                    mode = SearchMode.IDEAS,
                    updateMode = true,
                )
            }
            if (saveUser.isSuccess) {
                _activeConversationId.value = convId
                _uiState.update { it.copy(activeConversationId = convId, selectedMode = SearchMode.IDEAS) }
                conversationRepository.appendMessage(
                    userId = currentUserId,
                    conversationId = convId,
                    role = MessageRole.ASSISTANT,
                    content = assistantText,
                    mode = SearchMode.IDEAS,
                ).onSuccess {
                    showInfo("Saved to chat")
                }.onFailure { err ->
                    showError(err.localizedMessage ?: "Could not save ideas.")
                }
            } else {
                showError(saveUser.exceptionOrNull()?.localizedMessage ?: "Could not save to chat.")
            }
        }
    }
}
