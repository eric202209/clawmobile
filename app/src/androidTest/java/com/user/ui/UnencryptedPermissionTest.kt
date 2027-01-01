package com.user.ui

import android.app.Activity
import android.content.Context
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.user.R
import com.user.data.PrefsManager
import com.user.ui.activities.SettingsActivity
import com.user.ui.tasks.TaskListActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real screens with the settings file of an earlier version. */
@RunWith(AndroidJUnit4::class)
class UnencryptedPermissionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = context.getSharedPreferences(PrefsManager.FILE, Context.MODE_PRIVATE)
    private val address = "http://box.invalid:8080"
    private val prefs get() = PrefsManager(context)

    @Before
    fun settingsOfAnEarlierVersion() {
        clear()
        file.edit().putBoolean("onboarding_completed", true)
            .putString("orchestrator_server_url", address)
            .putString("orchestrator_api_key", "key").commit()
    }

    @After
    fun clear() {
        file.edit().clear().commit()
    }

    @Test
    fun theAppAsksWhenItOpensAndOnlyOnce() {
        ActivityScenario.launch(TaskListActivity::class.java).use {
            assertEquals(emptySet<String>(), prefs.unencryptedOrigins)
            onView(withText(R.string.unencrypted_allow)).inRoot(isDialog()).perform(click())
            assertEquals(setOf(address), prefs.unencryptedOrigins)
        }
        ActivityScenario.launch(TaskListActivity::class.java).use {
            onView(withText(R.string.unencrypted_allow)).check(doesNotExist())
        }
    }

    @Test
    fun cancelAllowsNothing() {
        ActivityScenario.launch(TaskListActivity::class.java).use {
            onView(withText(android.R.string.cancel)).inRoot(isDialog()).perform(click())
            assertEquals(emptySet<String>(), prefs.unencryptedOrigins)
        }
    }

    @Test
    fun aSaveThatCannotBeDoneShowsTheFieldThatStopsIt() {
        file.edit().putString("gateway_token", "token").commit()
        ActivityScenario.launch<Activity>(
            android.content.Intent(context, SettingsActivity::class.java)
        ).use { scenario ->
            scenario.onActivity { it.findViewById<EditText>(R.id.gatewayHostInput).setText("") }
            onView(withId(R.id.saveButton)).perform(scrollTo(), click())
            scenario.onActivity { assertTrue(it.findViewById<EditText>(R.id.gatewayHostInput).isFocused) }
            assertEquals(emptySet<String>(), prefs.unencryptedOrigins)
        }
    }
}
