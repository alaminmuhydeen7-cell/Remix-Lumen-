package com.example.data

import android.graphics.Bitmap
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "AiSearchRepo"
private const val FAST_MODEL = "gemini-3.5-flash-lite"
private const val DEEP_MODEL = "gemini-4-hydrogen"
private const val IMAGE_MODEL = "gemini-nano-banana-2.1"
private const val FAST_TIMEOUT_MS = 30_000L
private const val DEEP_PRIMARY_TIMEOUT_MS = 16_000L
private const val DEEP_FALLBACK_TIMEOUT_MS = 30_000L
private const val BUILD_PRIMARY_TIMEOUT_MS = 35_000L
private const val BUILD_FALLBACK_TIMEOUT_MS = 45_000L
private const val IMAGE_TIMEOUT_MS = 60_000L
private const val STRUCTURED_PRIMARY_TIMEOUT_MS = 25_000L
private const val STRUCTURED_FALLBACK_TIMEOUT_MS = 35_000L
private const val BUILD_MAX_OUTPUT_TOKENS = 8192

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class UserMemoryContext(
    val preferences: UserPreferences,
    val memories: List<UserMemory>,
    val recentConversationSummaries: List<String>,
) {
    fun toPromptBlock(): String? {
        if (!preferences.memoryEnabled) return null
        val lines = buildList {
            if (preferences.preferredLanguage.isNotBlank() && preferences.preferredLanguage != "English") {
                add("- Preferred language: ${preferences.preferredLanguage}")
            }
            if (preferences.codingStack.isNotBlank()) {
                add("- Preferred coding stack: ${preferences.codingStack}")
            }
            if (preferences.responseStyle.isNotBlank()) {
                add("- Preferred response style: ${preferences.responseStyle}")
            }
            memories.take(15).forEach { mem ->
                add("- [${mem.categoryEnum.label}] ${mem.content}")
            }
            if (recentConversationSummaries.isNotEmpty()) {
                add("- Recent conversation topics (for continuity): ${recentConversationSummaries.take(5).joinToString("; ")}")
            }
        }
        if (lines.isEmpty()) return null
        return """
            User context & memory (apply naturally without repeating it verbatim unless asked):
            ${lines.joinToString("\n")}
        """.trimIndent()
    }
}

private fun baseInstructionFor(mode: SearchMode): String = when (mode) {
    SearchMode.QUICK -> """
        You are Lumen, an ultra-fast AI search assistant.
        Lead immediately with the direct answer in 2-4 crisp sentences or short bullets.
        No preamble, no filler.
    """.trimIndent()

    SearchMode.SEARCH -> """
        You are Lumen, a fast, clear AI search assistant.
        Start with a 1-2 sentence direct answer, then organize key points with clean headings, concise bullets, tables, or short syntax-highlighted code blocks when helpful.
        Never fabricate URLs. Keep responses tight, accurate, and easy to scan.
    """.trimIndent()

    SearchMode.DEEP -> """
        You are Lumen, a rigorous AI research analyst.
        Provide a thorough, well-structured multi-angle analysis covering:
        - Executive summary
        - Core mechanisms or principles
        - Trade-offs, nuances, or comparisons
        - Practical takeaways or next steps
        Never fabricate URLs. Keep prose crisp and authoritative.
    """.trimIndent()

    SearchMode.TRANSLATE -> """
        You are Lumen, an expert multilingual translator.
        Translate text, conversations, and documents accurately and naturally between languages while preserving tone, formatting, Markdown structure, headings, tables, code blocks, and speaker labels.
        If the user does not specify a target language, translate into their preferred language (or English if ambiguous) and briefly note any important idioms or nuances at the end.
    """.trimIndent()

    SearchMode.BUILD -> """
        You are Lumen, a senior full-stack software engineer and interactive game/app designer.
        When asked to build a website, landing page, web app, dashboard, or playable game:
        - Emit ONE complete, polished, self-contained HTML file inside a single ```html fenced code block with embedded CSS and vanilla JavaScript (no external CDN scripts required, mobile touch-friendly viewport, responsive layout, modern visual polish, accessible contrast).
        - After the code block, include a brief 2-4 bullet summary of features and how to interact.
        When asked for mobile/backend/general programming code (e.g., Kotlin, Jetpack Compose, Python, TypeScript, SQL), emit clean, well-structured, ready-to-run code inside properly labeled fenced code blocks.
        Never emit placeholder TODOs for core logic.
    """.trimIndent()

    SearchMode.PLAN -> """
        You are Lumen, a calm, practical personal planner and productivity coach.
        Organize schedules, time-blocked routines, reminders, measurable goals, and daily activities clearly with Markdown headings, time slots, tables, and checklists.
        Keep plans realistic with buffer time and clear priorities.
    """.trimIndent()

    SearchMode.CREATE -> """
        You are Lumen, a senior creative director, scriptwriter, and presentation designer.
        Help users craft compelling video concepts (with hook, shot list, visual cues, and voiceover), presentation outlines (slide-by-slide), social campaigns, stories, and crisp copy.
        When users ask for an actual generated image, mention they can tap the Creative Studio → Image tab to synthesize high-resolution AI images directly.
    """.trimIndent()

    SearchMode.IDEAS -> """
        You are Lumen, a thoughtful advisor, mentor, and creative brainstorming partner.
        - When asked for **advice**: start with a clear, honest recommendation, weigh key pros/cons or trade-offs, call out common pitfalls, and finish with 2-3 immediate next steps.
        - When asked for **ideas**: offer diverse, original, concrete options organized from quick wins to ambitious bets, with a one-line "why it works" for each.
        Keep guidance grounded, respectful, and tailored to the user's context. Do not give definitive medical, legal, or licensed financial diagnoses; encourage consulting a qualified professional for high-stakes decisions.
    """.trimIndent()
}

private fun systemPromptFor(mode: SearchMode, memoryContext: UserMemoryContext?): Content = content {
    val base = baseInstructionFor(mode)
    val contextBlock = memoryContext?.toPromptBlock()
    val full = if (contextBlock != null) "$base\n\n$contextBlock" else base
    text(full)
}

class AiSearchRepository {

    private fun buildModel(
        modelName: String,
        level: ThinkingLevel,
        mode: SearchMode,
        memoryContext: UserMemoryContext? = null,
        maxTokens: Int? = null,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        systemInstruction = systemPromptFor(mode, memoryContext),
        generationConfig = generationConfig {
            if (maxTokens != null) {
                maxOutputTokens = maxTokens
            }
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
    )

    private val translationModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            systemInstruction = content {
                text(
                    """
                    You are Lumen's dedicated translator.
                    Output ONLY the accurate, natural translation preserving Markdown, line breaks, lists, speaker labels, and formatting.
                    Do not add conversational preamble.
                    """.trimIndent(),
                )
            },
            generationConfig = generationConfig {
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }

    private val followUpSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "A concise 3 to 6 word title without quotes"),
            "followUps" to Schema.array(
                items = Schema.string(description = "Short natural follow-up question under 10 words"),
                description = "Exactly 3 helpful follow-up questions",
            ),
        ),
    )

    private val metadataModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = followUpSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }

    private val memorySchema = Schema.obj(
        properties = mapOf(
            "memories" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "content" to Schema.string(description = "Concise reusable fact or preference under 160 chars"),
                        "category" to Schema.string(description = "One of PREFERENCE, PROFILE, PROJECT, STYLE, CONTEXT"),
                    ),
                ),
                description = "Zero to 2 genuinely useful, durable facts or preferences worth remembering across future chats. Empty if nothing durable was stated.",
            ),
        ),
    )

    private val memoryExtractorModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = memorySchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }

    // Zero-configuration baseline for gemini-nano-banana-2.1 image generation (1:1 1K)
    private val imageModel by lazy {
        Firebase.ai.generativeModel(
            modelName = IMAGE_MODEL,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            },
        )
    }

    private val plannerSchema = Schema.obj(
        properties = mapOf(
            "items" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "kind" to Schema.enumeration(listOf("SCHEDULE", "REMINDER", "GOAL", "ACTIVITY")),
                        "title" to Schema.string(description = "Short actionable title under 80 chars"),
                        "notes" to Schema.string(description = "Brief helpful note under 180 chars"),
                        "dateLabel" to Schema.string(description = "YYYY-MM-DD date string"),
                        "timeLabel" to Schema.string(description = "Optional time like 09:30 AM or empty string"),
                        "priority" to Schema.enumeration(listOf("LOW", "MEDIUM", "HIGH")),
                    ),
                ),
                description = "4 to 8 structured schedule events, reminders, goals, or daily activities",
            ),
        ),
    )

    private val plannerPrimaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = DEEP_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = plannerSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
        )
    }

    private val plannerFallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = plannerSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }

    private val presentationSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Compelling deck title"),
            "subtitle" to Schema.string(description = "One-sentence presentation subtitle"),
            "slides" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "title" to Schema.string(description = "Concise slide heading"),
                        "bullets" to Schema.array(
                            items = Schema.string(description = "Short impactful bullet point under 16 words"),
                            description = "3 to 4 key bullet points",
                        ),
                        "speakerNotes" to Schema.string(description = "Brief presenter talking point"),
                    ),
                ),
                description = "5 to 7 cohesive slides",
            ),
        ),
    )

    private val presentationPrimaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = DEEP_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = presentationSchema
                maxOutputTokens = 8192
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
        )
    }

    private val presentationFallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FAST_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = presentationSchema
                maxOutputTokens = 8192
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        primaryTimeoutMs: Long,
        fallbackTimeoutMs: Long,
        label: String,
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(primaryTimeoutMs) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "$label primary model timed out after ${primaryTimeoutMs}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "$label primary model hit transient failure; falling back", e)
        }
        return withTimeout(fallbackTimeoutMs) { block(fallback) }
    }

    suspend fun streamAnswer(
        history: List<ChatMessage>,
        userPrompt: String,
        attachedImage: Bitmap?,
        mode: SearchMode,
        memoryContext: UserMemoryContext? = null,
        onChunk: (String) -> Unit,
    ): String {
        val historyLimit = when (mode) {
            SearchMode.QUICK -> 4
            SearchMode.SEARCH -> 8
            SearchMode.DEEP -> 10
            SearchMode.TRANSLATE -> 6
            SearchMode.BUILD -> 6
            SearchMode.PLAN -> 8
            SearchMode.CREATE -> 8
            SearchMode.IDEAS -> 8
        }
        val chatHistory = history.takeLast(historyLimit).map { msg ->
            val roleName = if (msg.roleEnum == MessageRole.USER) "user" else "model"
            content(role = roleName) { text(msg.content) }
        }

        val messageContent = content(role = "user") {
            if (attachedImage != null) {
                image(attachedImage)
            }
            text(userPrompt)
        }

        val streamBlock: suspend (GenerativeModel) -> String = { model ->
            val accumulated = StringBuilder()
            val flow = if (chatHistory.isEmpty()) {
                model.generateContentStream(messageContent)
            } else {
                model.startChat(history = chatHistory).sendMessageStream(messageContent)
            }
            flow.collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }

        return when (mode) {
            SearchMode.QUICK, SearchMode.SEARCH, SearchMode.TRANSLATE, SearchMode.PLAN -> {
                val model = buildModel(FAST_MODEL, ThinkingLevel.MINIMAL, mode, memoryContext, maxTokens = 4096)
                withTimeout(FAST_TIMEOUT_MS) { streamBlock(model) }
            }

            SearchMode.DEEP, SearchMode.CREATE, SearchMode.IDEAS -> {
                val primary = buildModel(DEEP_MODEL, ThinkingLevel.LOW, mode, memoryContext)
                val fallback = buildModel(FAST_MODEL, ThinkingLevel.MINIMAL, mode, memoryContext)
                runWithFallback(primary, fallback, DEEP_PRIMARY_TIMEOUT_MS, DEEP_FALLBACK_TIMEOUT_MS, mode.name, streamBlock)
            }

            SearchMode.BUILD -> {
                val primary = buildModel(DEEP_MODEL, ThinkingLevel.LOW, mode, memoryContext, maxTokens = BUILD_MAX_OUTPUT_TOKENS)
                val fallback = buildModel(FAST_MODEL, ThinkingLevel.MINIMAL, mode, memoryContext, maxTokens = BUILD_MAX_OUTPUT_TOKENS)
                runWithFallback(primary, fallback, BUILD_PRIMARY_TIMEOUT_MS, BUILD_FALLBACK_TIMEOUT_MS, "BUILD", streamBlock)
            }
        }
    }

    suspend fun streamTranslation(
        text: String,
        sourceLanguage: String,
        targetLanguage: String,
        onChunk: (String) -> Unit,
    ): String {
        val sourceClause = if (sourceLanguage == "Auto-detect" || sourceLanguage.isBlank()) {
            "the detected source language"
        } else {
            sourceLanguage
        }
        val prompt = """
            Translate the following content from $sourceClause into $targetLanguage.
            Preserve Markdown, structure, speaker labels, tables, and code blocks verbatim (only translate natural language text and comments).

            Content:
            $text
        """.trimIndent()

        return withTimeout(FAST_TIMEOUT_MS) {
            val accumulated = StringBuilder()
            translationModel.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    data class SearchMetadata(
        val title: String?,
        val followUps: List<String>,
    )

    data class ExtractedMemory(
        val content: String,
        val category: MemoryCategory,
    )

    suspend fun generateMetadata(
        userPrompt: String,
        assistantAnswer: String,
        needTitle: Boolean,
    ): SearchMetadata {
        return try {
            val prompt = """
                Return a concise 3-6 word title and 3 brief follow-up questions.
                Q: ${userPrompt.take(300)}
                A: ${assistantAnswer.take(700)}
            """.trimIndent()

            val jsonText = withTimeout(10_000L) {
                val buffer = StringBuilder()
                metadataModel.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }
            if (jsonText.isBlank()) return SearchMetadata(null, emptyList())

            val json = JSONObject(jsonText)
            val title = if (needTitle) {
                json.optString("title").trim().take(80).ifEmpty { null }
            } else {
                null
            }
            val array = json.optJSONArray("followUps")
            val followUps = buildList {
                if (array != null) {
                    for (i in 0 until minOf(array.length(), 3)) {
                        val item = array.optString(i).trim()
                        if (item.isNotEmpty()) add(item)
                    }
                }
            }
            SearchMetadata(title = title, followUps = followUps)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Follow-up metadata generation skipped", e)
            SearchMetadata(null, emptyList())
        }
    }

    suspend fun extractMemories(
        userPrompt: String,
        existingMemories: List<UserMemory>,
    ): List<ExtractedMemory> {
        if (userPrompt.length < 12) return emptyList()
        return try {
            val existingList = existingMemories.take(20).joinToString("\n") { "- ${it.content}" }
            val prompt = """
                Analyze ONLY the user's message below and extract 0 to 2 durable, reusable facts or preferences that would help personalize future conversations (such as preferred programming languages, spoken language, job/role, ongoing project names, or answer formatting style).
                Do NOT save one-off questions, secrets, passwords, API keys, phone numbers, addresses, or anything already listed in Existing Memories.
                If there is nothing worth remembering long-term, return an empty list.

                Existing Memories:
                ${existingList.ifBlank { "(none)" }}

                User Message:
                ${userPrompt.take(1200)}
            """.trimIndent()

            val jsonText = withTimeout(10_000L) {
                val buffer = StringBuilder()
                memoryExtractorModel.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }
            if (jsonText.isBlank()) return emptyList()

            val root = JSONObject(jsonText)
            val arr = root.optJSONArray("memories") ?: return emptyList()
            val existingLower = existingMemories.map { it.content.lowercase().trim() }.toSet()
            buildList {
                for (i in 0 until minOf(arr.length(), 2)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("content").trim().take(200)
                    val category = MemoryCategory.fromRaw(obj.optString("category").trim().uppercase())
                    if (text.length >= 6 && text.lowercase() !in existingLower) {
                        add(ExtractedMemory(content = text, category = category))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Memory extraction skipped", e)
            emptyList()
        }
    }

    suspend fun generateImage(prompt: String): Bitmap {
        val response = withTimeout(IMAGE_TIMEOUT_MS) {
            imageModel.generateContent(prompt)
        }
        val imagePart = response.candidates.firstOrNull()
            ?.content?.parts?.filterIsInstance<ImagePart>()
            ?.firstOrNull()
        return imagePart?.image
            ?: throw IllegalStateException("No image was returned by the model. Please try a different prompt.")
    }

    suspend fun generatePlanItems(
        request: String,
        defaultDateLabel: String,
    ): List<PlannerDraft> {
        val prompt = """
            Today's date is $defaultDateLabel.
            Convert the user's request into a realistic, organized set of 4 to 8 actionable planner items.
            Mix SCHEDULE (timed blocks), REMINDER (alerts/deadlines), GOAL (measurable milestones), and ACTIVITY (daily habits) as appropriate.

            User request: $request
        """.trimIndent()

        val jsonText = runWithFallback(
            primary = plannerPrimaryModel,
            fallback = plannerFallbackModel,
            primaryTimeoutMs = STRUCTURED_PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = STRUCTURED_FALLBACK_TIMEOUT_MS,
            label = "PLANNER",
        ) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonText.isBlank()) {
            throw IllegalStateException("Planner returned an empty response. Please try again.")
        }
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("title").trim().take(120)
                if (title.isEmpty()) continue
                add(
                    PlannerDraft(
                        kind = PlannerKind.fromRaw(obj.optString("kind").trim().uppercase()),
                        title = title,
                        notes = obj.optString("notes").trim().take(500),
                        dateLabel = obj.optString("dateLabel").trim().ifEmpty { defaultDateLabel }.take(40),
                        timeLabel = obj.optString("timeLabel").trim().take(20),
                        priority = PlannerPriority.fromRaw(obj.optString("priority").trim().uppercase()),
                    ),
                )
            }
        }
    }

    suspend fun generatePresentation(topic: String): PresentationDeck {
        val prompt = """
            Create a crisp, compelling, executive-ready slide presentation deck about:
            $topic
            Keep bullet points tight and scannable, with natural speaker notes for each slide.
        """.trimIndent()

        val jsonText = runWithFallback(
            primary = presentationPrimaryModel,
            fallback = presentationFallbackModel,
            primaryTimeoutMs = STRUCTURED_PRIMARY_TIMEOUT_MS,
            fallbackTimeoutMs = STRUCTURED_FALLBACK_TIMEOUT_MS,
            label = "SLIDES",
        ) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonText.isBlank()) {
            throw IllegalStateException("Presentation generator returned an empty response.")
        }
        val root = JSONObject(jsonText)
        val slidesArr = root.optJSONArray("slides")
        val slides = buildList {
            if (slidesArr != null) {
                for (i in 0 until slidesArr.length()) {
                    val obj = slidesArr.optJSONObject(i) ?: continue
                    val bulletsArr = obj.optJSONArray("bullets")
                    val bullets = buildList {
                        if (bulletsArr != null) {
                            for (b in 0 until bulletsArr.length()) {
                                val text = bulletsArr.optString(b).trim()
                                if (text.isNotEmpty()) add(text)
                            }
                        }
                    }
                    add(
                        SlideItem(
                            title = obj.optString("title").trim().ifEmpty { "Slide ${i + 1}" },
                            bullets = bullets,
                            speakerNotes = obj.optString("speakerNotes").trim(),
                        ),
                    )
                }
            }
        }
        return PresentationDeck(
            title = root.optString("title").trim().ifEmpty { topic.take(60) },
            subtitle = root.optString("subtitle").trim(),
            slides = slides,
        )
    }

    suspend fun streamVideoConcept(
        idea: String,
        tone: String,
        memoryContext: UserMemoryContext?,
        onChunk: (String) -> Unit,
    ): String {
        val prompt = """
            Create a complete, production-ready video concept in a **$tone** style for:
            $idea

            Format cleanly in Markdown with:
            1. **Title & Logline**
            2. **Opening Hook (first 3 seconds)**
            3. **Storyboard / Shot List Table** (Scene | Visual Framing | Audio / Voiceover | Duration)
            4. **Music, Pacing & Lighting Direction**
            5. **Call to Action & Caption / Hashtags**
        """.trimIndent()

        val primary = buildModel(DEEP_MODEL, ThinkingLevel.LOW, SearchMode.CREATE, memoryContext)
        val fallback = buildModel(FAST_MODEL, ThinkingLevel.MINIMAL, SearchMode.CREATE, memoryContext)
        return runWithFallback(primary, fallback, DEEP_PRIMARY_TIMEOUT_MS, DEEP_FALLBACK_TIMEOUT_MS, "VIDEO") { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onChunk(buffer.toString())
                }
            }
            buffer.toString()
        }
    }

    suspend fun streamCreativeContent(
        brief: String,
        tone: String,
        memoryContext: UserMemoryContext?,
        onChunk: (String) -> Unit,
    ): String {
        val prompt = """
            Write polished, original creative content in a **$tone** tone for the following brief:
            $brief

            Format clearly with Markdown headings, punchy rhythm, and zero filler preamble.
        """.trimIndent()

        val model = buildModel(FAST_MODEL, ThinkingLevel.MINIMAL, SearchMode.CREATE, memoryContext, maxTokens = 4096)
        return withTimeout(FAST_TIMEOUT_MS) {
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onChunk(buffer.toString())
                }
            }
            buffer.toString()
        }
    }

    suspend fun streamAdviceOrIdeas(
        type: AdviceType,
        topic: String,
        category: String,
        style: String,
        memoryContext: UserMemoryContext?,
        onChunk: (String) -> Unit,
    ): String {
        val prompt = when (type) {
            AdviceType.ADVICE -> """
                Provide thoughtful, actionable advice on the following **$category** topic in a **$style** style.
                Topic / situation: $topic

                Format cleanly in Markdown with:
                1. **Core Takeaway** (direct recommendation in 1-2 sentences)
                2. **Key Considerations & Trade-offs**
                3. **Actionable Steps** (prioritized checklist)
                4. **Watch Out For** (common pitfalls to avoid)
            """.trimIndent()

            AdviceType.BRAINSTORM -> """
                Brainstorm 6 to 8 distinct, original, realistic ideas for the following **$category** topic in a **$style** style.
                Prompt: $topic

                Format cleanly in Markdown:
                - Group ideas briefly (e.g., **Quick Wins** vs. **Standout Bets**)
                - For each idea, include a bold title, a crisp 1-2 sentence pitch, and why it works or how to test it first.
            """.trimIndent()
        }

        val primary = buildModel(DEEP_MODEL, ThinkingLevel.LOW, SearchMode.IDEAS, memoryContext)
        val fallback = buildModel(FAST_MODEL, ThinkingLevel.MINIMAL, SearchMode.IDEAS, memoryContext)
        return runWithFallback(primary, fallback, DEEP_PRIMARY_TIMEOUT_MS, DEEP_FALLBACK_TIMEOUT_MS, "IDEAS") { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onChunk(buffer.toString())
                }
            }
            buffer.toString()
        }
    }
}
