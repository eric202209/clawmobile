package com.user.viewmodel

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.user.data.DashboardSummary
import com.user.data.MobileTaskDetailResponse
import com.user.data.OrchestTask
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

    private val _allTasks = MutableLiveData<List<Task>>()
    val allTasks: LiveData<List<Task>> = _allTasks

    private val _pendingTasks = MutableLiveData<List<Task>>()
    val pendingTasks: LiveData<List<Task>> = _pendingTasks

    private val _runningTasks = MutableLiveData<List<Task>>()
    val runningTasks: LiveData<List<Task>> = _runningTasks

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

    /** Load the tasks of all projects. */
    fun loadOrchestratorTasks() {
        if (orchestratorClient == null) {
            _allTasks.value = emptyList()
            return
        }

        CoroutineScope(Dispatchers.Main).launch {
            Log.d("TaskViewModel", "Loading tasks from Orchestrator API...")

            val allOrchestTasks = mutableListOf<OrchestTask>()

            // First, get all projects
            orchestratorClient.getProjects().onSuccess { projects ->
                _orchestratorWarning.value = null
                Log.d("TaskViewModel", "Fetched ${projects.size} projects from Orchestrator")

                // Fetch tasks for each project
                projects.forEach { project ->
                    orchestratorClient.getProjectTasks(project.getProjectId()).onSuccess { tasks ->
                        Log.d("TaskViewModel", "Fetched ${tasks.size} tasks for project ${project.name}")
                        allOrchestTasks.addAll(tasks)
                    }.onFailure { error ->
                        Log.w("TaskViewModel", "Failed to fetch tasks for project ${project.name}: ${error.message}")
                    }
                }

                // Convert OrchestTask to local Task model and update UI
                val convertedTasks = allOrchestTasks.map { orchestTask ->
                    orchestTask.toLocalTask()
                }

                Log.d("TaskViewModel", "Successfully loaded ${convertedTasks.size} tasks from Orchestrator API")
                _allTasks.value = convertedTasks
                _pendingTasks.value = convertedTasks.filter { it.status == TaskStatus.PENDING }
                _runningTasks.value = convertedTasks.filter {
                    it.status == TaskStatus.IN_PROGRESS || it.status == TaskStatus.APPROVED
                }

                // Log task status breakdown for debugging
                val pendingCount = convertedTasks.count { it.status == TaskStatus.PENDING }
                val inProgressCount = convertedTasks.count {
                    it.status == TaskStatus.IN_PROGRESS || it.status == TaskStatus.APPROVED
                }
                val completedCount = convertedTasks.count { it.status == TaskStatus.COMPLETED }
                Log.d("TaskViewModel", "Orchestrator task breakdown - Pending: $pendingCount, In Progress: $inProgressCount, Completed: $completedCount")
            }.onFailure { error ->
                Log.w("TaskViewModel", "Failed to load Orchestrator tasks: ${error.message}")
                _orchestratorWarning.value = error.message ?: "Unable to sync tasks from Orchestrator."
            }
        }
    }

    /**
     * Convert an OrchestTask from the API to a local Task model
     */
    private fun com.user.data.OrchestTask.toLocalTask(): Task {
        return Task(
            taskId = this.taskId,
            sessionId = "",
            title = this.title,
            description = this.description ?: "",
            status = parseStatus(this.status),
            priority = this.priority,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            metadata = null
        )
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

    fun refreshAll() {
        loadOrchestratorTasks()
        loadOrchestratorStats()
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
