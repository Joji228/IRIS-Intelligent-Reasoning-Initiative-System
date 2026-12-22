package dev.iris.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailsTest {
    @Test
    fun noDividerMeansEverythingIsSpoken() {
        val p = splitDetails("Sure, it's sunny.")
        assertEquals("Sure, it's sunny.", p.spoken)
        assertNull(p.details)
    }

    @Test
    fun theDividerLineSplitsTheReply() {
        val p = splitDetails("Here is the summary.\n[details]\n| a | b |\n|---|---|")
        assertEquals("Here is the summary.", p.spoken)
        assertEquals("| a | b |\n|---|---|", p.details)
    }

    @Test
    fun theMarkerInsideALineIsNotADivider() {
        assertNull(splitDetails("Put [details] after it").details)
    }

    @Test
    fun aDividerAtTheEndGivesEmptyDetails() {
        val p = splitDetails("Done.\n[details]")
        assertEquals("Done.", p.spoken)
        assertEquals("", p.details)
    }

    @Test
    fun aClosingLineIsNotShown() {
        val p = splitDetails("All good.\n[details]\nThe numbers.\n[/details]\nThe source.\n")
        assertEquals("All good.", p.spoken)
        assertEquals("The numbers.\nThe source.", p.details)
        assertEquals("All good.\n\nThe numbers.", copyText("All good.\n[details]\nThe numbers.\n[/details]"))
        assertEquals("As it was", copyText("As it was"))
    }
}
