package app.van.timetable

import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.*

class AssistantReleaseRunner : AndroidJUnitRunner()

class AssistantReleaseFlow {
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun node(label: String, contains: Boolean = false): UiObject2 {
        val selector = if (contains) By.textContains(label) else By.text(label)
        fun current(): UiObject2? {
            val target = device.findObject(selector) ?: return null
            val scroll = device.findObjects(By.scrollable(true)).firstOrNull { it.visibleBounds.width() >= device.displayWidth * 0.8 }
                ?: return target
            val center = target.visibleCenter
            val bounds = scroll.visibleBounds
            return target.takeIf { center.y in (bounds.top + 12)..(bounds.bottom - 12) }
        }
        device.wait(Until.hasObject(selector), 1600)
        current()?.let { return it }
        for (down in listOf(true, false)) {
            repeat(12) {
                current()?.let { return it }
                val area = device.findObjects(By.scrollable(true)).map { it.visibleBounds }
                    .maxByOrNull { it.width() * it.height() } ?: error("找不到 $label")
                val x = area.left + area.width() / 8
                val upper = area.top + area.height() / 5
                val lower = area.bottom - area.height() / 5
                device.swipe(x, if (down) lower else upper, x, if (down) upper else lower, 25)
                device.waitForIdle()
            }
        }
        return requireNotNull(device.findObject(selector)) { "找不到 $label" }
    }
    private fun input(index: Int, text: String) {
        device.findObjects(By.clazz("android.widget.EditText"))[index].text = text
        device.waitForIdle()
    }
    private fun open(mode: String) {
        node("打开 AI 助手").click()
        node(mode).click()
    }

    @Test fun planAndRecognize() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeNotNull(args.getString("fixtureCa"))
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.van.timetable.ai")
        val ca = Base64.decode(requireNotNull(args.getString("fixtureCa")), Base64.DEFAULT)
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ca.inputStream())
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("localhost", cert) }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val ssl = SSLContext.getInstance("TLS").apply { init(null,tm.trustManagers,null) }
        val old = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
        try {
            node("打开 AI 助手").click()
            if (device.wait(Until.findObject(By.text("API 配置")), 1200) != null) {
                input(0, "https://localhost:${args.getString("fixturePort")}/v1")
                input(1, "fixture-model")
                input(2, "fixture-only-key")
                node("保存配置").click()
            } else node("fixture-model · localhost")
            node("一句话调课").click()
            input(0,"move-test")
            node("解析要求").click()
            node("到课表选择调课时段").click()
            node("核对单次调课 · AI 验证课表")
            assertFalse(device.hasObject(By.textContains("第5–6节")))
            node("16:30–18:10", true).click()
            node("确认只调整这一次").click()
            node("已保存「高等数学」的单次调课")
            open("复习计划")
            input(0,"study-test")
            node("解析要求").click()
            node("查看可用复习时段").click()
            val plan = node("数据库 · 每次 45 分钟", true).text
            assertEquals(3, Regex("""\d{4}-\d{2}-\d{2}  \d{2}:\d{2}–\d{2}:\d{2}""").findAll(plan).count())
            node("关闭预览").click()
            open("截图待办")
            node("选择班群截图").click()
            val fileName = "van-ai-notice-qa.png"
            fun imageTile() = device.findObject(By.descStartsWith("$fileName,")) ?: device.findObject(By.text(fileName))
            device.wait(Until.hasObject(By.desc("Show roots")), 5000)
            device.waitForIdle()
            if (imageTile() == null) {
                device.findObject(UiSelector().description("Show roots")).click()
                device.waitForIdle()
                val downloads = device.findObjects(By.text("Downloads")).last()
                device.click(downloads.visibleCenter.x, downloads.visibleCenter.y)
                device.waitForIdle()
            }
            val tile = requireNotNull(imageTile()) { "未找到测试截图" }
            val confirmImage = By.res(tile.applicationPackage, "action_menu_select")
            val image = tile.visibleCenter
            device.click(image.x, image.y)
            device.wait(Until.findObject(confirmImage), 1500)?.click()
            assertNotNull("OCR did not return the notice", device.wait(Until.findObject(
                By.clazz("android.widget.EditText").textContains("B204")), 30000))
            node("发送并识别")
            val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
            fun findText(root: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (root == null) return null
                if (root.text?.toString() == "发送并识别") return root
                for (i in 0 until root.childCount) findText(root.getChild(i))?.let { return it }
                return null
            }
            device.waitForIdle()
            val textNode = requireNotNull(findText(ui.rootInActiveWindow)) { "发送按钮未出现在当前窗口" }
            val send = generateSequence(textNode) { it.parent }.first { it.isClickable }
            assertTrue(send.isEnabled)
            assertTrue(send.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            node("核对 2 项", true)
            node("地点或提交方式")
            requireNotNull(device.findObject(By.clazz("android.widget.EditText").text("B204"))).text = "B205"
            if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) device.pressBack()
            node("复习计划").click()
            node("截图待办").click()
            node("地点或提交方式")
            assertNotNull("切换任务后应保留核对过的地点", device.findObject(By.clazz("android.widget.EditText").text("B205")))
            // Leave enough time to edit the reminder before observing real system delivery.
            val now = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
            val due = now.toLocalDate().plusDays(2).atTime(9, 0).atZone(now.zone)
            val lead = java.time.Duration.between(now.plusSeconds(70), due).toMinutes()
            node("提前提醒（分钟）")
            requireNotNull(device.findObject(By.clazz("android.widget.EditText").text("15"))).text = lead.toString()
            device.waitForIdle()
            if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) device.pressBack()
            val savedAfter = System.currentTimeMillis()
            node("确认并设置提醒").click()
            device.wait(Until.findObject(By.res("com.android.permissioncontroller:id/permission_allow_button")), 2000)?.click()
            node("已设置提醒 · ", true)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            fun savedReminder() = context.getSharedPreferences("notice_alarms", 0).all.entries.single {
                org.json.JSONObject(it.value.toString()).getString("title") == "Algorithms"
            }
            val firstKey = savedReminder().key
            node("地点或提交方式")
            requireNotNull(device.findObject(By.clazz("android.widget.EditText").text("B205"))).text = "B206"
            device.waitForIdle()
            if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) device.pressBack()
            node("确认并设置提醒").click()
            node("已设置提醒 · ", true)
            val saved = savedReminder()
            assertEquals(firstKey, saved.key)
            val alarm = org.json.JSONObject(saved.value.toString())
            assertEquals("B206", alarm.getString("place"))
            assertEquals(due.toInstant().toEpochMilli(), alarm.getLong("due"))
            assertTrue(device.executeShellCommand("dumpsys alarm").contains("app.van.timetable.ai.NOTICE_DUE"))
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
            val cutoff = android.os.SystemClock.elapsedRealtime() + 240000
            while (android.os.SystemClock.elapsedRealtime() < cutoff &&
                manager.activeNotifications.none { it.tag == saved.key && it.postTime >= savedAfter }) {
                android.os.SystemClock.sleep(1000)
            }
            assertTrue("系统应投递这次新建的通知", manager.activeNotifications.any { it.tag == saved.key && it.postTime >= savedAfter })
        } catch (failure: Throwable) {
            device.dumpWindowHierarchy(java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "assistant-qa-window.xml"))
            throw failure
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(old) }
    }
}
