package dev.itayp.tasker.ai

import dev.itayp.tasker.ai.client.AiConversationType
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/** The chat models a caller picks between. Vision and transcription stay configuration-only. */
enum class AiModelRole {
    /** The interactive weekly-planning conversation ([AiProperties.weeklyPlanningModel]). */
    WEEKLY_PLANNING,

    /** The single-shot sub-agents: task search, quick-add suggestion, reminders ([AiProperties.taskAssistantModel]). */
    TASK_ASSISTANT,
}

/**
 * Which model and reasoning level each AI functionality uses. Callers ask at call time rather than
 * having the model injected, so the choice can change without a restart.
 *
 * Normally that's just [AiProperties]. The dev console (`DevAiSelectionController`, dev profile
 * only) can lay in-memory overrides on top, to try another model or level against the dev pages;
 * nothing else writes them, so in production they're always empty. They are instance-wide: they
 * apply to every user and channel until cleared or the app restarts.
 *
 * An overridden reasoning level is sent as is, without checking it against the model's
 * capabilities (only the configured models' capabilities are known). A level the model doesn't
 * take then fails the call, which is fine for a dev tool.
 */
@Component
class AiModelSelection(private val properties: AiProperties) {

    private val modelOverrides = ConcurrentHashMap<AiModelRole, String>()
    private val effortOverrides = ConcurrentHashMap<String, String>()

    /** The model to send [role]'s calls to: the override, or the configured one. */
    fun model(role: AiModelRole): String = modelOverrides[role] ?: configuredModel(role)

    fun configuredModel(role: AiModelRole): String = when (role) {
        AiModelRole.WEEKLY_PLANNING -> properties.weeklyPlanningModel
        AiModelRole.TASK_ASSISTANT -> properties.taskAssistantModel
    }

    fun modelOverride(role: AiModelRole): String? = modelOverrides[role]

    /** Sets [role]'s model, or clears the override when [model] is null or blank. */
    fun overrideModel(role: AiModelRole, model: String?) {
        val trimmed = model?.trim()
        if (trimmed.isNullOrEmpty()) modelOverrides.remove(role) else modelOverrides[role] = trimmed
    }

    /**
     * The functionality's configured level, or [AiReasoningProperties.default] when it has none
     * (or it's blank). Subject to the model's capabilities, see [ReasoningResolver].
     */
    fun configuredEffort(conversationType: String): String? {
        val own = when (conversationType) {
            AiConversationType.WEEKLY_PLANNING -> properties.reasoning.weeklyPlanning
            AiConversationType.TASK_SEARCH -> properties.reasoning.taskSearch
            AiConversationType.TASK_SUGGESTION -> properties.reasoning.taskSuggestion
            AiConversationType.SLOT_REMINDER -> properties.reasoning.slotReminder
            else -> null
        }
        return own?.takeIf { it.isNotBlank() } ?: properties.reasoning.default
    }

    /** The overridden level for [conversationType], sent without a capability check; null when there is none. */
    fun effortOverride(conversationType: String): String? = effortOverrides[conversationType]

    /** Sets [conversationType]'s level, or clears the override when [effort] is null or blank. */
    fun overrideEffort(conversationType: String, effort: String?) {
        val normalized = effort?.trim()?.lowercase()
        if (normalized.isNullOrEmpty()) effortOverrides.remove(conversationType) else effortOverrides[conversationType] = normalized
    }

    companion object {
        /** The functionalities whose reasoning level can be overridden, i.e. those with a level of their own. */
        val REASONING_FUNCTIONALITIES = listOf(
            AiConversationType.WEEKLY_PLANNING,
            AiConversationType.TASK_SEARCH,
            AiConversationType.TASK_SUGGESTION,
            AiConversationType.SLOT_REMINDER,
        )
    }
}
