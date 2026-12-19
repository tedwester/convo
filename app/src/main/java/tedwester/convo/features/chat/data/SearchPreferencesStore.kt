package tedwester.convo.features.chat.data

import android.content.Context
import android.content.SharedPreferences

data class SearchPreferences(

    val persistAfterPrompt: Boolean = true,

    val maxResults: Int = DEFAULT_MAX_RESULTS,

    val maxToolCalls: Int = DEFAULT_MAX_TOOL_CALLS,
) {
    companion object {
        const val DEFAULT_MAX_RESULTS = 5
        const val DEFAULT_MAX_TOOL_CALLS = 10
    }
}

class SearchPreferencesStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): SearchPreferences = SearchPreferences(
        persistAfterPrompt = prefs.getBoolean(KEY_PERSIST, true),
        maxResults = prefs.getInt(KEY_MAX_RESULTS, SearchPreferences.DEFAULT_MAX_RESULTS)
            .coerceIn(1, 25),
        maxToolCalls = prefs.getInt(
            KEY_MAX_TOOL_CALLS,
            SearchPreferences.DEFAULT_MAX_TOOL_CALLS,
        ).coerceIn(1, 30),
    )

    fun save(value: SearchPreferences) {
        prefs.edit()
            .putBoolean(KEY_PERSIST, value.persistAfterPrompt)
            .putInt(KEY_MAX_RESULTS, value.maxResults.coerceIn(1, 25))
            .putInt(KEY_MAX_TOOL_CALLS, value.maxToolCalls.coerceIn(1, 30))
            .apply()
    }

    private companion object {
        const val PREFS = "convo_search_prefs"
        const val KEY_PERSIST = "persist_after_prompt"
        const val KEY_MAX_RESULTS = "max_results"
        const val KEY_MAX_TOOL_CALLS = "max_tool_calls"
    }
}
