package com.user.ui.tasks

import com.user.data.MobileTaskDetailResponse
import com.user.data.TaskChangeSetResponse
import com.user.data.TaskStatus

/**
 * What the review card of a Task offers.
 *
 * Orchestrator decides every review; this only keeps the card from offering
 * what it refuses, and names the attempt that was shown.
 */
data class WorkspaceReview(
    val visible: Boolean = false,
    val canAccept: Boolean = false,
    val canRequestChanges: Boolean = false,
    val canReject: Boolean = false,
    val canContinue: Boolean = false,
    /** The attempt whose changes are shown and reviewed. */
    val taskExecutionId: Int? = null,
    /** The earlier attempt to continue from, when the latest one kept no changes. */
    val earlierExecutionId: Int? = null,
    val outcome: Outcome? = null
) {
    enum class Outcome { PROMOTED, CHANGES_REQUESTED, REJECTED }

    companion object {
        private const val MAX_FILES = 20
        private const val MAX_LIMITATION = 700

        fun of(
            status: TaskStatus,
            workspaceStatus: String?,
            response: TaskChangeSetResponse?
        ): WorkspaceReview {
            val latest = response?.changeSet?.takeIf { it.changedCount > 0 }
            val earlierId = response?.earlierCandidate?.taskExecutionId
            val reviewedId = if (latest != null) response.taskExecutionId else earlierId
            val ended = status in setOf(TaskStatus.COMPLETED, TaskStatus.FAILED, TaskStatus.CANCELLED)

            val outcome = when {
                workspaceStatus == "promoted" -> Outcome.PROMOTED
                latest?.disposition == "rejected" -> Outcome.REJECTED
                workspaceStatus == "changes_requested" -> Outcome.CHANGES_REQUESTED
                else -> null
            }
            if (!ended) return WorkspaceReview()
            if (outcome != null) {
                return WorkspaceReview(
                    visible = true,
                    // Also the state after Reject; an ordinary retry is refused there.
                    canContinue = workspaceStatus == "changes_requested",
                    taskExecutionId = reviewedId,
                    earlierExecutionId = earlierId,
                    outcome = outcome
                )
            }

            val done = status == TaskStatus.COMPLETED
            // Older Tasks kept their result in a folder, without a change set.
            val readyWithoutChangeSet = done && workspaceStatus == "ready" && reviewedId == null
            if (reviewedId == null && !readyWithoutChangeSet) return WorkspaceReview()
            return WorkspaceReview(
                visible = true,
                // The mobile key names no user, so it cannot confirm deletions.
                canAccept = done && response?.acceptanceRefusal.isNullOrBlank() &&
                    (readyWithoutChangeSet || (latest != null && latest.deletedCount == 0)),
                canRequestChanges = true,
                canReject = done && latest != null,
                taskExecutionId = reviewedId,
                earlierExecutionId = earlierId
            )
        }

        /** The facts to read before a decision, one per line. */
        fun facts(response: TaskChangeSetResponse?): String {
            val changeSet = response?.changeSet ?: return ""
            val files = changeSet.added.map { "+ $it" } +
                changeSet.modified.map { "~ $it" } +
                changeSet.deleted.map { "- $it" }
            return buildList {
                addAll(files.take(MAX_FILES))
                if (files.size > MAX_FILES) add("… and ${files.size - MAX_FILES} more")
                val decision = response.reviewDecision
                if (decision?.heldForReview == true && !decision.reason.isNullOrBlank()) {
                    add("Held for review: ${readable(decision.reason)}")
                }
                response.acceptanceRefusal?.takeIf { it.isNotBlank() }?.let { add("Cannot be accepted: $it") }
                decision?.verification?.limitation?.takeIf { it.isNotBlank() }?.let {
                    val cut = if (it.length > MAX_LIMITATION) it.take(MAX_LIMITATION) + "…" else it
                    add("Checks: $cut")
                }
                val warnings = (changeSet.warningFlags + decision?.warningFlags.orEmpty()).distinct()
                if (warnings.isNotEmpty()) add("Warnings: ${warnings.joinToString { readable(it) }}")
                if (changeSet.deletedCount > 0) {
                    add("These changes delete files. Accept them in the dashboard, where the deletion can be confirmed.")
                }
                if (response.publicationUnresolved) {
                    add("An earlier publication of this project did not finish. Settle it in the dashboard first.")
                }
                response.earlierCandidate?.let {
                    add("Attempt ${it.taskExecutionId} kept ${it.changedCount} changed files that can be continued.")
                }
                if (files.isNotEmpty()) add("Only file names are shown here. The dashboard shows the differences.")
            }.joinToString("\n")
        }

        /** Why the latest attempt ended without a result, as Orchestrator explains it. */
        fun failure(detail: MobileTaskDetailResponse?): String? {
            val attempt = detail?.latestAttempt ?: return null
            return buildList {
                if (attempt.stoppedByUser) add("The run was stopped by the user.")
                attempt.failureExplanation?.takeIf { it.isNotBlank() }?.let { add(it) }
                attempt.failingTests?.takeIf { it.tests.isNotEmpty() }?.let { failing ->
                    add("Failing tests: ${failing.tests.take(5).joinToString()}")
                    if (failing.checkPassedBefore) add("The same check passed without the change.")
                }
            }.joinToString("\n").takeIf { it.isNotBlank() }
        }

        private fun readable(code: String) = code.replace('_', ' ')
    }
}
