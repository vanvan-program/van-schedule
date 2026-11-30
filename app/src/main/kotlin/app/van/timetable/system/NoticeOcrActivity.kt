// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.system

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

/** The picker and its temporary read grant stay in the app that owns the offline OCR engine. */
class NoticeOcrActivity : ComponentActivity() {
    private var selected: Uri? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) finish() else read(uri)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("正在本机提取截图文字…", modifier = Modifier.padding(16.dp))
                    TextButton(onClick = { finish() }) { Text("取消") }
                }
            }
        }
        val previous = savedInstanceState?.getString("image")
        if (previous != null) read(Uri.parse(previous)) else if (savedInstanceState == null) picker.launch(arrayOf("image/*"))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("image", selected?.toString())
    }

    private fun read(uri: Uri) {
        selected = uri
        lifecycleScope.launch {
            val result = Intent()
            try {
                val text = withContext(Dispatchers.IO) { DocumentFiles.screenshotText(this@NoticeOcrActivity, uri) }
                require(text.isNotBlank()) { "没有识别到文字，请换一张清晰截图或粘贴原文。" }
                require(text.length <= 16000) { "文字超过 16000 字，请裁剪后重选。" }
                result.putExtra("text", text)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { result.putExtra("error", e.message ?: "截图读取失败") }
            setResult(RESULT_OK, result)
            finish()
        }
    }
}
