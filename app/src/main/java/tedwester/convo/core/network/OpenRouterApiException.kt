package tedwester.convo.core.network

class OpenRouterApiException(
    message: String,
    val code: Int? = null,
    cause: Throwable? = null,
    val errorType: String? = null,
    val generationId: String? = null,
    val retryAfterSeconds: Long? = null,
    val limitSource: String? = null,
) : Exception(message, cause) {

    val isRetryable: Boolean
        get() = code == 429 || code == 502 || code == 503 || code == 529 ||
            (code == 402 && limitSource == "openrouter_in_flight_budget")
}
