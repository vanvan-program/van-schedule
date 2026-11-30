package app.van.timetable

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.*

/** An isolated timetable opened by ID, without changing the user's active timetable. */
class AssistantFixtureTest {
    private val key: String get() {
        val id = InstrumentationRegistry.getArguments().getString("fixtureId")
        org.junit.Assume.assumeNotNull(id)
        return "qa-ai-" + java.util.UUID.fromString(id)
    }
    private val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
    private fun database() = SQLiteDatabase.openDatabase(
        InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath("van.db").path, null,
        SQLiteDatabase.OPEN_READWRITE)
    @Test fun seed() {
        val courses = JSONArray().put(JSONObject().put("id", "math").put("name", "高等数学"))
            .put(JSONObject().put("id", "lab").put("name", "实验"))
        val sessions = JSONArray().put(JSONObject().put("id", "m").put("courseId", "math").put("date", today.plusDays(1)))
            .put(JSONObject().put("id", "b").put("courseId", "lab").put("date", today.plusDays(2))
                .put("startSection", 5).put("endSection", 6))
        val json = JSONObject().put("id", key).put("name", "AI 验证课表").put("week1Monday", today.with(DayOfWeek.MONDAY))
            .put("courses", courses).put("sessions", sessions)
        database().use { db -> db.insertOrThrow("schedules", null, ContentValues().apply {
            put("id", key); put("payload", json.toString())
        }) }
    }
    @Test fun verifySingleChange() {
        database().use { db -> db.rawQuery("SELECT payload FROM schedules WHERE id=?", arrayOf(key)).use {
            assertTrue(it.moveToFirst())
            val s = JSONObject(it.getString(0))
            assertEquals(2, s.getJSONArray("sessions").length())
            val rules = s.getJSONArray("sessionOverrides")
            assertEquals(1, rules.length())
            val rule = rules.getJSONObject(0)
            assertEquals("m", rule.getString("sessionId"))
            assertEquals(today.plusDays(1).toString(), rule.getString("originalDate"))
            assertEquals(today.plusDays(2).toString(), rule.getString("targetDate"))
            assertEquals("16:30", rule.getString("start"))
        } }
    }
    @Test fun clean() { database().use { it.delete("schedules", "id=?", arrayOf(key)) } }
}
