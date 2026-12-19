package masoon.publicui.planner

import masoon.publicui.demo.sampleWeek
import java.time.LocalDate
import java.util.Locale

// Run from mobile-ui/android with a standalone Kotlin compiler. No Android runtime required.
// src=app/src/main/kotlin/masoon/publicui
// jar="$(mktemp -d)/board-tests.jar"
// kotlinc "$src/planner/PlannerWeeklyState.kt" "$src/demo/SampleWeek.kt" tests/WeeklyBoardTest.kt -include-runtime -d "$jar"
// java -jar "$jar"
fun main() {
    val arabic = Locale.forLanguageTag("ar-u-ca-gregory-nu-arab")
    val english = Locale.ENGLISH
    val first = PlannerTask("warmup")
    val second = PlannerTask("listening")
    val custom = PlannerTask("murajaah", "A long detail that must survive grouping")
    val day = PlannerWeeklyDay(
        date = LocalDate.of(2026, 4, 15),
        isToday = true,
        dayState = PlannerDayState.PARTIAL,
        hasConsolidation = false,
        tasksBySession = linkedMapOf(
            "unknown" to listOf(first),
            "evening" to listOf(second),
            "custom" to listOf(custom),
            "missing" to listOf(first, second),
            "morning" to listOf(first),
        ),
    )
    val ids = listOf("evening", "custom", "morning", "missing", "evening")
    val descriptors = mapOf("custom" to PlannerSessionDescriptor("الظهيرة", "Midday"))
    val groups = day.sessionGroups(ids, descriptors, english)
    check(groups.map { it.title } == listOf("Evening", "Midday", "Morning", "Other sessions"))
    check(groups.map { it.tasks } == listOf(listOf(second), listOf(custom), listOf(first), listOf(first, first, second)))
    check(day.sessionGroups(ids, descriptors, arabic).map { it.title } ==
        listOf("المساء", "الظهيرة", "الصباح", "جلسات أخرى"))

    val unlisted = day.sessionGroups(emptyList(), descriptors, arabic).single()
    check(unlisted.title == "جلسات أخرى" && unlisted.tasks == day.tasksBySession.values.flatten())
    val incomplete = mapOf("custom" to PlannerSessionDescriptor("  ", "Midday"))
    check(day.sessionGroups(ids, incomplete, arabic).last().tasks == listOf(first, custom, first, second))
    check(day.copy(tasksBySession = mapOf("unknown" to emptyList())).sessionGroups(ids, descriptors, english).isEmpty())

    val legacy = PlannerWeeklyState(0, day.date, listOf("morning", "evening"), listOf(day))
    val morningOnly = day.copy(tasksBySession = mapOf("morning" to listOf(first)))
    check(morningOnly.sessionGroups(legacy.sessionIds, legacy.sessionDescriptors, english) ==
        listOf(SessionGroup("Morning", listOf(first)), SessionGroup("Evening", emptyList())))

    check(stackSessions(count = 3, widthDp = 800f, fontScale = 1f))
    check(stackSessions(count = 2, widthDp = 280f, fontScale = 1f))
    check(stackSessions(count = 2, widthDp = 600f, fontScale = 2f))
    check(!stackSessions(count = 2, widthDp = 600f, fontScale = 1f))

    for (locale in listOf(arabic, english)) {
        val week = sampleWeek(0, locale == arabic)
        check(week.sessionIds.size == 3)
        val today = week.days.single { it.isToday }
        val visible = today.sessionGroups(week.sessionIds, week.sessionDescriptors, locale)
        check(visible.size == 4)
        check(visible.flatMap { it.tasks }.groupingBy { it }.eachCount() ==
            today.tasksBySession.values.flatten().groupingBy { it }.eachCount())
        check(sampleWeek(1, locale == arabic).sessionIds == listOf("morning", "evening"))
    }
    println("Weekly board checks passed")
}
