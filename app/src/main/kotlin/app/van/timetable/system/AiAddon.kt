// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.van.timetable.domain.DocumentCourseRow
import app.van.timetable.domain.DocumentRecognition
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object AiAddon {
    const val PACKAGE = "app.van.timetable.ai"
    private const val ASSET = "van-ai-assistant-1.2.apk"
    private const val MAX_BYTES = 32 * 1024 * 1024
    enum class Status { Missing, Installed, Update, Incompatible }

    fun intent() = Intent().setClassName(PACKAGE, "$PACKAGE.AssistantActivity")

    fun readDraft(data: Intent): DocumentSource {
        val notice = data.getStringExtra("notice").orEmpty()
        val json = data.getStringExtra("rows").orEmpty()
        require(notice.length in 1..8000 && json.length in 1..32000)
        val array = JSONArray(json)
        require(array.length() in 1..64)
        val rows = List(array.length()) { index ->
            val row = array.getJSONObject(index)
            fun field(name: String) = row.getString(name).also { require(it.length <= 256) }
            DocumentCourseRow(name = field("name"), day = field("day"), startSection = field("startSection"),
                endSection = field("endSection"), weeks = field("weeks"), teacher = field("teacher"), place = field("place"))
        }
        val page = DocumentRecognition("上课通知", rows, "", notice, emptyList(), 0)
        return DocumentSource("上课通知", "AI 通知", listOf(page))
    }

    fun status(context: Context): Status {
        val pm = context.packageManager
        return try {
            val info = pm.getPackageInfo(PACKAGE, 0)
            when {
                pm.checkSignatures(context.packageName, PACKAGE) != PackageManager.SIGNATURE_MATCH ||
                    pm.resolveActivity(intent(), 0) == null -> Status.Incompatible
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info) < 3 -> Status.Update
                else -> Status.Installed
            }
        } catch (_: PackageManager.NameNotFoundException) {
            Status.Missing
        }
    }

    /** Both the local picker and the user-triggered download go through the same checks. */
    suspend fun prepare(context: Context, local: Uri?): File {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val temp = File.createTempFile("van-ai-", ".apk", directory)
        var connection: HttpURLConnection? = null
        try {
            val stream = if (local != null) {
                context.contentResolver.openInputStream(local) ?: throw IOException("无法读取所选文件")
            } else {
                val hostVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName
                val url = URL("${UpdateChecker.RELEASES_URL}/download/v$hostVersion/$ASSET")
                val http = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 20000
                }
                connection = http
                if (http.responseCode != 200) throw IOException("在线扩展暂不可用，可选择本地扩展 APK")
                http.inputStream
            }
            stream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(32768)
                    var size = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > MAX_BYTES) throw IOException("扩展文件过大")
                        output.write(buffer, 0, count)
                    }
                }
            }
            val info = context.packageManager.getPackageArchiveInfo(temp.path, 0)
            if (info?.packageName != PACKAGE || !UpdateInstaller.sameSigner(context, temp))
                throw IOException("请选择与 van课表签名一致的 AI 扩展 APK")
            if (androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info) < 3)
                throw IOException("请选择 1.2 或更高版本的 AI 扩展")
            val target = File(directory, ASSET)
            if (!temp.renameTo(target)) throw IOException("无法保存扩展，请重试")
            return target
        } finally {
            connection?.disconnect()
            temp.delete()
        }
    }
}
