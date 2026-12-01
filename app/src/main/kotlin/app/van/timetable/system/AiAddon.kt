// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.van.timetable.domain.ApkAsset
import app.van.timetable.domain.UpdateCheck
import app.van.timetable.domain.DocumentCourseRow
import app.van.timetable.domain.DocumentRecognition
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object AiAddon {
    const val PACKAGE = "app.van.timetable.ai"
    const val VERSION = "1.3"
    private const val MIN_VERSION_CODE = 4
    private const val ASSET = "van-ai-assistant-$VERSION.apk"
    private const val MAX_BYTES = 32 * 1024 * 1024
    // Pin the published extension independently of the host version.
    private val release = ApkAsset(
        name = ASSET,
        url = "${UpdateChecker.RELEASES_URL}/download/v0.5.31/$ASSET",
        sha256 = "d12b3e08159ee6b88d3d6388ea9cc6345b888af26d1486be08529f058eee6e12",
        size = 1_244_781L,
    )
    enum class Status { Missing, Installed, Update, Incompatible }

    fun preparedFile(context: Context, path: String): File? =
        File(context.cacheDir, "updates/$ASSET").takeIf { it.absolutePath == path && it.isFile && it.length() > 0 }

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
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info) < MIN_VERSION_CODE -> Status.Update
                else -> Status.Installed
            }
        } catch (_: PackageManager.NameNotFoundException) {
            Status.Missing
        }
    }

    /** Both installation paths verify the extension package, signer and minimum version. */
    suspend fun prepare(
        context: Context, local: Uri?, useMirror: Boolean, preferredSource: String,
        onSource: suspend (name: String, attempt: Int, count: Int) -> Unit,
    ): File {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val temp = File.createTempFile("van-ai-", ".apk", directory)
        try {
            if (local == null) {
                val sources = UpdateCheck.downloadSources(release.url, useMirror, preferredSource)
                downloadFromSources(release, sources, temp, onSource)
            } else {
                val input = context.contentResolver.openInputStream(local) ?: throw IOException("无法读取所选文件")
                input.use { copyLocal(it, temp) }
            }
            val info = context.packageManager.getPackageArchiveInfo(temp.path, 0)
            if (info?.packageName != PACKAGE || !UpdateInstaller.sameSigner(context, temp))
                throw IOException("请选择与 van课表签名一致的 AI 扩展 APK")
            if (androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info) < MIN_VERSION_CODE)
                throw IOException("请选择 ${VERSION} 或更高版本的 AI 扩展")
            val target = File(directory, ASSET)
            if (!temp.renameTo(target)) throw IOException("无法保存扩展，请重试")
            return target
        } finally {
            temp.delete()
        }
    }

    internal suspend fun downloadFromSources(
        asset: ApkAsset, sources: List<String>, temp: File,
        onSource: suspend (name: String, attempt: Int, count: Int) -> Unit,
    ) {
        val jobContext = currentCoroutineContext()
        var failure: IOException? = null
        for ((index, source) in sources.withIndex()) {
            jobContext.ensureActive()
            val name = if (source == asset.url) UpdateCheck.GITHUB else URL(source).host
            onSource(name, index + 1, sources.size)
            try {
                transferApk(source, asset, "ai-assistant", temp, index < sources.lastIndex) { _, _ ->
                    jobContext.ensureActive()
                }
                if (!UpdateInstaller.matchesAsset(temp, asset)) throw IOException("扩展文件校验失败")
                return
            } catch (e: IOException) {
                failure = e
                // Discard failed responses before moving on to another source.
                if (temp.exists() && !temp.delete()) throw IOException("无法清理扩展下载缓存", e)
            }
        }
        throw IOException("在线下载失败，可重试或选择本地扩展 APK。${failure?.localizedMessage.orEmpty()}", failure)
    }

    private suspend fun copyLocal(input: InputStream, destination: File) {
        destination.outputStream().use { output ->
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
}
