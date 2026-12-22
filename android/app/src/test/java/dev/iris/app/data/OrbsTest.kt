package dev.iris.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbsTest {
    @Test fun `what an agent does decides how its orb looks`() {
        assertEquals(OrbState.Thinking, orbState(activity = "writing", working = true))
        assertEquals(OrbState.Compacting, orbState(activity = "compacting", working = true))
        assertEquals(OrbState.Waiting, orbState(activity = "run_command", working = true, waiting = true))
        assertEquals(OrbState.Searching, orbState(activity = "search_files"))
        assertEquals(OrbState.Unread, orbState(unread = true, sleepy = true))
        assertEquals(OrbState.Sleeping, orbState(sleepy = true))
    }

    @Test fun `every act can come up and its faces fit in its time`() {
        assertEquals(ACTS.first(), pickAct(ACTS, 0f))
        assertEquals(ACTS.last(), pickAct(ACTS, 0.9999f))
        for (a in ACTS + NUDGES + POKES) {
            assertTrue(a.name, a.faces.all { it.first < a.ms })
            assertEquals(a.name, a.faces.map { it.first }.sorted(), a.faces.map { it.first })
        }
    }

    @Test fun `only an orb with work to do counts as busy`() {
        assertTrue(OrbState.Compacting.busy)
        assertFalse(OrbState.Idle.busy || OrbState.Unread.busy || OrbState.Sleeping.busy || OrbState.Failed.busy)
    }
}
