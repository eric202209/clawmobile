package com.user.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.ProviderException

class CredentialStoreTest {
    private val file = FakePreferences()
    private val legacy = FakePreferences()
    private val cipher = FakeCipher()
    private fun store() = CredentialStore(file, cipher)

    @Test
    fun theFileNeverContainsTheValue() {
        assertTrue(store().set("gateway_token", "secret-token"))
        assertFalse(file.values.values.any { it.toString().contains("secret-token") })
        assertEquals("secret-token", store().get("gateway_token"))
    }

    @Test
    fun anEarlierPlaintextValueIsMovedAndRemoved() {
        legacy.values["gateway_token"] = "old"
        store().moveFrom(legacy, "gateway_token")
        assertNull(legacy.values["gateway_token"])
        assertEquals("old", store().get("gateway_token"))
    }

    @Test
    fun anInterruptedMoveIsCompletedWithoutReplacingTheNewerValue() {
        store().set("gateway_token", "new")
        legacy.values["gateway_token"] = "old"
        store().moveFrom(legacy, "gateway_token")
        assertNull(legacy.values["gateway_token"])
        assertEquals("new", store().get("gateway_token"))
    }

    @Test
    fun plaintextStaysWhenItCannotBeEncrypted() {
        legacy.values["gateway_token"] = "old"
        cipher.unavailable = true
        store().moveFrom(legacy, "gateway_token")
        assertEquals("old", legacy.values["gateway_token"])
        assertTrue(file.values.isEmpty())

        cipher.unavailable = false
        store().moveFrom(legacy, "gateway_token")
        assertNull(legacy.values["gateway_token"])
    }

    @Test
    fun aValueThatCannotBeEncryptedIsNotStored() {
        cipher.unavailable = true
        assertFalse(store().set("gateway_token", "x"))
        assertTrue(file.values.isEmpty())
    }

    @Test
    fun aLostKeyRemovesTheValueAndAsksForANewOne() {
        store().set("gateway_token", "x")
        cipher.key++
        val store = store()
        assertEquals("", store.get("gateway_token"))
        assertFalse(store.has("gateway_token"))
        assertTrue(store.lost)
        assertTrue(store.set("gateway_token", "y"))
        assertEquals("y", store().get("gateway_token"))
    }

    @Test
    fun aKeystoreThatDoesNotAnswerNowLosesNothing() {
        store().set("gateway_token", "x")
        cipher.unavailable = true
        val store = store()
        assertEquals("", store.get("gateway_token"))
        assertTrue(store.has("gateway_token"))
        assertFalse(store.lost)
        assertTrue(store.set("gateway_token", ""))
        cipher.unavailable = false
        assertEquals("x", store.get("gateway_token"))
    }

    @Test
    fun valuesCannotBeSwapped() {
        store().set("gateway_token", "x")
        file.values["github_token"] = file.values["gateway_token"]
        assertEquals("", store().get("github_token"))
    }

    @Test
    fun anEmptyValueRemovesTheCredential() {
        val store = store()
        store.set("gateway_token", "x")
        assertTrue(store.set("gateway_token", ""))
        assertFalse(store.has("gateway_token"))
        assertEquals("", store.get("gateway_token"))
    }

    private class FakeCipher : CredentialCipher {
        var key = 1
        var unavailable = false

        override fun encrypt(name: String, value: String): String {
            if (unavailable) throw ProviderException("busy")
            return "$key|$name|${value.reversed()}"
        }

        override fun decrypt(name: String, stored: String): String {
            if (unavailable) throw ProviderException("busy")
            val (usedKey, usedName, value) = stored.split("|", limit = 3)
            if (usedKey != key.toString() || usedName != name) throw CredentialLostException()
            return value.reversed()
        }
    }
}

internal class FakePreferences : SharedPreferences {
    val values = HashMap<String, Any?>()

    override fun getAll() = values
    override fun contains(key: String) = key in values
    override fun getString(key: String, default: String?) = values[key] as String? ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as Boolean? ?: default
    override fun getInt(key: String, default: Int) = throw UnsupportedOperationException()
    override fun getLong(key: String, default: Long) = throw UnsupportedOperationException()
    override fun getFloat(key: String, default: Float) = throw UnsupportedOperationException()
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, default: Set<String>?) = values[key] as Set<String>? ?: default
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit() = object : SharedPreferences.Editor {
        private val changes = ArrayList<() -> Unit>()
        private fun later(change: () -> Unit) = apply { changes += change }

        override fun putString(key: String, value: String?) = later { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = later { values[key] = value }
        override fun remove(key: String) = later { values.remove(key) }
        override fun putStringSet(key: String, value: Set<String>?) = later { values[key] = value }
        override fun putInt(key: String, value: Int) = throw UnsupportedOperationException()
        override fun putLong(key: String, value: Long) = throw UnsupportedOperationException()
        override fun putFloat(key: String, value: Float) = throw UnsupportedOperationException()
        override fun clear() = throw UnsupportedOperationException()
        override fun apply() { commit() }
        override fun commit(): Boolean {
            changes.forEach { it() }
            return true
        }
    }
}
