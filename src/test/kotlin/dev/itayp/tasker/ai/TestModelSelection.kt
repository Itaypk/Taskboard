package dev.itayp.tasker.ai

/** An [AiModelSelection] that sends every functionality to [model], for tests that construct agents by hand. */
fun testModelSelection(model: String) =
    AiModelSelection(AiProperties(weeklyPlanningModel = model, taskAssistantModel = model))
