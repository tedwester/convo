package tedwester.convo.features.chat.data

import android.content.Context
import android.content.SharedPreferences
import tedwester.convo.features.chat.model.ReasoningEffort
import tedwester.convo.features.chat.model.ReasoningPreferences

class ReasoningPreferencesStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(modelId: String, defaultEnabled: Boolean = true): ReasoningPreferences {
        if (modelId.isBlank()) return ReasoningPreferences.Default
        val prefix = keyPrefix(modelId)
        if (!prefs.contains("${prefix}_enabled")) {
            return ReasoningPreferences.Default.copy(enabled = defaultEnabled)
        }
        return ReasoningPreferences(
            enabled = prefs.getBoolean("${prefix}_enabled", true),
            effort = ReasoningEffort.fromApiValue(
                prefs.getString("${prefix}_effort", ReasoningEffort.Medium.apiValue),
            ),
            streamThinking = prefs.getBoolean("${prefix}_stream", true),
            reasoningTokenBudget = prefs.getInt("${prefix}_token_budget", 0)
                .takeIf { it > 0 },
        )
    }

    fun save(modelId: String, prefsValue: ReasoningPreferences) {
        if (modelId.isBlank()) return
        val prefix = keyPrefix(modelId)
        prefs.edit()
            .putBoolean("${prefix}_enabled", prefsValue.enabled)
            .putString("${prefix}_effort", prefsValue.effort.apiValue)
            .putBoolean("${prefix}_stream", prefsValue.streamThinking)
            .putInt("${prefix}_token_budget", prefsValue.reasoningTokenBudget ?: 0)
            .apply()
    }

    private fun keyPrefix(modelId: String): String = "model_$modelId"

    private companion object {
        const val PREFS = "convo_reasoning_prefs"
    }
}
