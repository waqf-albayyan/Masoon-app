public enum VerificationSource: String, Sendable {
    case teacher = "teacher_verification"
    case legacy = "legacy_verified"
    case namedListener = "named_listener_attestation"
}

public struct ReplayDiagnostic: Equatable, Sendable {
    public enum Code: String, Sendable {
        case unsupportedVersion = "unsupported_version"
        case malformedSwitch = "malformed_switch"
        case malformedPolicy = "malformed_policy"
        case malformedPause = "malformed_pause"
        case unknownPatchKey = "unknown_patch_key"
    }
    public let eventId: String
    public let code: Code
}

/// Deterministic event fold (ENGINE_SEMANTICS §9, DOMAIN_MODEL I-3).
///
/// Fold order: all acked events by `server_seq`, then local-unacked events by
/// `(device_id, client_seq)`. Superseded events fold as state no-ops but remain
/// available for history/status derivation.

public struct FoldedEvents: Equatable, Sendable {
    public var diagnostics: [ReplayDiagnostic] = []
    /// task_uid -> completion info for non-superseded, non-uncompleted completions.
    public var completions: [String: TaskCompletion] = [:]
    /// task_uids excused by teacher/supervisor.
    public var excused: Set<String> = []
    /// Policy patches in fold order: `plan.policy_changed` and `override.applied`
    /// both contribute `{effective_from, patch}` entries. Day D uses every entry
    /// with `effective_from <= D`, applied in fold order (ENGINE_SEMANTICS §9).
    public var policyTimeline: [PolicyPatch] = []
    /// Curriculum-switch timeline, folded from `plan.curriculum_upgraded`
    /// (D-054): append-only in fold order, one entry per well-formed event.
    /// Day D resolves to the entry with the greatest `effectiveFrom <= D`
    /// (ties broken by fold order — the later fold wins, mirroring how a
    /// later `policyTimeline` entry at the same date wins); `baseCurriculum`
    /// applies before the earliest entry or when the timeline is empty
    /// (every fixture today: Batch 3 Stage 3, PC-4).
    public var curriculumTimeline: [CurriculumChange] = []
    /// Closed/open pause spans: generation emits nothing on a date inside
    /// `[pausedFrom, resumeAnchor)`; an open span pauses through the end.
    public var pauseSpans: [PauseSpan] = []
    /// Dates on which `plan.recovery_applied` folded (redistribute activation).
    public var recoveryApplications: [RecoveryApplication] = []
    /// Latest `starting_state.declared/amended` payload, if any.
    public var startingStateOverride: JSONValue? = nil
    /// Explicit status transitions observed (activation only; completed is derived).
    public var activated: Bool = false

    public struct TaskCompletion: Equatable, Sendable {
        public let eventId: String
        public let verificationSource: VerificationSource?
        public var verifiedForAdvancement: Bool { verificationSource != nil }
        public var staffVerified: Bool { verificationSource == .teacher || verificationSource == .legacy }
        /// Compatibility for existing curriculum gates. Use staffVerified for assessment status.
        public var teacherVerified: Bool { verifiedForAdvancement }
        /// D-032: the task instance's plan-LocalDate from `payload.date`,
        /// falling back to the local-date part of `occurred_at_local` (which is
        /// when the actor acted and may differ under D-021 backdating).
        /// Ledgers key on this, never on receipt time.
        public let date: LocalDate?
        public init(eventId: String, teacherVerified: Bool, date: LocalDate?) {
            self.init(eventId: eventId, verificationSource: teacherVerified ? .teacher : nil, date: date)
        }
        public init(eventId: String, verificationSource: VerificationSource?, date: LocalDate?) {
            self.eventId = eventId
            self.verificationSource = verificationSource
            self.date = date
        }
    }

    public struct PolicyPatch: Equatable, Sendable {
        /// nil = effective from the beginning of the plan (D-032(5):
        /// `override.applied` without `effective_from` is never silently narrowed).
        public let effectiveFrom: LocalDate?
        public let patch: JSONValue
        public let isOverride: Bool
        public init(effectiveFrom: LocalDate?, patch: JSONValue, isOverride: Bool) {
            self.effectiveFrom = effectiveFrom
            self.patch = patch
            self.isOverride = isOverride
        }
        public func isEffective(on date: LocalDate) -> Bool {
            guard let from = effectiveFrom else { return true }
            return from <= date
        }
    }

    public struct PauseSpan: Equatable, Sendable {
        public let from: LocalDate
        /// First generating date after the pause (`plan.resumed` anchor); nil = still paused.
        public let resumeAnchor: LocalDate?
        public init(from: LocalDate, resumeAnchor: LocalDate?) {
            self.from = from
            self.resumeAnchor = resumeAnchor
        }
        public func contains(_ date: LocalDate) -> Bool {
            if date < from { return false }
            if let anchor = resumeAnchor { return date < anchor }
            return true
        }
    }

    public struct RecoveryApplication: Equatable, Sendable {
        public let date: LocalDate
        public init(date: LocalDate) { self.date = date }
    }

    /// One `plan.curriculum_upgraded` fold (D-054): the plan switches to
    /// `slug@version` from `effectiveFrom` (inclusive) onward.
    public struct CurriculumChange: Equatable, Sendable {
        public let effectiveFrom: LocalDate
        public let slug: String
        /// Empty string when the event omits `version` — never fatal; PC-4's
        /// `EngineRun.cur(_:)` falls back to `baseCurriculum` when the
        /// resulting "slug@version" key has no `CurriculumSet.byKey` entry.
        public let version: String
        public init(effectiveFrom: LocalDate, slug: String, version: String) {
            self.effectiveFrom = effectiveFrom
            self.slug = slug
            self.version = version
        }
    }

    public init() {}

    public func isPaused(on date: LocalDate) -> Bool {
        pauseSpans.contains { $0.contains(date) }
    }
}

public enum EventFold {
    private static let patchKeys: Set<String> = [
        "new_amount", "target_range", "memorization_order", "active_weekdays", "listening_days",
        "listening_count", "takrar_count", "takrar_spacing_minutes", "murajaah_daily_ceiling",
        "recovery_policy", "cycle_week_mode", "sessions", "separate_session_completion",
        "murajaah_ramp", "variable_overrides", "evidence_policy",
    ]

    private static func verificationSource(_ payload: JSONValue) -> VerificationSource? {
        if let evidence = payload["evidence"] {
            switch evidence["kind"]?.stringValue {
            case TasmeeAttestation.evidenceKind:
                return TasmeeAttestation.isVerifiedEvidence(evidence) ? .namedListener : nil
            case "teacher_verification": return .teacher
            default: break
            }
        }
        return payload["verified"]?.boolValue == true ? .legacy : nil
    }

    private static func date(_ value: JSONValue?) -> LocalDate? {
        guard let text = value?.stringValue, let day = LocalDate(iso: text), day.isoString == text else { return nil }
        return day
    }

    /// Total fold order (I-3): acked by server_seq, then unacked by (device_id, client_seq).
    public static func foldOrder(_ events: [PlanEvent]) -> [PlanEvent] {
        let acked = events.filter { $0.serverSeq != nil }.sorted {
            if $0.serverSeq != $1.serverSeq { return $0.serverSeq! < $1.serverSeq! }
            return $0.eventId < $1.eventId
        }
        let unacked = events.filter { $0.serverSeq == nil }.sorted {
            if $0.deviceId != $1.deviceId { return $0.deviceId < $1.deviceId }
            if $0.clientSeq != $1.clientSeq { return $0.clientSeq < $1.clientSeq }
            return $0.eventId < $1.eventId
        }
        return acked + unacked
    }

    /// The original claim never earns credit. Only a later, separate canonical
    /// completion for the same dated task can release its review hold.
    public static func outstandingReviews(_ events: [PlanEvent]) -> [String: String] {
        let claims = events.filter {
            $0.schemaVersion == 1 && $0.type == PlanEventType.completionPending && $0.supersededBy == nil
        }
        guard !claims.isEmpty else { return [:] }
        var accepted: [String: [String: Int64]] = [:]
        for event in events where event.schemaVersion == 1 && event.supersededBy == nil
            && event.type == PlanEventType.taskCompleted {
            guard let seq = event.serverSeq, let uid = event.payload["task_uid"]?.stringValue,
                  let date = event.payload["date"]?.stringValue ?? event.occurredOnLocalDate?.isoString else { continue }
            accepted[uid, default: [:]][date] = max(accepted[uid]?[date] ?? 0, seq)
        }
        var open: [String: String] = [:]
        for event in claims {
            guard let uid = event.payload["task_uid"]?.stringValue,
                  let date = event.payload["date"]?.stringValue ?? event.occurredOnLocalDate?.isoString else { continue }
            if (accepted[uid]?[date] ?? 0) <= (event.serverSeq ?? 0) { open[event.eventId] = uid }
        }
        return open
    }

    public static func fold(_ events: [PlanEvent]) -> FoldedEvents {
        var state = FoldedEvents()
        let awaitingReview = Set(outstandingReviews(events).values)
        var openPauseFrom: LocalDate? = nil

        for event in foldOrder(events) {
            func diagnose(_ code: ReplayDiagnostic.Code) {
                state.diagnostics.append(ReplayDiagnostic(eventId: event.eventId, code: code))
            }
            func appendPatch(_ patch: JSONValue, from: LocalDate?, isOverride: Bool) {
                if patch.objectValue?.keys.contains(where: { !patchKeys.contains($0) }) == true {
                    diagnose(.unknownPatchKey)
                }
                state.policyTimeline.append(FoldedEvents.PolicyPatch(
                    effectiveFrom: from, patch: patch, isOverride: isOverride))
            }
            guard event.schemaVersion == 1 else {
                diagnose(.unsupportedVersion)
                continue
            }
            // Superseded events fold as no-ops for state (DOMAIN_MODEL I-2).
            if event.supersededBy != nil { continue }

            // D-032: task.* events key on payload.date, falling back to the
            // local-date part of occurred_at_local for legacy events.
            let taskDate = event.payload["date"]?.stringValue.flatMap(LocalDate.init(iso:))
                ?? event.occurredOnLocalDate

            switch event.type {
            case PlanEventType.taskCompleted:
                guard let uid = event.payload["task_uid"]?.stringValue else { continue }
                if event.serverSeq == nil && awaitingReview.contains(uid) { continue }
                state.completions[uid] = FoldedEvents.TaskCompletion(
                    eventId: event.eventId, verificationSource: verificationSource(event.payload), date: taskDate)

            case PlanEventType.taskUncompleted:
                guard let uid = event.payload["task_uid"]?.stringValue else { continue }
                state.completions.removeValue(forKey: uid)

            case PlanEventType.taskExcused:
                guard let uid = event.payload["task_uid"]?.stringValue else { continue }
                state.excused.insert(uid)

            case PlanEventType.planPolicyChanged, PlanEventType.overrideApplied:
                let isOverride = event.type == PlanEventType.overrideApplied
                let explicit = event.payload["effective_from"]
                let from = date(explicit)
                guard let patch = event.payload["patch"], patch.objectValue != nil,
                      from != nil || (isOverride && explicit == nil)
                else {
                    diagnose(.malformedPolicy)
                    continue
                }
                appendPatch(patch, from: from, isOverride: isOverride)

            case PlanEventType.planCurriculumUpgraded:
                // Validate the complete switch before changing either timeline.
                let version = event.payload["version"]
                let patch = event.payload["policy_patch"]
                guard let slug = event.payload["slug"]?.stringValue, slug.contains(where: { !$0.isWhitespace }),
                      let from = date(event.payload["effective_from"]),
                      version == nil || version?.stringValue != nil,
                      patch == nil || patch?.objectValue != nil
                else {
                    diagnose(.malformedSwitch)
                    continue
                }
                state.curriculumTimeline.append(FoldedEvents.CurriculumChange(
                    effectiveFrom: from, slug: slug, version: version?.stringValue ?? ""))
                if let patch { appendPatch(patch, from: from, isOverride: false) }

            case PlanEventType.planPaused:
                let explicit = event.payload["effective_from"]
                let legacy = event.payload["from"]
                let from: LocalDate?
                if let value = explicit ?? legacy {
                    from = date(value)
                } else {
                    from = event.occurredOnLocalDate
                }
                guard let from, explicit == nil || legacy == nil || explicit == legacy else {
                    diagnose(.malformedPause)
                    continue
                }
                if openPauseFrom == nil { openPauseFrom = from }

            case PlanEventType.planResumed:
                if let from = openPauseFrom {
                    let anchor = event.payload["anchor"]?.stringValue.flatMap(LocalDate.init(iso:))
                        ?? event.occurredOnLocalDate
                    state.pauseSpans.append(FoldedEvents.PauseSpan(from: from, resumeAnchor: anchor))
                    openPauseFrom = nil
                }

            case PlanEventType.planRecoveryApplied:
                let date = event.payload["effective_from"]?.stringValue.flatMap(LocalDate.init(iso:))
                    ?? event.occurredOnLocalDate
                if let d = date {
                    state.recoveryApplications.append(FoldedEvents.RecoveryApplication(date: d))
                }

            case PlanEventType.startingStateDeclared, PlanEventType.startingStateAmended:
                state.startingStateOverride = event.payload

            case PlanEventType.planActivated:
                state.activated = true

            default:
                // Unknown types are preserved opaquely (I-4); no state effect here.
                continue
            }
        }

        if let from = openPauseFrom {
            state.pauseSpans.append(FoldedEvents.PauseSpan(from: from, resumeAnchor: nil))
        }
        return state
    }
}

// MARK: - Task status derivation (DOMAIN_MODEL §3 invariants)

public enum TaskStatus: String, Sendable {
    case pending, completed, verified, missed, excused, superseded
}

public enum TaskStatusDerivation {
    /// Status is derived, never stored as truth:
    /// completed ⟺ a non-superseded `task.completed` exists; verified adds
    /// teacher verification; missed ⟺ deadline < today ∧ no completion ∧ not
    /// excused, where deadline is `window.closesOn` when the task carries an
    /// engine-emitted submission window (e.g. the tasmeeʿ window — v1 audit
    /// 6.11), else the task's own `date`.
    ///
    /// Supply the submission window for tasks whose due date differs
    /// from their scheduled date.
    public static func status(
        taskUid: String,
        date: LocalDate,
        today: LocalDate,
        folded: FoldedEvents,
        window: (opensOn: LocalDate, closesOn: LocalDate)? = nil
    ) -> TaskStatus {
        if let completion = folded.completions[taskUid] {
            return completion.staffVerified ? .verified : .completed
        }
        if folded.excused.contains(taskUid) { return .excused }
        let deadline = window?.closesOn ?? date
        if deadline < today { return .missed }
        return .pending
    }
}
