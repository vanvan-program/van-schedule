// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.ai

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

class AssistantActivity : ComponentActivity() {
    private val assistant by viewModels<AssistantModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        NoticeAlarms.onOpen(this)
        val agenda = intent.getStringExtra("agenda").orEmpty()
        val zone = java.time.ZoneId.of(intent.getStringExtra("zone") ?: java.time.ZoneId.systemDefault().id)
        val upgraded = intent.getIntExtra("plannerVersion", 0) >= 1
        if (savedInstanceState == null && intent.getBooleanExtra("startInNotice", false)) assistant.select(Task.Notice)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    AssistantPage(assistant, agenda, upgraded, intent.getBooleanExtra("hasSchedule", false), zone, close = { finish() }) { result ->
                        setResult(RESULT_OK, result)
                        finish()
                    }
                }
            }
        }
    }
}

internal class AssistantModel(app: Application) : AndroidViewModel(app) {
    private val store = ConfigStore(app)
    var error by mutableStateOf("")
    var config by mutableStateOf<ApiConfig?>(null)
        private set
    var configReady by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            config = withContext(Dispatchers.IO) { runCatching { store.read() } }.getOrElse {
                error = "原配置无法解密，请重新填写。"
                null
            }
            configReady = true
        }
    }
    var task by mutableStateOf(Task.Question)
        private set
    private val inputs = mutableStateMapOf<Task, String>()
    private val results = mutableStateMapOf<Task, String>()
    val input get() = inputs[task].orEmpty()
    val result get() = results[task].orEmpty()
    val screenshotResult get() = results[Task.Screenshot]
    var revealFor by mutableStateOf<Task?>(null)
        private set
    fun didReveal(mode: Task) {
        if (revealFor == mode) revealFor = null
    }
    fun edit(text: String) {
        inputs[task] = text
        results.remove(task)
        error = ""
    }
    var attach by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set

    fun configure(value: ApiConfig): Boolean = try {
        value.endpoint()
        store.save(value)
        config = value
        error = ""
        true
    } catch (e: IllegalArgumentException) {
        error = e.message.orEmpty()
        false
    } catch (_: Exception) {
        error = "无法加密保存配置，请重试。"
        false
    }

    fun clearConfig() {
        store.clear()
        config = null
        results.clear()
        error = ""
    }

    fun select(value: Task) {
        task = value
        error = ""
    }

    fun send(agenda: String, zone: java.time.ZoneId) {
        val api = config ?: return
        val mode = task
        val input = this.input.trim()
        if (busy || input.isEmpty()) return
        busy = true
        error = ""
        results.remove(mode)
        val selectedAgenda = if (mode == Task.Question && attach) agenda else ""
        viewModelScope.launch {
            try {
                results[mode] = withContext(Dispatchers.IO) {
                    AiApi.request(api, mode, input, selectedAgenda, java.time.LocalDate.now(zone))
                }
                revealFor = mode
            } catch (e: CancellationException) {
                throw e
            } catch (_: SocketTimeoutException) {
                error = "连接超时，请检查网络后重试。"
            } catch (_: SSLException) {
                error = "无法验证 HTTPS 连接，请检查 API 地址和证书。"
            } catch (e: Exception) {
                error = if (e.javaClass == java.io.IOException::class.java || e is IllegalArgumentException)
                    e.localizedMessage.orEmpty() else "无法连接服务商，请检查网络和 API 地址。"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun AssistantPage(vm: AssistantModel, agenda: String, upgraded: Boolean, hasSchedule: Boolean,
                          zone: java.time.ZoneId, close: () -> Unit, review: (Intent) -> Unit) {
    if (!vm.configReady) {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    var settings by rememberSaveable { mutableStateOf(vm.config == null) }
    var showAgenda by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val noticeDrafts = key(vm.screenshotResult) { androidx.compose.runtime.saveable.rememberSaveableStateHolder() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = close) { Text("返回课表") }
        Text(if (settings) "API 配置" else "AI 课表助手", style = MaterialTheme.typography.headlineMedium)
        if (settings) {
            ConfigEditor(vm) { settings = false }
        } else {
            val config = vm.config ?: return@Column
            Text(remember(config) { "${config.model} · ${config.endpoint().host}" }, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { settings = true; vm.error = "" }, enabled = !vm.busy) { Text("管理 API 配置") }
            val tasks = if (upgraded) Task.entries else listOf(Task.Question, Task.Notice)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 3) {
                for (mode in tasks) FilterChip(vm.task == mode, {
                    focus.clearFocus()
                    vm.select(mode)
                }, label = { Text(mode.label) }, enabled = !vm.busy)
            }
            val mode = vm.task
            val needsSchedule = mode == Task.Move || mode == Task.Study
            if (mode == Task.Screenshot) {
                SavedNoticeAlarms()
                ScreenshotPicker(vm)
            }
            val label = when (mode) {
                Task.Question -> "想问什么？"
                Task.Notice -> "上课通知原文"
                Task.Move -> "原课程和目标时间"
                Task.Study -> "科目、考试日、次数和时长"
                Task.Screenshot -> "准备发送的通知文字"
            }
            val example = when (mode) {
                Task.Question -> "例如：明天第一节课在哪上？"
                Task.Notice -> "粘贴老师或教务发来的文字通知"
                Task.Move -> "把这周二上午的高数挪到周四下午"
                Task.Study -> "周五考数据库，考前安排三次复习，每次 45 分钟"
                Task.Screenshot -> "选择截图后，在这里核对或删去无关文字"
            }
            OutlinedTextField(vm.input, { if (it.length <= (if (mode == Task.Screenshot) 16000 else 8000)) vm.edit(it) },
                Modifier.fillMaxWidth(), enabled = !vm.busy, minLines = 3, label = { Text(label) }, placeholder = { Text(example) })
            if (mode == Task.Question && agenda.isNotEmpty()) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(vm.attach, { vm.attach = it }, enabled = !vm.busy)
                    Text("附上未来七天的课程摘要")
                }
                TextButton(onClick = { showAgenda = !showAgenda }) { Text(if (showAgenda) "收起摘要" else "预览课程摘要") }
                if (showAgenda) Text(agenda)
            }
            if (mode == Task.Notice) Text("只向服务商发送这段通知，识别后可核对课程草稿。")
            if (needsSchedule) Text(if (hasSchedule) "只发送你的要求和参考日期，返回课表后在本机匹配时段。" else "请先在主程序启用一份课表。")
            val sendLabel = when (mode) {
                Task.Question -> "发送问题"
                Task.Notice, Task.Screenshot -> "发送并识别"
                else -> "解析要求"
            }
            Button(onClick = { focus.clearFocus(); vm.send(agenda, zone) },
                enabled = vm.input.isNotBlank() && !vm.busy && (!needsSchedule || hasSchedule)) {
                Text(if (vm.busy) "正在请求…" else sendLabel)
            }
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val result = vm.result
            if (result.isNotEmpty()) key(mode, result) {
                val reveal = remember { vm.revealFor == mode }
                val visible = remember { MutableTransitionState(!reveal).apply { targetState = true } }
                val anchor = remember { BringIntoViewRequester() }
                val previewHeight = with(LocalDensity.current) { 72.dp.toPx() }
                AnimatedVisibility(visible, enter = fadeIn(tween(150)) + slideInVertically(tween(150)) { it.coerceAtMost(40) / 3 }) {
                    Column(Modifier.bringIntoViewRequester(anchor),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (mode) {
                            Task.Notice -> {
                                Text("识别出 ${remember(result) { org.json.JSONArray(result).length() }} 个上课安排")
                                Button(onClick = { review(Intent().putExtra("notice", vm.input).putExtra("rows", result)) }) { Text("到课表核对草稿") }
                            }
                            Task.Question -> SelectionContainer { Text(result) }
                            Task.Screenshot -> noticeDrafts.SaveableStateProvider("notice") { NoticeReview(result, zone) }
                            else -> Button(onClick = { review(Intent().putExtra("task", mode.name).putExtra("proposal", result)) }) {
                                Text(if (mode == Task.Move) "到课表选择调课时段" else "查看可用复习时段")
                            }
                        }
                        if (reveal) LaunchedEffect(result) {
                            vm.didReveal(mode)
                            withFrameNanos { }
                            anchor.bringIntoView(Rect(0f, 0f, 1f, previewHeight))
                        }
                    }
                }
            }
        }
        if (upgraded && settings) SavedNoticeAlarms()
        if (vm.error.isNotEmpty()) Text(vm.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ConfigEditor(vm: AssistantModel, done: () -> Unit) {
    val saved = vm.config
    var address by remember(saved) { mutableStateOf(saved?.address.orEmpty()) }
    var model by remember(saved) { mutableStateOf(saved?.model.orEmpty()) }
    // Keep an unsaved key out of the Activity saved-state bundle.
    var apiKey by remember(saved) { mutableStateOf(saved?.key.orEmpty()) }
    Text("使用兼容 OpenAI Chat Completions 的服务。密钥加密保存在此设备，费用按服务商规则计算。")
    OutlinedTextField(address, {
        if (address != it && saved != null && apiKey == saved.key) apiKey = ""
        address = it
    }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("HTTPS API 地址") },
        placeholder = { Text("https://api.example.com/v1") })
    OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("模型名") })
    OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("API Key（无鉴权服务可留空）") }, visualTransformation = PasswordVisualTransformation())
    Button(onClick = { if (vm.configure(ApiConfig(address.trim(), model.trim(), apiKey.trim()))) done() }) { Text("保存配置") }
    if (saved != null) {
        TextButton(onClick = done) { Text("取消修改") }
        TextButton(onClick = { vm.clearConfig() }) { Text("清除本机 API 配置") }
    }
}
