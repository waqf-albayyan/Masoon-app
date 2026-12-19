package masoon.curriculum

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import masoon.domain.BEGINNING_OF_PLAN
import masoon.domain.LocalDate
import masoon.domain.PolicyJson
import masoon.domain.PolicyPatchEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PolicyTimelineTest {
    @Test
    fun `lookahead and repeated dates match replay of the folded list`() {
        val base = PolicyJson.parsePolicy(
            Json.parseToJsonElement(
                """
                {"new_amount":{"unit":"page","value":"1"},"target_range":"full_quran",
                 "memorization_order":{"kind":"mushaf_forward"},"active_weekdays":["mon"],
                 "sessions":[{"id":"morning","start":"05:00"}],"recovery_policy":{"kind":"strict_backlog"}}
                """.trimIndent()
            ).jsonObject
        )
        fun change(date: LocalDate, count: Int) = PolicyPatchEntry(
            date, Json.parseToJsonElement("""{"listening_count":$count}""").jsonObject
        )
        val start = LocalDate(2028, 5, 1)
        val changes = listOf(
            change(BEGINNING_OF_PLAN, 1), change(start, 2), change(start, 3),
            change(LocalDate(2028, 5, 4), 4),
        )
        val timeline = PolicyTimeline(base, changes)
        for (day in listOf(4, 1, 2, 3, 8, 2, 1)) {
            val date = LocalDate(2028, 5, day)
            val expected = changes.filter { it.effectiveFrom <= date }
                .fold(base) { policy, entry -> PolicyJson.applyPatch(policy, entry.patch) }
            assertEquals(expected, timeline.policyAt(date))
        }
        assertEquals(1, timeline.policyAt(LocalDate(2028, 4, 30)).listeningCount)
        assertEquals(base, PolicyTimeline(base, emptyList()).policyAt(start))

        // If a later fold entry backdates just one field, preserve unrelated
        // changes made at the later boundary while keeping the last writer.
        val later = LocalDate(2028, 5, 4)
        val retroactive = listOf(
            PolicyPatchEntry(later, Json.parseToJsonElement("""{"listening_count":4,"takrar_count":7}""").jsonObject),
            change(start, 2),
        )
        val edited = PolicyTimeline(base, retroactive)
        assertEquals(2, edited.policyAt(later).listeningCount)
        assertEquals(7, edited.policyAt(later).takrarCount)
        assertEquals(base.takrarCount, edited.policyAt(start).takrarCount)
    }
}
