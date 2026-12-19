package tedwester.convo.features.chat.model

sealed interface AssistantSegment {
    data class Text(val text: String) : AssistantSegment

    data class Search(val steps: List<WebSearchStep>) : AssistantSegment
}

internal fun List<AssistantSegment>.withSearchesFinalized(): List<AssistantSegment> =
    map { segment ->
        when (segment) {
            is AssistantSegment.Text -> segment
            is AssistantSegment.Search -> AssistantSegment.Search(
                segment.steps.map { it.copy(isSearching = false) },
            )
        }
    }

internal fun List<AssistantSegment>.hasVisibleSearch(): Boolean =
    any { segment ->
        segment is AssistantSegment.Search && segment.steps.any { step ->
            step.isSearching || step.query.isNotBlank() || step.citations.isNotEmpty()
        }
    }

internal class AssistantSegmentBuilder {
    private val finished = mutableListOf<AssistantSegment>()
    private val openText = StringBuilder()
    private var openSearch: List<WebSearchStep>? = null
    private var sealedSearchStepCount = 0

    val hasOpenSearch: Boolean
        get() = openSearch != null

    fun onText(chunk: String) {
        if (chunk.isEmpty()) return
        openSearch?.let { steps ->
            finished.add(AssistantSegment.Search(steps))
            sealedSearchStepCount += steps.size
            openSearch = null
        }
        openText.append(chunk)
    }

    fun onSearchSteps(allSteps: List<WebSearchStep>) {
        val roundSteps = allSteps.drop(sealedSearchStepCount)
        if (openSearch == null) {
            if (roundSteps.isEmpty()) {
                refreshSealedSearch(allSteps)
                return
            }
            flushOpenText()
        }
        if (roundSteps.isNotEmpty()) {
            openSearch = roundSteps
        }
    }

    fun snapshot(finalized: Boolean = false): List<AssistantSegment> {
        val segments = mutableListOf<AssistantSegment>()
        segments.addAll(finished)
        if (openText.isNotBlank()) {
            segments.add(AssistantSegment.Text(openText.toString()))
        }
        openSearch?.let { steps ->
            if (steps.isNotEmpty()) {
                segments.add(AssistantSegment.Search(steps))
            }
        }
        return if (finalized) segments.withSearchesFinalized() else segments
    }

    private fun flushOpenText() {
        if (openText.isNotBlank()) {
            finished.add(AssistantSegment.Text(openText.toString()))
        }
        openText.setLength(0)
    }

    private fun refreshSealedSearch(allSteps: List<WebSearchStep>) {
        val index = finished.indexOfLast { it is AssistantSegment.Search }
        if (index < 0) return
        val sealed = finished[index] as AssistantSegment.Search
        val start = (sealedSearchStepCount - sealed.steps.size).coerceAtLeast(0)
        val refreshed = allSteps.drop(start).take(sealed.steps.size)
        if (refreshed.isNotEmpty() && refreshed != sealed.steps) {
            finished[index] = AssistantSegment.Search(refreshed)
        }
    }
}
