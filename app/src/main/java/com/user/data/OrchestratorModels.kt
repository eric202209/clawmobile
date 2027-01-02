package com.user.data

import com.google.gson.annotations.SerializedName

/**
 * Recent activity item from Orchestrator API
 */
data class RecentActivity(
    @SerializedName("level")
    val level: String = "INFO",
    val message: String = "",
    val timestamp: String = "",
    @SerializedName("session_id")
    val sessionId: Int = 0
)

/**
 * Dashboard summary from Orchestrator API
 */
data class DashboardSummary(
    val projects: Int,
    val sessions: OrchestratorSessionStats,
    val tasks: OrchestratorTaskStats
)

data class DashboardResponse(
    val summary: DashboardSummary? = null,
    @SerializedName("recent_activity")
    val recentActivity: List<RecentActivity> = emptyList()
)

/**
 * Session statistics from Orchestrator API response
 *
 * Orchestrator returns: { "total": N, "active": N, "running": N }
 */
data class OrchestratorSessionStats(
    val total: Int = 0,
    @SerializedName("active")
    val active: Int = 0,
    // Support both 'running' and 'inProgress' field names
    @SerializedName("running")
    val running: Int = 0,
    @SerializedName("inProgress")
    val inProgress: Int = 0,
    // Support both 'completed' (legacy) and 'active' field names
    @SerializedName("completed")
    val completed: Int = 0
)

/**
 * Task statistics from Orchestrator API response
 *
 * Orchestrator returns: { "total": N, "done": N, "running": N, "failed": N, "completion_rate": "X.X%" }
 */
data class OrchestratorTaskStats(
    val total: Int = 0,
    val pending: Int = 0,
    // Support both 'inProgress' and 'running' field names from orchestrator
    @SerializedName("inProgress")
    val inProgress: Int = 0,
    @SerializedName("running")
    val running: Int = 0,
    val approved: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    // Use snake_case as returned by Orchestrator API
    @SerializedName("completion_rate")
    val completionRate: String = "N/A"
)

/**
 * Project from Orchestrator API
 * Supports both 'id' (from orchestrator) and 'projectId' formats
 */
data class Project(
    // Support both field names that orchestrator might use
    @SerializedName("id")
    val id: String = "",
    @SerializedName("projectId")
    val _projectId: String = "",
    val name: String,
    val description: String? = null,
    @SerializedName("github_url")
    val githubUrl: String? = null,
    val branch: String = "main",
    val status: String = "unknown",
    @SerializedName("created_at")
    val createdAt: String = "",
    @SerializedName("updated_at")
    val updatedAt: String = "",
    @SerializedName("active_sessions")
    val activeSessions: Int = 0,
    /** Counts of its Tasks; missing from a server that is older than this app. */
    val tasks: TaskStatsResponse? = null
) {
    // Return id if set, otherwise projectId for backwards compatibility
    fun getProjectId(): String = if (id.isNotEmpty()) id else _projectId
}

data class MobileProjectsResponse(
    val projects: List<Project> = emptyList(),
    val total: Int = 0
)

/**
 * Task from Orchestrator API (internal model matching exact API response format)
 */
data class OrchestTaskResponse(
    @SerializedName("id")
    val id: Int,
    val title: String,
    val description: String? = null,
    val status: String,
    @SerializedName("project_id")
    val projectId: Int,
    @SerializedName("created_at")
    val createdAt: String,
    @SerializedName("updated_at")
    val updatedAt: String? = null,
    val priority: Int = 0,
    @SerializedName("sequence_index")
    val sequenceIndex: Int? = null,
    @SerializedName("sequence_total")
    val sequenceTotal: Int? = null,
    @SerializedName("latest_session_id")
    val latestSessionId: Int? = null,
    @SerializedName("latest_session_name")
    val latestSessionName: String? = null,
    @SerializedName("latest_session_status")
    val latestSessionStatus: String? = null,
    @SerializedName("has_active_session")
    val hasActiveSession: Boolean = false,
    @SerializedName("is_live_attempt")
    val isLiveAttempt: Boolean = false,
    @SerializedName("workspace_status")
    val workspaceStatus: String? = null,
    @SerializedName("promotion_note")
    val promotionNote: String? = null,
    @SerializedName("promoted_at")
    val promotedAt: String? = null,
)

/**
 * Task from Orchestrator API (mobile app model - string IDs for compatibility)
 */
data class OrchestTask(
    val taskId: String,
    val title: String,
    val description: String? = null,
    val status: String,
    val projectId: String,
    val sessionId: String? = null,
    val sessionName: String? = null,
    val sessionStatus: String? = null,
    val hasActiveSession: Boolean = false,
    val isLiveAttempt: Boolean = false,
    val createdAt: String,
    val updatedAt: String,
    val priority: Int = 0,
    val sequenceIndex: Int? = null,
    val sequenceTotal: Int? = null,
    val workspaceStatus: String? = null,
    val promotionNote: String? = null,
    val promotedAt: String? = null,
)

/**
 * Response wrapper for /api/v1/mobile/projects/{projectId}/tasks endpoint
 */
data class ProjectTasksResponse(
    @SerializedName("project_id")
    val projectId: Int,
    val tasks: List<OrchestTaskResponse>,
    @SerializedName("total")
    val total: Int
)

/** One page of the Tasks that match a search in all projects. */
data class TaskSearchResponse(
    val tasks: List<OrchestTaskResponse> = emptyList(),
    val total: Int = 0
)

/**
 * API response wrapper for Orchestrator API
 */
data class OrchestratorApiResponse<T>(
    val success: Boolean,
    val data: T? = null,
    val error: String? = null
)

/**
 * Response wrapper for project status endpoint
 */
data class ProjectStatusResponse(
    @SerializedName("project_id")
    val projectId: String = "",
    @SerializedName("project_name")
    val projectName: String = "",
    val description: String? = null,
    @SerializedName("project_rules")
    val projectRules: String? = null,
    @SerializedName("active_sessions")
    val activeSessions: Int = 0,
    @SerializedName("recent_sessions")
    val recentSessions: Int = 0,
    val tasks: TaskStatsResponse? = null,
    val sessions: List<ProjectSessionSummary> = emptyList()
)

data class ProjectSessionSummary(
    val id: Int = 0,
    val name: String = "",
    val status: String = "",
    @SerializedName("is_active")
    val isActive: Boolean = false,
    @SerializedName("started_at")
    val startedAt: String? = null
)

data class MobileSessionListItem(
    val id: Int = 0,
    val name: String = "",
    val status: String = "",
    @SerializedName("is_active")
    val isActive: Boolean = false,
    @SerializedName("project_id")
    val projectId: Int = 0,
    @SerializedName("started_at")
    val startedAt: String? = null,
    @SerializedName("stopped_at")
    val stoppedAt: String? = null,
)

data class MobileSessionsListResponse(
    val sessions: List<MobileSessionListItem> = emptyList()
)

data class ProjectBaselineOverview(
    val exists: Boolean = false,
    val path: String? = null,
    @SerializedName("file_count")
    val fileCount: Int = 0,
    @SerializedName("promoted_task_count")
    val promotedTaskCount: Int = 0,
)

data class ProjectTaskWorkspaceSummary(
    @SerializedName("task_id")
    val taskId: Int = 0,
    val title: String = "",
    @SerializedName(value = "subfolder", alternate = ["task_subfolder"])
    val taskSubfolder: String = "",
    @SerializedName("workspace_status")
    val workspaceStatus: String? = null,
)

data class ProjectTreeResponse(
    @SerializedName("project_id")
    val projectId: String = "",
    @SerializedName("project_name")
    val projectName: String = "",
    val root: String = "",
    val exists: Boolean = false,
    @SerializedName("tree_lines")
    val treeLines: List<String> = emptyList(),
    @SerializedName("total_entries_shown")
    val totalEntriesShown: Int = 0,
    val truncated: Boolean = false,
    val baseline: ProjectBaselineOverview? = null,
    @SerializedName("task_workspaces")
    val taskWorkspaces: List<ProjectTaskWorkspaceSummary> = emptyList(),
)

data class ReviewDecision(
    @SerializedName("held_for_review")
    val heldForReview: Boolean = false,
    @SerializedName("workspace_review_policy")
    val policy: String? = null,
    val reason: String? = null,
    @SerializedName("changed_count")
    val changedCount: Int = 0,
    @SerializedName("warning_flags")
    val warningFlags: List<String> = emptyList(),
    @SerializedName("task_behavior_verification")
    val verification: VerificationEvidence? = null,
)

/** What the checks of the changes leave open, as Orchestrator says it. */
data class VerificationEvidence(
    val limitation: String? = null,
)

data class TaskChangeSetPayload(
    @SerializedName("schema")
    val schema: String? = null,
    @SerializedName("task_id")
    val taskId: Int? = null,
    @SerializedName("session_id")
    val sessionId: Int? = null,
    @SerializedName("task_execution_id")
    val taskExecutionId: Int? = null,
    @SerializedName("added_files")
    val added: List<String> = emptyList(),
    @SerializedName("modified_files")
    val modified: List<String> = emptyList(),
    @SerializedName("deleted_files")
    val deleted: List<String> = emptyList(),
    @SerializedName("changed_count")
    val changedCount: Int = 0,
    @SerializedName("added_count")
    val addedCount: Int = 0,
    @SerializedName("modified_count")
    val modifiedCount: Int = 0,
    @SerializedName("deleted_count")
    val deletedCount: Int = 0,
    @SerializedName("warning_flags")
    val warningFlags: List<String> = emptyList(),
    val disposition: String? = null,
)

data class TaskChangeSetResponse(
    @SerializedName("task_id")
    val taskId: Int = 0,
    @SerializedName("task_execution_id")
    val taskExecutionId: Int? = null,
    @SerializedName("change_set")
    val changeSet: TaskChangeSetPayload? = null,
    @SerializedName("review_decision")
    val reviewDecision: ReviewDecision? = null,
    @SerializedName("recorded_at")
    val recordedAt: String? = null,
    /** Why Orchestrator would refuse Accept for these changes; older servers do not say. */
    @SerializedName("acceptance_refusal")
    val acceptanceRefusal: String? = null,
    @SerializedName("publication_unresolved")
    val publicationUnresolved: Boolean = false,
    @SerializedName("earlier_candidate")
    val earlierCandidate: EarlierCandidate? = null,
)

/** Changes that an attempt before the latest one kept. */
data class EarlierCandidate(
    @SerializedName("task_execution_id")
    val taskExecutionId: Int = 0,
    @SerializedName("changed_count")
    val changedCount: Int = 0,
)

data class MobileActiveAlert(
    val level: String? = null,
    val message: String? = null,
    val at: String? = null
)

data class OrchestrationState(
    @SerializedName("current_phase")
    val currentPhase: String? = null,
    @SerializedName("terminal_reason")
    val terminalReason: String? = null,
    val coordinator: String? = null,
    @SerializedName("is_terminal")
    val isTerminal: Boolean = false,
    /** Of the latest attempt: failed although the session itself may only be paused. */
    @SerializedName("attempt_status")
    val attemptStatus: String? = null,
    @SerializedName("attempt_failure_reason")
    val attemptFailureReason: String? = null,
    @SerializedName("allowed_actions")
    val allowedActions: List<String> = emptyList()
)

data class MobileSessionSummaryResponse(
    @SerializedName("session_id")
    val sessionId: Int = 0,
    val name: String = "",
    val status: String = "",
    @SerializedName("execution_mode")
    val executionMode: String = "automatic",
    @SerializedName("is_active")
    val isActive: Boolean = false,
    @SerializedName("started_at")
    val startedAt: String? = null,
    @SerializedName("active_alert")
    val activeAlert: MobileActiveAlert? = null,
    /** Of the whole project, not only of this session. */
    @SerializedName("task_progress")
    val taskProgress: TaskStatsResponse? = null,
    @SerializedName("recent_logs")
    val recentLogs: List<RecentActivity> = emptyList(),
    @SerializedName("orchestration_state")
    val orchestrationState: OrchestrationState? = null,
    /** Why the latest attempt failed; older servers do not say. */
    @SerializedName("attempt_failure_explanation")
    val attemptFailureExplanation: String? = null
)

data class MobileCheckpoint(
    val name: String = "",
    @SerializedName("created_at")
    val createdAt: String? = null,
    @SerializedName("step_index")
    val stepIndex: Int? = null,
    @SerializedName("completed_steps")
    val completedSteps: Int = 0,
    @SerializedName("checkpoint_type")
    val checkpointType: String? = null,
    val description: String? = null,
    @SerializedName("task_id")
    val taskId: Int? = null,
    val resumable: Boolean = true,
    @SerializedName("resume_reason")
    val resumeReason: String? = null
)

data class MobileCheckpointListResponse(
    @SerializedName("session_id")
    val sessionId: Int = 0,
    @SerializedName("total_count")
    val totalCount: Int = 0,
    val checkpoints: List<MobileCheckpoint> = emptyList()
)

data class MobileSessionActionResponse(
    val status: String = "",
    @SerializedName("session_id")
    val sessionId: Int = 0,
    val message: String = ""
)

data class MobileTaskActionResponse(
    val status: String = "",
    @SerializedName("task_id")
    val taskId: Int = 0,
    @SerializedName("session_id")
    val sessionId: Int? = null,
    val message: String = ""
)

data class MobileTaskDetailResponse(
    val id: Int = 0,
    val title: String = "",
    val description: String? = null,
    val status: String = "pending",
    @SerializedName("project_id")
    val projectId: Int = 0,
    val priority: Int = 0,
    @SerializedName("created_at")
    val createdAt: String? = null,
    @SerializedName("updated_at")
    val updatedAt: String? = null,
    @SerializedName("error_message")
    val errorMessage: String? = null,
    @SerializedName("session_id")
    val sessionId: Int? = null,
    @SerializedName("session_name")
    val sessionName: String? = null,
    @SerializedName("has_active_session")
    val hasActiveSession: Boolean = false,
    @SerializedName("is_live_attempt")
    val isLiveAttempt: Boolean = false,
    @SerializedName("workspace_status")
    val workspaceStatus: String? = null,
    @SerializedName("promotion_note")
    val promotionNote: String? = null,
    @SerializedName("promoted_at")
    val promotedAt: String? = null,
    @SerializedName("latest_attempt")
    val latestAttempt: AttemptFacts? = null,
)

/** Why the latest attempt ended, as Orchestrator explains it. */
data class AttemptFacts(
    @SerializedName("task_execution_id")
    val taskExecutionId: Int = 0,
    @SerializedName("failure_explanation")
    val failureExplanation: String? = null,
    @SerializedName("failing_tests")
    val failingTests: FailingTests? = null,
    @SerializedName("stopped_by_user")
    val stoppedByUser: Boolean = false,
)

data class FailingTests(
    val tests: List<String> = emptyList(),
    @SerializedName("check_passed_before")
    val checkPassedBefore: Boolean = false,
)

data class InterventionRequest(
    val id: Int = 0,
    @SerializedName("session_id")
    val sessionId: Int = 0,
    @SerializedName("task_id")
    val taskId: Int? = null,
    @SerializedName("project_id")
    val projectId: Int? = null,
    @SerializedName("intervention_type")
    val interventionType: String = "guidance",
    @SerializedName("initiated_by")
    val initiatedBy: String = "ai",
    val prompt: String = "",
    @SerializedName("context_snapshot")
    val contextSnapshot: Map<String, Any>? = null,
    val status: String = "pending",
    @SerializedName(value = "operator_reply", alternate = ["reply"])
    val operatorReply: String? = null,
    @SerializedName("operator_id")
    val operatorId: String? = null,
    @SerializedName("created_at")
    val createdAt: String? = null,
    @SerializedName(value = "replied_at", alternate = ["resolved_at"])
    val repliedAt: String? = null,
    @SerializedName("expires_at")
    val expiresAt: String? = null,
    @SerializedName("updated_at")
    val updatedAt: String? = null,
    val message: String? = null
)

data class InterventionListResponse(
    val interventions: List<InterventionRequest> = emptyList(),
    val total: Int = 0
)

data class ExecutionFailureSummaryResponse(
    @SerializedName("session_id")
    val sessionId: Int = 0,
    val summary: String = "",
    @SerializedName("operator_feedback")
    val operatorFeedback: String? = null,
    @SerializedName("replan_planning_session_id")
    val replanPlanningSessionId: Int? = null,
    @SerializedName("replan_planning_session_status")
    val replanPlanningSessionStatus: String? = null,
    @SerializedName("replan_planning_session_title")
    val replanPlanningSessionTitle: String? = null,
    val diagnostics: Map<String, Any>? = null,
    val message: String? = null
)

data class ReplanResponse(
    @SerializedName(value = "planning_session_id", alternate = ["new_session_id"])
    val planningSessionId: Int = 0,
    @SerializedName("session_id")
    val sessionId: Int = 0,
    val message: String = ""
) {
    val newSessionId: Int
        get() = planningSessionId
}

/**
 * Task statistics for project status response
 */
data class TaskStatsResponse(
    val total: Int = 0,
    val pending: Int = 0,
    val running: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    /** Also the withdrawn ones: neither failed nor delivered. */
    val cancelled: Int = 0
) {
    /** Every state that occurs, so that the numbers add up to the total. */
    fun text(): String = listOf(
        failed to "failed", running to "running", pending to "waiting", done to "done", cancelled to "cancelled"
    ).filter { it.first > 0 }
        .joinToString(" • ") { (count, state) -> "$count $state" }
        .ifEmpty { "No tasks yet" }
}
