// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.domain

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Suggestions are resolved against actual occurrences, including holidays and one-off overrides. */
object AssistantPlanner {
    data class Slot(val date: LocalDate, val start: LocalTime, val end: LocalTime) {
        override fun toString() = "$date  $start–$end"
    }

    enum class Period { any, morning, afternoon, evening;
        fun includes(time: LocalTime) = when (this) {
            any -> true
            morning -> time.hour < 12
            afternoon -> time.hour in 12..17
            evening -> time.hour >= 18
        }
    }

    data class Move(val course: String, val source: LocalDate, val target: LocalDate,
                    val from: Period, val to: Period, val time: LocalTime?, val section: Int?)
    data class Study(val subject: String, val deadline: LocalDateTime, val count: Int, val minutes: Int)

    fun sourceLessons(s: Schedule, days: List<DayOverride>, move: Move) =
        CourseEngine.resolveDay(s, move.source, days).filter { move.from.includes(it.start) }

    fun namedLessons(lessons: List<Occurrence>, name: String): List<Occurrence> {
        val requested = name.trim().replace(" ", "")
        if (requested.isEmpty()) return emptyList()
        val term = if (requested == "高数") "高等数学" else requested
        return lessons.filter {
            val title = it.course.name.replace(" ", "")
            title.contains(term, true) || title.contains(requested, true)
        }
    }

    fun moveSlots(s: Schedule, days: List<DayOverride>, move: Move, source: Occurrence,
                  now: LocalDateTime): List<Slot> {
        val target = move.target
        if (CourseEngine.holiday(s, target) != null || CourseEngine.plannedSourceDate(s, target, days) == null)
            return emptyList()
        val busy = CourseEngine.resolveDay(s, target, days).filterNot { it.id == source.id }
        val sections = CourseEngine.routine(s, target).sections.sortedBy { it.number }
        val span = source.session.endSection - source.session.startSection
        val duration = Duration.between(source.start, source.end)
        val overriddenClock = s.sessionOverrides.any {
            it.sessionId == source.session.id && it.originalDate == CourseEngine.originalDate(source) && it.start != null
        }
        val candidates = if (move.time != null) {
            listOf(move.time to move.time.plus(duration))
        } else sections.mapNotNull { sec ->
            if (move.section != null && sec.number != move.section) return@mapNotNull null
            val start = sec.startTime

            val end = if (source.session.mode == TimeMode.SECTIONS && !overriddenClock) {
                val last = sections.firstOrNull { it.number == sec.number + span } ?: return@mapNotNull null
                if (!move.to.includes(last.startTime)) return@mapNotNull null
                last.endTime
            } else start.plus(duration)
            start to end
        }
        return candidates.filter { (start, end) ->
            start < end && move.to.includes(start) && target.atTime(start) > now &&
                !(target == source.date && start == source.start && end == source.end) &&
                busy.none { start < it.end && it.start < end }
        }.map { (start, end) -> Slot(target, start, end) }
    }

    fun applyMove(s: Schedule, days: List<DayOverride>, move: Move, occurrenceId: String, slot: Slot,
                  now: LocalDateTime): Schedule {
        val source = sourceLessons(s, days, move).singleOrNull { it.id == occurrenceId }
            ?: error("原课程已变更，请重新选择。")
        require(slot in moveSlots(s, days, move, source, now)) { "所选时段已失效或发生冲突，请重新核对。" }
        val original = CourseEngine.originalDate(source)
        val prior = s.sessionOverrides.firstOrNull { it.sessionId == source.session.id && it.originalDate == original }
        val updated = (prior ?: SessionOverride(source.session.id, original)).copy(targetDate = slot.date.toString(),
            start = slot.start.toString(), end = slot.end.toString(), cancelled = false)
        return s.copy(sessionOverrides = s.sessionOverrides.filterNot { it == prior } + updated)
    }

    /** Use local daytime gaps, spreading sessions over different days before taking a second gap. */
    fun studySlots(s: Schedule, days: List<DayOverride>, study: Study, now: LocalDateTime): List<Slot> {
        require(study.subject.isNotBlank() && study.count in 1..30 && study.minutes in 1..240) {
            "请填写科目，次数须为 1–30，每次 1–240 分钟。"
        }
        require(study.deadline > now) { "截止时间已过，请调整考试日期或时间。" }
        require(study.deadline <= now.plusYears(1)) { "请在未来一年内安排复习。" }
        fun ceilMinute(time: LocalTime) = time.hour * 60 + time.minute + if (time.second > 0 || time.nano > 0) 1 else 0
        val windows = listOf(480 to 720, 840 to 1080, 1140 to 1320)
        fun availableOn(date: LocalDate) = iterator {
            val lessons = CourseEngine.resolveDay(s, date, days)
            val opening = if (date == now.toLocalDate()) ceilMinute(now.toLocalTime()) else 0
            val closing = if (date == study.deadline.toLocalDate()) study.deadline.toLocalTime().toSecondOfDay() / 60 else 1440
            for ((first, limit) in windows) {
                var cursor = maxOf(first, opening)
                val stop = minOf(limit, closing)
                for (index in 0..lessons.size) {
                    if (cursor + study.minutes > stop) break
                    val lesson = lessons.getOrNull(index)
                    val gapEnd = minOf(stop, lesson?.start?.toSecondOfDay()?.div(60) ?: stop)
                    while (cursor + study.minutes <= gapEnd) {
                        val start = LocalTime.ofSecondOfDay(cursor * 60L)
                        yield(Slot(date, start, start.plusMinutes(study.minutes.toLong())))
                        cursor += study.minutes
                    }
                    if (lesson != null) cursor = maxOf(cursor, ceilMinute(lesson.end))
                }
            }
        }
        val result = ArrayList<Slot>(study.count)
        val remaining = ArrayDeque<Iterator<Slot>>()
        var date = now.toLocalDate()
        while (date <= study.deadline.toLocalDate() && result.size < study.count) {
            val slots = availableOn(date)
            if (slots.hasNext()) {
                result += slots.next()
                remaining.addLast(slots)
            }
            date = date.plusDays(1)
        }
        // Only visit second and later slots when the distinct days did not fill the plan.
        while (remaining.isNotEmpty() && result.size < study.count) {
            val slots = remaining.removeFirst()
            if (slots.hasNext()) {
                result += slots.next()
                remaining.addLast(slots)
            }
        }
        result.sortWith(compareBy({ it.date }, { it.start }))
        return result
    }
}
