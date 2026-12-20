package dev.itayp.tasker.ai

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AiModelSelectionTest {

    private val selection = AiModelSelection(AiProperties(weeklyPlanningModel = "planner", taskAssistantModel = "assistant"))

    @Test
    fun `without overrides, each role gets its configured model`() {
        assertEquals("planner", selection.model(AiModelRole.WEEKLY_PLANNING))
        assertEquals("assistant", selection.model(AiModelRole.TASK_ASSISTANT))
    }

    @Test
    fun `an override replaces only its own role's model`() {
        selection.overrideModel(AiModelRole.TASK_ASSISTANT, " other/model ")

        assertEquals("other/model", selection.model(AiModelRole.TASK_ASSISTANT))
        assertEquals("planner", selection.model(AiModelRole.WEEKLY_PLANNING))
        assertEquals("assistant", selection.configuredModel(AiModelRole.TASK_ASSISTANT))
    }

    @Test
    fun `a blank override clears it`() {
        selection.overrideModel(AiModelRole.TASK_ASSISTANT, "other/model")
        selection.overrideModel(AiModelRole.TASK_ASSISTANT, "")

        assertEquals("assistant", selection.model(AiModelRole.TASK_ASSISTANT))
        assertNull(selection.modelOverride(AiModelRole.TASK_ASSISTANT))
    }
}
