package masoon.publicui.planner

import java.time.LocalDate
import java.util.Locale

/**
 * Supply days and session IDs in display order. Descriptors are keyed by session ID.
 * Morning and evening have built-in names. Other IDs need a name in the active
 * language or their tasks appear together under Other sessions.
 */
data class PlannerWeeklyState(
    val weekOffset: Int,
    val weekStart: LocalDate,
    val sessionIds: List<String>,
    val days: List<PlannerWeeklyDay>,
    val sessionDescriptors: Map<String, PlannerSessionDescriptor> = emptyMap(),
)

data class PlannerSessionDescriptor(val arabic: String, val english: String) {
    internal fun title(locale: Locale): String = if (locale.language == "ar") arabic else english
}

data class PlannerWeeklyDay(
    val date: LocalDate,
    val isToday: Boolean,
    val dayState: PlannerDayState,
    val hasConsolidation: Boolean,
    val tasksBySession: Map<String, List<PlannerTask>>,
)

enum class PlannerDayState { PLANNED, COMPLETED, PARTIAL, MISSED, REST }

/** The optional detail is display text supplied by the host. */
data class PlannerTask(
    val type: String,
    val detail: String? = null,
)

data class PlannerWeeklyCallbacks(
    val onWeekShift: (Int) -> Unit,
    val onJumpToCurrentWeek: () -> Unit,
)

internal data class SessionGroup(val title: String, val tasks: List<PlannerTask>)

private val standardSessions = mapOf(
    "morning" to PlannerSessionDescriptor("الصباح", "Morning"),
    "evening" to PlannerSessionDescriptor("المساء", "Evening"),
)
private val otherSessions = PlannerSessionDescriptor("جلسات أخرى", "Other sessions")

internal fun PlannerWeeklyDay.sessionGroups(
    sessionIds: List<String>,
    descriptors: Map<String, PlannerSessionDescriptor>,
    locale: Locale,
): List<SessionGroup> {
    if (tasksBySession.values.all { it.isEmpty() }) return emptyList()
    val remaining = tasksBySession.toMutableMap()
    return buildList {
        for (id in sessionIds.distinct()) {
            val title = descriptors[id]?.title(locale)?.takeIf { it.isNotBlank() }
                ?: standardSessions[id]?.title(locale)
                ?: continue
            add(SessionGroup(title, remaining.remove(id).orEmpty()))
        }
        // Each unlisted or unnamed session contributes all its tasks, even identical ones.
        val otherTasks = remaining.values.flatten()
        if (otherTasks.isNotEmpty()) add(SessionGroup(otherSessions.title(locale), otherTasks))
    }
}

// Reserve 200 dp per column including padding and spacing, scaling up with text.
internal fun stackSessions(count: Int, widthDp: Float, fontScale: Float): Boolean =
    count != 2 || widthDp < 400f * fontScale.coerceAtLeast(1f)
