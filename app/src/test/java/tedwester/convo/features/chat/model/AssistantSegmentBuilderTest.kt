package tedwester.convo.features.chat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantSegmentBuilderTest {

    private fun step(id: String, searching: Boolean = false) =
        WebSearchStep(id = id, query = "q$id", isSearching = searching)

    private fun render(segments: List<AssistantSegment>): List<String> = segments.map { segment ->
        when (segment) {
            is AssistantSegment.Text -> "T:${segment.text}"
            is AssistantSegment.Search -> "S:${segment.steps.map { it.id }}"
        }
    }

    @Test
    fun textSearchTextKeepsStreamOrder() {
        val builder = AssistantSegmentBuilder()
        builder.onText("Let me check.")
        builder.onSearchSteps(listOf(step("1", searching = true)))
        assertEquals(
            listOf("T:Let me check.", "S:[1]"),
            render(builder.snapshot()),
        )
        assertTrue(builder.hasOpenSearch)
        builder.onSearchSteps(listOf(step("1")))
        builder.onText("Found it.")
        assertFalse(builder.hasOpenSearch)
        assertEquals(
            listOf("T:Let me check.", "S:[1]", "T:Found it."),
            render(builder.snapshot(finalized = true)),
        )
    }

    @Test
    fun searchFirstStaysFirst() {
        val builder = AssistantSegmentBuilder()
        builder.onSearchSteps(listOf(step("1", searching = true)))
        builder.onSearchSteps(listOf(step("1")))
        builder.onText("Answer.")
        assertEquals(
            listOf("S:[1]", "T:Answer."),
            render(builder.snapshot()),
        )
    }

    @Test
    fun twoSearchRoundsStaySeparated() {
        val builder = AssistantSegmentBuilder()
        builder.onText("One.")
        builder.onSearchSteps(listOf(step("1", searching = true)))
        builder.onText("Two.")
        builder.onSearchSteps(listOf(step("1"), step("2", searching = true)))
        builder.onText("Three.")
        assertEquals(
            listOf("T:One.", "S:[1]", "T:Two.", "S:[2]", "T:Three."),
            render(builder.snapshot(finalized = true)),
        )
    }

    @Test
    fun textOnlyIsSingleSegment() {
        val builder = AssistantSegmentBuilder()
        builder.onText("Hello ")
        builder.onText("world")
        assertEquals(listOf("T:Hello world"), render(builder.snapshot()))
    }
}
