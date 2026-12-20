package dev.itayp.tasker.controller

import dev.itayp.nescioquid.openrouter.ModelCapabilityService
import dev.itayp.tasker.ai.AiModelRole
import dev.itayp.tasker.ai.AiModelSelection
import dev.itayp.tasker.ai.AiProperties
import dev.itayp.tasker.ai.AiReasoningProperties
import dev.itayp.tasker.ai.client.AiConversationType
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.springframework.http.HttpStatus
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DevAiSelectionControllerTest {

    private val properties = AiProperties(
        apiKey = "key",
        weeklyPlanningModel = "planner",
        taskAssistantModel = "assistant",
        reasoning = AiReasoningProperties(weeklyPlanning = "low"),
    )
    private val selection = AiModelSelection(properties)
    private val capabilities = mock<ModelCapabilityService> {
        on { zdrModels() } doReturn setOf("zdr/model", "planner")
    }
    private val controller = DevAiSelectionController(selection, properties, capabilities)

    @Test
    fun `reports configured values, overrides, and the zero-data-retention models as suggestions`() {
        val response = controller.get()

        assertEquals(DevAiSelectionEntry("planner", null), response.models["WEEKLY_PLANNING"])
        assertEquals(DevAiSelectionEntry("low", null), response.reasoning[AiConversationType.WEEKLY_PLANNING])
        assertEquals(listOf("assistant", "planner", "zdr/model"), response.knownModels)
    }

    @Test
    fun `changes only the entries it is sent, and a null clears one`() {
        controller.update(DevAiSelectionRequest(
            models = mapOf("TASK_ASSISTANT" to "zdr/model"),
            reasoning = mapOf(AiConversationType.TASK_SEARCH to "high"),
        ))
        val response = controller.update(DevAiSelectionRequest(reasoning = mapOf(AiConversationType.TASK_SEARCH to null))).body!!

        assertEquals("zdr/model", selection.model(AiModelRole.TASK_ASSISTANT))
        assertEquals("planner", selection.model(AiModelRole.WEEKLY_PLANNING))
        assertNull(response.reasoning.getValue(AiConversationType.TASK_SEARCH).override)
    }

    @Test
    fun `refuses unknown keys without applying any of the request`() {
        val response = controller.update(DevAiSelectionRequest(
            models = mapOf("TASK_ASSISTANT" to "zdr/model", "VISION" to "x"),
        ))

        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        assertEquals("assistant", selection.model(AiModelRole.TASK_ASSISTANT))
        assertEquals(HttpStatus.BAD_REQUEST, controller.update(DevAiSelectionRequest(reasoning = mapOf("quick_add" to "low"))).statusCode)
    }

    @Test
    fun `still answers when the zero-data-retention list can't be fetched`() {
        val failing = mock<ModelCapabilityService> { on { zdrModels() } doThrow RuntimeException("offline") }

        assertEquals(listOf("assistant", "planner"), DevAiSelectionController(selection, properties, failing).get().knownModels)
    }
}
