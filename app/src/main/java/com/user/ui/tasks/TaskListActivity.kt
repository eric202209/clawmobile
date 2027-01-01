package com.user.ui.tasks

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import com.user.ClawMobileApplication
import com.user.R
import com.user.data.DashboardSummary
import com.user.data.MobileSessionListItem
import com.user.data.RecentActivity
import com.user.data.OrchestTask
import com.user.data.PrefsManager
import com.user.data.Project
import com.user.data.TaskStatsResponse
import com.user.databinding.ActivityTaskListBinding
import com.user.service.OrchestratorApiClient
import com.user.ui.CommandAssist
import com.user.ui.askForSavedAddresses
import com.user.ui.activities.SessionsActivity
import com.user.viewmodel.TaskViewModel
import com.user.viewmodel.TaskViewModelFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Activity for displaying and managing tasks
 */
class TaskListActivity : AppCompatActivity() {

    private companion object {
        /** Wait for the end of a word before the server is asked. */
        const val SEARCH_DELAY_MS = 300L
    }

    private enum class TaskFilterMode {
        ALL,
        PENDING,
        ACTIVE,
        DONE,
        FAILED
    }

    private data class BlockerItem(
        val project: Project,
        val summary: String,
        val severity: Int,
    )

    private enum class ControlPlaneState {
        HEALTHY,
        DEGRADED,
        AUTH_ISSUE,
        NOT_CONFIGURED
    }

    private data class DiagnosticsSnapshot(
        val state: ControlPlaneState,
        val title: String,
        val details: String,
        val help: String,
    )

    private lateinit var binding: ActivityTaskListBinding
    private lateinit var viewModel: TaskViewModel
    private var orchestratorApiClient: OrchestratorApiClient? = null
    private lateinit var prefsManager: PrefsManager
    private lateinit var projectProgressAdapter: ProjectProgressAdapter
    private var latestDashboardStats: DashboardSummary? = null
    private var latestRecentActivity: List<RecentActivity> = emptyList()
    private var lastDiagnosticsMessage: String? = null
    private var primaryBlockerProject: Project? = null
    private var latestProjects: List<Project> = emptyList()
    private var projectsAnswered = false
    private var visibleProjects: List<Project> = emptyList()
    private var latestSessions: List<MobileSessionListItem> = emptyList()
    private var currentTaskFilterMode: TaskFilterMode = TaskFilterMode.ALL
    private var latestDiagnosticsSnapshot: DiagnosticsSnapshot? = null
    private lateinit var groupedTaskAdapter: GroupedTaskAdapter
    private val expandedProjectIds = mutableSetOf<String>()

    /** The Tasks of the projects that were opened in the list. */
    private val loadedTasks = mutableMapOf<String, List<OrchestTask>>()

    /** What the server found for the search text; null while it has not answered. */
    private var searchResult: Result<List<OrchestTask>>? = null
    private var refreshJob: Job? = null
    private var searchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTaskListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(R.string.task_hub_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.orchestratorStatsView.setOnClickListener {
            if (prefsManager.isOrchestratorConfigured().not() || lastDiagnosticsMessage != null) {
                startActivity(Intent(this, com.user.ui.activities.SettingsActivity::class.java))
            }
        }

        binding.blockersCard.setOnClickListener {
            primaryBlockerProject?.let { project ->
                openProject(project)
            }
        }
        binding.searchInput.addTextChangedListener { search(SEARCH_DELAY_MS) }
        binding.chipBrowseSessions.setOnClickListener { scrollToSection(binding.executionCard) }
        binding.chipBrowseProjects.setOnClickListener { scrollToSection(binding.projectsCard) }
        binding.chipBrowseTasks.setOnClickListener { scrollToSection(binding.tasksSectionHeader) }
        binding.latestFailureView.setOnClickListener { openLatestFailure() }
        binding.runningSessionView.setOnClickListener { openRunningSession() }
        binding.resumableSessionView.setOnClickListener { openResumableSession() }
        binding.openSessionsButton.setOnClickListener {
            startActivity(Intent(this, SessionsActivity::class.java))
        }

        setupStatusChips()
        setupRecyclerView()
        setupProjectRecyclerView()
        setupViewModel()
        setupObservers()
        askForSavedAddresses(prefsManager) { refresh() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    /** Three requests, however many projects there are, and one for each opened project. */
    private fun refresh() {
        viewModel.loadOrchestratorStats()
        val client = orchestratorApiClient ?: return
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val answer = client.getProjects()
            projectsAnswered = true
            answer.onSuccess { projects ->
                latestProjects = sortProjectsForDisplay(projects)
                applyVisibleFilters()
            }.onFailure { error ->
                latestProjects = emptyList()
                applyVisibleFilters()
                updateOrchestratorWarning(error.message ?: "Unable to load Orchestrator projects.")
            }
            latestSessions = client.listSessions().getOrDefault(emptyList())
            renderOverviewDetails()
            latestProjects.map { it.getProjectId() }.filter { it in expandedProjectIds }
                .forEach { loadTasks(client, it) }
        }
        search(0)
    }

    private suspend fun loadTasks(client: OrchestratorApiClient, projectId: String) {
        client.getProjectTasks(projectId).onSuccess { tasks ->
            loadedTasks[projectId] = tasks
            showTasks()
        }.onFailure { error ->
            Snackbar.make(binding.root, error.message.orEmpty(), Snackbar.LENGTH_LONG).show()
        }
    }

    private fun loadMissingTasks() {
        val client = orchestratorApiClient ?: return
        lifecycleScope.launch {
            expandedProjectIds.filter { it !in loadedTasks }.forEach { loadTasks(client, it) }
        }
    }

    private fun searchText() = binding.searchInput.text?.toString()?.trim().orEmpty()

    /** Filter the projects here and have the server find the Tasks; a newer search replaces this one. */
    private fun search(delayMs: Long) {
        searchJob?.cancel()
        val text = searchText()
        if (delayMs > 0 || text.isEmpty()) searchResult = null
        applyVisibleFilters()
        if (text.isEmpty()) return loadMissingTasks()
        val client = orchestratorApiClient ?: return
        searchJob = lifecycleScope.launch {
            delay(delayMs)
            searchResult = client.searchTasks(text)
            showTasks()
        }
    }

    private fun setupViewModel() {
        val app = application as ClawMobileApplication
        prefsManager = app.prefsManager
        orchestratorApiClient = app.orchestratorClient()
        val factory = TaskViewModelFactory(orchestratorApiClient)
        viewModel = ViewModelProvider(this, factory)[TaskViewModel::class.java]
        renderDiagnosticsCard()
    }

    private fun setupStatusChips() {
        binding.taskStatusChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            currentTaskFilterMode = when (checkedIds.firstOrNull()) {
                R.id.chipPending -> TaskFilterMode.PENDING
                R.id.chipRunning -> TaskFilterMode.ACTIVE
                R.id.chipDone -> TaskFilterMode.DONE
                R.id.chipFailed -> TaskFilterMode.FAILED
                else -> TaskFilterMode.ALL
            }
            applyVisibleFilters()
        }
    }

    private fun setupRecyclerView() {
        groupedTaskAdapter = GroupedTaskAdapter(
            onHeaderClick = { projectId ->
                if (!expandedProjectIds.add(projectId)) {
                    expandedProjectIds.remove(projectId)
                } else if (searchText().isEmpty()) {
                    loadMissingTasks()
                }
                showTasks()
            },
            onTaskClick = { task -> viewOrchestTaskDetails(task) },
            onTaskLongPress = { task ->
                CommandAssist.showTaskActions(this, task.taskId, task.title)
            }
        )

        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(this@TaskListActivity)
            adapter = groupedTaskAdapter
        }
    }

    private fun setupProjectRecyclerView() {
        projectProgressAdapter = ProjectProgressAdapter(
            onProjectClickListener = { project -> openProject(project) },
            onProjectPinClickListener = { project -> toggleProjectPin(project) },
            isProjectPinned = { project -> prefsManager.isProjectPinned(project.getProjectId()) },
            onProjectLongClickListener = { project ->
                CommandAssist.showProjectActions(this, project.getProjectId(), project.name)
            }
        )
        binding.projectsRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@TaskListActivity)
            adapter = projectProgressAdapter
        }
    }

    private fun setupObservers() {
        // Observe Orchestrator stats for comprehensive dashboard view
        viewModel.orchestratorStats.observe(this) { stats ->
            updateOrchestratorDashboard(stats)
        }

        viewModel.recentActivity.observe(this) { activity ->
            updateRecentActivity(activity)
        }

        viewModel.orchestratorWarning.observe(this) { warning ->
            updateOrchestratorWarning(warning)
        }
    }

    private fun updateOrchestratorDashboard(stats: DashboardSummary?) {
        if (stats == null) return
        latestDashboardStats = stats
        lastDiagnosticsMessage = null

        // Update all dashboard stats
        binding.totalProjectsCount.text = stats.projects.toString()
        binding.totalTasksCount.text = stats.tasks.total.toString()
        val running = maxOf(stats.tasks.inProgress, stats.tasks.running)
        binding.runningCount.text = running.toString()

        // Calculate pending and completed from Orchestrator data
        val pending = stats.tasks.pending + stats.tasks.approved
        binding.pendingCountNew.text = pending.toString()
        binding.completedCount.text = stats.tasks.done.toString()

        // Show comprehensive stats summary
        binding.executionSummaryView.text = when {
            running > 0 && stats.tasks.failed > 0 ->
                "$running running • ${stats.tasks.failed} failed • ${stats.tasks.done} done"
            running > 0 ->
                "$running task(s) currently running"
            stats.tasks.failed > 0 && stats.tasks.done > 0 ->
                "${stats.tasks.failed} failed • ${stats.tasks.done} done"
            stats.tasks.failed > 0 -> "${stats.tasks.failed} failed task(s) need attention"
            pending > 0 -> "$pending task(s) waiting to run"
            stats.tasks.done > 0 -> "${stats.tasks.done} task(s) completed successfully"
            else -> "No execution activity yet"
        }

        renderDiagnosticsCard()
        binding.orchestratorStatsView.visibility = TextView.VISIBLE
        renderOverviewDetails()
    }

    private fun updateOrchestratorWarning(warning: String?) {
        lastDiagnosticsMessage = warning
        if (warning.isNullOrBlank()) {
            renderDiagnosticsCard()
            return
        }

        renderDiagnosticsCard()
        binding.orchestratorStatsView.visibility = TextView.VISIBLE
        binding.executionSummaryView.text = "Sync problem detected"
    }

    private fun updateRecentActivity(activity: List<RecentActivity>) {
        latestRecentActivity = activity
        renderOverviewDetails()
    }

    private fun buildDiagnosticsSnapshot(): DiagnosticsSnapshot {
        val orchestratorConfigured = prefsManager.isOrchestratorConfigured()
        val activeSessions = latestDashboardStats?.sessions?.active ?: 0
        val issue = lastDiagnosticsMessage?.trim()

        if (!orchestratorConfigured) {
            return DiagnosticsSnapshot(
                state = ControlPlaneState.NOT_CONFIGURED,
                title = "Setup needed",
                details = "Connect ClawMobile to Orchestrator in Settings.",
                help = "You can still browse local tasks, search, and use pinned items.\nLive project updates and recovery actions will appear after setup."
            )
        }

        val isAuthIssue = issue?.contains("401", ignoreCase = true) == true ||
                issue?.contains("unauthorized", ignoreCase = true) == true ||
                issue?.contains("invalid", ignoreCase = true) == true ||
                issue?.contains("auth", ignoreCase = true) == true

        if (isAuthIssue) {
            return DiagnosticsSnapshot(
                state = ControlPlaneState.AUTH_ISSUE,
                title = "Sign-in needs attention",
                details = "ClawMobile could reach Orchestrator, but the shared key was rejected.\n${issue?.let { "Issue: $it" } ?: "Update the key in Settings and try again."}",
                help = "You can still browse local task data and search.\nLive refresh and session actions will return after the key matches again."
            )
        }

        if (latestDashboardStats == null) {
            return DiagnosticsSnapshot(
                state = ControlPlaneState.DEGRADED,
                title = "Live updates unavailable",
                details = "ClawMobile can still show saved task data, but it cannot refresh Orchestrator right now.${issue?.let { "\nIssue: $it" } ?: ""}",
                help = "You can still browse tasks, search, and open existing details.\nLive project updates, recent run cards, and remote recovery will return when the connection comes back."
            )
        }

        return DiagnosticsSnapshot(
            state = ControlPlaneState.HEALTHY,
            title = "Connected",
            details = "Live project status and recovery actions are available.\nActive sessions: $activeSessions",
            help = "Live project status, blockers, recent execution, and recovery actions are available."
        )
    }

    private fun renderDiagnosticsCard() {
        val snapshot = buildDiagnosticsSnapshot()
        latestDiagnosticsSnapshot = snapshot
        binding.orchestratorStatsView.text = "${snapshot.title}\n${snapshot.details}"
        binding.orchestratorStatsView.visibility = TextView.VISIBLE
        binding.orchestratorHelpView.text = snapshot.help
        binding.orchestratorHelpView.visibility =
            if (snapshot.state == ControlPlaneState.HEALTHY) View.GONE else View.VISIBLE
        binding.orchestratorStatsView.setBackgroundColor(
            ContextCompat.getColor(
                this,
                when (snapshot.state) {
                    ControlPlaneState.HEALTHY -> R.color.success_surface
                    ControlPlaneState.DEGRADED -> R.color.surface_container_high
                    ControlPlaneState.AUTH_ISSUE -> R.color.error_surface
                    ControlPlaneState.NOT_CONFIGURED -> R.color.warning_surface
                }
            )
        )
        binding.orchestratorStatsView.setTextColor(
            ContextCompat.getColor(
                this,
                when (snapshot.state) {
                    ControlPlaneState.HEALTHY -> R.color.text_primary
                    ControlPlaneState.DEGRADED -> R.color.text_primary
                    ControlPlaneState.AUTH_ISSUE -> R.color.white
                    ControlPlaneState.NOT_CONFIGURED -> R.color.text_primary
                }
            )
        )
        binding.orchestratorStatsView.isClickable =
            snapshot.state != ControlPlaneState.HEALTHY
    }

    private fun renderOverviewDetails() {
        val diagnostics = latestDiagnosticsSnapshot ?: buildDiagnosticsSnapshot()
        val blockers = visibleProjects.mapNotNull { project ->
            val stats = project.tasks ?: return@mapNotNull null
            when {
                stats.failed > 0 -> BlockerItem(
                    project = project,
                    summary = "${project.name}: ${stats.failed} failed • ${project.activeSessions} active session${if (project.activeSessions == 1) "" else "s"}",
                    severity = 0,
                )
                stats.pending > 0 -> BlockerItem(
                    project = project,
                    summary = "${project.name}: ${stats.pending} waiting",
                    severity = 1,
                )
                else -> null
            }
        }.sortedBy { it.severity }

        primaryBlockerProject = blockers.firstOrNull()?.project
        val canOpenBlocker = primaryBlockerProject != null && diagnostics.state == ControlPlaneState.HEALTHY
        binding.blockersCard.isClickable = canOpenBlocker
        binding.blockersCard.isFocusable = canOpenBlocker
        val showBlockersCard =
            diagnostics.state != ControlPlaneState.HEALTHY || blockers.isNotEmpty()
        binding.blockersCard.visibility = if (showBlockersCard) View.VISIBLE else View.GONE

        binding.blockerSummaryView.text = when {
            diagnostics.state != ControlPlaneState.HEALTHY -> "Blocker check unavailable"
            blockers.any { it.severity == 0 } -> "Needs attention now"
            blockers.any { it.severity == 1 } -> "Waiting on next step"
            else -> "Nothing urgent right now"
        }
        binding.blockerDetailsView.text = when {
            diagnostics.state != ControlPlaneState.HEALTHY ->
                "ClawMobile cannot check blockers right now.\nYou can still browse tasks or reconnect in Settings."
            blockers.isNotEmpty() -> buildString {
                append(blockers.take(3).joinToString("\n") { it.summary })
                primaryBlockerProject?.let {
                    append("\n\nTap this card to open ")
                    append(it.name)
                }
            }
            else -> "Failed work or waiting projects will appear here."
        }

        val recentActivityText = when {
            diagnostics.state == ControlPlaneState.NOT_CONFIGURED ->
                "Finish setup first. Once Orchestrator is connected, this area will show failures, live sessions, and resumable work."
            diagnostics.state == ControlPlaneState.AUTH_ISSUE ->
                "The shared mobile key was rejected. Fix the key in Settings, then refresh to restore live execution visibility."
            diagnostics.state == ControlPlaneState.DEGRADED ->
                "Remote execution details are temporarily unavailable. You can still browse local tasks while the backend or network path recovers."
            latestRecentActivity.isNotEmpty() -> latestRecentActivity.take(3).joinToString("\n\n") { activity ->
                "[${activity.level}] ${activity.message}"
            }
            latestProjects.isNotEmpty() ->
                "Open a project to inspect logs, status, checkpoints, and recovery actions."
            else -> "Create or sync a project to see live execution details here."
        }
        val latestFailure = latestSessions.firstOrNull { session ->
            session.status.equals("failed", true) || session.status.equals("stopped", true)
        }
        val showUnavailableOverviewCards = diagnostics.state != ControlPlaneState.HEALTHY
        val runningSession = latestSessions.firstOrNull { session ->
            session.status.equals("running", true) || session.isActive
        }
        val resumableSession = latestSessions.firstOrNull { session ->
            session.status.equals("paused", true) || session.status.equals("stopped", true)
        }
        val showRecentActivityText = when {
            diagnostics.state != ControlPlaneState.HEALTHY -> true
            latestRecentActivity.isNotEmpty() -> true
            latestFailure != null -> false
            runningSession != null || resumableSession != null -> false
            else -> true
        }
        binding.recentActivityView.text = recentActivityText
        binding.recentActivityView.visibility = if (showRecentActivityText) View.VISIBLE else View.GONE

        renderOverviewCard(
            textView = binding.latestFailureView,
            title = when {
                showUnavailableOverviewCards -> "Latest failure unavailable"
                latestFailure != null -> "Latest failure: ${latestFailure.name}"
                else -> ""
            },
            details = when {
                showUnavailableOverviewCards ->
                    "Restore connection or auth to inspect the newest failed run."
                latestFailure != null ->
                    "#${latestFailure.id} • ${latestFailure.status}"
                else -> ""
            },
            visible = showUnavailableOverviewCards || latestFailure != null,
            enabled = diagnostics.state == ControlPlaneState.HEALTHY && latestFailure != null
        )

        renderOverviewCard(
            textView = binding.runningSessionView,
            title = when {
                showUnavailableOverviewCards -> "Live session unavailable"
                runningSession != null -> "Running now: ${runningSession.name}"
                else -> "No active session"
            },
            details = when {
                showUnavailableOverviewCards ->
                    "Local browsing still works, but live session monitoring is paused."
                runningSession != null ->
                    "#${runningSession.id} • tap to open"
                else -> "Nothing is actively running right now."
            },
            visible = showUnavailableOverviewCards || runningSession != null || latestProjects.isNotEmpty(),
            enabled = diagnostics.state == ControlPlaneState.HEALTHY && runningSession != null
        )

        renderOverviewCard(
            textView = binding.resumableSessionView,
            title = when {
                showUnavailableOverviewCards -> "Resumable work unavailable"
                resumableSession != null -> "Best resumable: ${resumableSession.name}"
                else -> ""
            },
            details = when {
                showUnavailableOverviewCards ->
                    "Reconnect to check which stopped run has the safest checkpoint."
                resumableSession != null ->
                    "#${resumableSession.id} • ${resumableSession.status}"
                else -> ""
            },
            visible = showUnavailableOverviewCards || resumableSession != null,
            enabled = diagnostics.state == ControlPlaneState.HEALTHY && resumableSession != null
        )
    }

    private fun renderOverviewCard(
        textView: TextView,
        title: String,
        details: String,
        visible: Boolean,
        enabled: Boolean,
    ) {
        textView.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) {
            return
        }

        textView.text = if (details.isBlank()) {
            title
        } else {
            "$title\n$details"
        }
        textView.alpha = if (enabled) 1f else 0.9f
        textView.isClickable = enabled
        textView.isFocusable = enabled
    }

    private fun openLatestFailure() {
        val session = latestSessions.firstOrNull {
            it.status.equals("failed", true) || it.status.equals("stopped", true)
        } ?: return
        openSession(session)
    }

    private fun openRunningSession() {
        val session = latestSessions.firstOrNull {
            it.status.equals("running", true) || it.isActive
        } ?: return
        openSession(session)
    }

    private fun openResumableSession() {
        val session = latestSessions.firstOrNull {
            it.status.equals("paused", true) || it.status.equals("stopped", true)
        } ?: return
        openSession(session)
    }

    private fun openSession(session: MobileSessionListItem) {
        startActivity(
            Intent(this, SessionDetailActivity::class.java).apply {
                putExtra("session_id", session.id.toString())
                putExtra("session_name", session.name)
            }
        )
    }

    private fun openProject(project: Project) {
        val intent = Intent(this, ProjectDetailActivity::class.java).apply {
            putExtra("project_id", project.getProjectId())
            putExtra("project_name", project.name)
        }
        startActivity(intent)
    }

    private fun toggleProjectPin(project: Project) {
        val pinned = prefsManager.togglePinnedProject(project.getProjectId())
        latestProjects = sortProjectsForDisplay(latestProjects)
        applyVisibleFilters()
        Snackbar.make(
            binding.root,
            if (pinned) R.string.project_pinned else R.string.project_unpinned,
            Snackbar.LENGTH_SHORT
        ).show()
    }

    private fun scrollToSection(target: View) {
        val topInset = resources.getDimensionPixelSize(R.dimen.space_md)
        binding.taskListScrollView.post {
            binding.taskListScrollView.smoothScrollTo(0, (target.top - topInset).coerceAtLeast(0))
        }
    }

    private fun applyVisibleFilters() {
        val query = searchText().lowercase()
        visibleProjects = if (query.isBlank()) {
            latestProjects
        } else {
            latestProjects.filter { project ->
                project.name.lowercase().contains(query) ||
                        (project.description?.lowercase()?.contains(query) == true) ||
                        project.getProjectId().lowercase().contains(query)
            }
        }
        projectProgressAdapter.submitList(visibleProjects)
        renderOverviewDetails()
        showTasks()
    }

    private fun sortProjectsForDisplay(projects: List<Project>): List<Project> {
        return projects.sortedWith(
            compareByDescending<Project> { prefsManager.isProjectPinned(it.getProjectId()) }
                .thenBy { it.name.lowercase() }
        )
    }

    /** One header for each project that has Tasks of the chosen kind, and the Tasks of the opened ones. */
    private fun showTasks() {
        val searching = searchText().isNotEmpty()
        val found = searchResult?.getOrNull()?.filter(::matchesChip)?.groupBy { it.projectId }
        val items = mutableListOf<GroupedTaskAdapter.ListItem>()
        for (project in latestProjects) {
            val projectId = project.getProjectId()
            val tasks = if (searching) found?.get(projectId) else loadedTasks[projectId]?.filter(::matchesChip)
            val count = if (searching) tasks?.size ?: 0 else project.tasks?.let(::countForChip) ?: 0
            if (count == 0) continue
            val isExpanded = projectId in expandedProjectIds
            items.add(GroupedTaskAdapter.ListItem.Header(projectId, project.name, count, isExpanded))
            if (isExpanded) tasks?.forEach { items.add(GroupedTaskAdapter.ListItem.Task(it)) }
        }
        groupedTaskAdapter.submitList(items)

        binding.recyclerView.visibility = View.VISIBLE
        binding.emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyView.text = when {
            orchestratorApiClient == null -> "Orchestrator not configured. Please configure it in Settings."
            !projectsAnswered -> "Loading…"
            searching && searchResult == null -> "Searching…"
            searching -> searchResult?.exceptionOrNull()?.message ?: "No Task matches."
            else -> "No tasks available"
        }
    }

    private fun countForChip(tasks: TaskStatsResponse) = when (currentTaskFilterMode) {
        TaskFilterMode.ALL -> tasks.total
        TaskFilterMode.PENDING -> tasks.pending
        TaskFilterMode.ACTIVE -> tasks.running
        TaskFilterMode.DONE -> tasks.done
        TaskFilterMode.FAILED -> tasks.failed
    }

    private fun matchesChip(task: OrchestTask): Boolean {
        val status = resolveOrchestTaskStatus(task)
        return when (currentTaskFilterMode) {
            TaskFilterMode.ALL -> true
            TaskFilterMode.PENDING -> status == "pending"
            TaskFilterMode.ACTIVE -> status in setOf("in_progress", "running", "executing", "approved")
            TaskFilterMode.DONE -> status in setOf("completed", "done", "success")
            TaskFilterMode.FAILED -> status in setOf("failed", "timeout", "rejected")
        }
    }

    private fun resolveOrchestTaskStatus(task: OrchestTask) = when {
        task.status == "unknown" && task.hasActiveSession -> "running"
        task.status == "unknown" -> task.sessionStatus?.lowercase() ?: "pending"
        else -> task.status.lowercase()
    }

    private fun viewOrchestTaskDetails(task: OrchestTask) {
        startActivity(Intent(this, TaskDetailActivity::class.java).apply {
            putExtra("task_id", task.taskId)
        })
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.task_list_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            R.id.action_settings -> {
                startActivity(Intent(this, com.user.ui.activities.SettingsActivity::class.java))
                true
            }
            R.id.action_refresh -> {
                refresh()
                Snackbar.make(binding.root, "Syncing with Orchestrator...", Snackbar.LENGTH_SHORT).show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
