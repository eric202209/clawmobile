package com.user.data

import android.content.Context
import com.user.BuildConfig
import com.user.service.Transport

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val credentials = CredentialStore.get(context)

    companion object {
        const val FILE = "openclaw_prefs"
        private const val GATEWAY_TOKEN = "gateway_token"
        private const val ORCHESTRATOR_API_KEY = "orchestrator_api_key"
        private const val GITHUB_TOKEN = "github_token"
        val CREDENTIALS = listOf(GATEWAY_TOKEN, ORCHESTRATOR_API_KEY, GITHUB_TOKEN)
        private const val KEY_PINNED_PROJECT_IDS = "pinned_project_ids"
        private const val KEY_RECENT_INPUT_HISTORY = "recent_input_history"
        private const val MAX_RECENT_INPUTS = 24
    }

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean("onboarding_completed", false)
        set(value) = prefs.edit().putBoolean("onboarding_completed", value).apply()

    // The default comes from local.properties
    var serverUrl: String
        get() = prefs.getString("server_url", BuildConfig.DEFAULT_SERVER_URL)
            ?: BuildConfig.DEFAULT_SERVER_URL
        set(value) = prefs.edit().putString("server_url", value).apply()

    // ── Credentials, stored encrypted ─────────────────────────
    val gatewayToken: String get() = credential(GATEWAY_TOKEN)
    val orchestratorApiKey: String get() = credential(ORCHESTRATOR_API_KEY)
    val githubToken: String get() = credential(GITHUB_TOKEN)

    /** Falls back to the unencrypted value of an earlier version that could not be moved yet. */
    private fun credential(name: String): String =
        credentials.get(name).ifEmpty { prefs.getString(name, "") ?: "" }

    /** False if this phone could not encrypt one of them. */
    fun saveCredentials(gatewayToken: String, orchestratorApiKey: String, githubToken: String): Boolean {
        val values = listOf(gatewayToken, orchestratorApiKey, githubToken)
        val stored = CREDENTIALS.zip(values).all { (name, value) ->
            credentials.set(name, value).also { if (it) prefs.edit().remove(name).apply() }
        }
        if (stored) credentials.lost = false
        return stored
    }

    /** Stored credentials could not be decrypted any more and have to be entered again. */
    val credentialsLost: Boolean get() = credentials.lost

    /** Servers the user allowed to be reached without encryption, see [com.user.service.Transport]. */
    var unencryptedOrigins: Set<String>
        get() = prefs.getStringSet("unencrypted_origins", emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("unencrypted_origins", value).apply()

    /** Saved addresses without permission. An earlier version stored them and did not ask. */
    val originsToAllow: Set<String>
        get() = Transport.unencryptedOrigins(
            listOf(
                serverUrl.takeIf { gatewayToken.isNotBlank() }.orEmpty(),
                orchestratorServerUrl,
                githubApiUrl.takeIf { githubToken.isNotBlank() }.orEmpty()
            )
        ) - unencryptedOrigins

    // ── GitHub Integration ───────────────────────────────────
    var githubApiUrl: String
        get() = prefs.getString("github_api_url", "https://api.github.com") ?: "https://api.github.com"
        set(value) = prefs.edit().putString("github_api_url", value).apply()

    var githubDefaultRepo: String
        get() = prefs.getString("github_default_repo", "") ?: ""
        set(value) = prefs.edit().putString("github_default_repo", value).apply()

    // ── Orchestrator Integration ──────────────────────────────
    var orchestratorServerUrl: String
        get() = prefs.getString("orchestrator_server_url", "") ?: ""
        set(value) = prefs.edit().putString("orchestrator_server_url", value).apply()

    // Check if Orchestrator is configured
    fun isOrchestratorConfigured(): Boolean {
        return orchestratorServerUrl.isNotEmpty() &&
            (orchestratorApiKey.isNotEmpty() || gatewayToken.isNotEmpty())
    }

    fun getPinnedProjectIds(): Set<String> =
        prefs.getStringSet(KEY_PINNED_PROJECT_IDS, emptySet()) ?: emptySet()

    fun isProjectPinned(projectId: String): Boolean = getPinnedProjectIds().contains(projectId)

    fun togglePinnedProject(projectId: String): Boolean {
        val updated = getPinnedProjectIds().toMutableSet()
        val pinned = if (updated.contains(projectId)) {
            updated.remove(projectId)
            false
        } else {
            updated.add(projectId)
            true
        }
        prefs.edit().putStringSet(KEY_PINNED_PROJECT_IDS, updated).apply()
        return pinned
    }

    fun getRecentInputHistory(): List<String> {
        val raw = prefs.getString(KEY_RECENT_INPUT_HISTORY, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    fun saveRecentInputHistory(history: List<String>) {
        val trimmed = history
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeLast(MAX_RECENT_INPUTS)
        prefs.edit().putString(KEY_RECENT_INPUT_HISTORY, trimmed.joinToString("\n")).apply()
    }

    // ── Phase 2.4: Gateway Alerts ────────────────────────────────
    var gatewayAlertsEnabled: Boolean
        get() = prefs.getBoolean("gateway_alerts_enabled", false)
        set(value) = prefs.edit().putBoolean("gateway_alerts_enabled", value).apply()

    var lastGatewayHealthy: Boolean
        get() = prefs.getBoolean("last_gateway_healthy", true)
        set(value) = prefs.edit().putBoolean("last_gateway_healthy", value).apply()

    // ── Intervention Polling ──────────────────────────────────
    var lastKnownInterventionSessionIds: Set<Int>
        get() = (prefs.getStringSet("last_known_intervention_session_ids", emptySet()) ?: emptySet())
            .mapNotNull { it.toIntOrNull() }.toSet()
        set(value) = prefs.edit().putStringSet("last_known_intervention_session_ids", value.map { it.toString() }.toSet()).apply()
}
