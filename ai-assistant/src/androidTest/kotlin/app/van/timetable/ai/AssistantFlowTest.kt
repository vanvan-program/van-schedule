// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.ai

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.*

/** Run against a loopback HTTPS fixture on the emulator, with its certificate passed as fixtureCa.
 * Start from the main app's AI extension screen with an active timetable and fresh extension data. */
@RunWith(AndroidJUnit4::class)
class AssistantFlowTest {
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun node(label: String): UiObject2 {
        val selector = By.text(label)
        device.wait(Until.findObject(selector), 2000)?.let { return it }
        val scroll = UiScrollable(UiSelector().scrollable(true))
        if (scroll.exists()) scroll.scrollIntoView(UiSelector().text(label))
        return requireNotNull(device.wait(Until.findObject(selector), 5000)) { "找不到：$label" }
    }
    private fun enter(index: Int, text: String) {
        val fields = device.findObjects(By.clazz("android.widget.EditText"))
        require(index in fields.indices) { "未找到输入框 $index，当前有 ${fields.size} 个" }
        fields[index].text = text
        device.waitForIdle()
    }

    @Test fun askThenReviewNoticeFromMainApp() {
        val args = InstrumentationRegistry.getArguments()
        val ca = args.getString("fixtureCa")
        assumeNotNull(ca)
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(
            Base64.decode(ca!!, Base64.DEFAULT).inputStream())
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("local-fixture", cert) }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, tm.trustManagers, null) }
        val original = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
        try {
            node("打开 AI 助手").click()
            device.wait(Until.findObject(By.text("管理 API 配置")), 1500)?.click()
            node("API 配置")
            enter(0, "https://localhost:${args.getString("fixturePort")}/v1")
            enter(1, "fixture-model")
            enter(2, "fixture-only-key")
            node("保存配置").click()
            node("课表问答")
            enter(0, "question-alone")
            node("发送问题").click()
            node("仅收到问题")
            node("预览课程摘要").click()
            node("收起摘要").click()
            device.findObject(By.checkable(true).clazz("android.widget.CheckBox")).click()
            enter(0, "question-with-agenda")
            node("发送问题").click()
            node("已收到七天摘要")
            node("识别上课通知").click()
            enter(0, "Biology on Tuesday, periods 1-2, weeks 1-12, room A101")
            node("发送并识别").click()
            node("到课表核对草稿").click()
            node("核对识别结果")
            node("Biology").click()
            assertNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText").text("Biology")), 5000))
            device.findObject(By.text("Biology").clazz("android.widget.TextView")).click()
            node("已对照原课表核对")
            device.findObject(By.checkable(true)).click()
            node("继续核对学期与作息").click()
            node("更新已有课表").click()
            node("通知中未提到的课程默认保留。遇到同名课程，请核对后选择保留原安排或采用通知安排。")
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(original)
        }
    }
}
