package dev.iris.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepsTest {
    private fun command(status: String, purpose: String? = "Checking free disk space.") =
        ToolStep("s", "run_command", if (purpose == null) """{"command":"df"}""" else """{"command":"df","purpose":"$purpose"}""", status, "Ran: df")

    @Test fun aCommandGoesByWhatItIsFor() {
        assertEquals("Checking free disk space", stepTitle(command("done")))
        assertEquals("", noteOf(command("done")))
        assertEquals("A command failed", stepTitle(command("error")))
        assertEquals("Checking free disk space", noteOf(command("error")))
        assertEquals("Running a command", stepTitle(command("running", null)))
        assertEquals("Read a.txt", stepTitle(ToolStep("s", "read_file", summary = "Read a.txt · auto-approved")))
    }

    @Test fun anApprovalShowsEverythingItLetsThrough() {
        assertEquals("rm -rf x\nrm y", askedFor("""{"purpose":"Tidying","command":"rm -rf x\nrm y"}"""))
        assertEquals("path: a.txt\nnew text: hi\nlines: 3", askedFor("""{"path":"a.txt","new_text":"hi","lines":3}"""))
        assertEquals("not json", askedFor("not json"))
    }

    @Test fun aWarningNeverHidesWhatWouldBeSent() {
        val search = PendingApproval("1", "a", "t", tool = "web_search", arguments = """{"query":"who is alice"}""", detail = "Your private text may be leaving.")
        assertEquals(ToReview("Your private text may be leaving.", "query: who is alice", false), toReview(search))
        assertEquals(ToReview("", "rm x", false), toReview(PendingApproval("1", "a", "t", tool = "run_command", arguments = """{"command":"rm x"}""")))
        val change = PendingApproval("1", "a", "t", tool = "code_apply", arguments = """{"message":"Fix"}""", detail = "+new\n-old")
        assertEquals(ToReview("", "+new\n-old", true), toReview(change))
    }

    @Test fun aLongChangeIsShownWhole() {
        val text = "+a\n\n" + "x".repeat(2500) + "\n-b"
        val lines = reviewLines(text)
        assertEquals(listOf(2, 0, 1000, 1000, 500, 2), lines.map { it.length })
        assertEquals(text.replace("\n", ""), lines.joinToString(""))
    }

    @Test fun thePlanIsTheLastOneWritten() {
        fun plan(steps: String, status: String = "done") = ToolStep("p", "update_plan", """{"steps":[$steps]}""", status)
        val rounds = listOf(
            Round(tools = listOf(plan("""{"step":"A","status":"doing"}"""))),
            Round(tools = listOf(plan("""{"step":"A","status":"completed"},{"step":"B","status":"in_progress"},{"step":"C"}"""), plan("", "error"))),
        )
        assertEquals(listOf(PlanStep("A", "done"), PlanStep("B", "doing"), PlanStep("C", "todo")), planOf(rounds))
        assertNull(planOf(listOf(Round(content = "Hi"))))
    }

    @Test fun aThoughtIsTheLastWholeSentence() {
        assertEquals("Then I check the logs.", thought("First I look at the **disk**. Then I check the logs. And th", live = true))
        assertEquals("", thought("I am still wri", live = true))
        assertEquals("Short note", thought("Short note"))
        assertEquals("I should answer in Greek.", thought("- I should answer in Greek.\n\n```\ncode. here is more code.\n```"))
    }

    @Test fun whoWroteAMessage() {
        assertTrue(fromEngine("[Routine: Morning] go"))
        assertTrue(fromEngine("[Task from Iris] go"))
        assertFalse(fromEngine("[Deep research] go"))
        val note = Message("1", "t", "user", "[I.R.I.S. update] Coder has finished")
        assertTrue(repeatedBelow(note, Message("2", "t", "assistant", rounds = listOf(Round(tools = listOf(ToolStep("s", "check_task")))))))
        assertFalse(repeatedBelow(note, Message("2", "t", "assistant")))
    }

    @Test
    fun whatWasLearnedIsSaidInItsOwnWords() {
        fun memory(args: String, said: String) = ToolStep(id = "1", name = "memory", arguments = args, status = "done", summary = said, changeId = "c")
        assertEquals("learned" to "Likes tea", learned(memory("""{"action":"add","content":"Likes tea"}""", "Saved to USER.md: “Likes…”")))
        assertEquals("forgot" to "Likes “green” tea", learned(memory("""{"action":"remove","old":"tea"}""", "Removed from USER.md: “Likes “green” tea”")))
        assertEquals("learned" to "x", learned(memory("{\"act", "Saved to MEMORY.md: “x”")))
        val good = memory("{}", "")
        assertEquals(1, memories(listOf(Round(tools = listOf(good, good.copy(status = "error"), good.copy(changeId = null), good.copy(name = "x"))))).size)
    }
}
