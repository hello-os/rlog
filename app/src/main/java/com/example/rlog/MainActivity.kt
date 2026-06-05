package com.example.rlog

import android.Manifest
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.rlog.ui.theme.RlogTheme
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RlogTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    FullStackAudioScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
fun FullStackAudioScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tag = "RlogApp"
    
    var statusText by remember { mutableStateOf("正在准备离线模型...") }
    var resultText by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    
    // 增加文件存在状态跟踪
    var audioFileExists by remember { mutableStateOf(false) }
    var textFileExists by remember { mutableStateOf(false) }
    
    var voskModel by remember { mutableStateOf<Model?>(null) }
    val recordFile = remember { File(context.getExternalFilesDir(null), "recording.pcm") }
    val textFile = remember { File(context.getExternalFilesDir(null), "result.txt") }
    val executor = remember { Executors.newSingleThreadExecutor() }

    // 初始化检测
    LaunchedEffect(Unit) {
        audioFileExists = recordFile.exists()
        textFileExists = textFile.exists()
        
        val modelDir = File(context.getExternalFilesDir(null), "model")
        if (modelDir.exists()) modelDir.deleteRecursively()

        statusText = "正在解压离线模型..."
        StorageService.unpack(context, "model-cn", "model",
            { model: Model ->
                voskModel = model
                statusText = "离线模型就绪"
            },
            { exception: IOException ->
                Log.e(tag, "Unpack failed", exception)
                statusText = "模型初始化失败：\n${exception.localizedMessage}"
            })
    }

    fun startRecording() {
        Log.d(tag, "StartRecording requested")
        if (recordFile.exists()) recordFile.delete()
        audioFileExists = false
        isRecording = true
        statusText = "正在录音 (16kHz PCM)..."
        
        thread {
            val sampleRate = 16000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            
            var recorder: AudioRecord? = null
            var fos: FileOutputStream? = null
            
            try {
                recorder = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, audioFormat, bufferSize)
                fos = FileOutputStream(recordFile)
                val data = ByteArray(bufferSize)
                
                recorder.startRecording()
                Log.d(tag, "AudioRecord started")
                
                while (isRecording) {
                    val read = recorder.read(data, 0, data.size)
                    if (read > 0) fos.write(data, 0, read)
                }
                
                Log.d(tag, "Loop ended, releasing resources")
                recorder.stop()
                recorder.release()
                fos.close()
                
                // 强制在主线程更新 UI 状态
                context.getMainExecutor().execute {
                    audioFileExists = true
                    Log.d(tag, "audioFileExists set to true on Main Thread")
                }
            } catch (e: Exception) {
                Log.e(tag, "Recording error: ${e.message}", e)
                context.getMainExecutor().execute {
                    statusText = "录音失败：${e.message}"
                    isRecording = false
                }
            } finally {
                try {
                    recorder?.release()
                    fos?.close()
                } catch (e: Exception) {}
            }
        }
    }

    fun stopRecording() {
        Log.d(tag, "StopRecording requested")
        isRecording = false
        statusText = "正在保存录音..."
    }

    fun decodeAudio() {
        val model = voskModel ?: return
        isProcessing = true
        statusText = "正在识别 (本地计算)..."
        
        executor.execute {
            try {
                val rec = Recognizer(model, 16000.0f)
                val fis = FileInputStream(recordFile)
                val buffer = ByteArray(8000)
                val finalResult = StringBuilder()
                
                var nbytes: Int
                while (fis.read(buffer).also { nbytes = it } >= 0) {
                    if (rec.acceptWaveForm(buffer, nbytes)) {
                        val res = JSONObject(rec.result).optString("text", "")
                        if (res.isNotEmpty()) finalResult.append(res).append(" ")
                    }
                }
                finalResult.append(JSONObject(rec.finalResult).optString("text", ""))
                
                val text = finalResult.toString()
                textFile.writeText(text)
                
                // 更新 UI 状态
                isProcessing = false
                resultText = text
                textFileExists = true
                statusText = "转换成功！"
                fis.close()
            } catch (e: Exception) {
                Log.e(tag, "Decoding failed", e)
                isProcessing = false
                statusText = "转换失败：${e.message}"
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startRecording() else statusText = "需要录音权限"
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Card(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp).fillMaxSize()) {
                Text("状态: $statusText", style = MaterialTheme.typography.labelMedium)
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    text = resultText.ifEmpty { "识别文字将显示在这里..." },
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (isRecording) stopRecording() else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                enabled = !isProcessing && voskModel != null,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isRecording) "停止" else "录音")
            }

            Button(
                onClick = { decodeAudio() },
                enabled = audioFileExists && !isRecording && !isProcessing,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isProcessing) "处理中" else "生成文本")
            }
            
            Button(
                onClick = {
                    if (textFile.exists()) {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", textFile)
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "text/plain")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "查看结果"))
                    }
                },
                enabled = textFileExists,
                modifier = Modifier.weight(1f)
            ) {
                Text("文件")
            }
        }
    }
}
