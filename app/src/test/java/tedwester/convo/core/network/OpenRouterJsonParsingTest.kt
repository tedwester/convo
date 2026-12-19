package tedwester.convo.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterJsonParsingTest {

    @Test
    fun midStreamErrorChunkIsSurfaced() {
        val data = """{"id":"gen-abc","object":"chat.completion.chunk","created":1,"model":"openai/gpt-4o","provider":"openai","error":{"code":502,"message":"Provider disconnected unexpectedly","metadata":{"error_type":"provider_unavailable"}},"choices":[{"index":0,"delta":{"content":""},"finish_reason":"error"}]}"""
        val delta = parseStreamDelta(data)
        assertNotNull(delta)
        assertEquals("Provider disconnected unexpectedly", delta!!.error?.message)
        assertEquals(502, delta.error?.code)
        assertEquals("provider_unavailable", delta.error?.errorType)
        assertEquals("gen-abc", delta.error?.generationId)
    }

    @Test
    fun usageChunkIsParsed() {
        val data = """{"id":"gen-abc","choices":[{"index":0,"delta":{"content":"","role":"assistant"},"finish_reason":"stop","native_finish_reason":"stop"}],"usage":{"prompt_tokens":194,"completion_tokens":12,"total_tokens":206,"cost":0.0012,"completion_tokens_details":{"reasoning_tokens":5},"prompt_tokens_details":{"cached_tokens":100,"cache_write_tokens":0},"server_tool_use_details":{"tool_calls_requested":1,"tool_calls_executed":1,"web_search_requests":1}}}"""
        val delta = parseStreamDelta(data)
        assertNotNull(delta)
        val usage = delta!!.usage
        assertEquals(194, usage?.promptTokens)
        assertEquals(12, usage?.completionTokens)
        assertEquals(206, usage?.totalTokens)
        assertEquals(0.0012, usage?.costUsd)
        assertEquals(5, usage?.reasoningTokens)
        assertEquals(100, usage?.cachedTokens)
        assertEquals(1, usage?.webSearchRequests)
        assertEquals("stop", delta.finishReason)
    }

    @Test
    fun reasoningSummaryDetailsAreKept() {
        val data = """{"choices":[{"index":0,"delta":{"reasoning_details":[{"type":"reasoning.summary","summary":"The user wants a summary.","index":0}]},"finish_reason":null}]}"""
        val delta = parseStreamDelta(data)
        assertEquals("The user wants a summary.", delta?.reasoning)
    }

    @Test
    fun lengthFinishReasonIsCaptured() {
        val data = """{"choices":[{"index":0,"delta":{"content":""},"finish_reason":"length"}]}"""
        val delta = parseStreamDelta(data)
        assertNotNull(delta)
        assertEquals("length", delta!!.finishReason)
        assertNull(delta.content)
    }

    @Test
    fun apiExceptionCarriesTypeLimitSourceAndRetryAfter() {
        val body = """{"error":{"code":402,"message":"In flight budget","metadata":{"limit_source":"openrouter_in_flight_budget"}}}"""
        val exception = parseApiException(body, code = 402, retryAfterSeconds = 7L, generationId = "gen-1")
        assertEquals("In flight budget", exception.message)
        assertEquals(402, exception.code)
        assertEquals("openrouter_in_flight_budget", exception.limitSource)
        assertEquals(7L, exception.retryAfterSeconds)
        assertEquals("gen-1", exception.generationId)
        assertTrue(exception.isRetryable)
    }

    @Test
    fun refusalsBecomeContent() {
        val data = """{"choices":[{"index":0,"delta":{"refusal":"I can't help with that."},"finish_reason":"stop"}]}"""
        val delta = parseStreamDelta(data)
        assertEquals("I can't help with that.", delta?.content)
    }
}
