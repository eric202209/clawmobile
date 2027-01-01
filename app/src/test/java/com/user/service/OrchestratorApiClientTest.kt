package com.user.service

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The requests Orchestrator's `/api/v1/mobile` routes accept, and its errors. */
class OrchestratorApiClientTest {

    private val server = MockWebServer()
    private lateinit var client: OrchestratorApiClient

    @Before
    fun setUp() {
        server.start()
        client = OrchestratorApiClient(OrchestratorEndpoint({ server.url("/").toString() }, { "key" }))
    }

    @After
    fun tearDown() = server.shutdown()

    private fun answer(body: String = "{}", code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun RecordedRequest.json(): JsonObject = JsonParser().parse(body.readUtf8()).asJsonObject

    private fun <T> Result<T>.error(): String = exceptionOrNull()?.message.orEmpty()

    @Test
    fun acceptNamesTheAttemptThatWasShown() = runTest {
        answer()
        assertTrue(client.submitWorkspaceReview("7", "promote", null, 41).isSuccess)

        val request = server.takeRequest()
        assertEquals("POST /api/v1/mobile/tasks/7/review HTTP/1.1", request.requestLine)
        assertEquals("key", request.getHeader("X-OpenClaw-API-Key"))
        val body = request.json()
        assertEquals("promote", body.get("action").asString)
        assertEquals(41, body.get("task_execution_id").asInt)
        assertTrue("an absent note is not sent", !body.has("note"))
    }

    @Test
    fun textWithLineBreaksQuotesAndBackslashesArrivesUnchanged() = runTest {
        val text = "first line\nC:\\temp \"quoted\"\tend"
        repeat(4) { answer() }
        client.submitWorkspaceReview("7", "request_changes", text, 41)
        client.replyToIntervention("3", 5, text)
        client.submitOperatorFeedback("3", text)
        client.rejectTaskChangeSet("7", 41, text)

        assertEquals(text, server.takeRequest().json().get("note").asString)
        assertEquals(text, server.takeRequest().json().get("reply").asString)
        assertEquals(text, server.takeRequest().json().get("feedback").asString)
        assertEquals(text, server.takeRequest().json().get("note").asString)
    }

    @Test
    fun aFailureCarriesTheReasonOfTheServer() = runTest {
        answer("""{"detail":"A review note is required when requesting changes"}""", 400)
        answer("""{"detail":{"code":"PROJECT_BUSY","message":"Another run is active"}}""", 409)
        answer("""{"detail":[{"loc":["body","name"],"msg":"Field required"}]}""", 422)
        answer("""{"detail":{"category":"project_retired","detail":"Project 4 is retired"}}""", 409)
        answer("<html>Bad gateway</html>", 502)

        assertEquals(
            "A review note is required when requesting changes (400)",
            client.submitWorkspaceReview("7", "request_changes").error()
        )
        assertEquals("Another run is active (409)", client.retryTask("7").error())
        assertEquals("Field required (422)", client.pauseSession("3").error())
        assertEquals("Project 4 is retired (409)", client.startSession(4, "n").error())
        assertEquals("Could not stop session 3. (502)", client.stopSession("3").error())
    }

    @Test
    fun aRejectedKeyIsNamedByTheConnectionTest() = runTest {
        answer("""{"detail":"Invalid or missing mobile gateway API key"}""", 401)
        assertEquals("Invalid or missing mobile gateway API key (401)", client.testConnection().error())
    }

    @Test
    fun retryContinuesRequestedChangesOnlyWhenAsked() = runTest {
        repeat(2) { answer("""{"task_id":7,"session_id":9}""") }
        assertEquals(9, client.retryTask("7").getOrThrow().sessionId)
        client.retryTask("7", continueRequestedChanges = true, sourceTaskExecutionId = 40)

        assertEquals(0L, server.takeRequest().bodySize)
        val body = server.takeRequest().json()
        assertEquals("request_changes", body.get("retry_intent").asString)
        assertEquals(40, body.get("source_task_execution_id").asInt)
    }

    @Test
    fun aMissingTaskIsNotRetriedOnAnotherRoute() = runTest {
        answer("""{"detail":"Task not found"}""", 404)
        assertEquals("Task not found (404)", client.retryTask("7").error())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun stopAsksOnceAndWithoutForce() = runTest {
        answer("""{"status":"stopped","session_id":3}""")
        assertEquals("stopped", client.stopSession("3").getOrThrow().status)
        assertEquals("/api/v1/mobile/sessions/3/stop", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun startCreatesTheSessionForTheChosenTaskAndStartsIt() = runTest {
        answer("""{"session_id":12,"status":"pending","name":"n"}""")
        answer("""{"session_id":12,"status":"started","message":"started"}""")
        assertEquals("started", client.startSession(2, "n", 7).getOrThrow().status)

        val create = server.takeRequest()
        assertEquals("/api/v1/mobile/sessions", create.path)
        assertEquals(7, create.json().get("task_id").asInt)
        assertEquals("/api/v1/mobile/sessions/12/start", server.takeRequest().path)
    }

    @Test
    fun aSessionThatWasCreatedButNotStartedIsReportedAsSuch() = runTest {
        answer("""{"session_id":12,"status":"pending"}""")
        answer("""{"detail":"Session is not startable"}""", 400)
        assertEquals(
            "Session 12 was created but not started. Session is not startable (400)",
            client.startSession(2, "n").error()
        )
    }

    @Test
    fun missingCheckpointsAreAnEmptyList() = runTest {
        answer("""{"detail":"none"}""", 404)
        assertEquals(0, client.getSessionCheckpoints("3").getOrThrow().totalCount)
    }

    @Test
    fun filtersAndNamesAreEncoded() = runTest {
        repeat(2) { answer("""{"sessions":[]}""") }
        client.listSessions(status = "awaiting_input", projectId = null, limit = 5, offset = 10)
        client.deleteCheckpoint("3", "a b?c")
        assertEquals("/api/v1/mobile/sessions?status=awaiting_input&limit=5&offset=10", server.takeRequest().path)
        assertEquals("/api/v1/mobile/sessions/3/checkpoints/a%20b%3Fc", server.takeRequest().path)
    }

    @Test
    fun everyFormOfTheServerAddressReachesTheMobileApi() = runTest {
        for (suffix in listOf("", "/api/v1", "/api/v1/mobile", "/mobile")) {
            answer()
            val base = server.url("/").toString().trimEnd('/') + suffix
            OrchestratorApiClient(OrchestratorEndpoint({ base }, { "key" })).testConnection()
            assertEquals("/api/v1/mobile/dashboard", server.takeRequest().path)
        }
        val invalid = OrchestratorApiClient(OrchestratorEndpoint({ "not an address" }, { "key" }))
        assertTrue(invalid.testConnection().isFailure)
    }

    @Test
    fun aSearchReadsEveryPageOnce() = runTest {
        fun page(ids: IntRange) = ids.joinToString(",", """{"tasks":[""", """],"total":201}""") {
            """{"id":$it,"project_id":3,"title":"t","status":"done","created_at":""}"""
        }
        answer(page(1..200))
        answer(page(200..201)) // One moved to the next page meanwhile.
        val found = client.searchTasks("50% & more").getOrThrow()
        assertEquals((1..201).map { it.toString() }, found.map { it.taskId })
        assertEquals("3", found.first().projectId)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/api/v1/mobile/tasks", url.encodedPath)
        assertEquals("50% & more", url.queryParameter("search"))
        assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("page"))
    }

    @Test
    fun aFailedSearchIsNotAnEmptyOne() = runTest {
        answer("""{"detail":"Not now"}""", 503)
        assertTrue(client.searchTasks("x").error().contains("Not now"))
    }

    @Test
    fun projectsCarryTheirCounts() = runTest {
        answer("""{"projects":[{"id":1,"name":"a","active_sessions":2,"tasks":{"total":3,"failed":1}},{"id":2,"name":"b"}]}""")
        val (new, old) = client.getProjects().getOrThrow()
        assertEquals(listOf(3, 1, 2), listOf(new.tasks?.total, new.tasks?.failed, new.activeSessions))
        assertEquals(null, old.tasks)
    }
}
