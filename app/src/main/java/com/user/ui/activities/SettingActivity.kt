package com.user.ui.activities

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.user.ClawMobileApplication
import com.user.R
import com.user.data.BackendSettings
import com.user.data.GatewayProviderStatus
import com.user.data.GatewaySettingsResolver
import com.user.data.PrefsManager
import com.user.databinding.ActivitySettingsBinding
import com.user.service.GatewayHealthChecker
import com.user.service.GatewayProviderStatusClient
import com.user.service.OrchestratorApiClient
import com.user.service.OrchestratorEndpoint
import com.user.service.Transport
import com.user.util.GatewaySettingsValidator
import com.user.util.ValidationResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Settings for the Gateway, Orchestrator and GitHub connections; each of them is optional. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: PrefsManager
    private val gatewayHealthChecker = GatewayHealthChecker()
    private val providerStatusClient = GatewayProviderStatusClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(com.user.R.string.main_menu_settings)

        prefs = PrefsManager(this)

        val gatewaySettings = BackendSettings.parseUrl(prefs.serverUrl)
        binding.gatewayHostInput.setText(gatewaySettings.host)
        binding.gatewayPortInput.setText(gatewaySettings.port.toString())
        binding.useHttpsSwitch.isChecked = gatewaySettings.useHttps
        binding.serverUrlInput.setText(gatewaySettings.baseUrl)

        binding.gatewayTokenInput.setText(prefs.gatewayToken)
        binding.githubTokenInput.setText(prefs.githubToken)
        binding.githubApiUrlInput.setText(prefs.githubApiUrl)
        binding.githubDefaultRepoInput.setText(prefs.githubDefaultRepo)

        // Load Orchestrator settings (optional)
        binding.orchestratorServerUrlInput.setText(prefs.orchestratorServerUrl)

        binding.orchestratorApiKeyInput.setText(prefs.orchestratorApiKey)
        // Always show Orchestrator section so users can configure it
        binding.orchestratorSection.visibility = android.view.View.VISIBLE

        binding.gatewayAlertsSwitch.isChecked = prefs.gatewayAlertsEnabled

        binding.orchestratorTestButton.setOnClickListener {
            withTransportPermission(orchestratorUrl()) { testOrchestratorConnection() }
        }
        binding.gatewayTestButton.setOnClickListener {
            val settings = readGatewaySettings() ?: return@setOnClickListener
            withTransportPermission(settings.baseUrl) { testGatewayConnection(settings) }
        }
        binding.providerStatusRefreshButton.setOnClickListener {
            val settings = readGatewaySettings(tokenRequired = false)
            withTransportPermission(settings?.baseUrl?.takeIf { settings.token.isNotBlank() }.orEmpty()) {
                refreshProviderStatus(settings)
            }
        }
        loadCachedProviderStatus()

        // Auto-test connection when URL field loses focus; asks nothing by itself
        binding.orchestratorServerUrlInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && binding.orchestratorServerUrlInput.text?.isNotBlank() == true) {
                testOrchestratorConnection()
            }
        }

        binding.saveButton.setOnClickListener { save() }

        if (prefs.credentialsLost) {
            AlertDialog.Builder(this)
                .setTitle(R.string.credentials_lost_title)
                .setMessage(R.string.credentials_lost_message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun orchestratorUrl() = binding.orchestratorServerUrlInput.text.toString().trim()

    private fun save() {
        val orchestratorUrl = orchestratorUrl()
        val orchestratorKey = binding.orchestratorApiKeyInput.text.toString().trim()
        val gatewayToken = binding.gatewayTokenInput.text.toString().trim()
        val githubApiUrl = binding.githubApiUrlInput.text.toString().trim().ifBlank { "https://api.github.com" }
        val githubToken = binding.githubTokenInput.text.toString().trim()

        val problems = GatewaySettingsValidator.orchestratorProblems(orchestratorUrl, orchestratorKey, gatewayToken)
        binding.orchestratorServerUrlInput.error = problems.url
        binding.orchestratorApiKeyInput.error = problems.key
        if (problems.url != null || problems.key != null) return

        val gateway = when (val result = validateGateway(tokenRequired = orchestratorUrl.isBlank())) {
            is ValidationResult.Valid -> result.settings
            is ValidationResult.Invalid -> return
            ValidationResult.NotUsed -> null
        }

        val used = listOf(
            gateway?.baseUrl?.takeIf { gatewayToken.isNotBlank() }.orEmpty(),
            orchestratorUrl,
            githubApiUrl.takeIf { githubToken.isNotBlank() }.orEmpty()
        )
        withTransportPermission(*used.toTypedArray()) {
            if (!prefs.saveCredentials(gatewayToken, orchestratorKey, githubToken)) {
                Toast.makeText(this, R.string.credentials_not_stored, Toast.LENGTH_LONG).show()
                return@withTransportPermission
            }
            gateway?.let { prefs.serverUrl = it.baseUrl }
            prefs.orchestratorServerUrl = orchestratorUrl
            prefs.githubApiUrl = githubApiUrl
            prefs.githubDefaultRepo = binding.githubDefaultRepoInput.text.toString().trim()
            prefs.gatewayAlertsEnabled = binding.gatewayAlertsSwitch.isChecked
            // A permission ends when its address is no longer used.
            prefs.unencryptedOrigins = prefs.unencryptedOrigins intersect unencryptedOrigins(used)

            Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_LONG).show()
            // At the first start no other screen is open behind this one.
            if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    private fun unencryptedOrigins(urls: List<String>): Set<String> =
        urls.mapNotNull { it.toHttpUrlOrNull() }
            .filter(Transport::needsPermission)
            .map(Transport::origin)
            .toSet()

    /** Runs [proceed] at once, or after the user allowed the unencrypted addresses in [urls]. */
    private fun withTransportPermission(vararg urls: String, proceed: () -> Unit) {
        val open = unencryptedOrigins(urls.toList()) - prefs.unencryptedOrigins
        if (open.isEmpty()) return proceed()
        AlertDialog.Builder(this)
            .setTitle(R.string.unencrypted_title)
            .setMessage(getString(R.string.unencrypted_message, open.joinToString("\n")))
            .setPositiveButton(R.string.unencrypted_allow) { _, _ ->
                prefs.unencryptedOrigins = prefs.unencryptedOrigins + open
                proceed()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun testOrchestratorConnection() {
        val orchestratorServerUrl = orchestratorUrl()
        val gatewayToken = binding.gatewayTokenInput.text.toString().trim()
        val orchestratorApiKey = binding.orchestratorApiKeyInput.text.toString().trim()
        val apiKeyToUse = orchestratorApiKey.ifEmpty { gatewayToken }

        if (orchestratorServerUrl.isBlank()) {
            showOrchestratorTestStatus(getString(R.string.settings_orchestrator_test_missing_url), false)
            return
        }

        if (apiKeyToUse.isBlank()) {
            showOrchestratorTestStatus(getString(R.string.settings_orchestrator_test_missing_key), false)
            return
        }

        binding.orchestratorTestButton.isEnabled = false
        showOrchestratorTestStatus(getString(R.string.settings_orchestrator_test_in_progress), neutral = true)

        val client = OrchestratorApiClient(
            OrchestratorEndpoint({ orchestratorServerUrl }, { apiKeyToUse })
        )

        CoroutineScope(Dispatchers.Main).launch {
            client.testConnection().onSuccess {
                showOrchestratorTestStatus(getString(R.string.settings_orchestrator_test_success), true)
            }.onFailure { error ->
                val message = error.message ?: getString(R.string.settings_orchestrator_test_failed)
                showOrchestratorTestStatus(message, false)
            }
            binding.orchestratorTestButton.isEnabled = true
        }
    }

    /** The entered Gateway, or null; an error is shown at its field. */
    private fun readGatewaySettings(tokenRequired: Boolean = true): BackendSettings? =
        (validateGateway(tokenRequired) as? ValidationResult.Valid)?.settings

    private fun validateGateway(tokenRequired: Boolean): ValidationResult {
        val result = GatewaySettingsValidator.validate(
            host = binding.gatewayHostInput.text?.toString().orEmpty(),
            portText = binding.gatewayPortInput.text?.toString().orEmpty(),
            token = binding.gatewayTokenInput.text?.toString().orEmpty(),
            useHttps = binding.useHttpsSwitch.isChecked,
            tokenRequired = tokenRequired
        )
        val invalid = result as? ValidationResult.Invalid
        binding.gatewayHostInput.error = invalid?.hostError
        binding.gatewayPortInput.error = invalid?.portError
        binding.gatewayTokenInput.error = invalid?.tokenError
        if (result is ValidationResult.Valid) binding.serverUrlInput.setText(result.settings.baseUrl)
        return result
    }

    private fun testGatewayConnection(settings: BackendSettings) {
        binding.gatewayTestButton.isEnabled = false
        showGatewayTestStatus("Testing Gateway connection...", neutral = true)

        CoroutineScope(Dispatchers.Main).launch {
            val result = gatewayHealthChecker.check(settings, settings.token)
            result.onSuccess {
                showGatewayTestStatus("Connected to Gateway successfully.", success = true)
            }.onFailure { error ->
                showGatewayTestStatus(error.message ?: "Could not connect to Gateway.", success = false)
            }
            binding.gatewayTestButton.isEnabled = true
        }
    }

    private fun loadCachedProviderStatus() {
        lifecycleScope.launch {
            val providers = withContext(Dispatchers.IO) {
                (application as ClawMobileApplication).providerStatusDao.getAll()
            }
            showProviderStatuses(providers)
        }
    }

    private fun refreshProviderStatus(settings: BackendSettings?) {
        val token = settings?.token.orEmpty()
        if (token.isBlank() && binding.orchestratorApiKeyInput.text?.toString()?.trim().isNullOrBlank()) {
            showProviderStatusMessage(getString(R.string.provider_status_missing_token), success = false)
            return
        }

        binding.providerStatusRefreshButton.isEnabled = false
        showProviderStatusMessage(getString(R.string.provider_status_refreshing), neutral = true)

        lifecycleScope.launch {
            val savedSources = GatewaySettingsResolver.resolveProviderStatusSources(this@SettingsActivity)
            val sources = (listOfNotNull(settings) + savedSources)
                .filter { it.token.isNotBlank() }
                .distinctBy { "${it.baseUrl}|${it.token}" }
            val result = providerStatusClient.fetchAny(sources)
            result.onSuccess { providers ->
                val cachedProviders = withContext(Dispatchers.IO) {
                    val dao = (application as ClawMobileApplication).providerStatusDao
                    dao.upsertAll(providers)
                    dao.deleteStale(System.currentTimeMillis() - PROVIDER_STATUS_STALE_MS)
                    dao.getAll()
                }
                showProviderStatuses(cachedProviders)
            }.onFailure { error ->
                showProviderStatusMessage(
                    error.message ?: getString(R.string.provider_status_failed),
                    success = false
                )
            }
            binding.providerStatusRefreshButton.isEnabled = true
        }
    }

    private fun showProviderStatuses(providers: List<GatewayProviderStatus>) {
        if (providers.isEmpty()) {
            showProviderStatusMessage(getString(R.string.provider_status_empty), neutral = true)
            return
        }

        binding.providerStatusSummary.visibility = View.VISIBLE
        binding.providerStatusSummary.text = resources.getQuantityString(
            R.plurals.provider_status_summary,
            providers.size,
            providers.size
        )
        binding.providerStatusSummary.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        binding.providerStatusList.visibility = View.VISIBLE
        binding.providerStatusList.text = providers.joinToString("\n\n") { provider ->
            val model = provider.activeModel ?: getString(R.string.provider_status_model_unknown)
            val latency = provider.lastLatencyMs?.let {
                getString(R.string.provider_status_latency_ms, it)
            } ?: getString(R.string.provider_status_latency_unknown)
            val checked = formatProviderCheckedAt(provider.lastCheckedAt)
            getString(
                R.string.provider_status_row,
                provider.displayName,
                provider.status,
                model,
                latency,
                checked
            )
        }
        binding.providerStatusList.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
    }

    private fun showProviderStatusMessage(
        message: String,
        success: Boolean? = null,
        neutral: Boolean = false
    ) {
        binding.providerStatusSummary.visibility = View.VISIBLE
        binding.providerStatusSummary.text = message
        val colorRes = when {
            neutral -> R.color.timestamp_text
            success == true -> R.color.status_completed
            else -> R.color.status_failed
        }
        binding.providerStatusSummary.setTextColor(ContextCompat.getColor(this, colorRes))
        binding.providerStatusList.visibility = View.GONE
    }

    private fun formatProviderCheckedAt(checkedAtMillis: Long): String {
        val elapsedMinutes = ((System.currentTimeMillis() - checkedAtMillis) / 60_000).coerceAtLeast(0)
        return when {
            elapsedMinutes == 0L -> getString(R.string.provider_status_checked_now)
            elapsedMinutes == 1L -> getString(R.string.provider_status_checked_one_minute)
            else -> getString(R.string.provider_status_checked_minutes, elapsedMinutes)
        }
    }

    private fun showGatewayTestStatus(message: String, success: Boolean? = null, neutral: Boolean = false) {
        binding.gatewayTestStatus.visibility = View.VISIBLE
        binding.gatewayTestStatus.text = message
        val colorRes = when {
            neutral -> R.color.timestamp_text
            success == true -> R.color.status_completed
            else -> R.color.status_failed
        }
        binding.gatewayTestStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun showOrchestratorTestStatus(message: String, success: Boolean? = null, neutral: Boolean = false) {
        binding.orchestratorTestStatus.visibility = View.VISIBLE
        binding.orchestratorTestStatus.text = message
        val colorRes = when {
            neutral -> R.color.timestamp_text
            success == true -> R.color.status_completed
            else -> R.color.status_failed
        }
        binding.orchestratorTestStatus.setTextColor(ContextCompat.getColor(this, colorRes))

        // Update MD3 connection status indicator (T021)
        when {
            neutral -> {
                binding.connectionStatusText.text = getString(R.string.connection_status_checking)
                binding.connectionStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                binding.connectionStatusIcon.setImageResource(android.R.drawable.presence_away)
            }
            success == true -> {
                binding.connectionStatusText.text = getString(R.string.connection_status_connected)
                binding.connectionStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
                binding.connectionStatusIcon.setImageResource(android.R.drawable.presence_online)
            }
            else -> {
                binding.connectionStatusText.text = getString(R.string.connection_status_disconnected)
                binding.connectionStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_failed))
                binding.connectionStatusIcon.setImageResource(android.R.drawable.presence_offline)
            }
        }
    }

    companion object {
        private const val PROVIDER_STATUS_STALE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
