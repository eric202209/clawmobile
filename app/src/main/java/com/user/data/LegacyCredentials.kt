package com.user.data

import android.content.Context
import java.io.File

/**
 * Removes the unencrypted credentials of earlier versions.
 *
 * Runs at every start, because a restored backup can bring them back. A value
 * that cannot be encrypted stays where it is and is tried again.
 */
object LegacyCredentials {
    fun move(context: Context, store: CredentialStore = CredentialStore.get(context)) {
        val prefs = context.getSharedPreferences(PrefsManager.FILE, Context.MODE_PRIVATE)
        PrefsManager.CREDENTIALS.forEach { store.moveFrom(prefs, it) }
        store.moveFrom(
            context.getSharedPreferences("ed25519_prefs", Context.MODE_PRIVATE),
            "priv",
            DEVICE_KEY
        )
        // Only a second copy of the Gateway address and token.
        File(context.filesDir, "datastore/settings.preferences_pb").delete()
    }

    /** The table held a second copy of the GitHub token. */
    fun clearDatabaseCopy(database: ChatDatabase) {
        val db = database.openHelper.writableDatabase
        val rows = db.query("SELECT COUNT(*) FROM git_connections").use { it.moveToFirst(); it.getInt(0) }
        if (rows == 0) return
        // A query runs only when its result is read, and in a transaction all
        // statements use the same connection.
        db.beginTransaction()
        try {
            db.query("PRAGMA secure_delete=ON").use { it.moveToFirst() }
            db.execSQL("DELETE FROM git_connections")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }

    const val DEVICE_KEY = "device_private_key"
}
