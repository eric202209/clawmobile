package com.user.ui

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.user.R
import com.user.data.PrefsManager

/** Runs [allowed] at once, or after the user allowed the unencrypted [origins]. */
fun AppCompatActivity.askForUnencrypted(prefs: PrefsManager, origins: Set<String>, allowed: () -> Unit) {
    val open = origins - prefs.unencryptedOrigins
    if (open.isEmpty()) return allowed()
    AlertDialog.Builder(this)
        .setTitle(R.string.unencrypted_title)
        .setMessage(getString(R.string.unencrypted_message, open.joinToString("\n")))
        .setPositiveButton(R.string.unencrypted_allow) { _, _ ->
            prefs.unencryptedOrigins = prefs.unencryptedOrigins + open
            allowed()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

/** Asks when the app opens with a saved address that has no permission yet; [allowed] runs only after that. */
fun AppCompatActivity.askForSavedAddresses(prefs: PrefsManager, allowed: () -> Unit) {
    val origins = prefs.originsToAllow
    if (origins.isNotEmpty()) askForUnencrypted(prefs, origins, allowed)
}
