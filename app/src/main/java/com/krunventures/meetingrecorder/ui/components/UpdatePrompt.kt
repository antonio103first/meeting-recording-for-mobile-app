package com.krunventures.meetingrecorder.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.krunventures.meetingrecorder.BuildConfig
import com.krunventures.meetingrecorder.util.AppUpdater
import kotlinx.coroutines.launch
import java.io.File

/** 앱을 켤 때 한 번 새 버전을 확인한다. 실패하면 조용히 넘기지 않고 로그에 남긴다. */
@Composable
fun UpdateOnLaunch() {
    var info by remember { mutableStateOf<AppUpdater.Info?>(null) }
    var checked by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (checked) return@LaunchedEffect
        try {
            info = AppUpdater.check()
        } catch (e: Exception) {
            android.util.Log.w("AppUpdater", "업데이트 확인 실패: ${e.message}")
        }
        checked = true
    }
    info?.let { UpdateDialog(it) { info = null } }
}

/** 설정 화면의 '업데이트 확인' */
@Composable
fun UpdateCheckRow() {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<AppUpdater.Info?>(null) }
    var status by remember { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = {
                status = "확인 중..."
                scope.launch {
                    status = try {
                        info = AppUpdater.check()
                        if (info == null) "최신 버전입니다." else ""
                    } catch (e: Exception) {
                        "확인 실패: ${e.message?.take(80)}"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("업데이트 확인 (현재 v${BuildConfig.VERSION_NAME})") }
        if (status.isNotEmpty()) Text(status, fontSize = 12.sp)
    }
    info?.let { UpdateDialog(it) { info = null } }
}

@Composable
private fun UpdateDialog(info: AppUpdater.Info, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf("") }

    fun install(file: File) {
        message = try {
            if (AppUpdater.install(context, file)) "설치 화면에서 '업데이트'를 눌러 주세요."
            else "'이 출처 허용'을 켠 뒤 돌아와서 [설치]를 다시 눌러 주세요."
        } catch (e: Exception) {
            "설치 화면을 열 수 없습니다: ${e.message?.take(80)}"
        }
    }

    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        title = { Text("새 버전 v${info.versionName}") },
        text = {
            Column {
                if (info.notes.isNotBlank()) Text(info.notes, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Text("녹음·변환이 끝난 뒤 업데이트해 주세요. 설정과 회의록은 그대로 유지됩니다.", fontSize = 12.sp)
                progress?.let {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
                }
                if (message.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(message, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = progress == null,
                onClick = {
                    val ready = apk
                    if (ready != null) {
                        install(ready)
                    } else {
                        progress = 0f
                        message = "내려받는 중..."
                        scope.launch {
                            try {
                                val file = AppUpdater.download(context, info) { progress = it }
                                apk = file
                                progress = null
                                install(file)
                            } catch (e: Exception) {
                                progress = null
                                message = e.message?.take(120) ?: "다운로드 실패"
                            }
                        }
                    }
                }
            ) { Text(if (apk == null) "업데이트" else "설치") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = progress == null) { Text("나중에") }
        }
    )
}
