package masoon.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Data-boundary JSON parsing for policy / starting state / events (ENGINE_PARITY §4.1 shapes).
 * JSON values are converted to typed domain values here; nothing downstream touches JSON.
 */
object PolicyJson {

    fun parseAmount(el: JsonElement): QuranAmount {
        val o = el.jsonObject
        val unit = AmountUnit.fromCode(o.getValue("unit").jsonPrimitive.content)
        val value = o.getValue("value").jsonPrimitive.content // decimal string OR number literal
        return QuranAmount(unit, value)
    }

    fun parseRange(el: JsonElement): CanonicalRange {
        val o = el.jsonObject
        return CanonicalRange(
            surah = o.getValue("surah").jsonPrimitive.int,
            ayahStart = o.getValue("ayah_start").jsonPrimitive.int,
            ayahEnd = o.getValue("ayah_end").jsonPrimitive.int,
        )
    }

    fun parsePosition(el: JsonElement): CanonicalPosition {
        val o = el.jsonObject
        return CanonicalPosition(o.getValue("surah").jsonPrimitive.int, o.getValue("ayah").jsonPrimitive.int)
    }

    fun parseTargetRange(el: JsonElement): TargetRange = when {
        el is JsonPrimitive && el.content == "full_quran" -> TargetRange.FullQuran
        el is JsonArray -> TargetRange.Ranges(el.map { parseRange(it) })
        else -> throw IllegalArgumentException("invalid target_range: $el")
    }

    fun parseOrder(el: JsonElement): OrderSpec {
        val o = el.jsonObject
        return when (val kind = o.getValue("kind").jsonPrimitive.content) {
            "mushaf_forward" -> OrderSpec.MushafForward
            "juz_amma_backward" -> OrderSpec.JuzAmmaBackward
            "custom_list" -> OrderSpec.CustomList(o.getValue("list").jsonArray.map { parseRange(it) })
            else -> throw IllegalArgumentException("unknown memorization_order kind: $kind")
        }
    }

    fun parseSession(el: JsonElement): SessionSpec {
        val s = el.jsonObject
        return SessionSpec(s.getValue("id").jsonPrimitive.content, s.getValue("start").jsonPrimitive.content)
    }

    fun parseWeekdaySet(el: JsonElement): Set<Weekday> =
        el.jsonArray.map { Weekday.fromCode(it.jsonPrimitive.content) }.toSet()

    fun parseRecovery(el: JsonElement): RecoveryPolicy {
        val o = el.jsonObject
        return when (val kind = o.getValue("kind").jsonPrimitive.content) {
            "strict_backlog" -> RecoveryPolicy.StrictBacklog
            "redistribute" -> RecoveryPolicy.Redistribute(
                days = o.getValue("days").jsonPrimitive.int,
                maxExtra = o["max_extra"]?.let { parseAmount(it) },
            )
            "pause_and_resume" -> RecoveryPolicy.PauseAndResume
            else -> throw IllegalArgumentException("unknown recovery_policy kind: $kind")
        }
    }

    fun parseEvidenceSpec(el: JsonElement): EvidenceSpec = when (el) {
        is JsonPrimitive -> when (el.content) {
            "self_check" -> EvidenceSpec.SelfCheck
            else -> throw IllegalArgumentException("unknown evidence spec: ${el.content}")
        }
        is JsonArray -> EvidenceSpec.Composite(el.map { parseEvidenceSpec(it) })
        is JsonObject -> {
            require(el.size == 1) { "evidence spec must have exactly one kind: $el" }
            val (kind, body) = el.entries.first()
            when (kind) {
                "self_check" -> EvidenceSpec.SelfCheck
                "timer" -> EvidenceSpec.Timer(body.jsonObject.getValue("min_seconds").jsonPrimitive.int)
                "counter" -> EvidenceSpec.Counter(body.jsonObject.getValue("target").jsonPrimitive.int)
                "teacher_verification" -> EvidenceSpec.TeacherVerification(
                    body.jsonObject["form_version_id"]?.jsonPrimitive?.content
                )
                "form" -> EvidenceSpec.Form(body.jsonObject.getValue("form_version_id").jsonPrimitive.content)
                "composite" -> EvidenceSpec.Composite(body.jsonArray.map { parseEvidenceSpec(it) })
                else -> throw IllegalArgumentException("unknown evidence spec kind: $kind")
            }
        }
    }

    fun parseVarValue(el: JsonElement): VarValue = when (el) {
        is JsonPrimitive -> when {
            el.booleanOrNull != null -> VarValue.BoolV(el.booleanOrNull!!)
            el.isString -> VarValue.StrV(el.content)
            else -> VarValue.IntV(el.int)
        }
        is JsonArray -> VarValue.WeekdaySetV(parseWeekdaySet(el))
        is JsonObject -> VarValue.AmountV(parseAmount(el))
    }

    fun parsePolicy(o: JsonObject): PlanPolicy = PlanPolicy(
        newAmount = parseAmount(o.getValue("new_amount")),
        targetRange = parseTargetRange(o.getValue("target_range")),
        memorizationOrder = parseOrder(o.getValue("memorization_order")),
        activeWeekdays = parseWeekdaySet(o.getValue("active_weekdays")),
        sessions = o.getValue("sessions").jsonArray.map { parseSession(it) },
        separateSessionCompletion = o["separate_session_completion"]?.jsonPrimitive?.booleanOrNull ?: true,
        // Multi-curriculum robustness (2026-07-16): absent variable-bound fields
        // stay NULL so the §11.21 binding falls through to the curriculum's DSL
        // variable default (H-2 originally defaulted them to Maknoon values,
        // which masked non-Maknoon DSL defaults — e.g. line-chunking takrar 10).
        listeningDays = o["listening_days"]?.let { parseWeekdaySet(it) },
        listeningCount = o["listening_count"]?.jsonPrimitive?.int,
        takrarCount = o["takrar_count"]?.jsonPrimitive?.int,
        takrarSpacingMinutes = o["takrar_spacing_minutes"]?.jsonPrimitive?.int,
        murajaahDailyCeiling = o["murajaah_daily_ceiling"]?.let { parseAmount(it) },
        murajaahRamp = o["murajaah_ramp"]?.let {
            val r = it.jsonObject
            RampSpec(parseAmount(r.getValue("start")), parseAmount(r.getValue("step")))
        },
        recoveryPolicy = parseRecovery(o.getValue("recovery_policy")),
        variableOverrides = o["variable_overrides"]?.jsonObject
            ?.mapValues { (_, v) -> parseVarValue(v) } ?: emptyMap(),
        cycleWeekMode = o["cycle_week_mode"]?.jsonPrimitive?.content,
        evidencePolicy = o["evidence_policy"]?.jsonObject
            ?.mapValues { (_, v) -> parseEvidenceSpec(v) } ?: emptyMap(),
    )

    /**
     * Apply a policy patch (plan.policy_changed / override.applied): field-wise replacement of
     * the listed top-level policy keys. Unknown keys remain in the raw patch and have no effect.
     *
     * PC-6 null semantics: an ABSENT key still means "don't touch this field" (house style for
     * every key here), while a present JSON `null` explicitly CLEARS the field back to the
     * curriculum's own DSL default. `murajaah_ramp` holds one value, so clearing it means null;
     * `variable_overrides` and `evidence_policy` are per-name dictionaries of overrides, so
     * clearing means emptying the whole dictionary (the pre-existing `{}` behaviour merges
     * nothing and stays ambiguous with "no change" — hence the distinct null signal).
     */
    fun applyPatch(base: PlanPolicy, patch: JsonObject): PlanPolicy {
        var p = base
        for ((key, value) in patch) {
            val isNull = value is JsonNull
            p = when (key) {
                "new_amount" -> p.copy(newAmount = parseAmount(value))
                "target_range" -> p.copy(targetRange = parseTargetRange(value))
                "memorization_order" -> p.copy(memorizationOrder = parseOrder(value))
                "active_weekdays" -> p.copy(activeWeekdays = parseWeekdaySet(value))
                "listening_days" -> p.copy(listeningDays = parseWeekdaySet(value))
                "listening_count" -> p.copy(listeningCount = value.jsonPrimitive.int)
                "takrar_count" -> p.copy(takrarCount = value.jsonPrimitive.int)
                "takrar_spacing_minutes" -> p.copy(takrarSpacingMinutes = value.jsonPrimitive.int)
                "murajaah_daily_ceiling" -> p.copy(murajaahDailyCeiling = parseAmount(value))
                "murajaah_ramp" -> if (isNull) {
                    p.copy(murajaahRamp = null)
                } else {
                    val r = value.jsonObject
                    p.copy(murajaahRamp = RampSpec(parseAmount(r.getValue("start")), parseAmount(r.getValue("step"))))
                }
                "recovery_policy" -> p.copy(recoveryPolicy = parseRecovery(value))
                "cycle_week_mode" -> p.copy(cycleWeekMode = value.jsonPrimitive.content)
                "variable_overrides" -> if (isNull) {
                    p.copy(variableOverrides = emptyMap())
                } else {
                    p.copy(
                        variableOverrides = p.variableOverrides +
                            value.jsonObject.mapValues { (_, v) -> parseVarValue(v) }
                    )
                }
                "evidence_policy" -> if (isNull) {
                    p.copy(evidencePolicy = emptyMap())
                } else {
                    p.copy(
                        evidencePolicy = p.evidencePolicy +
                            value.jsonObject.mapValues { (_, v) -> parseEvidenceSpec(v) }
                    )
                }
                // PC-6(a): both were declared on PlanPolicy but never patchable — a `sessions` or
                // `separate_session_completion` key in a patch was rejected outright. A present,
                // parseable array replaces `sessions` wholesale (no per-session merge).
                "sessions" -> p.copy(sessions = value.jsonArray.map { parseSession(it) })
                "separate_session_completion" -> p.copy(
                    separateSessionCompletion = requireNotNull(value.jsonPrimitive.booleanOrNull) {
                        "separate_session_completion must be a boolean: $value"
                    }
                )
                else -> p
            }
        }
        return p
    }

    fun parseStartingState(o: JsonObject): LearnerStartingState = LearnerStartingState(
        memorizedRanges = o["memorized_ranges"]?.jsonArray?.map {
            val r = it.jsonObject
            DeclaredRange(
                range = parseRange(r.getValue("range")),
                strength = Strength.fromCode(r.getValue("strength").jsonPrimitive.content),
                declaredBy = r["declared_by"]?.jsonPrimitive?.content ?: "self",
            )
        } ?: emptyList(),
        placementCursor = parsePosition(o.getValue("placement_cursor")),
    )

    private fun verificationSource(payload: JsonObject): VerificationSource? {
        val evidence = payload["evidence"] as? JsonObject
        return when (evidence?.get("kind")) {
            JsonPrimitive(TasmeeAttestation.EVIDENCE_KIND) -> {
                if (evidence != null && TasmeeAttestation.isVerifiedEvidence(evidence)) {
                    VerificationSource.NAMED_LISTENER
                } else null
            }
            JsonPrimitive("teacher_verification") -> VerificationSource.TEACHER
            else -> if (payload["verified"] == JsonPrimitive(true)) VerificationSource.LEGACY else null
        }
    }

    private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun date(value: String?): LocalDate? = value?.let {
        try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null }
    }

    fun parseEvent(o: JsonObject): PlanEvent {
        val type = o.getValue("type").jsonPrimitive.content
        val occurred = o.getValue("occurred_at_local").jsonPrimitive.content
        val version = o["schema_version"]?.let { value ->
            (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0
        } ?: 1
        fun event(payload: EventPayload) = PlanEvent(
            eventId = o.getValue("event_id").jsonPrimitive.content,
            type = type,
            payload = payload,
            serverSeq = o["server_seq"]?.jsonPrimitive?.content?.toLongOrNull(),
            deviceId = o["device_id"]?.jsonPrimitive?.content ?: "",
            clientSeq = o["client_seq"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
            occurredAtLocal = occurred,
            schemaVersion = version,
            supersededBy = o["superseded_by"]?.jsonPrimitive?.contentOrNull,
        )
        // Future payloads need not even be objects. Keep the original envelope for export.
        if (version != 1) return event(EventPayload.Opaque(type, o, ReplayIssue.UNSUPPORTED_VERSION))
        val payload = o["payload"] as? JsonObject ?: JsonObject(emptyMap())
        fun payloadDate(key: String): LocalDate =
            payload[key]?.jsonPrimitive?.content?.let { LocalDate.parse(it) }
                ?: LocalDate.parse(occurred.substring(0, 10))

        val typed: EventPayload = when (type) {
            // D-032: task.* events key on payload.date (task instance's plan-LocalDate),
            // falling back to the local-date part of occurred_at_local
            "task.started" -> EventPayload.TaskStarted(
                payload.getValue("task_uid").jsonPrimitive.content,
                payloadDate("date"),
            )
            "task.completed" -> {
                val source = verificationSource(payload)
                EventPayload.TaskCompleted(
                    payload.getValue("task_uid").jsonPrimitive.content,
                    payloadDate("date"),
                    verified = source != null,
                    verificationSource = source,
                )
            }
            "task.uncompleted" -> EventPayload.TaskUncompleted(
                payload.getValue("task_uid").jsonPrimitive.content,
                payloadDate("date"),
                payload["reason"]?.jsonPrimitive?.content,
            )
            "task.excused" -> EventPayload.TaskExcused(
                payload.getValue("task_uid").jsonPrimitive.content,
                payloadDate("date"),
                payload["by"]?.jsonPrimitive?.content,
                payload["reason"]?.jsonPrimitive?.content,
            )
            "plan.policy_changed", "override.applied" -> {
                val patch = payload["patch"] as? JsonObject
                val from = date(payload["effective_from"].stringValue())
                when {
                    patch == null || (from == null && (type == "plan.policy_changed" || "effective_from" in payload)) ->
                        EventPayload.Opaque(type, o, ReplayIssue.MALFORMED_POLICY)
                    type == "override.applied" -> EventPayload.OverrideApplied(from, patch, payload["reason"].stringValue())
                    else -> EventPayload.PolicyChanged(requireNotNull(from), patch)
                }
            }
            "plan.curriculum_upgraded" -> {
                val slug = payload["slug"].stringValue()
                val from = date(payload["effective_from"].stringValue())
                val versionName = payload["version"].stringValue()
                val patch = payload["policy_patch"] as? JsonObject
                if (slug.isNullOrBlank() || from == null ||
                    ("version" in payload && versionName == null) || ("policy_patch" in payload && patch == null)
                ) {
                    EventPayload.Opaque(type, o, ReplayIssue.MALFORMED_SWITCH)
                } else {
                    EventPayload.CurriculumUpgraded(from, slug, versionName ?: "", patch)
                }
            }
            // §11.26: recovery reads effective_from (a `date` key is NOT read),
            // else occurred_at_local's date — matches the Swift/TS engines.
            "plan.recovery_applied" -> EventPayload.RecoveryApplied(
                payload["effective_from"]?.jsonPrimitive?.content?.let { LocalDate.parse(it) }
                    ?: LocalDate.parse(occurred.substring(0, 10)),
            )
            "plan.paused" -> {
                val explicit = payload["effective_from"]
                val legacy = payload["from"]
                val value = explicit ?: legacy
                val from = date(if (value == null) occurred.take(10) else value.stringValue())
                if (from == null || (explicit != null && legacy != null && explicit != legacy)) {
                    EventPayload.Opaque(type, o, ReplayIssue.MALFORMED_PAUSE)
                } else {
                    EventPayload.Paused(from)
                }
            }
            "plan.resumed" -> EventPayload.Resumed(payloadDate("anchor"))
            "plan.day_closed" -> EventPayload.DayClosed(payloadDate("date"))
            "starting_state.declared", "starting_state.amended" ->
                EventPayload.StartingStateDeclared(parseStartingState(payload))
            else -> EventPayload.Opaque(type, o)
        }
        return event(typed)
    }
}
