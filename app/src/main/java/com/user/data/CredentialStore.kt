package com.user.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts one credential. The name is bound to the result, so values cannot be swapped. */
interface CredentialCipher {
    fun encrypt(name: String, value: String): String

    /** Throws [CredentialLostException] if the value can never be read again. */
    fun decrypt(name: String, stored: String): String
}

class CredentialLostException(cause: Throwable? = null) : Exception(cause)

/** AES-GCM with a key that the Android Keystore keeps outside the app's files. */
class KeystoreCipher : CredentialCipher {
    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    override fun encrypt(name: String, value: String): String {
        val cipher = try {
            encryptCipher()
        } catch (e: InvalidKeyException) {
            replaceKey()
        } catch (e: UnrecoverableKeyException) {
            replaceKey()
        }
        cipher.updateAAD(name.toByteArray())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray())
        return Base64.getEncoder().encodeToString(sealed)
    }

    override fun decrypt(name: String, stored: String): String {
        val key = existingKey() ?: throw CredentialLostException()
        return try {
            val sealed = Base64.getDecoder().decode(stored)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV_BYTES))
            cipher.updateAAD(name.toByteArray())
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES))
        } catch (e: IllegalArgumentException) {
            throw CredentialLostException(e)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw CredentialLostException(e)
        } catch (e: AEADBadTagException) {
            throw CredentialLostException(e)
        }
    }

    private fun encryptCipher(): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey()) }

    /** The key is unusable, and with it all that it encrypted. */
    private fun replaceKey(): Cipher {
        keyStore.deleteEntry(ALIAS)
        return encryptCipher()
    }

    private fun existingKey(): SecretKey? = keyStore.getKey(ALIAS, null) as SecretKey?

    private fun newKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()

    private companion object {
        const val ALIAS = "clawmobile_credentials"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/**
 * The only place where the app keeps keys and tokens.
 *
 * The file is excluded from backup: the key that decrypts it never leaves the phone.
 */
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: CredentialCipher
) {
    // Background work and screens read the keys for every request.
    private val opened = HashMap<String, String>()

    /** The credential, or "" if there is none or it cannot be read. */
    @Synchronized
    fun get(name: String): String {
        opened[name]?.let { return it }
        val stored = prefs.getString(name, null) ?: return ""
        return try {
            cipher.decrypt(name, stored).also { opened[name] = it }
        } catch (e: CredentialLostException) {
            Log.w(TAG, "$name can no longer be decrypted and has to be entered again")
            prefs.edit().remove(name).putBoolean(LOST, true).commit()
            ""
        } catch (e: Exception) {
            Log.w(TAG, "$name cannot be read now: ${e.javaClass.simpleName}")
            ""
        }
    }

    /** False if the value could not be stored encrypted; it is then not stored at all. */
    @Synchronized
    fun set(name: String, value: String): Boolean {
        if (value.isEmpty()) {
            // Settings shows a value that cannot be read now as empty; do not erase it.
            if (get(name).isEmpty() && has(name)) return true
            opened.remove(name)
            return prefs.edit().remove(name).commit()
        }
        if (prefs.contains(name) && get(name) == value) return true
        return try {
            val stored = cipher.encrypt(name, value)
            check(cipher.decrypt(name, stored) == value)
            prefs.edit().putString(name, stored).commit().also { if (it) opened[name] = value }
        } catch (e: Exception) {
            Log.w(TAG, "$name cannot be stored: ${e.javaClass.simpleName}")
            false
        }
    }

    fun has(name: String): Boolean = prefs.contains(name)

    /** Take over a value that an earlier version stored unencrypted, then remove it there. */
    fun moveFrom(legacy: SharedPreferences, legacyKey: String, name: String = legacyKey) {
        val plain = legacy.getString(legacyKey, null) ?: return
        if (get(name).isNotEmpty() || set(name, plain)) legacy.edit().remove(legacyKey).commit()
    }

    /** Set when a stored credential could not be recovered, until new ones are saved. */
    var lost: Boolean
        get() = prefs.getBoolean(LOST, false)
        set(value) = prefs.edit().putBoolean(LOST, value).apply()

    companion object {
        private const val TAG = "CredentialStore"
        private const val LOST = "credentials_lost"

        /** Named in res/xml/backup_rules.xml and data_extraction_rules.xml. */
        private const val FILE = "credentials"

        @Volatile
        private var instance: CredentialStore? = null

        fun get(context: Context): CredentialStore = instance ?: synchronized(this) {
            instance ?: CredentialStore(
                context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE),
                KeystoreCipher()
            ).also { instance = it }
        }
    }
}
