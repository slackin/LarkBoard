package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class CleanupPromptTest {

    @Test fun keepsTheUsersOwnLeadIns() {
        for (text in listOf(
            "Okay, the plan is: buy milk.",
            "Sure thing, here's my address: 12 Main St.",
            "Here's the list: eggs, milk, bread.",
            "Okay so the time is: 4 o'clock.",
        )) assertEquals(text, CleanupPrompt.tidy(text))
    }

    @Test fun stripsModelPreambles() {
        for (preamble in listOf(
            "Here's the rewritten text:",
            "Here is the cleaned-up version:\n",
            "Sure, here is the corrected text:\n\n",
            "Rewritten:",
            "Cleaned up text:",
        )) assertEquals("Can we meet at 4 tomorrow?", CleanupPrompt.tidy("$preamble Can we meet at 4 tomorrow?"))
    }

    @Test fun stripsEchoedTagsAndQuotes() {
        assertEquals("Hi there.", CleanupPrompt.tidy("<transcript>Hi there.</transcript>"))
        assertEquals("Hi there.", CleanupPrompt.tidy("\"Hi there.\""))
    }
}
