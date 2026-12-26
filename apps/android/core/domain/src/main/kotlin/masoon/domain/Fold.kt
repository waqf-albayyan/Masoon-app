package masoon.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Sentinel "beginning of plan" date for overrides without effective_from (§11.20/D-032.5). */
val BEGINNING_OF_PLAN: LocalDate = LocalDate(1, 1, 1)

/** A policy patch effective from a date (PRD §7.3 effective_policy_timeline). */
data class PolicyPatchEntry(val effectiveFrom: LocalDate, val patch: JsonObject)

/** Pause span; open (still paused) when resumeAnchor is null. */
data class PauseSpan(val from: LocalDate, val resumeAnchor: LocalDate?)

/**
 * One `plan.curriculum_upgraded` fold (D-054): the plan switches to `slug@version` from
 * [effectiveFrom] (inclusive) onward. [version] is empty when the event omitted it.
 */
data class CurriculumChange(val effectiveFrom: LocalDate, val slug: String, val version: String) {
    /** `CurriculumSet` lookup key. */
    val key: String get() = "$slug@$version"
}

data class ReplayDiagnostic(val eventId: String, val code: ReplayIssue)

private val patchKeys = setOf(
    "new_amount", "target_range", "memorization_order", "active_weekdays", "listening_days",
    "listening_count", "takrar_count", "takrar_spacing_minutes", "murajaah_daily_ceiling",
    "recovery_policy", "cycle_week_mode", "sessions", "separate_session_completion",
    "murajaah_ramp", "variable_overrides", "evidence_policy",
)

/**
 * Deterministic fold of the event log (ENGINE_SEMANTICS §9).
 * Task status truth: completed iff a non-superseded task.completed exists and no later
 * (fold-order) task.uncompleted negates it.
 */
data class FoldResult(
    val completed: Set<String>,
    /** Advancement passes, including named listeners. See [verificationSources] for provenance. */
    val verifiedCompleted: Set<String>,
    val started: Set<String>,
    val excused: Set<String>,
    val policyPatches: List<PolicyPatchEntry>,
    val pauses: List<PauseSpan>,
    val recoveryDates: List<LocalDate>,
    val declaredStartingState: LearnerStartingState?,
    /**
     * Curriculum-switch timeline folded from `plan.curriculum_upgraded` (D-054): append-only in
     * fold order, one entry per well-formed event. Resolve a date with [curriculumOn]. Defaulted
     * so every existing construction site is unaffected — the base curriculum applies whenever
     * this is empty, which is every frozen fixture today.
     */
    val curriculumTimeline: List<CurriculumChange> = emptyList(),
    val verificationSources: Map<String, VerificationSource> = emptyMap(),
    val diagnostics: List<ReplayDiagnostic> = emptyList(),
)

/**
 * Fold order: all acked events by server_seq, then local-unacked by (device_id, client_seq).
 * Superseded events fold as no-ops for state.
 */
fun foldOrder(events: List<PlanEvent>): List<PlanEvent> =
    events.sortedWith(
        compareBy<PlanEvent> { it.serverSeq == null }
            .thenBy { it.serverSeq ?: 0L }
            .thenBy { if (it.serverSeq == null) it.deviceId else "" }
            .thenBy { if (it.serverSeq == null) it.clientSeq else 0L }
            .thenBy { it.eventId }
    )

/** Original claims stay inert. Only a separate canonical completion of the dated task resolves review. */
fun outstandingReviews(events: List<PlanEvent>): Map<String, String> {
    val claims = events.filter { it.schemaVersion == 1 && it.type == "task.completion_pending" && it.supersededBy == null }
    if (claims.isEmpty()) return emptyMap()
    val accepted = mutableMapOf<Pair<String, LocalDate>, Long>()
    for (event in events) {
        if (event.schemaVersion != 1 || event.supersededBy != null) continue
        val done = event.payload as? EventPayload.TaskCompleted ?: continue
        val seq = event.serverSeq ?: continue
        val key = done.taskUid to (done.date ?: continue)
        accepted[key] = maxOf(accepted[key] ?: 0L, seq)
    }
    return buildMap {
        for (claim in claims) {
            val fields = (claim.payload as? EventPayload.Opaque)?.rawEvent?.get("payload") as? JsonObject ?: continue
            val uid = (fields["task_uid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val raw = (fields["date"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: claim.occurredAtLocal.take(10)
            val date = runCatching { LocalDate.parse(raw) }.getOrNull() ?: continue
            if ((accepted[uid to date] ?: 0L) <= (claim.serverSeq ?: 0L)) put(claim.eventId, uid)
        }
    }
}

fun foldEvents(events: List<PlanEvent>): FoldResult {
    val completed = LinkedHashSet<String>()
    val awaitingReview = outstandingReviews(events).values.toSet()
    val verificationSources = linkedMapOf<String, VerificationSource>()
    val diagnostics = mutableListOf<ReplayDiagnostic>()
    val started = LinkedHashSet<String>()
    val excused = LinkedHashSet<String>()
    val policyPatches = mutableListOf<PolicyPatchEntry>()
    val pauses = mutableListOf<PauseSpan>()
    val recoveryDates = mutableListOf<LocalDate>()
    val curriculumTimeline = mutableListOf<CurriculumChange>()
    var startingState: LearnerStartingState? = null

    fun appendPatch(eventId: String, from: LocalDate, patch: JsonObject) {
        if (patch.keys.any { it !in patchKeys }) diagnostics.add(ReplayDiagnostic(eventId, ReplayIssue.UNKNOWN_PATCH_KEY))
        policyPatches.add(PolicyPatchEntry(from, patch))
    }

    for (e in foldOrder(events)) {
        if (e.schemaVersion != 1) {
            diagnostics.add(ReplayDiagnostic(e.eventId, ReplayIssue.UNSUPPORTED_VERSION))
            continue
        }
        if (e.supersededBy != null) continue // no-op for state (I-2), retained for history
        when (val p = e.payload) {
            is EventPayload.TaskStarted -> started.add(p.taskUid)
            is EventPayload.TaskCompleted -> {
                if (e.serverSeq == null && p.taskUid in awaitingReview) continue
                completed.add(p.taskUid)
                // Last live completion wins, so a re-completion can flip verified
                // either way (teacher accepts, then rejects and re-marks).
                if (p.verified) {
                    verificationSources[p.taskUid] = p.verificationSource ?: VerificationSource.LEGACY
                } else {
                    verificationSources.remove(p.taskUid)
                }
            }
            is EventPayload.TaskUncompleted -> {
                completed.remove(p.taskUid)
                verificationSources.remove(p.taskUid)
            }
            is EventPayload.TaskExcused -> excused.add(p.taskUid)
            is EventPayload.PolicyChanged -> appendPatch(e.eventId, p.effectiveFrom, p.patch)
            is EventPayload.OverrideApplied ->
                appendPatch(e.eventId, p.effectiveFrom ?: BEGINNING_OF_PLAN, p.patch)
            is EventPayload.CurriculumUpgraded -> {
                if (p.slug.isBlank()) {
                    diagnostics.add(ReplayDiagnostic(e.eventId, ReplayIssue.MALFORMED_SWITCH))
                    continue
                }
                curriculumTimeline.add(CurriculumChange(p.effectiveFrom, p.slug, p.version))
                // A bundled policy_patch rides the SAME effective_from into the existing policy
                // timeline — NOT a supervisor override, so it uses the plain policy-change append.
                p.policyPatch?.let { appendPatch(e.eventId, p.effectiveFrom, it) }
            }
            is EventPayload.RecoveryApplied -> recoveryDates.add(p.date)
            is EventPayload.Paused -> {
                if (pauses.isEmpty() || pauses.last().resumeAnchor != null) pauses.add(PauseSpan(p.from, null))
            }
            is EventPayload.Resumed -> {
                val open = pauses.indexOfLast { it.resumeAnchor == null }
                if (open >= 0) pauses[open] = pauses[open].copy(resumeAnchor = p.anchor)
            }
            is EventPayload.StartingStateDeclared -> startingState = p.state
            is EventPayload.DayClosed -> Unit // bookkeeping marker; misses are derived, not stored
            is EventPayload.Opaque -> p.issue?.let { diagnostics.add(ReplayDiagnostic(e.eventId, it)) }
        }
    }

    return FoldResult(
        completed = completed,
        verifiedCompleted = verificationSources.keys,
        verificationSources = verificationSources,
        diagnostics = diagnostics,
        started = started,
        excused = excused,
        policyPatches = policyPatches.sortedBy { it.effectiveFrom },
        pauses = pauses,
        recoveryDates = recoveryDates.sorted(),
        declaredStartingState = startingState,
        curriculumTimeline = curriculumTimeline.toList(),
    )
}

/**
 * The curriculum in force on [d] (D-054): the entry with the greatest `effectiveFrom <= d`, ties
 * broken by fold order (the later fold wins, mirroring how a later [policyPatches] entry at the
 * same date wins). Null means "no switch applies" — the plan's base curriculum stands.
 */
fun FoldResult.curriculumOn(d: LocalDate): CurriculumChange? {
    var best: CurriculumChange? = null
    for (c in curriculumTimeline) {
        if (c.effectiveFrom > d) continue
        if (best == null || c.effectiveFrom >= best.effectiveFrom) best = c
    }
    return best
}

/** Is date D inside a pause span (no tasks, no misses — ENGINE_SEMANTICS §8)? */
fun FoldResult.isPaused(d: LocalDate): Boolean =
    pauses.any { span -> d >= span.from && (span.resumeAnchor == null || d < span.resumeAnchor) }

/** Derived task status (DOMAIN_MODEL §3 invariants; never stored as truth). */
enum class TaskStatus { PENDING, IN_PROGRESS, COMPLETED, MISSED, EXCUSED }

fun deriveStatus(
    taskUid: String,
    taskDate: LocalDate,
    today: LocalDate,
    fold: FoldResult,
    windowClosesOn: LocalDate? = null,
): TaskStatus = when {
    fold.completed.contains(taskUid) -> TaskStatus.COMPLETED
    fold.excused.contains(taskUid) -> TaskStatus.EXCUSED
    (windowClosesOn ?: taskDate) < today -> TaskStatus.MISSED
    fold.started.contains(taskUid) -> TaskStatus.IN_PROGRESS
    else -> TaskStatus.PENDING
}
