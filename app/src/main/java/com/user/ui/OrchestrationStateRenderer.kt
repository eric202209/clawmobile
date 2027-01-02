package com.user.ui

import com.user.data.MobileSessionSummaryResponse
import com.user.data.OrchestrationState

object OrchestrationStateRenderer {

    private val PHASE_LABELS = mapOf(
        "step_executing" to "Executing",
        "awaiting_input" to "Awaiting Input",
        "completion_repair" to "Fixing Output",
        "repair_churn_limit" to "Completion Repair Limit",
        "cancelled" to "Cancelled",
        "failed" to "Failed",
        "done" to "Complete"
    )

    private val TERMINAL_REASON_LABELS = mapOf(
        "completion_repair" to "Fixing output",
        "repair_churn_limit" to "Completion repair churn limit hit"
    )

    private val ACTION_LABELS = mapOf(
        "view_logs" to "View Logs",
        "view_timeline" to "View Timeline",
        "view_recovery_context" to "View Recovery Context",
        "start_session" to "Start",
        "pause_session" to "Pause",
        "stop_session" to "Stop",
        "resume_session" to "Resume",
        "submit_guidance" to "Submit Guidance",
        "retry_task" to "Retry Task"
    )

    fun phaseLabel(phase: String?): String =
        if (phase == null) "—" else PHASE_LABELS[phase] ?: humanize(phase)

    fun terminalReasonLabel(reason: String?): String? =
        reason?.let { TERMINAL_REASON_LABELS[it] ?: humanize(it) }

    fun actionLabel(action: String): String =
        ACTION_LABELS[action] ?: humanize(action)

    fun isOperatorPause(state: OrchestrationState): Boolean =
        "resume_session" in state.allowedActions && "submit_guidance" !in state.allowedActions

    fun isHitlWait(state: OrchestrationState): Boolean =
        "submit_guidance" in state.allowedActions

    fun attemptLabel(attemptStatus: String?): String =
        attemptStatus?.let(::humanize) ?: "None yet"

    enum class NextStep { RESUME, WAIT, RETRY, NEW_ATTEMPT, NONE }

    /** Advises only what Orchestrator offers for this session now. */
    fun nextStep(status: String, state: OrchestrationState?): NextStep {
        val actions = state?.allowedActions ?: return NextStep.NONE
        return when {
            "resume_session" in actions -> NextStep.RESUME
            "pause_session" in actions -> NextStep.WAIT
            "retry_task" in actions -> NextStep.RETRY
            status.lowercase() in setOf("paused", "stopped") -> NextStep.NEW_ATTEMPT
            else -> NextStep.NONE
        }
    }

    /** Why this session's own latest attempt failed, or null if it did not. */
    fun failureText(summary: MobileSessionSummaryResponse): String? {
        val state = summary.orchestrationState
        if (state?.attemptStatus != "failed" && !summary.status.equals("failed", true)) return null
        val recorded = summary.activeAlert?.takeIf { it.level.equals("error", true) }?.message
        return listOfNotNull(summary.attemptFailureExplanation, recorded)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n")
            .ifEmpty { state?.attemptFailureReason?.let(::humanize) ?: "The logs say more." }
    }

    private fun humanize(raw: String): String =
        raw.replace('_', ' ').replace('-', ' ')
            .split(' ')
            .joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
}
