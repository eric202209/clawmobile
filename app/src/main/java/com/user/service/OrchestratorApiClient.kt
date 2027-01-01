package com.user.service

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import com.user.data.DashboardResponse
import com.user.data.ExecutionFailureSummaryResponse
import com.user.data.HumanGuidanceConflict
import com.user.data.HumanGuidanceConflictListResponse
import com.user.data.HumanGuidanceEntry
import com.user.data.HumanGuidanceListResponse
import com.user.data.HumanGuidanceReadiness
import com.user.data.HumanGuidanceRendered
import com.user.data.InterventionListResponse
import com.user.data.InterventionRequest
import com.user.data.MobileCheckpointListResponse
import com.user.data.MobileProjectsResponse
import com.user.data.MobileSessionActionResponse
import com.user.data.MobileSessionListItem
import com.user.data.MobileSessionSummaryResponse
import com.user.data.MobileSessionsListResponse
import com.user.data.MobileTaskActionResponse
import com.user.data.MobileTaskDetailResponse
import com.user.data.OrchestTask
import com.user.data.OrchestTaskResponse
import com.user.data.OrchestratorApiResponse
import com.user.data.PrefsManager
import com.user.data.Project
import com.user.data.ProjectStatusResponse
import com.user.data.ProjectTasksResponse
import com.user.data.ProjectTreeResponse
import com.user.data.ReplanResponse
import com.user.data.TaskChangeSetResponse
import com.user.data.TaskSearchResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Client for the Orchestrator `/api/v1/mobile` API.
 *
 * Every call returns a [Result]; a failure carries the reason the server gave.
 *
 * Required configuration:
 * - server URL: Base URL of Orchestrator backend (e.g., http://xxx.xx.x.x:8080)
 * - API key: the shared mobile key from the Orchestrator settings
 */
class OrchestratorApiClient(private val endpoint: OrchestratorEndpoint) {
    constructor(prefs: PrefsManager) : this(OrchestratorEndpoint(prefs))

    private companion object {
        private const val TAG = "OrchestratorApiClient"
        private val JSON = "application/json".toMediaType()

        // Stop, Start and Accept answer only when the work is done.
        private const val ACTION_TIMEOUT_SECONDS = 120L

        // The most the server gives in one page.
        private const val SEARCH_PAGE_SIZE = 200
    }

    private val client = Transport.client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val actionClient = client.newBuilder()
        .readTimeout(ACTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

    // ── Request handling ──────────────────────────────────────────

    /**
     * Send one request and hand the response body to [parse].
     *
     * [label] completes the sentence "Could not … ." for a failure without a
     * reason from the server.
     */
    private suspend fun <T> send(
        label: String,
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: Map<String, Any?>? = null,
        parse: (String) -> T
    ): Result<T> = withContext(Dispatchers.IO) {
        try {
            val payload = when {
                body != null -> gson.toJson(body.filterValues { it != null }).toRequestBody(JSON)
                method == "POST" -> ByteArray(0).toRequestBody(null)
                else -> null
            }
            val request = endpoint.request(path, query).method(method, payload).build()
            val http = if (method == "GET") client else actionClient
            http.newCall(request).execute().use { response ->
                Log.d(TAG, "$method $path -> ${response.code}")
                val text = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    Result.success(parse(text))
                } else {
                    val reason = readApiError(text)
                        ?: redirectTarget(response)?.let { "The server redirects to $it. Enter that address in Settings." }
                        ?: "Could not $label."
                    Result.failure(OrchestratorApiException(response.code, "$reason (${response.code})"))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "$method $path failed: ${e.message}")
            val reason = when (e) {
                is UnencryptedConnectionException -> e.message.orEmpty()
                is SSLException ->
                    "No secure connection: the server does not use https, or its certificate is not valid for this address."
                is SocketTimeoutException -> "Request timed out. Check if Orchestrator is reachable."
                is IOException -> "Unable to reach Orchestrator. Check the server URL, network, and backend status."
                else -> e.message.orEmpty()
            }
            Result.failure(Exception("Could not $label. $reason".trim(), e))
        }
    }

    private fun redirectTarget(response: Response): String? =
        response.header("Location")?.takeIf { response.isRedirect }
            ?.let { response.request.url.resolve(it) }
            ?.let(Transport::origin)

    private suspend inline fun <reified T> get(
        label: String,
        path: String,
        query: Map<String, Any?> = emptyMap()
    ): Result<T> = send(label, "GET", path, query) { parseJson(it, T::class.java) }

    private suspend inline fun <reified T> post(
        label: String,
        path: String,
        body: Map<String, Any?>? = null
    ): Result<T> = send(label, "POST", path, body = body) { parseJson(it, T::class.java) }

    private fun <T> parseJson(text: String, type: Class<T>): T =
        gson.fromJson(text, type) ?: throw IllegalStateException("Empty response")

    /** The server's `detail`: a sentence, an object with a code, or validation errors. */
    private fun readApiError(errorBody: String): String? = runCatching {
        val json = gson.fromJson(errorBody, JsonObject::class.java) ?: return null
        listOf("detail", "error", "message").firstNotNullOfOrNull { describe(json.get(it)) }
    }.getOrNull()

    private fun describe(element: JsonElement?): String? = when {
        element == null || element.isJsonNull -> null
        element.isJsonPrimitive -> element.asString.takeIf { it.isNotBlank() }
        element.isJsonArray -> element.asJsonArray.mapNotNull { describe(it) }
            .joinToString("; ").takeIf { it.isNotBlank() }
        else -> listOf("message", "msg", "detail", "reason", "code")
            .firstNotNullOfOrNull { describe(element.asJsonObject.get(it)) }
    }

    // ── Dashboard and projects ────────────────────────────────────

    /**
     * Fetch full dashboard payload including recent activity.
     */
    suspend fun getDashboard(): Result<DashboardResponse> =
        send("load the Orchestrator dashboard", "GET", "dashboard") { text ->
            parseJson(text, DashboardResponse::class.java).also {
                checkNotNull(it.summary) { "Dashboard response did not include summary data." }
            }
        }

    suspend fun getProjects(): Result<List<Project>> =
        send("load the projects", "GET", "projects") { text ->
            runCatching { gson.fromJson(text, MobileProjectsResponse::class.java) }
                .getOrNull()?.projects
                ?: run {
                    val type = object : TypeToken<OrchestratorApiResponse<List<Project>>>() {}.type
                    val wrapped = gson.fromJson<OrchestratorApiResponse<List<Project>>>(text, type)
                    wrapped.data?.takeIf { wrapped.success }
                        ?: error(wrapped.error ?: "Projects response was missing usable data.")
                }
        }

    suspend fun getProjectTasks(projectId: String): Result<List<OrchestTask>> =
        get<ProjectTasksResponse>("load the Tasks of project $projectId", "projects/$projectId/tasks")
            .map { response -> response.tasks.map { it.toOrchestTask() } }

    /** All Tasks whose title or description contains [text], from every project. */
    suspend fun searchTasks(text: String): Result<List<OrchestTask>> {
        val found = mutableListOf<OrchestTask>()
        var page = 1
        while (true) {
            val response = get<TaskSearchResponse>(
                "search the Tasks", "tasks",
                mapOf("search" to text, "page" to page, "per_page" to SEARCH_PAGE_SIZE)
            ).getOrElse { return Result.failure(it) }
            found += response.tasks.map { it.toOrchestTask() }
            if (response.tasks.isEmpty() || page * SEARCH_PAGE_SIZE >= response.total) break
            page++
        }
        return Result.success(found.distinctBy { it.taskId })
    }

    private fun OrchestTaskResponse.toOrchestTask(): OrchestTask {
        return OrchestTask(
            taskId = this.id.toString(),
            title = this.title,
            description = this.description,
            status = this.status?.lowercase() ?: "unknown",
            projectId = this.projectId.toString(),
            sessionId = this.latestSessionId?.toString(),
            sessionName = this.latestSessionName,
            sessionStatus = this.latestSessionStatus,
            hasActiveSession = this.hasActiveSession,
            isLiveAttempt = this.isLiveAttempt,
            createdAt = this.createdAt,
            updatedAt = this.updatedAt ?: this.createdAt,
            priority = this.priority,
            sequenceIndex = this.sequenceIndex,
            sequenceTotal = this.sequenceTotal,
            workspaceStatus = this.workspaceStatus,
            promotionNote = this.promotionNote,
            promotedAt = this.promotedAt,
        )
    }

    /**
     * Get project status including task counts - called by mobile app for project progress display
     */
    suspend fun getProjectStatus(projectId: String): Result<ProjectStatusResponse> =
        send("load the status of project $projectId", "GET", "projects/$projectId/status") { text ->
            val parsed = parseJson(text, ProjectStatusResponse::class.java)
            check(parsed.projectId.isNotBlank()) { "The response was missing project_id." }
            parsed.copy(
                projectName = parsed.projectName.ifBlank { "Project" },
                sessions = parsed.sessions.filter { it.id != 0 || it.name.isNotBlank() || it.status.isNotBlank() }
            )
        }

    /**
     * Fetch a compact file tree for a project.
     */
    suspend fun getProjectTree(projectId: String): Result<ProjectTreeResponse> =
        get("load the files of project $projectId", "projects/$projectId/tree")

    // ── Sessions ──────────────────────────────────────────────────

    suspend fun getSessionSummary(sessionId: String): Result<MobileSessionSummaryResponse> =
        get("load session $sessionId", "sessions/$sessionId/summary")

    suspend fun listSessions(
        status: String? = null,
        projectId: String? = null,
        limit: Int = 50,
        offset: Int = 0
    ): Result<List<MobileSessionListItem>> =
        get<MobileSessionsListResponse>(
            "load the sessions",
            "sessions",
            mapOf("status" to status, "project_id" to projectId, "limit" to limit, "offset" to offset)
        ).map { it.sessions }

    suspend fun getSessionCheckpoints(sessionId: String): Result<MobileCheckpointListResponse> {
        val result = get<MobileCheckpointListResponse>(
            "load the checkpoints of session $sessionId",
            "sessions/$sessionId/checkpoints"
        )
        val missing = (result.exceptionOrNull() as? OrchestratorApiException)?.code == 404
        return if (missing) {
            Result.success(MobileCheckpointListResponse(sessionId = sessionId.toIntOrNull() ?: 0))
        } else {
            result
        }
    }

    /**
     * Create a session and start it. The server keeps a session that could not
     * be started, so the failure says that it exists.
     */
    suspend fun startSession(projectId: Int, name: String, taskId: Int? = null): Result<MobileSessionActionResponse> {
        val created = post<MobileSessionActionResponse>(
            "create the session",
            "sessions",
            mapOf("project_id" to projectId, "name" to name, "task_id" to taskId)
        ).getOrElse { return Result.failure(it) }
        return post<MobileSessionActionResponse>("start the session", "sessions/${created.sessionId}/start").fold(
            onSuccess = { Result.success(created.copy(status = it.status, message = it.message)) },
            onFailure = {
                Result.failure(
                    Exception("Session ${created.sessionId} was created but not started. ${it.message}", it)
                )
            }
        )
    }

    suspend fun pauseSession(sessionId: String): Result<MobileSessionActionResponse> =
        post("pause session $sessionId", "sessions/$sessionId/pause")

    suspend fun resumeSession(sessionId: String): Result<MobileSessionActionResponse> =
        post("resume session $sessionId", "sessions/$sessionId/resume")

    suspend fun stopSession(sessionId: String): Result<MobileSessionActionResponse> =
        post("stop session $sessionId", "sessions/$sessionId/stop")

    suspend fun loadCheckpoint(sessionId: String, checkpointName: String): Result<MobileSessionActionResponse> =
        post(
            "load the checkpoint",
            "sessions/$sessionId/checkpoint/load",
            mapOf("checkpoint_name" to checkpointName)
        )

    suspend fun deleteCheckpoint(sessionId: String, checkpointName: String): Result<Unit> =
        send("delete the checkpoint", "DELETE", "sessions/$sessionId/checkpoints/$checkpointName") { }

    // ── Tasks and review ──────────────────────────────────────────

    suspend fun getTaskDetail(taskId: String): Result<MobileTaskDetailResponse> =
        get("load Task $taskId", "tasks/$taskId")

    /**
     * Run a Task again. A Task that was sent back continues from its changes
     * only when that is asked for with [continueRequestedChanges].
     */
    suspend fun retryTask(
        taskId: String,
        continueRequestedChanges: Boolean = false,
        sourceTaskExecutionId: Int? = null
    ): Result<MobileTaskActionResponse> =
        post(
            "retry Task $taskId",
            "tasks/$taskId/retry",
            if (continueRequestedChanges) {
                mapOf(
                    "retry_intent" to "request_changes",
                    "source_task_execution_id" to sourceTaskExecutionId
                )
            } else {
                null
            }
        )

    suspend fun getLatestTaskChangeSet(taskId: String): Result<TaskChangeSetResponse> =
        get("load the changes of Task $taskId", "tasks/$taskId/change-set")

    /**
     * Accept ("promote") or send back ("request_changes") the changes of the
     * attempt that was shown. The server refuses to accept without that attempt.
     */
    suspend fun submitWorkspaceReview(
        taskId: String,
        action: String,
        note: String? = null,
        taskExecutionId: Int? = null
    ): Result<Unit> =
        send(
            "submit the review",
            "POST",
            "tasks/$taskId/review",
            body = mapOf("action" to action, "note" to note, "task_execution_id" to taskExecutionId)
        ) { }

    suspend fun rejectTaskChangeSet(taskId: String, taskExecutionId: Int, note: String? = null): Result<Unit> =
        send(
            "reject the changes of Task $taskId",
            "POST",
            "tasks/$taskId/change-set/reject",
            body = mapOf("task_execution_id" to taskExecutionId, "note" to note)
        ) { }

    // ── Interventions ─────────────────────────────────────────────

    suspend fun listInterventions(sessionId: String, status: String? = null): Result<InterventionListResponse> =
        get("load the questions of session $sessionId", "sessions/$sessionId/interventions", mapOf("status" to status))

    suspend fun replyToIntervention(sessionId: String, interventionId: Int, reply: String): Result<InterventionRequest> =
        post("send the reply", "sessions/$sessionId/interventions/$interventionId/reply", mapOf("reply" to reply))

    suspend fun approveIntervention(sessionId: String, interventionId: Int): Result<InterventionRequest> =
        post("approve the request", "sessions/$sessionId/interventions/$interventionId/approve")

    suspend fun denyIntervention(sessionId: String, interventionId: Int, reason: String? = null): Result<InterventionRequest> =
        post("deny the request", "sessions/$sessionId/interventions/$interventionId/deny", mapOf("reason" to reason))

    // ── Replan Flow ───────────────────────────────────────────────

    suspend fun getFailureSummary(sessionId: String): Result<ExecutionFailureSummaryResponse> =
        get("load the failure summary of session $sessionId", "sessions/$sessionId/failure-summary")

    suspend fun submitOperatorFeedback(sessionId: String, feedback: String): Result<Unit> =
        send(
            "save the feedback",
            "POST",
            "sessions/$sessionId/operator-feedback",
            body = mapOf("feedback" to feedback)
        ) { }

    suspend fun triggerReplan(sessionId: String): Result<ReplanResponse> =
        post("start a new plan for session $sessionId", "sessions/$sessionId/replan")

    // ── Human Guidance ────────────────────────────────────────────

    suspend fun getGuidanceReadiness(projectId: Int): Result<HumanGuidanceReadiness> =
        get("load the guidance state of project $projectId", "projects/$projectId/guidance/readiness")

    suspend fun listGuidance(projectId: Int, status: String? = "active", limit: Int = 50): Result<HumanGuidanceListResponse> =
        get(
            "load the guidance of project $projectId",
            "projects/$projectId/guidance",
            mapOf("limit" to limit, "status" to status?.takeIf { it != "all" })
        )

    suspend fun createGuidance(projectId: Int, payload: Map<String, Any>): Result<HumanGuidanceEntry> =
        post("create the guidance", "projects/$projectId/guidance", payload)

    suspend fun patchGuidance(guidanceId: Int, payload: Map<String, Any>): Result<HumanGuidanceEntry> =
        send("change guidance $guidanceId", "PATCH", "guidance/$guidanceId", body = payload) {
            parseJson(it, HumanGuidanceEntry::class.java)
        }

    suspend fun archiveGuidance(guidanceId: Int): Result<Unit> =
        send("archive guidance $guidanceId", "DELETE", "guidance/$guidanceId") { }

    suspend fun getRenderedGuidance(projectId: Int, backend: String? = null, modelFamily: String? = null, purpose: String? = null): Result<HumanGuidanceRendered> =
        get(
            "load the rendered guidance of project $projectId",
            "projects/$projectId/guidance/rendered",
            mapOf("backend" to backend, "model_family" to modelFamily, "purpose" to purpose)
        )

    suspend fun listGuidanceConflicts(projectId: Int, status: String? = "open"): Result<HumanGuidanceConflictListResponse> =
        get(
            "load the guidance conflicts of project $projectId",
            "projects/$projectId/guidance/conflicts",
            mapOf("status" to status)
        )

    suspend fun patchGuidanceConflict(projectId: Int, conflictId: Int, payload: Map<String, Any>): Result<HumanGuidanceConflict> =
        send(
            "change guidance conflict $conflictId",
            "PATCH",
            "projects/$projectId/guidance/conflicts/$conflictId",
            body = payload
        ) { parseJson(it, HumanGuidanceConflict::class.java) }

    suspend fun patchGuidanceActivation(projectId: Int, payload: Map<String, Any>): Result<Unit> =
        send(
            "change the guidance activation of project $projectId",
            "PATCH",
            "projects/$projectId/guidance/activation",
            body = payload
        ) { }

    /**
     * Test connection to Orchestrator API
     */
    suspend fun testConnection(): Result<Unit> =
        send("connect to Orchestrator", "GET", "dashboard") { }
}

/** The server answered with an error; [code] is the HTTP status. */
class OrchestratorApiException(val code: Int, message: String) : Exception(message)
