package tedwester.convo.features.chat.data

import android.content.Context
import android.content.SharedPreferences

data class ApiPreferences(

    val requestTimeoutMinutes: Int = DEFAULT_REQUEST_TIMEOUT_MINUTES,

    val maxTokens: Int = DEFAULT_MAX_TOKENS,

    val providerSort: String? = null,

    val providerZdr: Boolean = false,

    val providerDenyDataCollection: Boolean = false,

    val showUsageLabel: Boolean = false,
) {
    companion object {
        const val DEFAULT_REQUEST_TIMEOUT_MINUTES = 5
        const val DEFAULT_MAX_TOKENS = 12_000
        const val MIN_REQUEST_TIMEOUT_MINUTES = 1
        const val MAX_REQUEST_TIMEOUT_MINUTES = 45
    }
}

class ApiPreferencesStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): ApiPreferences = ApiPreferences(
        requestTimeoutMinutes = prefs.getInt(
            KEY_REQUEST_TIMEOUT_MINUTES,
            ApiPreferences.DEFAULT_REQUEST_TIMEOUT_MINUTES,
        ).coerceIn(
            ApiPreferences.MIN_REQUEST_TIMEOUT_MINUTES,
            ApiPreferences.MAX_REQUEST_TIMEOUT_MINUTES,
        ),
        maxTokens = prefs.getInt(KEY_MAX_TOKENS, ApiPreferences.DEFAULT_MAX_TOKENS)
            .coerceAtLeast(1),
        providerSort = prefs.getString(KEY_PROVIDER_SORT, null)
            ?.takeIf { it in PROVIDER_SORTS },
        providerZdr = prefs.getBoolean(KEY_PROVIDER_ZDR, false),
        providerDenyDataCollection = prefs.getBoolean(KEY_PROVIDER_DENY_DATA, false),
        showUsageLabel = prefs.getBoolean(KEY_SHOW_USAGE, false),
    )

    fun save(value: ApiPreferences) {
        prefs.edit()
            .putInt(
                KEY_REQUEST_TIMEOUT_MINUTES,
                value.requestTimeoutMinutes.coerceIn(
                    ApiPreferences.MIN_REQUEST_TIMEOUT_MINUTES,
                    ApiPreferences.MAX_REQUEST_TIMEOUT_MINUTES,
                ),
            )
            .putInt(KEY_MAX_TOKENS, value.maxTokens.coerceAtLeast(1))
            .putString(
                KEY_PROVIDER_SORT,
                value.providerSort?.takeIf { it in PROVIDER_SORTS },
            )
            .putBoolean(KEY_PROVIDER_ZDR, value.providerZdr)
            .putBoolean(KEY_PROVIDER_DENY_DATA, value.providerDenyDataCollection)
            .putBoolean(KEY_SHOW_USAGE, value.showUsageLabel)
            .apply()
    }

    private companion object {
        const val PREFS = "convo_api_prefs"
        const val KEY_REQUEST_TIMEOUT_MINUTES = "request_timeout_minutes"
        const val KEY_MAX_TOKENS = "max_tokens"
        const val KEY_PROVIDER_SORT = "provider_sort"
        const val KEY_PROVIDER_ZDR = "provider_zdr"
        const val KEY_PROVIDER_DENY_DATA = "provider_deny_data_collection"
        const val KEY_SHOW_USAGE = "show_usage_label"
        val PROVIDER_SORTS = setOf("price", "throughput", "latency")
    }
}
