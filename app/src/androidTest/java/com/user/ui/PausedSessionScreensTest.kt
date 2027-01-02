package com.user.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.user.R
import com.user.data.PrefsManager
import com.user.ui.tasks.ProjectDetailActivity
import com.user.ui.tasks.SessionDetailActivity
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** What the phone says about a paused session, as the server describes it. */
@RunWith(AndroidJUnit4::class)
class PausedSessionScreensTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = context.getSharedPreferences(PrefsManager.FILE, Context.MODE_PRIVATE)
    private val asked = CopyOnWriteArrayList<String>()
    private val server = MockWebServer()
    private var attempt = "failed"
    private var actions = ""
    private var explanation = "null"

    private val counts = """{"total":2,"pending":0,"running":0,"done":0,"failed":1,"cancelled":1}"""

    private fun body(path: String): String = when {
        path == "sessions/5/summary" ->
            """{"session_id":5,"name":"Run","status":"paused","task_progress":$counts,"recent_logs":[],
                "attempt_failure_explanation":$explanation,
                "orchestration_state":{"current_phase":"paused","attempt_status":"$attempt","is_terminal":false,
                "allowed_actions":["view_logs","view_timeline",$actions"stop_session"]}}"""
        path == "projects/1/status" ->
            """{"project_id":1,"project_name":"P","active_sessions":0,"recent_sessions":1,"tasks":$counts,
                "sessions":[{"id":5,"name":"Run","status":"paused","is_active":false}]}"""
        path == "projects/1/tasks" ->
            """{"project_id":1,"total":2,"tasks":[{"id":1,"project_id":1,"title":"A","status":"failed","created_at":""},
                {"id":2,"project_id":1,"title":"B","status":"cancelled","created_at":""}]}"""
        else -> "{}"
    }

    @Before
    fun connect() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().removePrefix("/api/v1/mobile/")
                asked += path
                return MockResponse().setBody(body(path))
            }
        }
        server.start()
        file.edit().clear().putBoolean("onboarding_completed", true)
            .putString("orchestrator_server_url", "http://localhost:${server.port}")
            .putString("orchestrator_api_key", "key").commit()
    }

    @After
    fun disconnect() {
        file.edit().clear().commit()
        server.shutdown()
    }

    private fun texts(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        view is TextView -> listOf(view.text.toString())
        else -> emptyList()
    }

    /** All visible texts, once [expected] is one of them. */
    private fun <T : Activity> shown(screen: Class<T>, expected: String, vararg extras: Pair<String, String>): List<String> {
        val intent = Intent(context, screen)
        extras.forEach { (key, value) -> intent.putExtra(key, value) }
        ActivityScenario.launch<T>(intent).use { scenario ->
            var found = emptyList<String>()
            repeat(200) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { found = texts(it.findViewById(android.R.id.content)) }
                if (expected in found) return found
                Thread.sleep(50)
            }
            error("Not shown: $expected. Shown: $found. Asked: $asked")
        }
    }

    private fun session(expected: String) =
        shown(SessionDetailActivity::class.java, expected, "session_id" to "5", "session_name" to "Run")

    @Test
    fun resumeIsNotAdvisedWhenTheServerRefusesIt() {
        explanation = "\"The Task reached its limit.\""
        val texts = session(context.getString(R.string.recovery_not_resumable_title))
        assertTrue("$texts", "The Task reached its limit." in texts)
        assertTrue("$texts", "Failed" in texts)
        assertTrue("$texts", "Tasks of the project: 1 failed • 1 cancelled" in texts)
        assertFalse("$texts", texts.any { it == "Active" || it.contains("Resume") })
    }

    @Test
    fun aPausedRunCanBeResumedAlthoughAnotherTaskFailed() {
        attempt = "cancelled"
        actions = "\"resume_session\","
        val texts = session(context.getString(R.string.recovery_resume_title))
        assertTrue("$texts", context.getString(R.string.resume_button_label) in texts)
        assertFalse("$texts", "Why the last attempt failed" in texts)
    }

    @Test
    fun theProjectNamesRecentSessionsAndTheCancelledTask() {
        val texts = shown(
            ProjectDetailActivity::class.java, "0/1 done • 1 cancelled",
            "project_id" to "1", "project_name" to "P"
        )
        assertTrue("$texts", "Recent sessions" in texts)
        assertTrue("$texts", "1 failed • 1 cancelled" in texts)
        assertFalse("$texts", "Active Sessions" in texts)
        // Nothing is asked for each Task or session.
        assertEquals(
            listOf("guidance/readiness", "status", "tasks", "tree").map { "projects/1/$it" },
            asked.sorted()
        )
    }
}
