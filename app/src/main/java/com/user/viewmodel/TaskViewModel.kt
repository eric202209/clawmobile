package com.user.viewmodel

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.user.data.DashboardSummary
import com.user.data.MobileTaskDetailResponse
import com.user.data.RecentActivity
import com.user.data.Task
import com.user.data.TaskStatus
import com.user.service.OrchestratorApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * ViewModel for managing tasks in the mobile application
 */
class TaskViewModel(
    private val orchestratorClient: OrchestratorApiClient? = null
) : ViewModel() {

    // Orchestrator stats
    private val _orchestratorStats = MutableLiveData<DashboardSummary?>(null)
    val orchestratorStats: LiveData<DashboardSummary?> = _orchestratorStats

    private val _recentActivity = MutableLiveData<List<RecentActivity>>(emptyList())
    val recentActivity: LiveData<List<RecentActivity>> = _recentActivity

    private val _orchestratorWarning = MutableLiveData<String?>(null)
    val orchestratorWarning: LiveData<String?> = _orchestratorWarning

    private val _currentTask = MutableLiveData<Task?>()
    val currentTask: LiveData<Task?> = _currentTask

    private var loadOrchestratorStatsJob: Job? = null

    /**
     * Load statistics from Orchestrator API
     */
    fun loadOrchestratorStats() {
        // Cancel any existing job first
        loadOrchestratorStatsJob?.cancel()

        // Don't attempt to load if no client is configured
        if (orchestratorClient == null) {
            Log.d("TaskViewModel", "No Orchestrator client configured - skipping stats load")
            return
        }

        loadOrchestratorStatsJob = CoroutineScope(Dispatchers.Main).launch {
            // Log the attempt but don't show errors to user
            Log.d("TaskViewModel", "Attempting to load Orchestrator stats...")

            orchestratorClient.getDashboard().onSuccess { dashboard ->
                _orchestratorStats.value = dashboard.summary
                _recentActivity.value = dashboard.recentActivity
                _orchestratorWarning.value = null
                if (dashboard.summary != null) {
                    Log.d("TaskViewModel", "Successfully loaded Orchestrator stats: ${dashboard.summary}")
                } else {
                    Log.w("TaskViewModel", "Orchestrator returned empty stats")
                }
            }.onFailure { error ->
                Log.d("TaskViewModel", "Orchestrator stats unavailable: ${error.message}")
                _orchestratorWarning.value = error.message ?: "Orchestrator stats are currently unavailable."
                _recentActivity.value = emptyList()
            }
        }
    }

    private fun MobileTaskDetailResponse.toLocalTask(): Task {
        return Task(
            taskId = id.toString(),
            sessionId = sessionId?.toString().orEmpty(),
            title = title,
            description = description.orEmpty(),
            status = parseStatus(status),
            priority = priority,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            error = errorMessage,
            metadata = null
        )
    }

    /**
     * Parse Orchestrator task status string to local TaskStatus enum
     */
    private fun parseStatus(status: String): TaskStatus {
        return when (status.lowercase()) {
            "pending" -> TaskStatus.PENDING
            "approved", "waiting_for_approval" -> TaskStatus.APPROVED
            "in_progress", "running", "executing" -> TaskStatus.IN_PROGRESS
            "completed", "done", "success" -> TaskStatus.COMPLETED
            "failed", "failure" -> TaskStatus.FAILED
            "rejected", "rejected_by_user" -> TaskStatus.REJECTED
            "timeout", "timed_out" -> TaskStatus.TIMEOUT
            "cancelled", "canceled" -> TaskStatus.CANCELLED
            else -> TaskStatus.PENDING  // Default to pending for unknown statuses
        }
    }

    /** Load one task. If that fails, a task that is already shown stays. */
    fun getTask(taskId: String) {
        CoroutineScope(Dispatchers.Main).launch {
            _currentTask.value = orchestratorClient?.getTaskDetail(taskId)
                ?.onFailure { Log.w("TaskViewModel", "Failed to load task $taskId: ${it.message}") }
                ?.getOrNull()
                ?.toLocalTask()
                ?: _currentTask.value?.takeIf { it.taskId == taskId }
        }
    }

    // ── US3: Workspace Review ─────────────────────

    private val _reviewResult = MutableLiveData<Result<Unit>>()
    val reviewResult: LiveData<Result<Unit>> = _reviewResult

    fun submitReview(taskId: String, action: String, note: String?, taskExecutionId: Int?) {
        if (orchestratorClient == null) {
            _reviewResult.value = Result.failure(Exception("Orchestrator not configured"))
            return
        }
        CoroutineScope(Dispatchers.Main).launch {
            orchestratorClient.submitWorkspaceReview(taskId, action, note, taskExecutionId).onSuccess {
                _reviewResult.value = Result.success(Unit)
                getTask(taskId)
            }.onFailure { error ->
                _reviewResult.value = Result.failure(error)
            }
        }
    }
}
