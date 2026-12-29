package dev.iris.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainTextTest {
    @Test fun leavesOutCardsCodeDetailsAndMarks() {
        assertEquals("All good. 3 orders today", plain("**All good.**\n\n```visual Orders\n<div>3</div>\n```\n\n- 3 orders `today`\n\n[details]\n| a | b |\n|---|---|"))
        assertEquals("Look", plain("Look\n```visual Half\n<div class="))
        assertEquals("See the page, now", plain("See [the page](https://example.com/a_b), _now_"))
        assertEquals("snake_case stays", plain("snake_case stays"))
        assertEquals("What is new?", plain("[Deep research] What is new?"))
        assertEquals("", plain("[details]\nonly this"))
        assertEquals("Hello…", plain("Hello wonderful world", 7))
    }

    private fun reply(content: String, status: String = "complete", rounds: List<Round> = emptyList(), error: String? = null) =
        Message("m", "t", "assistant", content = content, status = status, rounds = rounds, error = error)

    @Test fun saysWhatHappened() {
        assertEquals(AlertText("Iris is done", "It works."), replyAlert("Iris", reply("**It works.**\n\n[details]\nlong")))
        assertEquals(AlertText("Iris is done", "Open the chat to see it."), replyAlert("Iris", reply("```visual A\n<b>1</b>\n```")))
        assertEquals(AlertText("Iris couldn't finish", "No credit"), replyAlert("Iris", reply("", "error", error = "No credit")))
        val ask = Round(tools = listOf(ToolStep("s", "ask_user", """{"question":"Which **one**?"}""", "done")))
        assertEquals(AlertText("Iris has a question", "Which one?"), replyAlert("Iris", reply("", rounds = listOf(ask))))
        val work = listOf(Round(content = "Let me look.", tools = listOf(ToolStep("s", "read_file"))), Round(content = "Found it."))
        assertEquals("Found it.", replyAlert("Iris", reply("Let me look.Found it.", rounds = work))!!.body)
    }

    @Test fun staysQuietWhenNothingIsNew() {
        assertNull(replyAlert("Iris", reply("`HEARTBEAT_OK`.")))
        assertNull(replyAlert("Iris", reply("Half", "cancelled")))
        assertNull(replyAlert("Coder", reply("Done"), "[Task from Iris] Build it"))
        assertTrue(allClear(" heartbeat_ok "))
    }

    @Test fun anApprovalSaysWhatItIsFor() {
        val a = PendingApproval("a", "x", "t", tool = "run_command", arguments = """{"command":"rm x","purpose":"Clearing old logs."}""", summary = "rm x")
        assertEquals(AlertText("Iris needs your OK", "Clearing old logs."), approvalAlert("Iris", a))
        assertEquals("rm x", approvalAlert("Iris", a.copy(arguments = "")).body)
    }

    @Test fun `the morning brief and what was held back`() {
        val m = Message(id = "1", threadId = "t", role = "assistant", content = "Two things", status = "complete")
        assertEquals("Your morning brief", replyAlert("Iris", m, "[Routine: Morning brief] Facts")?.title)
        assertEquals(null, heldAlert(emptyList()))
        val one = AlertText("Atlas is done", "It works")
        assertEquals(one, heldAlert(listOf(one)))
        val many = heldAlert((1..5).map { AlertText("Agent $it", "x") })!!
        assertEquals("5 things came in while it was quiet", many.title)
        assertEquals("Agent 2: x\nAgent 3: x\nAgent 4: x\nAgent 5: x\nand 1 more", many.body)
    }
}
