package app.van.timetable.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class AssistantPlannerTest {
    private val monday = LocalDate.parse("2026-11-30")
    private val tuesday = monday.plusDays(1)
    private val thursday = monday.plusDays(3)
    private val now = monday.atTime(10, 5)
    private val days = emptyList<DayOverride>()
    private val schedule = Schedule(week1Monday = monday.toString(),
        courses = listOf(Course(id = "math", name = "高等数学"), Course(id = "busy", name = "实验")),
        sessions = listOf(CourseSession(id = "m", courseId = "math", day = 2),
            CourseSession(id = "b", courseId = "busy", day = 4, startSection = 5, endSection = 6)))
    private val move = AssistantPlanner.Move("高数", tuesday, thursday, AssistantPlanner.Period.morning,
        AssistantPlanner.Period.afternoon, null, null)

    @Test fun confirmsOneOccurrenceAndRejectsOverlappingOrExpiredSlots() {
        val source = AssistantPlanner.namedLessons(AssistantPlanner.sourceLessons(schedule, days, move), "高数").single()
        val slots = AssistantPlanner.moveSlots(schedule, days, move, source, now)
        assertEquals(listOf("16:30"), slots.map { it.start.toString() })
        val revised = AssistantPlanner.applyMove(schedule, days, move, source.id, slots.single(), now)
        assertTrue(CourseEngine.resolveDay(revised, tuesday).isEmpty())
        assertEquals(2, CourseEngine.resolveDay(revised, thursday).size)
        assertEquals("m", CourseEngine.resolveDay(revised, tuesday.plusWeeks(1)).single().session.id)
        val clash = slots.single().copy(start = LocalTime.parse("14:30"))
        assertTrue(runCatching { AssistantPlanner.applyMove(schedule, days, move, source.id, clash, now) }.isFailure)
        assertTrue(runCatching { AssistantPlanner.applyMove(schedule, days, move, source.id, slots.single(), thursday.atTime(17,0)) }.isFailure)
    }
    @Test fun repeatedMoveKeepsOriginalKeyAndRespectsHolidayAndGlobalCancellation() {
        val first = SessionOverride("m", tuesday.toString(), monday.toString(), place = "实验楼")
        val s = schedule.copy(sessionOverrides = listOf(first))
        val again = move.copy(source = monday)
        val source = AssistantPlanner.sourceLessons(s, days, again).single()
        val slot = AssistantPlanner.moveSlots(s, days, again, source, now).first()
        val edited = AssistantPlanner.applyMove(s, days, again, source.id, slot, now)
        assertEquals(tuesday.toString(), edited.sessionOverrides.single().originalDate)
        assertEquals("实验楼", edited.sessionOverrides.single().place)
        val holiday = s.copy(holidays = listOf(Holiday(name="休息", from=thursday.toString(), through=thursday.toString())))
        assertTrue(AssistantPlanner.moveSlots(holiday, days, again, source, now).isEmpty())
        assertTrue(AssistantPlanner.moveSlots(s, listOf(DayOverride(thursday.toString(), cancelled=true)), again, source, now).isEmpty())
    }

    @Test fun revisionFillsSecondSlotsAcrossDaysWhenDistinctDaysRunOut() {
        val study = AssistantPlanner.Study("复习", tuesday.atTime(10, 26), 5, 45)
        val slots = AssistantPlanner.studySlots(schedule, days, study, monday.atTime(20, 0))
        assertEquals(listOf("20:00", "20:45", "09:40"), slots.map { it.start.toString() })
        assertEquals(listOf(monday, monday, tuesday), slots.map { it.date })
    }

    @Test fun revisionPlanSpreadsSessionsAndDoesNotOverlapCoursesOrDeadline() {
        val study = AssistantPlanner.Study("数据库", thursday.atStartOfDay(), 3,45)
        val result = AssistantPlanner.studySlots(schedule, days, study, now)
        assertEquals(3, result.map { it.date }.distinct().size)
        result.forEach {
            assertEquals(45, Duration.between(it.start,it.end).toMinutes())
            assertTrue(it.date.atTime(it.start) >= now && it.date.atTime(it.end) <= study.deadline)
            assertTrue(CourseEngine.resolveDay(schedule,it.date).none { course -> it.start < course.end && course.start < it.end })
        }
        assertEquals("09:40", result.single { it.date == tuesday }.start.toString())
        assertTrue(AssistantPlanner.studySlots(schedule, days, study.copy(deadline=now.plusMinutes(30)), now).isEmpty())
    }
}
