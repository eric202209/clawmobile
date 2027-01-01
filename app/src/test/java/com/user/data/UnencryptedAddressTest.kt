package com.user.data

import android.content.Context
import android.content.ContextWrapper
import com.user.service.OrchestratorApiClient
import com.user.service.Transport
import com.user.service.UnencryptedConnectionException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The permission for saved http addresses, from the stored settings to the request. */
class UnencryptedAddressTest {
    private val file = FakePreferences()
    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) =
            if (name == PrefsManager.FILE) file else FakePreferences()
    }

    /** What the app reads from the same file after a start. */
    private fun start() = PrefsManager(context).also { prefs ->
        Transport.unencryptedAllowed = { it in prefs.unencryptedOrigins }
    }

    /** The settings as an earlier version left them; it had no permissions. */
    private fun savedByEarlierVersion(address: String) {
        file.values["orchestrator_server_url"] = address
        file.values["orchestrator_api_key"] = "key"
    }

    private fun refused(prefs: PrefsManager) =
        runBlocking { OrchestratorApiClient(prefs).testConnection() }
            .exceptionOrNull()?.cause is UnencryptedConnectionException

    @After
    fun reset() {
        Transport.unencryptedAllowed = { false }
    }

    @Test
    fun anAddressOfAnEarlierVersionIsAskedForAndNotAllowedSilently() {
        savedByEarlierVersion("http://box.invalid:8080")
        val prefs = start()
        assertEquals(setOf("http://box.invalid:8080"), prefs.originsToAllow)
        assertTrue(refused(prefs))
        assertEquals(emptySet<String>(), prefs.unencryptedOrigins)
    }

    @Test
    fun aPermissionWorksAtOnceAndAfterARestart() {
        savedByEarlierVersion("http://box.invalid:8080")
        val prefs = start()
        prefs.unencryptedOrigins += prefs.originsToAllow
        assertFalse(refused(prefs))

        val restarted = start()
        assertEquals(emptySet<String>(), restarted.originsToAllow)
        assertFalse(refused(restarted))
    }

    @Test
    fun oneServerNeedsOnePermissionHoweverItIsWritten() {
        file.values["unencrypted_origins"] = setOf("http://box.invalid:8080")
        for (address in listOf(
            "http://box.invalid:8080/", " http://BOX.invalid:8080 ", "HTTP://box.invalid:8080",
            "http://box.invalid:8080/api/v1", "http://box.invalid:8080/mobile/"
        )) {
            savedByEarlierVersion(address)
            val prefs = start()
            assertEquals(address, emptySet<String>(), prefs.originsToAllow)
            assertFalse(address, refused(prefs))
        }
        file.values["unencrypted_origins"] = setOf("http://box.invalid")
        savedByEarlierVersion("http://box.invalid:80")
        assertEquals(emptySet<String>(), start().originsToAllow)
    }

    @Test
    fun anotherServerNeedsItsOwnPermission() {
        file.values["unencrypted_origins"] = setOf("http://box.invalid:8080")
        for (address in listOf("http://box.invalid:9090", "http://other.invalid:8080")) {
            savedByEarlierVersion(address)
            val prefs = start()
            assertEquals(setOf(address), prefs.originsToAllow)
            assertTrue(address, refused(prefs))
        }
    }

    @Test
    fun onlyAddressesInUseAreAskedFor() {
        savedByEarlierVersion("https://box.invalid")
        file.values["server_url"] = "http://gateway.invalid:18789"
        assertEquals(emptySet<String>(), start().originsToAllow)
        file.values["gateway_token"] = "token"
        assertEquals(setOf("http://gateway.invalid:18789"), start().originsToAllow)
    }
}
