package com.krunventures.meetingrecorder.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.krunventures.meetingrecorder.MeetingApp
import com.krunventures.meetingrecorder.data.ConfigManager
import com.krunventures.meetingrecorder.data.Meeting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.krunventures.meetingrecorder.util.MdToPdfConverter
import com.krunventures.meetingrecorder.util.ShareUtil
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MeetingListUiState(
    val showActionMenu: Boolean = false,
    val showRenameDialog: Boolean = false,
    val showDeleteDialog: Boolean = false,
    val showMoveDialog: Boolean = false,
    val showSpeakerDialog: Boolean = false,
    val showShareSheet: Boolean = false,
    val targetMeeting: Meeting? = null,
    val renameText: String = "",
    val statusMessage: String = "",
    val currentSpeakers: List<Pair<String, String>> = emptyList(),
)

class MeetingListViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        private const val TAG = "MeetingListVM"
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "wav", "aac")
    }

    private val dao = (app as MeetingApp).database.meetingDao()
    private val config = ConfigManager(app)
    val meetings = dao.getAll()

    private val _uiState = MutableStateFlow(MeetingListUiState())
    val uiState: StateFlow<MeetingListUiState> = _uiState

    // === Action Menu ===
    fun showActionMenu(meeting: Meeting) {
        _uiState.value = _uiState.value.copy(
            showActionMenu = true,
            targetMeeting = meeting
        )
    }

    fun dismissActionMenu() {
        _uiState.value = _uiState.value.copy(showActionMenu = false)
    }

    // === Delete ===
    fun showDeleteDialog() {
        _uiState.value = _uiState.value.copy(
            showDeleteDialog = true,
            showActionMenu = false
        )
    }

    fun dismissDeleteDialog() {
        _uiState.value = _uiState.value.copy(showDeleteDialog = false)
    }

    /**
     * DB 레코드 삭제 + 로컬 파일도 함께 삭제
     */
    fun deleteMeeting(deleteFiles: Boolean = true) {
        val meeting = _uiState.value.targetMeeting ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (deleteFiles) {
                    // 녹음 파일 삭제
                    deleteFileIfExists(meeting.mp3LocalPath)
                    // 회의록 파일 삭제
                    deleteFileIfExists(meeting.sttLocalPath)
                    if (meeting.summaryLocalPath != meeting.sttLocalPath) {
                        deleteFileIfExists(meeting.summaryLocalPath)
                    }
                    Log.d(TAG, "Local files deleted for meeting: ${meeting.id}")
                }
                dao.delete(meeting.id)
                Log.d(TAG, "Meeting ${meeting.id} deleted from DB")
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        showDeleteDialog = false,
                        targetMeeting = null,
                        statusMessage = "삭제 완료"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Delete failed", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        showDeleteDialog = false,
                        statusMessage = "삭제 실패: ${e.message?.take(100)}"
                    )
                }
            }
        }
    }

    private fun deleteFileIfExists(path: String) {
        if (path.isNotBlank()) {
            val file = File(path)
            if (file.exists()) {
                val deleted = file.delete()
                Log.d(TAG, "Delete file: $path → $deleted")
            }
        }
    }

    // === Rename ===
    fun showRenameDialog() {
        val meeting = _uiState.value.targetMeeting ?: return
        _uiState.value = _uiState.value.copy(
            showRenameDialog = true,
            showActionMenu = false,
            renameText = meeting.fileName.substringBeforeLast(".")
        )
    }

    fun dismissRenameDialog() {
        _uiState.value = _uiState.value.copy(showRenameDialog = false)
    }

    fun updateRenameText(text: String) {
        _uiState.value = _uiState.value.copy(renameText = text)
    }

    /**
     * 파일 이름 변경 — DB + 실제 로컬 파일
     */
    fun confirmRename() {
        val meeting = _uiState.value.targetMeeting ?: return
        val newName = _uiState.value.renameText.trim()
        if (newName.isBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ext = meeting.fileName.substringAfterLast(".", "")
                val fullNewName = if (ext.isNotEmpty()) "$newName.$ext" else newName

                // 녹음 파일 이름 변경
                val newMp3Path = renameFileIfExists(meeting.mp3LocalPath, fullNewName)
                // 회의록 파일 이름 변경
                val sttName = newName + "_회의록.md"
                val newSttPath = renameFileIfExists(meeting.sttLocalPath, sttName)
                val newSummaryPath = if (meeting.summaryLocalPath == meeting.sttLocalPath) {
                    newSttPath
                } else {
                    renameFileIfExists(meeting.summaryLocalPath, sttName)
                }

                // DB 업데이트
                dao.updateFileName(meeting.id, fullNewName)
                dao.updateFilePaths(meeting.id, newMp3Path, newSttPath, newSummaryPath)

                Log.d(TAG, "Renamed meeting ${meeting.id}: $fullNewName")
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        showRenameDialog = false,
                        targetMeeting = null,
                        statusMessage = "이름 변경 완료: $fullNewName"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Rename failed", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        showRenameDialog = false,
                        statusMessage = "이름 변경 실패: ${e.message?.take(100)}"
                    )
                }
            }
        }
    }

    private fun renameFileIfExists(oldPath: String, newFileName: String): String {
        if (oldPath.isBlank()) return oldPath
        val oldFile = File(oldPath)
        if (!oldFile.exists()) return oldPath
        val newFile = File(oldFile.parentFile, newFileName)
        return if (oldFile.renameTo(newFile)) {
            Log.d(TAG, "Renamed: ${oldFile.name} → $newFileName")
            newFile.absolutePath
        } else {
            Log.w(TAG, "Rename failed: ${oldFile.name}")
            oldPath
        }
    }

    // === File Location ===
    /**
     * Copy file location(s) to clipboard for the current meeting
     */
    fun copyFileLocationToClipboard(meeting: Meeting) {
        val context = getApplication<Application>()
        val clipboardManager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

        // Build location info with all file paths
        val locations = buildString {
            if (meeting.mp3LocalPath.isNotBlank()) {
                appendLine("🎵 녹음 파일:")
                appendLine(meeting.mp3LocalPath)
                appendLine()
            }
            if (meeting.sttLocalPath.isNotBlank()) {
                appendLine("📝 회의록 파일:")
                appendLine(meeting.sttLocalPath)
                appendLine()
            }
        }.trim()

        if (locations.isNotBlank()) {
            val clip = android.content.ClipData.newPlainText("파일 위치", locations)
            clipboardManager.setPrimaryClip(clip)
            Log.d(TAG, "File locations copied to clipboard:\n$locations")
            _uiState.value = _uiState.value.copy(
                showActionMenu = false,
                statusMessage = "파일 경로가 클립보드에 복사되었습니다"
            )
        } else {
            _uiState.value = _uiState.value.copy(
                showActionMenu = false,
                statusMessage = "복사할 파일 경로가 없습니다"
            )
        }
    }

    // === Copy to Clipboard (복사) ===

    /**
     * 회의록 요약 + STT 원문을 클립보드에 복사
     */
    fun copyMeetingTextToClipboard() {
        val meeting = _uiState.value.targetMeeting ?: return
        val context = getApplication<Application>()
        val clipboardManager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

        val text = buildString {
            appendLine("=== ${meeting.fileName} ===")
            appendLine("작성일: ${meeting.createdAt}")
            appendLine()
            if (meeting.summaryText.isNotBlank()) {
                appendLine("## 회의록 요약")
                appendLine(meeting.summaryText)
                appendLine()
            }
            if (meeting.sttText.isNotBlank()) {
                appendLine("---")
                appendLine("## STT 변환 원문")
                appendLine(meeting.sttText)
            }
        }.trim()

        if (text.isNotBlank()) {
            val clip = android.content.ClipData.newPlainText("회의록", text)
            clipboardManager.setPrimaryClip(clip)
            _uiState.value = _uiState.value.copy(
                showActionMenu = false,
                statusMessage = "회의록이 클립보드에 복사되었습니다"
            )
        } else {
            _uiState.value = _uiState.value.copy(
                showActionMenu = false,
                statusMessage = "복사할 내용이 없습니다"
            )
        }
    }

    // === Share (공유) ===

    /**
     * 파일 형태별 공유
     * @param format "plain_text" | "md_file" | "txt_file" | "with_audio" | "audio_only"
     */
    fun shareByFormat(format: String) {
        val meeting = _uiState.value.targetMeeting ?: return
        _uiState.value = _uiState.value.copy(showShareSheet = false)
        val context = getApplication<Application>()

        try {
            when (format) {
                "audio_only" -> {
                    // v3.12.0: 녹음파일(MP3)만 카톡/슬랙 등으로 보내기
                    shareAudioFile(meeting)
                }

                "plain_text" -> {
                    // Plain text — 텍스트 내용을 직접 공유 (파일 첨부 없음)
                    val text = buildString {
                        appendLine("=== ${meeting.fileName} ===")
                        appendLine()
                        appendLine("## 회의록 요약")
                        appendLine(meeting.summaryText.ifEmpty { "(없음)" })
                    }
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, meeting.fileName)
                        putExtra(Intent.EXTRA_TEXT, text)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(Intent.createChooser(intent, "텍스트 공유").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }

                "md_file" -> {
                    // 회의록 PDF 공유 — MD→HTML→PDF 변환 (카카오톡 호환, 프린트 형태)
                    val tempDir = File(context.cacheDir, "share_temp")
                    tempDir.mkdirs()
                    val baseName = meeting.fileName.ifEmpty { "회의록" }
                        .removeSuffix(".m4a").removeSuffix(".mp3").removeSuffix(".md").removeSuffix(".txt")

                    // 원본 파일이 있으면 그 내용 사용, 없으면 DB summaryText 사용
                    val mdContent = if (meeting.summaryLocalPath.isNotBlank()) {
                        val srcFile = File(meeting.summaryLocalPath)
                        if (srcFile.exists()) srcFile.readText(Charsets.UTF_8)
                        else meeting.summaryText.ifEmpty { "(요약 없음)" }
                    } else {
                        meeting.summaryText.ifEmpty { "(요약 없음)" }
                    }

                    val pdfFile = File(tempDir, "${baseName}_회의록.pdf")
                    val success = MdToPdfConverter.convert(context, mdContent, pdfFile, baseName)
                    if (success) {
                        shareFileIntent(context, pdfFile, "application/pdf", "${baseName}_회의록.pdf")
                    } else {
                        // PDF 변환 실패 시 .txt 폴백
                        Log.w(TAG, "PDF 변환 실패, txt 폴백")
                        val txtFile = File(tempDir, "${baseName}_회의록.txt").apply {
                            writeText(mdContent, Charsets.UTF_8)
                        }
                        shareFileIntent(context, txtFile, "text/plain", meeting.fileName)
                    }
                }

                "txt_file" -> {
                    // .txt 파일 공유 — 회의록 요약을 텍스트 파일로 첨부
                    val tempDir = File(context.cacheDir, "share_temp")
                    tempDir.mkdirs()
                    val baseName = meeting.fileName.ifEmpty { "회의록" }
                    val txtFile = File(tempDir, "${baseName}.txt").apply {
                        writeText(buildString {
                            appendLine("[ ${meeting.fileName} ]")
                            appendLine("작성일: ${meeting.createdAt}")
                            appendLine()
                            appendLine(meeting.summaryText.ifEmpty { "(요약 없음)" })
                        }, Charsets.UTF_8)
                    }
                    shareFileIntent(context, txtFile, "text/plain", meeting.fileName)
                }

                "with_audio" -> {
                    // 녹음포함 — 회의록 .md + 녹음 .m4a/.mp3 파일 함께 공유
                    val filesToShare = mutableListOf<File>()

                    // 회의록 파일
                    if (meeting.summaryLocalPath.isNotBlank()) {
                        val f = File(meeting.summaryLocalPath)
                        if (f.exists()) filesToShare.add(f)
                    } else if (meeting.summaryText.isNotBlank()) {
                        val tempDir = File(context.cacheDir, "share_temp")
                        tempDir.mkdirs()
                        val baseName = meeting.fileName.ifEmpty { "회의록" }
                        filesToShare.add(File(tempDir, "${baseName}.md").apply {
                            writeText(meeting.summaryText, Charsets.UTF_8)
                        })
                    }

                    // 녹음 파일
                    if (meeting.mp3LocalPath.isNotBlank()) {
                        val f = File(meeting.mp3LocalPath)
                        if (f.exists()) filesToShare.add(f)
                    }

                    if (filesToShare.isEmpty()) {
                        _uiState.value = _uiState.value.copy(statusMessage = "공유할 파일이 없습니다.")
                        return
                    }

                    val uris = filesToShare.map { file ->
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    }

                    val intent = if (uris.size == 1) {
                        Intent(Intent.ACTION_SEND).apply {
                            type = "*/*"
                            putExtra(Intent.EXTRA_STREAM, uris[0])
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    } else {
                        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                            type = "*/*"
                            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    context.startActivity(Intent.createChooser(intent, "회의 파일 공유").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Share failed (format=$format)", e)
            _uiState.value = _uiState.value.copy(statusMessage = "공유 실패: ${e.message?.take(100)}")
        }
    }

    private fun shareFileIntent(context: Application, file: File, mimeType: String, title: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "파일 공유").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    // === Delete only files (keep DB record) ===
    fun deleteFilesOnly() {
        val meeting = _uiState.value.targetMeeting ?: return
        viewModelScope.launch(Dispatchers.IO) {
            deleteFileIfExists(meeting.mp3LocalPath)
            deleteFileIfExists(meeting.sttLocalPath)
            if (meeting.summaryLocalPath != meeting.sttLocalPath) {
                deleteFileIfExists(meeting.summaryLocalPath)
            }
            dao.updateFilePaths(meeting.id, "", "", "")
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    showActionMenu = false,
                    targetMeeting = null,
                    statusMessage = "로컬 파일 삭제 완료 (DB 기록은 유지)"
                )
            }
        }
    }

    fun clearStatus() {
        _uiState.value = _uiState.value.copy(statusMessage = "")
    }

    // === DB Export / Import ===

    fun exportMeetings(destUri: Uri) {
        val context = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val allMeetings = meetings.first()
                val jsonArray = JSONArray()
                allMeetings.forEach { m ->
                    jsonArray.put(JSONObject().apply {
                        put("createdAt", m.createdAt)
                        put("fileName", m.fileName)
                        put("mp3LocalPath", m.mp3LocalPath)
                        put("sttLocalPath", m.sttLocalPath)
                        put("summaryLocalPath", m.summaryLocalPath)
                        put("sttText", m.sttText)
                        put("summaryText", m.summaryText)
                        put("driveMp3Link", m.driveMp3Link)
                        put("driveSttLink", m.driveSttLink)
                        put("driveSummaryLink", m.driveSummaryLink)
                        put("fileSizeMb", m.fileSizeMb)
                        put("speakerMap", m.speakerMap ?: "")
                    })
                }
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    out.write(jsonArray.toString(2).toByteArray(Charsets.UTF_8))
                } ?: throw Exception("파일을 쓸 수 없습니다")
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(statusMessage = "✅ ${allMeetings.size}건 내보내기 완료")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Export failed", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(statusMessage = "내보내기 실패: ${e.message?.take(100)}")
                }
            }
        }
    }

    fun importMeetings(uri: Uri) {
        val context = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val jsonText = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.readText()
                    ?: run {
                        withContext(Dispatchers.Main) {
                            _uiState.value = _uiState.value.copy(statusMessage = "파일을 읽을 수 없습니다")
                        }
                        return@launch
                    }
                if (!jsonText.trimStart().startsWith("[")) {
                    withContext(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(
                            statusMessage = "잘못된 파일입니다. 📤 내보내기로 생성한 meeting_backup_*.json 파일을 선택하세요."
                        )
                    }
                    return@launch
                }
                val jsonArray = JSONArray(jsonText)
                var imported = 0
                var skipped = 0
                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    val fileName = obj.optString("fileName", "")
                    if (fileName.isBlank()) { skipped++; continue }
                    if (dao.getByFileName(fileName) != null) { skipped++; continue }
                    dao.insert(
                        Meeting(
                            id = 0,
                            createdAt = obj.optString("createdAt", ""),
                            fileName = fileName,
                            mp3LocalPath = obj.optString("mp3LocalPath", ""),
                            sttLocalPath = obj.optString("sttLocalPath", ""),
                            summaryLocalPath = obj.optString("summaryLocalPath", ""),
                            sttText = obj.optString("sttText", ""),
                            summaryText = obj.optString("summaryText", ""),
                            driveMp3Link = obj.optString("driveMp3Link", ""),
                            driveSttLink = obj.optString("driveSttLink", ""),
                            driveSummaryLink = obj.optString("driveSummaryLink", ""),
                            fileSizeMb = obj.optDouble("fileSizeMb", 0.0),
                            speakerMap = obj.optString("speakerMap", "").takeIf { it.isNotEmpty() }
                        )
                    )
                    imported++
                }
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "✅ ${imported}건 복원 완료 (${skipped}건 건너뜀)"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Import failed: ${e.javaClass.simpleName}", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "가져오기 실패 [${e.javaClass.simpleName}]: ${e.message?.take(80)}"
                    )
                }
            }
        }
    }

    // === Speaker Name Change ===
    fun extractSpeakers(sttText: String): List<String> {
        // Regex to find [화자1], [화자2], [Speaker 1] etc. patterns
        val pattern = Regex("\\[(화자\\d+|Speaker\\s\\d+)\\]")
        return pattern.findAll(sttText)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
    }

    fun replaceSpeakerNames(text: String, speakerMap: Map<String, String>): String {
        var result = text
        speakerMap.forEach { (label, name) ->
            result = result.replace("[$label]", "[$name]")
        }
        return result
    }

    fun showSpeakerDialog() {
        val meeting = _uiState.value.targetMeeting ?: return
        val speakers = extractSpeakers(meeting.sttText)
        val pairs = speakers.map { it to "" }
        _uiState.value = _uiState.value.copy(
            showSpeakerDialog = true,
            showActionMenu = false,
            currentSpeakers = pairs
        )
    }

    fun dismissSpeakerDialog() {
        _uiState.value = _uiState.value.copy(showSpeakerDialog = false)
    }

    fun updateSpeakerName(index: Int, newName: String) {
        val current = _uiState.value.currentSpeakers.toMutableList()
        if (index < current.size) {
            current[index] = current[index].copy(second = newName)
            _uiState.value = _uiState.value.copy(currentSpeakers = current)
        }
    }

    fun saveSpeakerMap(meetingId: Int) {
        val meeting = _uiState.value.targetMeeting ?: return
        val speakerMap = _uiState.value.currentSpeakers
            .filter { it.second.isNotBlank() }
            .associate { it.first to it.second }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Serialize to JSON
                val jsonObj = JSONObject()
                speakerMap.forEach { (label, name) ->
                    jsonObj.put(label, name)
                }
                val speakerMapJson = jsonObj.toString()

                // Replace speaker names in texts
                val newSttText = replaceSpeakerNames(meeting.sttText, speakerMap)
                val newSummaryText = replaceSpeakerNames(meeting.summaryText, speakerMap)

                // Update DB
                dao.updateSpeakerMap(meetingId, speakerMapJson)
                dao.updateSummary(meetingId, newSttText, newSummaryText, meeting.summaryLocalPath)

                Log.d(TAG, "Speaker map saved for meeting $meetingId")

                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        showSpeakerDialog = false,
                        targetMeeting = meeting.copy(
                            sttText = newSttText,
                            summaryText = newSummaryText,
                            speakerMap = speakerMapJson
                        ),
                        statusMessage = "화자 이름이 변경되었습니다"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save speaker map", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        showSpeakerDialog = false,
                        statusMessage = "화자 이름 변경 실패: ${e.message?.take(100)}"
                    )
                }
            }
        }
    }

    // === ★ v3.3: 찾기/바꾸기에서 텍스트 업데이트 ===
    fun updateSummaryText(meetingId: Int, newText: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                dao.updateSummaryTextOnly(meetingId, newText)
                Log.d(TAG, "Summary text updated for meeting $meetingId")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update summary text", e)
            }
        }
    }

    fun updateSttText(meetingId: Int, newText: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                dao.updateSttTextOnly(meetingId, newText)
                Log.d(TAG, "STT text updated for meeting $meetingId")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update STT text", e)
            }
        }
    }

    // === 로컬 파일 스캔 ===
    fun scanLocalFiles() {
        val context = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var added = 0

                // 헬퍼: 기본 이름으로 STT/요약 파일 찾기
                fun findText(dir: java.io.File, base: String): java.io.File? =
                    listOf("$base.txt", "$base.md").map { java.io.File(dir, it) }.firstOrNull { it.exists() }

                fun readSafe(f: java.io.File?) = try { f?.readText(Charsets.UTF_8) ?: "" } catch (_: Exception) { "" }

                // 앱 전용 오디오 디렉토리 스캔
                config.audioSaveDir.takeIf { it.exists() }
                    ?.listFiles()
                    ?.filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
                    ?.forEach { audioFile ->
                        if (dao.getByFileName(audioFile.name) == null) {
                            val base = audioFile.nameWithoutExtension
                            val sttFile = findText(config.sttSaveDir, base)
                            val summaryFile = findText(config.summarySaveDir, base)
                            dao.insert(Meeting(
                                createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                                    .format(Date(audioFile.lastModified())),
                                fileName = audioFile.name,
                                mp3LocalPath = audioFile.absolutePath,
                                sttLocalPath = sttFile?.absolutePath ?: "",
                                summaryLocalPath = summaryFile?.absolutePath ?: "",
                                sttText = readSafe(sttFile),
                                summaryText = readSafe(summaryFile),
                                fileSizeMb = audioFile.length() / (1024.0 * 1024.0)
                            ))
                            added++
                        }
                    }

                // SAF 오디오 디렉토리 스캔
                val audioSafUri = config.getSafUriForAudio()
                if (audioSafUri.isNotBlank()) {
                    DocumentFile.fromTreeUri(context, Uri.parse(audioSafUri))
                        ?.listFiles()
                        ?.filter { it.isFile && it.name?.substringAfterLast(".")?.lowercase() in AUDIO_EXTENSIONS }
                        ?.forEach { docFile ->
                            val name = docFile.name ?: return@forEach
                            if (dao.getByFileName(name) == null) {
                                val base = name.substringBeforeLast(".")
                                val sttFile = findText(config.sttSaveDir, base)
                                val summaryFile = findText(config.summarySaveDir, base)
                                dao.insert(Meeting(
                                    createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                                        .format(Date(docFile.lastModified())),
                                    fileName = name,
                                    mp3LocalPath = docFile.uri.toString(),
                                    sttLocalPath = sttFile?.absolutePath ?: "",
                                    summaryLocalPath = summaryFile?.absolutePath ?: "",
                                    sttText = readSafe(sttFile),
                                    summaryText = readSafe(summaryFile),
                                    fileSizeMb = docFile.length() / (1024.0 * 1024.0)
                                ))
                                added++
                            }
                        }
                }

                // 오디오 없이 STT/요약 파일만 있는 경우도 등록
                config.sttSaveDir.takeIf { it.exists() }
                    ?.listFiles()
                    ?.filter { it.isFile && it.extension.lowercase() in setOf("txt", "md") }
                    ?.forEach { sttFile ->
                        val base = sttFile.nameWithoutExtension
                        if (dao.getByFileName(base) == null && dao.getByFileName("${base}.txt") == null) {
                            val summaryFile = findText(config.summarySaveDir, base)
                            dao.insert(Meeting(
                                createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                                    .format(Date(sttFile.lastModified())),
                                fileName = base,
                                mp3LocalPath = "",
                                sttLocalPath = sttFile.absolutePath,
                                summaryLocalPath = summaryFile?.absolutePath ?: "",
                                sttText = readSafe(sttFile),
                                summaryText = readSafe(summaryFile),
                                fileSizeMb = 0.0
                            ))
                            added++
                        }
                    }

                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        statusMessage = if (added > 0) "✅ ${added}개 파일 추가됨" else "새로 추가할 파일이 없습니다"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Scan failed", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(statusMessage = "스캔 실패: ${e.message?.take(100)}")
                }
            }
        }
    }

    /** v3.12.0: 녹음파일(MP3/M4A)만 외부 앱으로 보내기 — MP3 탭 📤 버튼 / 공유 시트 공용 */
    fun shareAudioFile(meeting: Meeting) {
        val context = getApplication<Application>()
        val err = ShareUtil.shareAudio(context, meeting.mp3LocalPath, meeting.fileName.ifEmpty { null })
        if (err != null) {
            _uiState.value = _uiState.value.copy(statusMessage = err)
        }
    }

    // === Share Sheet ===
    fun showShareSheet() {
        _uiState.value = _uiState.value.copy(
            showShareSheet = true,
            showActionMenu = false
        )
    }

    fun dismissShareSheet() {
        _uiState.value = _uiState.value.copy(showShareSheet = false)
    }

}
