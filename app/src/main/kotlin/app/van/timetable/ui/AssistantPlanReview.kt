// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.van.timetable.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*
import org.json.JSONObject

@Composable
internal fun AssistantPlanReview(kind: String, payload: String, schedule: Schedule,
                                 days: List<DayOverride>, vm: VanViewModel, close: (String) -> Unit) {
    val clock = ZoneId.of(schedule.zone)
    val now = remember(payload, schedule, days) { LocalDateTime.now(clock) }
    val json = remember(payload) { JSONObject(payload) }
    Panel {
        if (kind == "Move") {
            val parsed = remember(payload) { runCatching {
                AssistantPlanner.Move(json.getString("course"), LocalDate.parse(json.getString("sourceDate")),
                    LocalDate.parse(json.getString("targetDate")), AssistantPlanner.Period.valueOf(json.optString("sourcePeriod", "any")),
                    AssistantPlanner.Period.valueOf(json.optString("targetPeriod", "any")),
                    json.optString("targetTime").takeIf { it.isNotBlank() }?.let(LocalTime::parse),
                    json.optString("targetSection").takeIf { it.isNotBlank() }?.toInt())
            } }
            val move = parsed.getOrNull()
            if (move == null) Text("未能确定原日期和目标时段，请重新描述。")
            else MoveChoices(move, schedule, days, now, vm, close)
        } else {
            val calculation = remember(payload, schedule, days) { Any() }
            key(calculation) {
                StudyPreview(json, schedule, days, now)
            }
        }
        TextButton(onClick = { close("") }) { Text("关闭预览") }
    }
}

@Composable
private fun StudyPreview(json: JSONObject, schedule: Schedule, days: List<DayOverride>, now: LocalDateTime) {
    val context = LocalContext.current
    val plan by produceState<Result<String>?>(initialValue = null) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                val date = LocalDate.parse(json.getString("deadlineDate"))
                val time = json.optString("deadlineTime").takeIf { it.isNotBlank() }?.let(LocalTime::parse)
                val study = AssistantPlanner.Study(json.getString("subject"), date.atTime(time ?: LocalTime.MIDNIGHT),
                    json.getInt("count"), json.getInt("minutes"))
                val slots = AssistantPlanner.studySlots(schedule, days, study, now)
                buildString {
                    appendLine("${study.subject} · 每次 ${study.minutes} 分钟")
                    appendLine(if (time == null) "安排在 ${date} 考试日之前" else "截止 $date $time")
                    slots.forEach { appendLine(it) }
                    if (slots.size < study.count) appendLine("需 ${study.count} 次，截止前仅找到 ${slots.size} 个足够长的空档。")
                }.trimEnd()
            }
        }
    }
    Text("复习计划 · ${schedule.name}", style = MaterialTheme.typography.titleMedium)
    Muted("按课表时区 ${schedule.zone} 排入 08–12、14–18、19–22 点的空档，优先分散到不同日期。")
    val ready = plan
    if (ready == null) LinearProgressIndicator()
    else {
        SelectionContainer { Text(ready.getOrElse { it.message ?: "计划参数不完整，请重新描述。" }) }
        ready.getOrNull()?.let { text ->
            OutlinedButton(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("复习计划", text))
            }) { Text("复制复习计划") }
        }
    }
}

@Composable
private fun MoveChoices(move: AssistantPlanner.Move, schedule: Schedule, days: List<DayOverride>, now: LocalDateTime,
                        vm: VanViewModel, close: (String) -> Unit) {
    Text("核对单次调课 · ${schedule.name}", style = MaterialTheme.typography.titleMedium)
    Text("原日期 ${move.source} · 课程「${move.course}」")
    var id by rememberSaveable(move.toString(), schedule.id) { mutableStateOf<String?>(null) }
    val resolved = remember(schedule, days, move) { mutableStateOf<Pair<List<Occurrence>, List<Occurrence>>?>(null) }
    LaunchedEffect(resolved) {
        resolved.value = withContext(Dispatchers.Default) {
            val lessons = AssistantPlanner.sourceLessons(schedule, days, move)
            lessons to AssistantPlanner.namedLessons(lessons, move.course)
        }
    }
    val (lessons, matched) = resolved.value ?: run {
        Muted("正在查找原课程…")
        return
    }
    val choices = matched.ifEmpty { lessons }
    val chosen = choices.firstOrNull { it.id == id } ?: matched.singleOrNull()
    if (choices.isEmpty()) Text("原日期的指定时段没有课程。")
    else {
        if (matched.isEmpty()) Muted("未匹配到这个课程名，请手动选择原课。")
        choices.forEach { lesson ->
            FilterChip(lesson == chosen, { id = lesson.id }, label = { Text("${lesson.course.name}  ${lesson.start}–${lesson.end}") })
        }
    }
    if (chosen != null) {
        Text("目标日期 ${move.target}")
        val available = remember(schedule, days, move, chosen.id, now) { mutableStateOf<List<AssistantPlanner.Slot>?>(null) }
        LaunchedEffect(available) {
            available.value = withContext(Dispatchers.Default) { AssistantPlanner.moveSlots(schedule, days, move, chosen, now) }
        }
        val slots = available.value ?: run {
            Muted("正在核对可用节次…")
            return
        }
        val sections = CourseEngine.routine(schedule, move.target).sections
        val labels = remember(slots, sections) {
            val starts = sections.associateBy { LocalTime.parse(it.start) }
            val ends = sections.associateBy { LocalTime.parse(it.end) }
            slots.map { slot ->
                val first = starts[slot.start]?.number
                val last = ends[slot.end]?.number
                val prefix = if (first != null && last != null) "第${first}–${last}节 · " else ""
                "$prefix${slot.start}–${slot.end}"
            }
        }
        var selected by rememberSaveable(chosen.id, move.toString()) { mutableStateOf<String?>(null) }
        if (slots.isEmpty()) Muted("指定日期和时段没有可用安排，请调整要求。")
        slots.forEachIndexed { index, slot ->
            FilterChip(slot.toString() == selected, { selected = slot.toString() },
                label = { Text(labels[index]) })
        }
        val slot = slots.firstOrNull { it.toString() == selected }
        Button(enabled = slot != null, onClick = {
            if (slot != null) vm.work {
                vm.store.moveOnce(schedule, days, move, chosen.id, slot)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { close("已保存「${chosen.course.name}」的单次调课") }
            }
        }) { Text("确认只调整这一次") }
    }
}
