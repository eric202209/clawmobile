package com.user.ui

import android.content.Context
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.user.R
import com.user.data.PrefsManager
import com.user.ui.tasks.TaskListActivity
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** What the Runs screen asks Orchestrator for, with many projects. */
@RunWith(AndroidJUnit4::class)
class TaskHubRequestsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = context.getSharedPreferences(PrefsManager.FILE, Context.MODE_PRIVATE)
    private val projects = 40
    private val asked = CopyOnWriteArrayList<String>()
    private val server = MockWebServer()
    private val opening = listOf("dashboard", "projects", "sessions?limit=50&offset=0")

    private fun task(id: Int, project: Int, title: String) =
        """{"id":$id,"project_id":$project,"title":"$title","status":"failed","priority":0,"created_at":"2027-01-01T00:00:00"}"""

    private fun body(path: String): String = when {
        path == "dashboard" ->
            """{"summary":{"projects":$projects,"sessions":{"total":0},"tasks":{"total":80,"failed":80}},"recent_activity":[]}"""
        path == "projects" -> (1..projects).joinToString(",", """{"projects":[""", "]}") {
            """{"id":$it,"name":"Project ${"%02d".format(it)}","active_sessions":0,""" +
                """"tasks":{"total":2,"pending":0,"running":0,"done":0,"failed":2,"cancelled":0}}"""
        }
        path == "projects/1/tasks" ->
            """{"project_id":1,"tasks":[${task(1, 1, "First")},${task(2, 1, "Second")}],"total":2}"""
        path.startsWith("tasks?search=needle") ->
            """{"tasks":[${task(79, 40, "A needle")}],"total":1}"""
        else -> """{"sessions":[]}"""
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

    /** Wait until the screen shows it, then a little longer for a request too many. */
    private fun ActivityScenario<TaskListActivity>.wait(what: String, shown: (TaskListActivity) -> Boolean) {
        var done = false
        repeat(200) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            onActivity { done = shown(it) }
            if (done) {
                Thread.sleep(300)
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                return
            }
            Thread.sleep(50)
        }
        error("Not shown: $what. Asked: $asked")
    }

    private fun TaskListActivity.rows() = findViewById<RecyclerView>(R.id.recyclerView).adapter?.itemCount

    @Test
    fun theNumberOfRequestsDoesNotDependOnTheNumberOfProjects() {
        ActivityScenario.launch(TaskListActivity::class.java).use { screen ->
            screen.wait("one header for each project") { it.rows() == projects && asked.size >= opening.size }
            assertEquals(opening, asked.sorted())
            screen.onActivity {
                assertEquals("80", it.findViewById<TextView>(R.id.totalTasksCount).text.toString())
            }

            // Opening a project asks for its Tasks, and only for those.
            asked.clear()
            screen.onActivity {
                it.findViewById<RecyclerView>(R.id.recyclerView)
                    .findViewHolderForAdapterPosition(0)!!.itemView.performClick()
            }
            screen.wait("its two Tasks") { it.rows() == projects + 2 }
            assertEquals(listOf("projects/1/tasks"), asked.toList())

            // A search asks once for all projects, after the last letter.
            asked.clear()
            screen.onActivity {
                val field = it.findViewById<EditText>(R.id.searchInput)
                "needle".indices.forEach { end -> field.setText("needle".take(end + 1)) }
            }
            screen.wait("the project of the match") { it.rows() == 1 }
            assertEquals(listOf("tasks?search=needle&page=1&per_page=200"), asked.toList())

            // Without it, what was loaded is still there.
            asked.clear()
            screen.onActivity { it.findViewById<EditText>(R.id.searchInput).setText("") }
            screen.wait("the list as before") { it.rows() == projects + 2 }
            assertEquals(emptyList<String>(), asked.toList())

            // Coming back refreshes the same three, and the Tasks of the opened project.
            screen.moveToState(Lifecycle.State.STARTED)
            screen.moveToState(Lifecycle.State.RESUMED)
            screen.wait("the refresh") { asked.size >= 4 }
            assertEquals((opening + "projects/1/tasks").sorted(), asked.sorted())
        }
    }
}
