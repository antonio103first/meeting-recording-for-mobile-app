package com.krunventures.meetingrecorder.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.krunventures.meetingrecorder.data.ConfigManager
import com.krunventures.meetingrecorder.service.FileManager
import com.krunventures.meetingrecorder.service.FocusPerson
import com.krunventures.meetingrecorder.viewmodel.RecordingUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 녹음/변환 화면 카드 공통 틀 */
@Composable
private fun SectionCard(
    title: String,
    expanded: Boolean = true,
    onToggle: (() -> Unit)? = null,   // 있으면 제목을 눌러 펼침/접음
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                if (onToggle == null) title else "${if (expanded) "▼" else "▶"} $title",
                fontWeight = FontWeight.Bold, fontSize = 18.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = if (onToggle == null) Modifier
                    else Modifier.fillMaxWidth().clickable { onToggle() }
            )
            if (expanded) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                content()
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** STT 변환 위 — 대화 중심 인물 · 참석자 · 파일 제목 · 저장 형식 (PC _build_meta_card 대응) */
@Composable
fun MeetingMetaCard(
    config: ConfigManager,
    state: RecordingUiState,
    summaryMode: String,
    onTitleChange: (String) -> Unit,
    onAttendeesChange: (String) -> Unit
) {
    var focusEnabled by remember { mutableStateOf(config.focusPersonEnabled) }
    var focusName by remember {
        mutableStateOf(config.focusPersonName.ifBlank { FocusPerson.DEFAULT_NAME })
    }
    var sttExt by remember { mutableStateOf(config.sttExt) }
    var summaryExt by remember { mutableStateOf(config.summaryExt) }
    // 기본 파일명 — 그대로 두면 요약 후 본문에서 뽑은 제목으로 저장한다
    val defaultTitle = remember(summaryMode) {
        SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date()) + "_" +
            FileManager().getModeLabel(summaryMode)
    }

    SectionCard("🙋 요약설정") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("이 사람 중심으로 요약", fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(checked = focusEnabled, onCheckedChange = {
                focusEnabled = it
                config.focusPersonEnabled = it
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = focusName,
                onValueChange = { focusName = it; config.focusPersonName = it },
                label = { Text("대화 중심 인물") },
                enabled = focusEnabled,
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = state.attendees,
                onValueChange = onAttendeesChange,
                label = { Text("참석자") },
                maxLines = 3,
                modifier = Modifier.weight(1f)
            )
        }
        val focusHint = if (FocusPerson.DEFAULT_NAME.isEmpty()) "중심 인물을 비워 두면 특정 인물 없이 요약하고"
            else "중심 인물을 비워 두면 ${FocusPerson.DEFAULT_NAME} 기준"
        Hint("$focusHint, 참석자를 비워 두면 AI가 자동으로 판단합니다.")

        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = state.fileTitle ?: defaultTitle,
            onValueChange = onTitleChange,
            label = { Text("파일 제목") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Hint("묻지 않고 자동 저장합니다. 제목을 바꾸면 그 이름으로, 그대로 두면 요약에서 뽑은 제목으로 저장합니다.")

        Spacer(Modifier.height(10.dp))
        ExtRow("STT 변환본", sttExt) { sttExt = it; config.sttExt = it }
        ExtRow("회의록(요약)", summaryExt) { summaryExt = it; config.summaryExt = it }
        Hint("Obsidian 노트는 항상 .md 로 저장합니다.")
    }
}

@Composable
private fun ExtRow(label: String, selected: String, onPick: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(92.dp))
        listOf("txt" to "텍스트", "md" to "MD").forEach { (ext, name) ->
            RadioButton(selected = selected == ext, onClick = { onPick(ext) })
            Text("$name(.$ext)", fontSize = 12.sp)
        }
    }
}

/** STT 변환 아래 — 요약 커스텀 프롬프트 (PC _build_custom_prompt_card 대응, 입력 즉시 저장) */
@Composable
fun CustomPromptCard(config: ConfigManager) {
    var enabled by remember { mutableStateOf(config.customPromptEnabled) }
    var text by remember { mutableStateOf(config.customPromptText) }
    var templates by remember { mutableStateOf(config.promptTemplates) }
    var menuOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("") }
    var saveName by remember { mutableStateOf<String?>(null) }   // null 이면 저장 창 닫힘

    var expanded by rememberSaveable { mutableStateOf(false) }   // 기본은 접음

    fun update(newText: String) {
        text = newText
        config.customPromptText = newText
    }

    SectionCard(
        title = "🎯 요약 커스텀 프롬프트" + if (enabled) "  (사용 중)" else "",
        expanded = expanded,
        onToggle = { expanded = !expanded }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("아래 지시사항을 요약에 추가", fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = {
                enabled = it
                config.customPromptEnabled = it
            })
        }
        OutlinedTextField(
            value = text,
            onValueChange = { update(it) },
            placeholder = { Text("예: 결정사항을 목록으로 명확히 정리해줘", fontSize = 13.sp) },
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                TextButton(onClick = { menuOpen = true }, enabled = templates.isNotEmpty()) {
                    Text("불러오기", fontSize = 13.sp)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    templates.forEach { (name, body) ->
                        DropdownMenuItem(text = { Text(name) }, onClick = {
                            selected = name
                            update(body)
                            menuOpen = false
                        })
                    }
                }
            }
            TextButton(onClick = { saveName = selected }, enabled = text.isNotBlank()) {
                Text("템플릿 저장", fontSize = 13.sp)
            }
            TextButton(
                onClick = {
                    templates = templates - selected
                    config.promptTemplates = templates
                    selected = ""
                },
                enabled = selected in templates
            ) { Text("삭제", fontSize = 13.sp) }
            TextButton(onClick = {
                update("")
                enabled = false
                config.customPromptEnabled = false
            }) { Text("초기화", fontSize = 13.sp) }
        }
    }

    saveName?.let { name ->
        AlertDialog(
            onDismissRequest = { saveName = null },
            title = { Text("템플릿 저장") },
            text = {
                OutlinedTextField(value = name, onValueChange = { saveName = it },
                    label = { Text("템플릿 이름") }, singleLine = true)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val key = name.trim()
                        templates = templates + (key to text.trim())
                        config.promptTemplates = templates
                        selected = key
                        saveName = null
                    },
                    enabled = name.isNotBlank()
                ) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { saveName = null }) { Text("취소") } }
        )
    }
}
