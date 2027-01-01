package com.user.ui

import com.google.gson.Gson
import com.user.data.MobileTaskDetailResponse
import com.user.data.TaskChangeSetResponse
import com.user.data.TaskStatus
import com.user.ui.tasks.WorkspaceReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceReviewTest {

    /** The names and nesting of `GET /mobile/tasks/{id}/change-set`. */
    private fun changes(deleted: Int = 0, disposition: String = "captured", more: String = "") =
        Gson().fromJson(
            """
            {"task_id": 7, "task_execution_id": 41,
             "change_set": {"modified_files": ["src/a.py"], "modified_count": 1,
               "deleted_files": [${if (deleted > 0) "\"old.py\"" else ""}],
               "deleted_count": $deleted, "changed_count": ${1 + deleted},
               "warning_flags": ["dependency_change"], "disposition": "$disposition"},
             "review_decision": {"held_for_review": true, "reason": "task_scope_requires_review"}
             $more}
            """.trimIndent(),
            TaskChangeSetResponse::class.java
        )

    private val empty = Gson().fromJson(
        """
        {"task_id": 7, "task_execution_id": 42, "change_set": {"changed_count": 0},
         "earlier_candidate": {"task_execution_id": 41, "changed_count": 3}}
        """.trimIndent(),
        TaskChangeSetResponse::class.java
    )

    @Test
    fun heldChangesCanBeDecidedForTheShownAttempt() {
        val review = WorkspaceReview.of(TaskStatus.COMPLETED, "ready", changes())
        assertTrue(review.visible && review.canAccept && review.canRequestChanges && review.canReject)
        assertEquals(41, review.taskExecutionId)
        assertFalse(review.canContinue)
    }

    @Test
    fun deletionsAreNotAcceptedFromMobile() {
        val review = WorkspaceReview.of(TaskStatus.COMPLETED, "ready", changes(deleted = 1))
        assertFalse(review.canAccept)
        assertTrue(review.canReject)
        assertTrue(WorkspaceReview.facts(changes(deleted = 1)).contains("delete files"))
    }

    @Test
    fun whatOrchestratorWouldRefuseIsNotOffered() {
        val refused = changes(more = ", \"acceptance_refusal\": \"1 test(s) fail\"")
        val review = WorkspaceReview.of(TaskStatus.COMPLETED, "ready", refused)
        assertFalse(review.canAccept)
        assertTrue(review.visible && review.canRequestChanges && review.canReject)
        assertTrue(WorkspaceReview.facts(refused).contains("Cannot be accepted: 1 test(s) fail"))
        val allowed = changes(more = ", \"acceptance_refusal\": null")
        assertTrue(WorkspaceReview.of(TaskStatus.COMPLETED, "ready", allowed).canAccept)
    }

    @Test
    fun aFailedOrStoppedTaskWithChangesCanOnlyBeSentBack() {
        for (status in listOf(TaskStatus.FAILED, TaskStatus.CANCELLED)) {
            val review = WorkspaceReview.of(status, "not_created", changes())
            assertTrue(review.visible && review.canRequestChanges)
            assertFalse(review.canAccept || review.canReject)
        }
        assertFalse(WorkspaceReview.of(TaskStatus.FAILED, "not_created", null).visible)
        assertFalse(WorkspaceReview.of(TaskStatus.IN_PROGRESS, "ready", changes()).visible)
        assertFalse(WorkspaceReview.of(TaskStatus.COMPLETED, "not_created", null).visible)
    }

    @Test
    fun changesOfAnEarlierAttemptAreNamed() {
        val review = WorkspaceReview.of(TaskStatus.FAILED, "not_created", empty)
        assertEquals(41, review.taskExecutionId)
        assertEquals(41, review.earlierExecutionId)
        assertTrue(review.canRequestChanges)
        assertFalse(review.canAccept)
    }

    @Test
    fun aSettledReviewOffersNoSecondDecision() {
        for ((workspace, disposition, outcome) in listOf(
            Triple("promoted", "promoted", WorkspaceReview.Outcome.PROMOTED),
            Triple("changes_requested", "rejected", WorkspaceReview.Outcome.REJECTED),
            Triple("changes_requested", "captured", WorkspaceReview.Outcome.CHANGES_REQUESTED)
        )) {
            val review = WorkspaceReview.of(TaskStatus.COMPLETED, workspace, changes(disposition = disposition))
            assertEquals(outcome, review.outcome)
            assertFalse(review.canAccept || review.canRequestChanges || review.canReject)
            assertEquals(workspace == "changes_requested", review.canContinue)
        }
    }

    @Test
    fun factsNameFilesReasonAndWarnings() {
        assertEquals(
            "~ src/a.py\nHeld for review: task scope requires review\nWarnings: dependency change\n" +
                "Only file names are shown here. The dashboard shows the differences.",
            WorkspaceReview.facts(changes())
        )
        val open = WorkspaceReview.facts(
            Gson().fromJson(
                """{"task_id": 7, "task_execution_id": 42, "change_set": {"changed_count": 1, "modified_files": ["src/a.py"]},
                    "review_decision": {"held_for_review": true, "reason": "task_scope_requires_review",
                        "task_behavior_verification": {"status": "x", "limitation": "1 new failure(s)"}}}""",
                TaskChangeSetResponse::class.java
            )
        )
        assertTrue(open, open.contains("\nChecks: 1 new failure(s)\n"))
        assertTrue(WorkspaceReview.facts(changes(more = ", \"publication_unresolved\": true")).contains("did not finish"))
        assertEquals("", WorkspaceReview.facts(null))
    }

    @Test
    fun theFailureIsExplainedByOrchestrator() {
        fun detail(attempt: String) =
            Gson().fromJson("""{"id": 7, "latest_attempt": $attempt}""", MobileTaskDetailResponse::class.java)
        assertEquals(
            "The work ran, but the result did not pass its checks.\nFailing tests: t.py::a",
            WorkspaceReview.failure(
                detail(
                    """{"failure_explanation": "The work ran, but the result did not pass its checks.",
                        "failing_tests": {"tests": ["t.py::a"], "check_passed_before": false}}"""
                )
            )
        )
        assertEquals("The run was stopped by the user.", WorkspaceReview.failure(detail("""{"stopped_by_user": true}""")))
        assertNull(WorkspaceReview.failure(detail("null")))
    }
}
