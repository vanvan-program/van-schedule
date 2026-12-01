// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.ai

import android.app.*
import android.content.*
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.time.*
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

internal data class NoticeAlarm(val kind: String, val title: String, val details: String, val place: String,
                               val due: Long, val at: Long, val zone: String,
                               val id: String = UUID.nameUUIDFromBytes(listOf(kind, title, place, due.toString()).joinToString("\u0000").toByteArray()).toString()) {
    fun json(): String = JSONObject().put("kind", kind).put("title", title).put("details", details).put("place", place)
        .put("due", due).put("at", at).put("zone", zone).toString()
    companion object {
        fun parse(id: String, s: String) = JSONObject(s).run { NoticeAlarm(getString("kind"), getString("title"),
            getString("details"), getString("place"), getLong("due"), getLong("at"), getString("zone"), id) }
    }
}

internal object NoticeAlarms {
    // Startup recovery, writes and broadcasts share one queue so recovery cannot rearm a cancelled reminder.
    private val worker = Executors.newSingleThreadExecutor()
    val dispatcher = worker.asCoroutineDispatcher()
    private var recovered = false

    fun onOpen(context: Context) {
        val app = context.applicationContext
        worker.execute {
            if (!recovered) {
                reconcile(app)
                recovered = true
            }
        }
    }

    fun dispatchBroadcast(context: Context, intent: Intent, pending: BroadcastReceiver.PendingResult) {
        worker.execute {
            try { receive(context, intent) } finally { pending.finish() }
        }
    }

    private const val CHANNEL = "notice_tasks"
    private const val FIRE = "app.van.timetable.ai.NOTICE_DUE"
    private fun prefs(c: Context) = c.getSharedPreferences("notice_alarms", Context.MODE_PRIVATE)
    fun list(c: Context) = prefs(c).all.mapNotNull { (id, raw) ->
        (raw as? String)?.let { NoticeAlarm.parse(id, it) }
    }.sortedBy { it.at }

    fun notificationsEnabled(c: Context): Boolean {
        val manager = c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "作业和考试提醒", NotificationManager.IMPORTANCE_HIGH))
        return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE
    }
    fun exact(c: Context) = Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun pending(c: Context, id: String) = PendingIntent.getBroadcast(c, 0,
        Intent(c, NoticeAlarmReceiver::class.java).setAction(FIRE).setData(Uri.parse("vanai://reminders/$id")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun arm(c: Context, alarm: NoticeAlarm) {
        val manager = c.getSystemService(AlarmManager::class.java)
        val operation = pending(c, alarm.id)
        if (exact(c)) {
            try { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, alarm.at, operation); return }
            catch (_: SecurityException) { /* permission changed while this page was open */ }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, alarm.at, operation)
    }

    fun save(c: Context, alarm: NoticeAlarm) {
        require(alarm.at > System.currentTimeMillis()) { "提醒时间已过，请修改日期、时刻或提前量。" }
        require(notificationsEnabled(c)) { "请先在系统中允许作业和考试通知。" }
        val prefs = prefs(c)
        val old = prefs.getString(alarm.id, null)
        require(old != null || prefs.all.size < 128) { "待提醒事项已达 128 条，请先移除已处理的事项。" }
        check(prefs.edit().putString(alarm.id, alarm.json()).commit()) { "提醒保存失败，请重试。" }
        try { arm(c, alarm) } catch (e: Exception) {
            prefs.edit().putString(alarm.id, old).commit()
            throw e
        }
    }

    fun remove(c: Context, id: String) {
        c.getSystemService(AlarmManager::class.java).cancel(pending(c, id))
        prefs(c).edit().remove(id).commit()
    }

    fun reconcile(c: Context) {
        val now = System.currentTimeMillis()
        for (alarm in list(c)) {
            if (alarm.due < now && now - alarm.due > 86400000L) remove(c, alarm.id)
            else arm(c, alarm)
        }
    }

    private fun receive(c: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> { reconcile(c); return }
            FIRE -> Unit
            else -> return
        }
        val id = intent.data?.lastPathSegment ?: return
        val alarm = prefs(c).getString(id, null)?.let { NoticeAlarm.parse(id, it) } ?: return
        if (alarm.at > System.currentTimeMillis()) { arm(c, alarm); return }
        if (!notificationsEnabled(c)) {
            recovered = false
            return
        }
        val whenText = Instant.ofEpochMilli(alarm.due).atZone(ZoneId.of(alarm.zone)).toLocalDateTime().toString().replace('T', ' ')
        val body = listOf(whenText, alarm.place, alarm.details).filter { it.isNotBlank() }.joinToString(" · ")
        val notification = Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_van)
            .setContentTitle("${alarm.kind} · ${alarm.title}").setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body)).setAutoCancel(true).build()
        c.getSystemService(NotificationManager::class.java).notify(id, 1, notification)
        prefs(c).edit().remove(id).commit()
    }
}

class NoticeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        NoticeAlarms.dispatchBroadcast(context.applicationContext, intent, goAsync())
}
