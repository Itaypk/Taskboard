package dev.itayp.tasker.boardactivity

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SubtaskChangesTest {

    @Test
    fun `counts ticks, unticks, additions and removals as net numbers`() {
        val before = "Notes\n- [ ] milk\n- [ ] eggs\n- [x] bread\n- [ ] jam"
        val after = "Notes\n- [x] milk\n- [x] eggs\n- [ ] bread\n- [ ] butter\n- [ ] honey"

        // milk, eggs ticked; bread unticked; butter, honey added; jam removed.
        assertEquals(SubtaskChanges(done = 1, added = 1), SubtaskChanges.between(before, after))
    }

    @Test
    fun `reordering, whitespace and duplicate items change nothing`() {
        val before = "- [x] call\n- [ ] call\n- [ ] write"
        val after = "- [ ] write  \n- [ ] call\n- [x] call"

        assertEquals(SubtaskChanges(0, 0), SubtaskChanges.between(before, after))
    }

    @Test
    fun `no checklist on either side, and a first checklist`() {
        assertEquals(SubtaskChanges(0, 0), SubtaskChanges.between(null, "plain text"))
        assertEquals(SubtaskChanges(0, 2), SubtaskChanges.between(null, "- [ ] a\n- [x] b"))
    }
}
