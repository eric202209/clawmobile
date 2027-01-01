package com.user.service

import android.content.Context
import android.util.Base64
import android.util.Log
import com.user.data.CredentialStore
import com.user.data.LegacyCredentials
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Security
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import org.bouncycastle.jce.provider.BouncyCastleProvider

/**
 * Manages Ed25519 keys for device identification and gateway authentication.
 * Uses BouncyCastle, because the Android Keystore signs with Ed25519 only on new
 * versions. The Keystore protects the stored private key instead.
 */
class Ed25519Manager(context: Context) : DeviceIdentity {

    private val prefs = context.getSharedPreferences("ed25519_prefs", Context.MODE_PRIVATE)
    private val credentials = CredentialStore.get(context)
    private val keyPair: KeyPair = loadOrGenerate()

    companion object {
        private const val TAG = "Ed25519Manager"
        private val bcProvider = BouncyCastleProvider()

        init {
            // Ensure BouncyCastle is registered and preferred for our operations
            Security.removeProvider("BC")
            Security.addProvider(bcProvider)
        }
    }

    override val publicKeyBase64url: String
        get() {
            val spki = keyPair.public.encoded
            // Ed25519 raw public key is the last 32 bytes of the SPKI encoding.
            val raw = if (spki.size >= 32) spki.takeLast(32).toByteArray() else spki
            return Base64.encodeToString(
                raw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
        }

    override val deviceId: String
        get() {
            val spki = keyPair.public.encoded
            val raw = if (spki.size >= 32) spki.takeLast(32).toByteArray() else spki
            val digest = MessageDigest.getInstance("SHA-256").digest(raw)
            return digest.joinToString("") { "%02x".format(it) }
        }

    fun sign(payload: String): String {
        val sig = try {
            // Explicitly use BouncyCastle for signing
            Signature.getInstance("Ed25519", bcProvider)
        } catch (e: Exception) {
            try {
                Signature.getInstance("EdDSA", bcProvider)
            } catch (e2: Exception) {
                Signature.getInstance("Ed25519")
            }
        }.apply {
            initSign(keyPair.private)
            update(payload.toByteArray(Charsets.UTF_8))
        }
        return Base64.encodeToString(
            sig.sign(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    override fun buildSignature(signedAt: Long, credential: String, nonce: String): String {
        val scopes = "operator.admin,operator.approvals,operator.pairing,operator.read,operator.write"
        val payload = listOf(
            "v2", deviceId, "gateway-client", "backend",
            "operator", scopes, signedAt.toString(), credential, nonce
        ).joinToString("|")
        return sign(payload)
    }

    private fun loadOrGenerate(): KeyPair {
        val savedPriv = credentials.get(LegacyCredentials.DEVICE_KEY)
            .ifEmpty { prefs.getString("priv", "") ?: "" }
        val savedPub = prefs.getString("pub", null)
        if (savedPriv.isEmpty() && credentials.has(LegacyCredentials.DEVICE_KEY)) {
            // The Keystore does not answer now. Keep the paired identity for the next start.
            return generate()
        }
        if (savedPriv.isNotEmpty() && savedPub != null) {
            return try {
                val f = KeyFactory.getInstance("Ed25519", bcProvider)
                KeyPair(
                    f.generatePublic(X509EncodedKeySpec(Base64.decode(savedPub, Base64.DEFAULT))),
                    f.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(savedPriv, Base64.DEFAULT)))
                )
            } catch (e: Exception) {
                Log.w(TAG, "Saved keys invalid or incompatible, generating new ones")
                generateAndSave()
            }
        }
        return generateAndSave()
    }

    private fun generate(): KeyPair =
        KeyPairGenerator.getInstance("Ed25519", bcProvider).generateKeyPair()

    /** If the private key cannot be encrypted, the identity lasts only until the app ends. */
    private fun generateAndSave(): KeyPair {
        val pair = generate()
        val private = Base64.encodeToString(pair.private.encoded, Base64.DEFAULT)
        if (credentials.set(LegacyCredentials.DEVICE_KEY, private)) {
            prefs.edit()
                .remove("priv")
                .putString("pub", Base64.encodeToString(pair.public.encoded, Base64.DEFAULT))
                .apply()
        }
        return pair
    }
}
