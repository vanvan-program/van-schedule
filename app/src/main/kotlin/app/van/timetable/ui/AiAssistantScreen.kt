// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.van.timetable.domain.*
import app.van.timetable.system.AiAddon
import app.van.timetable.system.DocumentSource
import app.van.timetable.system.UpdateInstaller
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*

@Composable
internal fun AiAssistantScreen(schedule: Schedule?, prefs: Preferences, vm: VanViewModel, startInNotice: Boolean, onDraft: (DocumentSource) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(AiAddon.status(context)) }
    var canInstall by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var filePath by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceLabel by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var launchedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var planKind by rememberSaveable { mutableStateOf("") }
    var plan by rememberSaveable { mutableStateOf("") }
    fun clearMissingDownload() {
        filePath = null
        sourceLabel = ""
        message = "扩展安装包已清除，请重新下载或选择本地 APK。"
    }
    LifecycleResumeEffect(Unit) {
        status = AiAddon.status(context)
        canInstall = UpdateInstaller.canInstall(context)
        if (status == AiAddon.Status.Installed) {
            filePath?.let { File(it).delete() }
            filePath = null
        } else {
            filePath?.let { if (AiAddon.preparedFile(context, it) == null) clearMissingDownload() }
        }
        onPauseOrDispose { }
    }
    fun prepare(uri: Uri?) {
        if (busy) return
        busy = true
        filePath = null
        sourceLabel = ""
        message = ""
        confirmation = ""
        scope.launch {
            try {
                filePath = withContext(Dispatchers.IO) {
                    AiAddon.prepare(context, uri, prefs.useDownloadMirror, prefs.preferredDownloadSource) { name, attempt, count ->
                        withContext(Dispatchers.Main.immediate) { sourceLabel = "$name（$attempt/$count）" }
                    }.absolutePath
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "获取扩展失败。${e.localizedMessage.orEmpty()}"
            } finally {
                busy = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) prepare(uri)
    }
    val assistant = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val data = result.data
            val kind = data?.getStringExtra("task")
            if (kind == "Move" || kind == "Study") {
                val raw = data.getStringExtra("proposal").orEmpty()
                if (schedule == null || schedule.id != launchedFor) message = "课表已切换，请重新生成建议。"
                else if (raw.length in 2..4096 && runCatching { org.json.JSONObject(raw) }.isSuccess) {
                    planKind = kind
                    plan = raw
                } else message = "建议格式无效，请重新生成。"
            } else runCatching { AiAddon.readDraft(requireNotNull(data)) }
                .onSuccess(onDraft)
                .onFailure { message = "无法读取课程草稿，请重新识别。" }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (schedule != null && schedule.id == launchedFor && plan.isNotEmpty()) {
            AssistantPlanReview(planKind, plan, schedule, prefs.globalDayOverrides, vm) { note ->
                plan = ""
                message = ""
                confirmation = note
            }
        }
        Panel {
            Text("AI 课表助手", style = MaterialTheme.typography.titleLarge)
            when (status) {
                AiAddon.Status.Missing, AiAddon.Status.Update -> {
                    Muted(if (status == AiAddon.Status.Update) "已安装旧版扩展，请覆盖更新到 ${AiAddon.VERSION}，原 API 配置会保留。"
                        else "未安装 · 按需下载。支持课表问答、通知识别、单次调课、复习计划与截图提醒。")
                    Button(onClick = { prepare(null) }, enabled = !busy) { Text("下载 AI 扩展") }
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) {
                        Text("选择本地扩展 APK")
                    }
                    if (busy) {
                        if (sourceLabel.isNotEmpty()) Text("正在下载 · $sourceLabel")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    filePath?.let { path ->
                        Text(if (sourceLabel.isEmpty()) "扩展已通过签名校验" else "扩展已校验 · $sourceLabel")
                        if (!canInstall) {
                            TextButton(onClick = { UpdateInstaller.openInstallSettings(context) }) {
                                Text("允许 van课表安装扩展")
                            }
                        } else Button(onClick = {
                            val file = AiAddon.preparedFile(context, path)
                            if (file == null) clearMissingDownload()
                            else if (!UpdateInstaller.install(context, file)) message = "无法打开系统安装器，请重试"
                        }) { Text("安装扩展") }
                    }
                }
                AiAddon.Status.Incompatible -> Text("检测到签名或版本不兼容的同名扩展。请在系统中卸载后重新安装。")
                AiAddon.Status.Installed -> Muted("已安装 · 可以预览课程摘要、识别通知和核对建议。")
            }
            if (status == AiAddon.Status.Installed || status == AiAddon.Status.Update) {
                Button(enabled = !busy, onClick = {
                    if (busy) return@Button
                    busy = true
                    message = ""
                    confirmation = ""
                    scope.launch {
                        try {
                            val launch = AiAddon.intent().putExtra("startInNotice", startInNotice)
                                .putExtra("plannerVersion", 1)
                                .putExtra("zone", schedule?.zone ?: ZoneId.systemDefault().id)
                                .putExtra("hasSchedule", schedule != null)
                            if (schedule != null) {
                                launch.putExtra("agenda", withContext(Dispatchers.Default) { agendaForAssistant(schedule, prefs) })
                            }
                            check(AiAddon.status(context) in listOf(AiAddon.Status.Installed, AiAddon.Status.Update))
                            launchedFor = schedule?.id
                            plan = ""
                            assistant.launch(launch)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status = AiAddon.status(context)
                            message = "无法打开助手，请检查扩展安装状态。"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (busy && status == AiAddon.Status.Installed) "正在准备课表…" else "打开 AI 助手") }
            }
            if (status != AiAddon.Status.Missing) TextButton(onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${AiAddon.PACKAGE}"))) }.onFailure { message = "无法打开系统应用信息" }
            }) { Text("管理或卸载扩展") }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            else if (confirmation.isNotEmpty()) Text(confirmation, color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun agendaForAssistant(s: Schedule, prefs: Preferences): String = buildString {
    val today = LocalDate.now(ZoneId.of(s.zone))
    appendLine("今天是 $today，课表时区 ${s.zone}。以下列出含具体时间的课程。")
    for (offset in 0L..6L) {
        val date = today.plusDays(offset)
        appendLine("$date 星期${"一二三四五六日"[date.dayOfWeek.value - 1]}")
        val lessons = CourseEngine.resolveDay(s, date, prefs.globalDayOverrides)
        if (lessons.isEmpty()) appendLine("无定时课程")
        for (lesson in lessons) {
            val line = "${lesson.start}–${lesson.end} ${lesson.course.name} ${lesson.place}"
            if (length + line.length > 16000) {
                appendLine("摘要已达上限，其余安排未附带。")
                return@buildString
            }
            appendLine(line.trimEnd())
        }
    }
}
