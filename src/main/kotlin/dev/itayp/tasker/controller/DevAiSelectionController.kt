package dev.itayp.tasker.controller

import dev.itayp.nescioquid.openrouter.ModelCapabilityService
import dev.itayp.tasker.ai.AiModelRole
import dev.itayp.tasker.ai.AiModelSelection
import dev.itayp.tasker.ai.AiProperties
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Lets the dev pages (`/dev-planning.html`, `/dev-quickadd.html`) switch the model and reasoning
 * level per functionality without a restart, through [AiModelSelection]'s overrides. Instance-wide
 * and in memory: every user and channel on the dev instance gets them until cleared or restarted.
 */
@RestController
@RequestMapping("/api/dev/ai-selection")
@Profile("dev")
class DevAiSelectionController(
    private val modelSelection: AiModelSelection,
    private val aiProperties: AiProperties,
    private val modelCapabilityService: ModelCapabilityService,
) {
    private val log = LoggerFactory.getLogger(DevAiSelectionController::class.java)

    @GetMapping
    fun get(): DevAiSelectionResponse = current()

    /**
     * Changes only the entries present in the request; a null or blank value clears that override.
     * Unknown keys are refused, so a typo doesn't pass for a change.
     */
    @PutMapping
    fun update(@RequestBody request: DevAiSelectionRequest): ResponseEntity<DevAiSelectionResponse> {
        val unknownRoles = request.models.orEmpty().keys - AiModelRole.entries.map { it.name }.toSet()
        val unknownFunctionalities = request.reasoning.orEmpty().keys - AiModelSelection.REASONING_FUNCTIONALITIES.toSet()
        if (unknownRoles.isNotEmpty() || unknownFunctionalities.isNotEmpty()) return ResponseEntity.badRequest().build()

        request.models.orEmpty().forEach { (role, model) -> modelSelection.overrideModel(AiModelRole.valueOf(role), model) }
        request.reasoning.orEmpty().forEach { (type, effort) -> modelSelection.overrideEffort(type, effort) }
        log.info("Dev AI selection changed: models={} reasoning={}", request.models, request.reasoning)
        return ResponseEntity.ok(current())
    }

    private fun current() = DevAiSelectionResponse(
        models = AiModelRole.entries.associate { role ->
            role.name to DevAiSelectionEntry(modelSelection.configuredModel(role), modelSelection.modelOverride(role))
        },
        reasoning = AiModelSelection.REASONING_FUNCTIONALITIES.associateWith { type ->
            DevAiSelectionEntry(modelSelection.configuredEffort(type), modelSelection.effortOverride(type))
        },
        knownModels = knownModels(),
    )

    /**
     * Suggestions for the model field. With zero data retention on, only models with a ZDR endpoint
     * can be called at all, so that list (cached by the library) is the useful one; otherwise there's
     * no catalog at hand and the field takes any slug.
     */
    private fun knownModels(): List<String> {
        val zdr = if (aiProperties.enabled && aiProperties.zeroDataRetention) {
            runCatching { modelCapabilityService.zdrModels() }
                .onFailure { log.debug("Couldn't list zero-data-retention models: {}", it.message) }
                .getOrDefault(emptySet())
        } else {
            emptySet()
        }
        return (aiProperties.configuredModels + zdr).sorted()
    }
}

data class DevAiSelectionRequest(
    /** [AiModelRole] name → model slug. */
    val models: Map<String, String?>? = null,
    /** Conversation type (see [AiModelSelection.REASONING_FUNCTIONALITIES]) → effort level. */
    val reasoning: Map<String, String?>? = null,
)

data class DevAiSelectionEntry(val configured: String?, val override: String?)

data class DevAiSelectionResponse(
    val models: Map<String, DevAiSelectionEntry>,
    val reasoning: Map<String, DevAiSelectionEntry>,
    val knownModels: List<String>,
)
