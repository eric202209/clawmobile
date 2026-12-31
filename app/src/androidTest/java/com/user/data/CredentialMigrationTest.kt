package com.user.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/** The real Android Keystore and the files of an earlier version. */
@RunWith(AndroidJUnit4::class)
class CredentialMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = context.getSharedPreferences("credentials_test", Context.MODE_PRIVATE)
    private val prefs get() = context.getSharedPreferences(PrefsManager.FILE, Context.MODE_PRIVATE)
    private val device get() = context.getSharedPreferences("ed25519_prefs", Context.MODE_PRIVATE)
    private val dataStore = File(context.filesDir, "datastore/settings.preferences_pb")

    @Before
    @After
    fun clear() {
        file.edit().clear().commit()
        prefs.edit().clear().commit()
        device.edit().clear().commit()
        dataStore.delete()
    }

    @Test
    fun theFilesOfAnEarlierVersionLoseTheirCredentialsAndKeepTheRest() {
        prefs.edit().putString("gateway_token", "g-secret").putString("orchestrator_api_key", "o-secret")
            .putString("github_token", "h-secret").putString("server_url", "https://box:1").commit()
        device.edit().putString("priv", "p-secret").putString("pub", "public").commit()
        dataStore.parentFile!!.mkdirs()
        dataStore.writeText("g-secret")

        val store = CredentialStore(file, KeystoreCipher())
        LegacyCredentials.move(context, store)

        val read = CredentialStore(file, KeystoreCipher())
        assertEquals("g-secret", read.get("gateway_token"))
        assertEquals("o-secret", read.get("orchestrator_api_key"))
        assertEquals("h-secret", read.get("github_token"))
        assertEquals("p-secret", read.get(LegacyCredentials.DEVICE_KEY))
        assertEquals(mapOf("server_url" to "https://box:1"), prefs.all)
        assertEquals(mapOf("pub" to "public"), device.all)
        assertFalse(dataStore.exists())
        assertFalse(file.all.values.any { it.toString().contains("secret") })
    }

    @Test
    fun aDeletedKeystoreKeyAsksForTheCredentialAgain() {
        assertTrue(CredentialStore(file, KeystoreCipher()).set("gateway_token", "x"))
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("clawmobile_credentials")

        val store = CredentialStore(file, KeystoreCipher())
        assertEquals("", store.get("gateway_token"))
        assertTrue(store.lost)
        assertTrue(store.set("gateway_token", "y"))
        assertEquals("y", CredentialStore(file, KeystoreCipher()).get("gateway_token"))
    }

    @Test
    fun theDatabaseCopyOfTheGithubTokenIsRemoved() {
        val db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java).build()
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "INSERT INTO git_connections (id, platform, apiUrl, token, createdAt, updatedAt) " +
                "VALUES ('github_default', 'GITHUB', 'u', 'secret', 0, 0)"
        )
        LegacyCredentials.clearDatabaseCopy(db)
        sql.query("SELECT COUNT(*) FROM git_connections").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
        db.close()
    }
}
