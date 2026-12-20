package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class SearchMode(val label: String, val subtitle: String) {
    QUICK("Quick", "Instant direct answers"),
    SEARCH("Search", "Fast structured synthesis"),
    DEEP("Deep", "In-depth reasoning"),
    TRANSLATE("Translate", "Text, chats & documents"),
    BUILD("Build", "Websites, apps, games & code"),
    PLAN("Plan", "Schedules, reminders & goals"),
    CREATE("Create", "Images, video & presentations"),
    IDEAS("Ideas", "Advice & fresh brainstorming");

    companion object {
        fun fromRaw(raw: String?): SearchMode =
            entries.firstOrNull { it.name == raw } ?: SEARCH
    }
}

enum class MessageRole {
    USER,
    ASSISTANT;

    companion object {
        fun fromRaw(raw: String?): MessageRole =
            entries.firstOrNull { it.name == raw } ?: USER
    }
}

enum class MemoryCategory(val label: String) {
    PREFERENCE("Preference"),
    PROFILE("Profile"),
    PROJECT("Project"),
    STYLE("Style"),
    CONTEXT("Context");

    companion object {
        fun fromRaw(raw: String?): MemoryCategory =
            entries.firstOrNull { it.name == raw } ?: CONTEXT
    }
}

enum class MemorySource(val label: String) {
    AUTO("Auto"),
    MANUAL("Added");

    companion object {
        fun fromRaw(raw: String?): MemorySource =
            entries.firstOrNull { it.name == raw } ?: MANUAL
    }
}

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "New search",
    val lastMessagePreview: String = "",
    val searchMode: String = SearchMode.SEARCH.name,
    val messageCount: Long = 0L,
    val pinned: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val modeEnum: SearchMode
        get() = SearchMode.fromRaw(searchMode)
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val role: String = MessageRole.USER.name,
    val content: String = "",
    val mode: String = SearchMode.SEARCH.name,
    val followUps: List<String> = emptyList(),
    val attachmentLabel: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val roleEnum: MessageRole
        get() = MessageRole.fromRaw(role)

    val modeEnum: SearchMode
        get() = SearchMode.fromRaw(mode)
}

@Keep
@IgnoreExtraProperties
data class UserMemory(
    @DocumentId val id: String = "",
    val userId: String = "",
    val content: String = "",
    val category: String = MemoryCategory.CONTEXT.name,
    val source: String = MemorySource.MANUAL.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val categoryEnum: MemoryCategory
        get() = MemoryCategory.fromRaw(category)

    val sourceEnum: MemorySource
        get() = MemorySource.fromRaw(source)
}

@Keep
@IgnoreExtraProperties
data class UserPreferences(
    @DocumentId val id: String = "profile",
    val userId: String = "",
    val preferredLanguage: String = "English",
    val codingStack: String = "",
    val responseStyle: String = "",
    val memoryEnabled: Boolean = true,
    val autoSaveMemories: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

data class StarterPrompt(
    val title: String,
    val query: String,
    val mode: SearchMode,
)

data class BuildPreset(
    val title: String,
    val subtitle: String,
    val prompt: String,
)

val SUPPORTED_LANGUAGES = listOf(
    "Auto-detect",
    "English",
    "Spanish",
    "French",
    "Arabic",
    "Chinese (Simplified)",
    "Japanese",
    "Hindi",
    "German",
    "Portuguese",
    "Korean",
    "Italian",
    "Swahili",
    "Hausa",
    "Yoruba",
    "Russian",
    "Turkish",
    "Dutch",
    "Indonesian",
    "Polish",
    "Vietnamese",
)

val TARGET_LANGUAGES = SUPPORTED_LANGUAGES.drop(1)

val DEFAULT_BUILD_PRESETS = listOf(
    BuildPreset(
        title = "Landing Page",
        subtitle = "Responsive modern website",
        prompt = "Build a sleek, responsive landing page website for a specialty coffee roaster with a hero banner, featured blends grid, brewing guide section, and interactive newsletter form in one self-contained HTML file.",
    ),
    BuildPreset(
        title = "Playable Game",
        subtitle = "Interactive HTML5 canvas",
        prompt = "Create a fun, playable neon Breakout arcade game using HTML5 Canvas with smooth touch and keyboard controls, score tracking, levels, sound-free visual particle effects, and a restart button in one self-contained HTML file.",
    ),
    BuildPreset(
        title = "Web App",
        subtitle = "Interactive utility tool",
        prompt = "Build a clean Pomodoro focus timer web app with customizable focus/break durations, animated circular progress ring, task checklist, and session counter in one self-contained HTML file.",
    ),
    BuildPreset(
        title = "App Code",
        subtitle = "Kotlin, Python or TS",
        prompt = "Write a clean Kotlin Jetpack Compose screen for a habit streak tracker with Material 3 cards, completion toggles, and a weekly progress strip.",
    ),
)

val DEFAULT_STARTER_PROMPTS = listOf(
    StarterPrompt(
        title = "Explain clearly",
        query = "How do solid-state batteries differ from lithium-ion batteries in plain terms?",
        mode = SearchMode.SEARCH,
    ),
    StarterPrompt(
        title = "Build a game",
        query = "Create a playable Snake game in one self-contained HTML5 file with smooth controls, score, and dark modern styling.",
        mode = SearchMode.BUILD,
    ),
    StarterPrompt(
        title = "Translate text",
        query = "Translate 'Welcome to our product launch — we are excited to build the future together.' into Spanish, French, Arabic, and Japanese with natural tone notes.",
        mode = SearchMode.TRANSLATE,
    ),
    StarterPrompt(
        title = "Compare options",
        query = "Compare Kotlin Flow vs StateFlow vs SharedFlow with a quick table and code example.",
        mode = SearchMode.DEEP,
    ),
)

enum class PlannerKind(val label: String) {
    SCHEDULE("Schedule"),
    REMINDER("Reminder"),
    GOAL("Goal"),
    ACTIVITY("Daily");

    companion object {
        fun fromRaw(raw: String?): PlannerKind =
            entries.firstOrNull { it.name == raw } ?: ACTIVITY
    }
}

enum class PlannerPriority(val label: String) {
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High");

    companion object {
        fun fromRaw(raw: String?): PlannerPriority =
            entries.firstOrNull { it.name == raw } ?: MEDIUM
    }
}

@Keep
@IgnoreExtraProperties
data class PlannerItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val kind: String = PlannerKind.ACTIVITY.name,
    val title: String = "",
    val notes: String = "",
    val dateLabel: String = "",
    val timeLabel: String = "",
    val priority: String = PlannerPriority.MEDIUM.name,
    val completed: Boolean = false,
    val progress: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val kindEnum: PlannerKind
        get() = PlannerKind.fromRaw(kind)

    val priorityEnum: PlannerPriority
        get() = PlannerPriority.fromRaw(priority)
}

enum class StudioTab(val label: String) {
    IMAGE("Image"),
    VIDEO("Video"),
    SLIDES("Slides"),
    WRITE("Content"),
}

data class SlideItem(
    val title: String,
    val bullets: List<String>,
    val speakerNotes: String,
)

data class PresentationDeck(
    val title: String,
    val subtitle: String,
    val slides: List<SlideItem>,
)

val IMAGE_STYLE_PRESETS = listOf(
    "Editorial photo",
    "Minimalist 3D",
    "Cinematic",
    "Watercolor art",
    "Flat vector",
    "Product studio",
)

val CREATIVE_TONES = listOf(
    "Engaging",
    "Professional",
    "Bold",
    "Warm",
    "Playful",
    "Minimal",
)

val DEFAULT_PLAN_PROMPTS = listOf(
    "Plan a balanced workday with deep focus blocks, lunch break, gym, and reading goal.",
    "Organize a 3-step weekly fitness goal with daily 30-minute activities and evening reminders.",
    "Schedule exam prep for next week with spaced repetition sessions and short breaks.",
)

enum class AdviceType(val label: String) {
    ADVICE("Get Advice"),
    BRAINSTORM("Brainstorm Ideas"),
}

val IDEA_CATEGORIES = listOf(
    "General",
    "Career",
    "Business",
    "Life",
    "Study",
    "Tech",
    "Finance",
    "Creative",
)

val IDEA_STYLES = listOf(
    "Practical",
    "Bold & fresh",
    "Step-by-step",
    "Balanced pros/cons",
    "Quick wins",
)

data class IdeaPromptPreset(
    val title: String,
    val type: AdviceType,
    val category: String,
    val prompt: String,
)

val DEFAULT_IDEA_PROMPTS = listOf(
    IdeaPromptPreset(
        title = "Side project ideas",
        type = AdviceType.BRAINSTORM,
        category = "Business",
        prompt = "Give me 6 practical app or digital product ideas a solo builder could launch in a weekend.",
    ),
    IdeaPromptPreset(
        title = "Career decision advice",
        type = AdviceType.ADVICE,
        category = "Career",
        prompt = "I want to switch into a higher-growth role without starting over. What concrete steps and trade-offs should I weigh?",
    ),
    IdeaPromptPreset(
        title = "Study smarter",
        type = AdviceType.ADVICE,
        category = "Study",
        prompt = "Give me actionable advice to stay focused, retain more from dense material, and avoid burnout.",
    ),
    IdeaPromptPreset(
        title = "Content & gift ideas",
        type = AdviceType.BRAINSTORM,
        category = "Creative",
        prompt = "Brainstorm 8 memorable, low-budget weekend ideas to recharge creatively and spark fresh inspiration.",
    ),
)

