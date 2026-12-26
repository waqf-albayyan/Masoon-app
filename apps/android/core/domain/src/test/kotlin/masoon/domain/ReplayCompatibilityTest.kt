package masoon.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReplayCompatibilityTest {
    private fun wire(seq: Int, type: String, payload: String, version: Int = 1) = Json.parseToJsonElement(
        """{"event_id":"e$seq","client_seq":$seq,"type":"$type","schema_version":$version,
            "occurred_at_local":"2026-07-12T23:30:00-07:00","payload":$payload}"""
    ).jsonObject

    @Test
    fun onlyLaterServerCompletionReleasesDatedReview() {
        val payload = """{"task_uid":"t","date":"2026-07-12"}"""
        val claim = PolicyJson.parseEvent(wire(2, "task.completion_pending", payload)).copy(serverSeq = 2L)
        val local = PolicyJson.parseEvent(wire(3, "task.completed", payload))
        val history = listOf(claim, local)
        assertTrue(foldEvents(history).completed.isEmpty())
        val prior = local.copy(eventId = "e1", serverSeq = 1L)
        assertEquals(mapOf("e2" to "t"), outstandingReviews(history + prior))
        val resolved = history + local.copy(eventId = "e4", serverSeq = 4L)
        assertTrue(outstandingReviews(resolved).isEmpty())
        assertTrue("t" in foldEvents(resolved).completed)
    }

    @Test
    fun listenerProvenanceAndReplacement() {
        val evidence = TasmeeAttestation("Listener", "06:40", 0, 0).evidenceJson().jsonObject
        fun completed(e: JsonObject) = PolicyJson.parseEvent(wire(1, "task.completed", """{"task_uid":"t","evidence":$e}"""))
        val pass = completed(evidence)
        val fold = foldEvents(listOf(pass))
        assertTrue("t" in fold.verifiedCompleted)
        assertEquals(VerificationSource.NAMED_LISTENER, fold.verificationSources["t"])
        val plain = PolicyJson.parseEvent(wire(2, "task.completed", """{"task_uid":"t"}"""))
        val undo = PolicyJson.parseEvent(wire(3, "task.uncompleted", """{"task_uid":"t"}"""))
        assertTrue(foldEvents(listOf(plain, pass, pass)).verificationSources.isEmpty())
        assertTrue(foldEvents(listOf(undo, pass)).verificationSources.isEmpty())
        for (change in listOf(
            "kind" to JsonPrimitive("self_check"), "musammi_name" to JsonPrimitive(" "),
            "time" to JsonPrimitive("24:00"), "score" to JsonPrimitive("99"),
            "mistake_count" to JsonPrimitive(-1), "verified" to JsonPrimitive("true"),
        )) {
            val bad = completed(JsonObject(evidence + change))
            assertFalse("t" in foldEvents(listOf(bad)).verifiedCompleted)
        }
    }

    @Test
    fun futureVersionIsOpaqueBeforePayloadDecode() {
        val original = wire(1, "task.completed", """["future"]""", 2)
        val parsed = PolicyJson.parseEvent(original)
        assertEquals(original, (parsed.payload as EventPayload.Opaque).rawEvent)
        val typed = PlanEvent("v2", "task.completed", EventPayload.TaskCompleted("t"), schemaVersion = 2)
        assertTrue(foldEvents(listOf(parsed, typed)).completed.isEmpty())
    }

    @Test
    fun malformedSwitchDoesNotLeakBundledPatch() {
        val bad = PolicyJson.parseEvent(wire(1, "plan.curriculum_upgraded",
            """{"slug":" ","effective_from":"2026-07-13","policy_patch":{"takrar_count":7}}"""))
        val fold = foldEvents(listOf(bad))
        assertTrue(fold.curriculumTimeline.isEmpty() && fold.policyPatches.isEmpty())
        assertEquals(ReplayIssue.MALFORMED_SWITCH, fold.diagnostics.single().code)
    }

    @Test
    fun unknownPatchNamesSurviveReplay() {
        val change = wire(1, "plan.policy_changed",
            """{"effective_from":"2026-07-13","patch":{"future_setting":true,"takrar_count":7}}""")
        val fold = foldEvents(listOf(PolicyJson.parseEvent(change)))
        assertEquals(ReplayIssue.UNKNOWN_PATCH_KEY, fold.diagnostics.single().code)
        assertEquals(change.getValue("payload").jsonObject["patch"], fold.policyPatches.single().patch)
    }

    @Test
    fun explicitPauseDatesAndAliases() {
        for (key in listOf("effective_from", "from")) {
            val pause = PolicyJson.parseEvent(wire(1, "plan.paused", """{"$key":"2026-07-13"}"""))
            val resume = PolicyJson.parseEvent(wire(3, "plan.resumed", """{"anchor":"2026-07-14"}"""))
            val fold = foldEvents(listOf(pause, pause.copy(eventId = "e2", clientSeq = 2), resume))
            assertFalse(fold.isPaused(LocalDate.parse("2026-07-12")))
            assertTrue(fold.isPaused(LocalDate.parse("2026-07-13")))
            assertFalse(fold.isPaused(LocalDate.parse("2026-07-14")))
        }
        val conflict = PolicyJson.parseEvent(wire(1, "plan.paused",
            """{"effective_from":"2026-07-13","from":"2026-07-12"}"""))
        assertTrue(foldEvents(listOf(conflict)).pauses.isEmpty())
    }
}
