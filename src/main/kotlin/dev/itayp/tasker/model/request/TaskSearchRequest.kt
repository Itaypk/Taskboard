package dev.itayp.tasker.model.request

import jakarta.validation.constraints.Size

data class TaskSearchRequest(
    @field:Size(max = 200) val query: String,
)
