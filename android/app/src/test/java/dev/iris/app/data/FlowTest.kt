package dev.iris.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowTest {
    @Test fun wordsComeWholeAndNothingIsLost() {
        var waiting = "The quick brown fox jumps over the lazy dog, again and again, until the evening comes."
        val all = waiting
        var shown = ""
        var rounds = 0
        while (waiting.isNotEmpty()) {
            val (now, later) = nextWords(waiting)
            assertTrue(now.isNotEmpty())
            assertTrue(later.isEmpty() || now.last() == ' ')
            shown += now
            waiting = later
            rounds++
        }
        assertEquals(all, shown)
        assertTrue(rounds > 3)
        assertEquals("abc" to "", nextWords("abc"))
        assertEquals(all to "", nextWords(all, all = true))
        // An emoji is two chars, never cut in the middle.
        assertTrue(!nextWords("😀".repeat(40)).first.last().isHighSurrogate())
    }

    @Test fun unfinishedMarksAreMadeWhole() {
        assertEquals("This is **bold**", mend("This is **bold"))
        assertEquals("This is **bold**", mend("This is **bold*"))
        assertEquals("Run `git st`", mend("Run `git st"))
        assertEquals("See the page", mend("See [the page](https://exa"))
        assertEquals("See the pa", mend("See [the pa"))
        assertEquals("Then ", mend("Then **"))
        assertEquals("", mend("| Name | Price"))
        assertEquals("", mend("| Name | Price |\n|---|"))
        assertEquals("| A | B |\n|---|---|\n| 1", mend("| A | B |\n|---|---|\n| 1"))
        assertEquals("```kt\nval x = **", mend("```kt\nval x = **"))
        assertEquals("**done** and `code`", mend("**done** and `code`"))
    }

    @Test fun finishedBlocksAreCutOff() {
        val text = "One.\n\nTwo\nlines.\n\n- a\n\n  still a\n\nThree"
        assertEquals("Three", text.substring(settled(text)))
        assertEquals(0, settled("Only one"))
        // Nothing inside code is a cut, however many empty lines it has.
        assertEquals("```\na\n\nb", "Hi\n\n```\na\n\nb".let { it.substring(settled(it)) })
        assertEquals("End", "```\na\n\nb\n```\n\nEnd".let { it.substring(settled(it)) })
    }
}
