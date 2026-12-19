package tedwester.convo.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tedwester.convo.core.network.model.ReasoningRequest

class ReasoningAndSearchParserTest {

    @Test
    fun reasoningMaxTokensReplacesEffort() {
        val json = ReasoningRequest(effort = "high", exclude = false, maxTokens = 2000).toJson()
        assertEquals(2000, json.optInt("max_tokens"))
        assertFalse(json.has("effort"))
        assertEquals(false, json.optBoolean("exclude"))
    }

    @Test
    fun reasoningEffortModeOmitsMaxTokens() {
        val json = ReasoningRequest(effort = "medium", exclude = true).toJson()
        assertEquals("medium", json.optString("effort"))
        assertFalse(json.has("max_tokens"))
        assertEquals(true, json.optBoolean("exclude"))
    }

    @Test
    fun webSearchToolCallAndCitationAreParsed() {
        val parser = WebSearchStreamParser()
        val toolChunk = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"openrouter:web_search","arguments":"{\"query\":\"current weather\"}"}}]},"finish_reason":null}]}"""
        parser.parseChunk(toolChunk)
        val citationChunk = """{"choices":[{"delta":{"annotations":[{"type":"url_citation","url_citation":{"url":"https://example.com/a","title":"Example A","content":"Snippet"}}]},"finish_reason":null}]}"""
        val steps = parser.parseChunk(citationChunk) ?: parser.currentSteps()
        assertEquals(1, steps.size)
        assertEquals("current weather", steps[0].query)
        assertEquals(1, steps[0].citations.size)
        assertEquals("https://example.com/a", steps[0].citations[0].url)
        assertEquals("Example A", steps[0].citations[0].title)
        assertTrue(steps[0].citations[0].description.contains("Snippet"))
    }
}
