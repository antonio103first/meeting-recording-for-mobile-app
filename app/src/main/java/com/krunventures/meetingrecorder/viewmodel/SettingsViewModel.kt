package com.krunventures.meetingrecorder.viewmodel

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.common.api.ApiException
import com.krunventures.meetingrecorder.data.ConfigManager
import com.krunventures.meetingrecorder.service.ChatGptService
import com.krunventures.meetingrecorder.service.ClovaService
import com.krunventures.meetingrecorder.service.ClaudeService
import com.krunventures.meetingrecorder.service.GeminiService
import com.krunventures.meetingrecorder.service.GoogleDriveService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val geminiApiKey: String = "",
    val claudeApiKey: String = "",
    val chatGptApiKey: String = "",
    val clovaInvokeUrl: String = "",
    val clovaSecretKey: String = "",
    val sttEngine: String = "clova",
    val aiEngine: String = "gemini",
    val summaryMode: String = "speaker",
    val numSpeakers: Int = 2,
    val autoSpeakerDetection: Boolean = true,
    val recordingGain: Float = 4.0f,
    val audioSaveDir: String = "",
    val sttSaveDir: String = "",
    val summarySaveDir: String = "",
    val userSelectedBaseDir: String = "",
    val userSelectedAudioDir: String = "",
    val userSelectedSttDir: String = "",
    val userSelectedSummaryDir: String = "",
    val obsidianVaultDir: String = "",
    val focusPersonEnabled: Boolean = true,
    val focusPersonName: String = "",
    val parishRoster: String = "",
    val sttExt: String = "txt",
    val summaryExt: String = "md",
    // ★ v3.11: 통화녹음 폴더 (Recordings/TPhoneCallRecords)
    val callRecordDirUri: String = "",
    val callRecordDisplayPath: String = "",
    val safAudioDisplayPath: String = "",
    val safSttDisplayPath: String = "",
    val safSummaryDisplayPath: String = "",
    val geminiStatus: String = "",
    val clovaStatus: String = "",
    val chatGptStatus: String = "",
    val claudeStatus: String = "",
    // Google Drive
    val driveSignedIn: Boolean = false,
    val driveEmail: String = "",
    val driveAutoUpload: Boolean = true,
    val driveMp3FolderName: String = "",
    val driveTxtFolderName: String = "",
    val driveStatus: String = "",
    val driveFolders: List<Pair<String, String>> = emptyList(), // id, name
    val showFolderPicker: Boolean = false,
    val folderPickerTarget: String = "", // "mp3" or "txt"
    val folderPickerLoading: Boolean = false,
    val folderPickerParentId: String = "root",
    val folderPickerPath: List<Pair<String, String>> = listOf("root" to "내 드라이브"), // id, name breadcrumb
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        private const val TAG = "SettingsVM"
    }

    private val config = ConfigManager(app)
    private val geminiService = GeminiService()
    private val clovaService = ClovaService()
    private val claudeService = ClaudeService()
    private val chatGptService = ChatGptService()
    val driveService = GoogleDriveService(app)

    private val _uiState = MutableStateFlow(SettingsUiState(
        geminiApiKey = config.geminiApiKey,
        claudeApiKey = config.claudeApiKey,
        chatGptApiKey = config.chatGptApiKey,
        clovaInvokeUrl = config.clovaInvokeUrl,
        clovaSecretKey = config.clovaSecretKey,
        sttEngine = config.sttEngine,
        aiEngine = config.aiEngine,
        summaryMode = config.summaryMode,
        numSpeakers = config.numSpeakers,
        autoSpeakerDetection = config.autoSpeakerDetection,
        recordingGain = config.recordingGain,
        audioSaveDir = config.audioSaveDir.absolutePath,
        sttSaveDir = config.sttSaveDir.absolutePath,
        summarySaveDir = config.summarySaveDir.absolutePath,
        userSelectedBaseDir = config.userSelectedBaseDir,
        userSelectedAudioDir = config.userSelectedAudioDir,
        userSelectedSttDir = config.userSelectedSttDir,
        userSelectedSummaryDir = config.userSelectedSummaryDir,
        obsidianVaultDir = config.obsidianVaultDir,
        callRecordDirUri = config.callRecordDirUri,
        callRecordDisplayPath = config.safUriToDisplayPath(config.callRecordDirUri),
        safAudioDisplayPath = config.safUriToDisplayPath(config.getSafUriForAudio()),
        safSttDisplayPath = config.safUriToDisplayPath(config.getSafUriForStt()),
        safSummaryDisplayPath = config.safUriToDisplayPath(config.getSafUriForSummary()),
        driveSignedIn = driveService.isSignedIn(),
        driveEmail = driveService.getAccountEmail(),
        driveAutoUpload = config.driveAutoUpload,
        focusPersonEnabled = config.focusPersonEnabled,
        focusPersonName = config.focusPersonName,
        parishRoster = config.parishRoster,
        sttExt = config.sttExt,
        summaryExt = config.summaryExt,
    ))
    val uiState: StateFlow<SettingsUiState> = _uiState

    init {
        // 이미 로그인 상태면 폴더명 로드
        if (driveService.isSignedIn()) {
            driveService.initFromLastAccount()
            loadDriveFolderNames()
        }
    }

    // === API Key Management ===
    fun updateGeminiKey(key: String) { _uiState.value = _uiState.value.copy(geminiApiKey = key) }
    fun updateClaudeKey(key: String) { _uiState.value = _uiState.value.copy(claudeApiKey = key) }
    fun updateClovaUrl(url: String) { _uiState.value = _uiState.value.copy(clovaInvokeUrl = url) }
    fun updateClovaKey(key: String) { _uiState.value = _uiState.value.copy(clovaSecretKey = key) }
    fun updateChatGptKey(key: String) { _uiState.value = _uiState.value.copy(chatGptApiKey = key) }

    fun saveGeminiKey() { config.geminiApiKey = _uiState.value.geminiApiKey }
    fun saveClaudeKey() { config.claudeApiKey = _uiState.value.claudeApiKey }
    fun saveChatGptKey() { config.chatGptApiKey = _uiState.value.chatGptApiKey }
    fun saveClovaKeys() {
        config.clovaInvokeUrl = _uiState.value.clovaInvokeUrl
        config.clovaSecretKey = _uiState.value.clovaSecretKey
    }

    fun setFocusPersonEnabled(enabled: Boolean) {
        config.focusPersonEnabled = enabled
        _uiState.value = _uiState.value.copy(focusPersonEnabled = enabled)
    }
    fun setFocusPersonName(name: String) {
        config.focusPersonName = name
        _uiState.value = _uiState.value.copy(focusPersonName = name)
    }
    fun setParishRoster(text: String) {
        config.parishRoster = text
        _uiState.value = _uiState.value.copy(parishRoster = text)
    }
    fun setSttExt(ext: String) {
        config.sttExt = ext
        _uiState.value = _uiState.value.copy(sttExt = ext)
    }
    fun setSummaryExt(ext: String) {
        config.summaryExt = ext
        _uiState.value = _uiState.value.copy(summaryExt = ext)
    }

    fun setSttEngine(engine: String) {
        config.sttEngine = engine
        _uiState.value = _uiState.value.copy(sttEngine = engine)
    }
    fun setAiEngine(engine: String) {
        config.aiEngine = engine
        _uiState.value = _uiState.value.copy(aiEngine = engine)
    }
    fun setSummaryMode(mode: String) {
        config.summaryMode = mode
        _uiState.value = _uiState.value.copy(summaryMode = mode)
    }

    fun setNumSpeakers(num: Int) {
        config.numSpeakers = num
        _uiState.value = _uiState.value.copy(numSpeakers = num)
    }

    fun setAutoSpeakerDetection(auto: Boolean) {
        config.autoSpeakerDetection = auto
        _uiState.value = _uiState.value.copy(autoSpeakerDetection = auto)
    }

    fun setRecordingGain(gain: Float) {
        val clamped = gain.coerceIn(1.0f, 8.0f)
        config.recordingGain = clamped
        _uiState.value = _uiState.value.copy(recordingGain = clamped)
    }

    fun setUserSelectedBaseDir(uri: String) {
        config.userSelectedBaseDir = uri
        _uiState.value = _uiState.value.copy(
            userSelectedBaseDir = uri,
            audioSaveDir = config.audioSaveDir.absolutePath,
            sttSaveDir = config.sttSaveDir.absolutePath,
            summarySaveDir = config.summarySaveDir.absolutePath
        )
    }

    fun setUserSelectedAudioDir(uri: String) {
        config.userSelectedAudioDir = uri
        _uiState.value = _uiState.value.copy(
            userSelectedAudioDir = uri,
            audioSaveDir = config.audioSaveDir.absolutePath,
            safAudioDisplayPath = config.safUriToDisplayPath(uri)
        )
    }

    fun setUserSelectedSttDir(uri: String) {
        config.userSelectedSttDir = uri
        _uiState.value = _uiState.value.copy(
            userSelectedSttDir = uri,
            sttSaveDir = config.sttSaveDir.absolutePath,
            safSttDisplayPath = config.safUriToDisplayPath(uri)
        )
    }

    fun setUserSelectedSummaryDir(uri: String) {
        config.userSelectedSummaryDir = uri
        _uiState.value = _uiState.value.copy(
            userSelectedSummaryDir = uri,
            summarySaveDir = config.summarySaveDir.absolutePath,
            safSummaryDisplayPath = config.safUriToDisplayPath(uri)
        )
    }

    fun setObsidianVaultDir(uri: String) {
        config.obsidianVaultDir = uri
        _uiState.value = _uiState.value.copy(obsidianVaultDir = uri)
    }

    /** ★ v3.11: 통화녹음 폴더 (Recordings/TPhoneCallRecords) */
    fun setCallRecordDir(uri: String) {
        config.callRecordDirUri = uri
        _uiState.value = _uiState.value.copy(
            callRecordDirUri = uri,
            callRecordDisplayPath = config.safUriToDisplayPath(uri)
        )
    }

    fun testGemini() {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(geminiStatus = "테스트 중...")
            }
            val result = geminiService.testConnection(_uiState.value.geminiApiKey)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(geminiStatus = result.text)
            }
        }
    }

    fun testClova() {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(clovaStatus = "테스트 중...")
            }
            val result = clovaService.testConnection(_uiState.value.clovaInvokeUrl, _uiState.value.clovaSecretKey)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(clovaStatus = if (result.success) result.text else "❌ ${result.text}")
            }
        }
    }

    fun testChatGpt() {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(chatGptStatus = "테스트 중...")
            }
            val result = chatGptService.testConnection(_uiState.value.chatGptApiKey)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(chatGptStatus = result.text)
            }
        }
    }

    fun testClaude() {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(claudeStatus = "테스트 중...")
            }
            val result = claudeService.testConnection(_uiState.value.claudeApiKey)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(claudeStatus = result.text)
            }
        }
    }

    // === Google Drive ===
    fun getSignInIntent(): Intent = driveService.getSignInIntent()

    fun handleSignInResult(data: Intent?) {
        viewModelScope.launch {
            try {
                if (data == null) {
                    Log.e(TAG, "Google Sign-In: data intent is null — 사용자가 취소했거나 Google Play Services 오류")
                    _uiState.value = _uiState.value.copy(
                        driveStatus = "❌ 로그인 취소 또는 Google Play Services 오류"
                    )
                    return@launch
                }
                val task = GoogleSignIn.getSignedInAccountFromIntent(data)
                val account: GoogleSignInAccount = task.getResult(ApiException::class.java)
                Log.d(TAG, "Google Sign-In 성공: ${account.email}, grantedScopes=${account.grantedScopes}")
                val success = driveService.handleSignInResult(account)
                if (success) {
                    _uiState.value = _uiState.value.copy(
                        driveSignedIn = true,
                        driveEmail = account.email ?: "",
                        driveStatus = "✅ Google Drive 연결 완료"
                    )
                    // 기본 폴더 자동 생성
                    initDefaultDriveFolders()
                } else {
                    Log.e(TAG, "Drive 서비스 초기화 실패 — account=${account.email}")
                    _uiState.value = _uiState.value.copy(
                        driveStatus = "❌ Drive 서비스 초기화 실패 — Google Cloud Console에서 Drive API 활성화를 확인해주세요."
                    )
                }
            } catch (e: ApiException) {
                Log.e(TAG, "Google Sign-In failed: statusCode=${e.statusCode}, message=${e.message}", e)
                val detail = when (e.statusCode) {
                    12500 -> "Google Play Services 업데이트 필요"
                    12501 -> "사용자가 로그인 취소"
                    12502 -> "로그인 진행 중 — 잠시 후 다시 시도"
                    10 -> "개발자 오류 — SHA-1 지문 또는 패키지명 불일치 (Google Cloud Console 확인 필요)"
                    else -> "오류 코드: ${e.statusCode}"
                }
                _uiState.value = _uiState.value.copy(
                    driveStatus = "❌ 로그인 실패: $detail"
                )
            } catch (e: Exception) {
                Log.e(TAG, "Google Sign-In unexpected error", e)
                _uiState.value = _uiState.value.copy(
                    driveStatus = "❌ 예상치 못한 오류: ${e.message?.take(100)}"
                )
            }
        }
    }

    fun signOutDrive() {
        viewModelScope.launch {
            driveService.signOut()
            config.driveMp3FolderId = ""
            config.driveTxtFolderId = ""
            _uiState.value = _uiState.value.copy(
                driveSignedIn = false,
                driveEmail = "",
                driveMp3FolderName = "",
                driveTxtFolderName = "",
                driveStatus = "로그아웃 완료"
            )
        }
    }

    fun setDriveAutoUpload(enabled: Boolean) {
        config.driveAutoUpload = enabled
        _uiState.value = _uiState.value.copy(driveAutoUpload = enabled)
    }

    private fun initDefaultDriveFolders() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (mp3Result, txtResult) = driveService.initDriveFolders("회의녹음_음성파일", "회의녹음_회의록")
                if (mp3Result.success) {
                    config.driveMp3FolderId = mp3Result.id
                }
                if (txtResult.success) {
                    config.driveTxtFolderId = txtResult.id
                }
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        driveMp3FolderName = if (mp3Result.success) "회의녹음_음성파일" else "설정 필요",
                        driveTxtFolderName = if (txtResult.success) "회의녹음_회의록" else "설정 필요",
                        driveStatus = "✅ Drive 폴더 준비 완료"
                    )
                }
                Log.d(TAG, "Drive folders initialized: mp3=${mp3Result.id}, txt=${txtResult.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to init Drive folders", e)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        driveStatus = "❌ 폴더 생성 실패: ${e.message?.take(100)}"
                    )
                }
            }
        }
    }

    private fun loadDriveFolderNames() {
        viewModelScope.launch(Dispatchers.IO) {
            val mp3Id = config.driveMp3FolderId
            val txtId = config.driveTxtFolderId
            val mp3Name = if (mp3Id.isNotBlank()) driveService.getFolderName(mp3Id) else ""
            val txtName = if (txtId.isNotBlank()) driveService.getFolderName(txtId) else ""
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    driveMp3FolderName = mp3Name.ifBlank { "미설정" },
                    driveTxtFolderName = txtName.ifBlank { "미설정" }
                )
            }
        }
    }

    fun showFolderPicker(target: String) {
        _uiState.value = _uiState.value.copy(
            showFolderPicker = true,
            folderPickerTarget = target,
            folderPickerLoading = true,
            folderPickerParentId = "root",
            folderPickerPath = listOf("root" to "내 드라이브"),
            driveFolders = emptyList()
        )
        loadFoldersForPicker("root")
    }

    fun navigateToFolder(folderId: String, folderName: String) {
        val currentPath = _uiState.value.folderPickerPath.toMutableList()
        currentPath.add(folderId to folderName)
        _uiState.value = _uiState.value.copy(
            folderPickerParentId = folderId,
            folderPickerPath = currentPath,
            folderPickerLoading = true,
            driveFolders = emptyList()
        )
        loadFoldersForPicker(folderId)
    }

    fun navigateUp() {
        val currentPath = _uiState.value.folderPickerPath
        if (currentPath.size <= 1) return
        val newPath = currentPath.dropLast(1)
        val parentId = newPath.last().first
        _uiState.value = _uiState.value.copy(
            folderPickerParentId = parentId,
            folderPickerPath = newPath,
            folderPickerLoading = true,
            driveFolders = emptyList()
        )
        loadFoldersForPicker(parentId)
    }

    fun navigateToPathIndex(index: Int) {
        val currentPath = _uiState.value.folderPickerPath
        if (index >= currentPath.size - 1) return
        val newPath = currentPath.take(index + 1)
        val parentId = newPath.last().first
        _uiState.value = _uiState.value.copy(
            folderPickerParentId = parentId,
            folderPickerPath = newPath,
            folderPickerLoading = true,
            driveFolders = emptyList()
        )
        loadFoldersForPicker(parentId)
    }

    private fun loadFoldersForPicker(parentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val folders = driveService.listFolders(parentId)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    driveFolders = folders,
                    folderPickerLoading = false
                )
            }
        }
    }

    fun dismissFolderPicker() {
        _uiState.value = _uiState.value.copy(showFolderPicker = false)
    }

    fun selectDriveFolder(folderId: String, folderName: String) {
        val target = _uiState.value.folderPickerTarget
        if (target == "mp3") {
            config.driveMp3FolderId = folderId
            _uiState.value = _uiState.value.copy(
                driveMp3FolderName = folderName,
                showFolderPicker = false
            )
        } else if (target == "txt") {
            config.driveTxtFolderId = folderId
            _uiState.value = _uiState.value.copy(
                driveTxtFolderName = folderName,
                showFolderPicker = false
            )
        }
    }

    fun createNewDriveFolder(folderName: String) {
        val parentId = _uiState.value.folderPickerParentId
        viewModelScope.launch(Dispatchers.IO) {
            val result = driveService.ensureFolder(folderName, parentId)
            if (result.success) {
                // Refresh folder list after creation
                val folders = driveService.listFolders(parentId)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(driveFolders = folders)
                }
            } else {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        driveStatus = "❌ 폴더 생성 실패: ${result.message}"
                    )
                }
            }
        }
    }
}
