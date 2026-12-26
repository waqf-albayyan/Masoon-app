package masoon.curriculum

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import masoon.curriculum.fixture.runFixture
import masoon.domain.LocalDate
import masoon.domain.PolicyJson
import masoon.domain.QuranIndex
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SyntheticPlanTest {
    private val directory = Path.of("../../fixtures/synthetic-plan")
    private fun read(file: String) = Files.readString(directory.resolve(file))

    @Test
    fun quranSessionAndLegacyCompatibility() {
        val definition = read("curriculum.json")
        val mixed = definition.replace("\"quran\"", "\"quran\", \"poem\"")
        val curriculum = CurriculumLoader.load(mixed)
        assertEquals(listOf("quran"), curriculum.meta.corpora)
        assertEquals("تمرين", curriculum.sessionTitle("practice", arabic = true))
        assertEquals("Practice", curriculum.sessionTitle("practice", arabic = false))
        assertEquals(null, LocalizedText(null, "Evening").forUiLanguage(arabic = true))
        assertThrows<CurriculumValidationException> { CurriculumLoader.load(definition.replace("quran", "poem")) }
        val rows = runFixture(directory).trimEnd().lines()
        assertEquals(listOf("1:1-2", "1:3-4", "1:5-6"), rows.dropLast(1).map { it.split('|')[6] })
    }

    @Test
    fun previewCanStopBeforeNextDay() {
        val input = Json.parseToJsonElement(read("input.json")).jsonObject
        val start = LocalDate(2026, 1, 5)
        val curriculum = CurriculumLoader.load(read("curriculum.json"))
        val context = PlanGenerationContext(
            planId = input.getValue("plan_id").jsonPrimitive.content,
            curriculum = curriculum,
            index = QuranIndex.fromJson(read("quran-ref.json")),
            policy = PolicyJson.parsePolicy(input.getValue("policy").jsonObject),
            startingState = PolicyJson.parseStartingState(input.getValue("starting_state").jsonObject),
            calendar = PlanCalendar("UTC", start),
            eventLog = emptyList(),
            today = LocalDate(2026, 1, 4),
        )
        var checks = 0
        assertThrows<CancellationException> {
            Engine(curriculum).generateFull(context, DateRange(start, start.plusDays(2))) {
                if (++checks == 2) throw CancellationException()
            }
        }
        assertEquals(2, checks)
    }
}
