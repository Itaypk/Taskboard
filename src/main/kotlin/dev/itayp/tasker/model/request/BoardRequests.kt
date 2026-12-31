package dev.itayp.tasker.model.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

data class CreateBoardRequest(
    @field:NotBlank @field:Size(max = 60) val name: String,
)

/** Null leaves a field as it is. */
data class UpdateBoardRequest(
    @field:Pattern(regexp = "(?s).*\\S.*") @field:Size(max = 60) val name: String? = null,
    /** Mascot id. Unknown values fall back to the default. */
    val mascot: String? = null,
    /** Whether the app's own AI may read the board. */
    val aiEnabled: Boolean? = null,
    /** Whether assistants that members connect over MCP may read it. */
    val externalAiEnabled: Boolean? = null,
)

data class DuplicateBoardRequest(
    @field:NotBlank @field:Size(max = 60) val name: String,
    /** When true (the default), every copied task's status is reset to TODO. */
    val resetTaskStatus: Boolean = true,
)
