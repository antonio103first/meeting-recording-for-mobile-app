package com.krunventures.meetingrecorder.viewmodel

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.krunventures.meetingrecorder.MeetingApp
import com.krunventures.meetingrecorder.data.ConfigManager
import com.krunventures.meetingrecorder.data.Meeting
import com.krunventures.meetingrecorder.service.*
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

enum class RecordingMode { MEETING, VOICE_MEMO }

data class RecordingUiState(
    val recordingState: RecordingState = RecordingState.IDLE,
    val elapsed: String = "00:00:00",
    val amplitude: Float = 0f,
    val currentFile: String = "(없음)",
    val currentFilePath: String? = null,   // v4.0.5 — 선택한 녹음파일 바로 청취용 전체 경로
    val sttProgress: Int = 0,
    val sttStatus: String = "",
    val sttText: String = "",
    val summaryProgress: Int = 0,
    val summaryStatus: String = "",
    val summaryText: String = "",
    val metricsText: String = "",
    val saveStatus: String = "파이프라인을 실행하면 자동으로 저장됩니다.",
    val isProcessing: Boolean = false,
    val error: String? = null,
    // 변환 전에 입력하는 정보 — fileTitle 이 null 이면 기본 파일명 사용
    val fileTitle: String? = null,
    val attendees: String = "",
    // 통화 상태
    val callState: CallState = CallState.NONE,
    val callerNumber: String = "",
    val callAutoPaused: Boolean = false,  // 통화로 인해 자동 일시정지된 상태
    // V2.0: 재요약 기능
    val selectedSttFile: String = "",  // selected STT file name for resummarization
    val selectedSttText: String = "",  // loaded STT text content
    val showResummarizeSheet: Boolean = false,  // show/hide summary mode BottomSheet
    val resummarizeProgress: Int = 0,  // progress for resummarize
    val resummarizeStatus: String = "",  // status for resummarize
    val safNotConfigured: Boolean = false,  // SAF 저장 폴더 미설정 경고
    val recordingMode: RecordingMode = RecordingMode.MEETING,
    // ★ v3.7.9: 음성메모 파이프라인(STT/요약)이 실패해 중단됐을 때, 같은 녹음으로 이어서 재처리할 수 있는
    //   오디오 파일 경로. 비어 있지 않으면 UI에 "🔁 다시 시도" 진입점을 노출한다.
    val voiceMemoResumeFile: String = "",
    // ★ v3.14.0: 🔬 정밀 재변환 — 회의목록에서 실행하므로 목록 화면이 이 상태를 표시한다
    val preciseRunning: Boolean = false,
    val preciseStatus: String = "",      // ①/②/③ 단계 진행 메시지
    val preciseProgress: Int = 0,
    val preciseResult: String = "",      // 완료/실패 결과 메시지(닫기 전까지 표시)
    val preciseFailed: Boolean = false
)

class RecordingViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        private const val TAG = "RecordingVM"
        // ★ v3.4.2: 회의록 요약본은 Obsidian vault 의 08_회의록/ 서브폴더에 저장 (vault 루트 직접 저장 금지)
        private const val OBSIDIAN_MEETING_SUBDIR = "08_회의록"
        // ★ v3.7.1: 음성 메모 본문은 vault 06_Resources/음성메모/ 에 저장 → 데일리노트에서 위키링크로 참조.
        //   자동화 voice_memo_inject 의 최종 위치(VOICE_MEMO_DIR)와 동일.
        private const val VOICE_MEMO_VAULT_DIR = "06_Resources/음성메모"
        // ★ v3.11: 통화 요약본은 vault 00_Inbox/ 에 저장한다(08_회의록 아님).
        //   자동화 route_inbox_notes 가 `{인물}_YYYYMMDD_전화통화.md` 를 02_Persons/{인물}/ 로 옮기고,
        //   처음 보는 인물이면 인덱스 노트까지 만들어 준다 — 08_회의록에 넣으면 이 라우팅을 못 탄다.
        private const val OBSIDIAN_CALL_SUBDIR = "00_Inbox"
        // ★ v3.11: 통화 요약은 항상 '전화통화 메모' 양식 — 설정의 기본 요약방식을 건드리지 않는다.
        private const val CALL_SUMMARY_MODE = "phone"
    }

    private val config = ConfigManager(app)

    /** SAF 저장 폴더가 하나라도 설정되어 있는지 확인 */
    private fun hasSafConfigured(): Boolean {
        return config.getSafUriForAudio().isNotBlank()
                || config.getSafUriForStt().isNotBlank()
                || config.getSafUriForSummary().isNotBlank()
    }

    /** ★ v3.6: 설정된 STT 엔진의 키가 누락됐으면 에러 메시지, 정상이면 null (음성메모 자동 실행 사전검증용) */
    private fun sttKeyError(): String? = when (config.sttEngine) {
        "clova" -> if (config.clovaInvokeUrl.isBlank() || config.clovaSecretKey.isBlank())
            "CLOVA Speech API 키가 설정되지 않았습니다.\n설정 탭에서 Invoke URL과 Secret Key를 입력해주세요." else null
        "whisper" -> if (config.chatGptApiKey.isBlank())
            "OpenAI API 키가 설정되지 않았습니다.\n설정 탭에서 OpenAI API 키를 입력해주세요." else null
        else -> if (config.geminiApiKey.isBlank())
            "Gemini API 키가 설정되지 않았습니다.\n설정 탭에서 Gemini API 키를 입력해주세요." else null
    }

    private val recorderManager = AudioRecorderManager(app)
    private val callManager = CallManager(app)
    private val clovaService = ClovaService()
    private val geminiService = GeminiService()
    private val claudeService = ClaudeService()
    private val chatGptService = ChatGptService()
    private val fileManager = FileManager()
    private val dao = (app as MeetingApp).database.meetingDao()

    private val _uiState = MutableStateFlow(RecordingUiState())
    val uiState: StateFlow<RecordingUiState> = _uiState

    private var currentAudioFile: File? = null
    private var isServiceRunning = false  // 서비스 실행 상태 추적

    // 파일이름 입력 대기를 위한 continuation
    private var pendingSttText: String? = null
    private var pendingSummaryText: String? = null
    private var pendingAudioFile: File? = null
    // 즉시 저장된 녹음파일 (saveResults에서 rename 시 사용)
    private var savedRecordingFile: File? = null
    // 음성메모 — 녹음 정지 즉시 DB에 삽입된 레코드 ID (STT 완료 후 update에 사용)
    private var pendingVoiceMemoId: Long = -1L
    // ★ v3.7.9: 음성메모 재처리(resume) 컨텍스트 — STT/요약 실패로 중단 시 같은 녹음으로 이어서 재시도.
    //   resumableVoiceMemoStt 가 채워져 있으면 STT 재변환 없이 요약 단계부터 재개한다.
    private var resumableVoiceMemoAudio: File? = null
    private var resumableVoiceMemoStt: String? = null
    // 회의녹음 — 녹음 정지 즉시 DB에 삽입된 레코드 ID (saveResults 후 update에 사용)
    private var pendingMeetingId: Long = -1L
    // V2.0: 재요약 기능 — 로드된 STT 파일
    private var loadedSttFile: File? = null

    // ★ v3.11: 통화녹음 원클릭 요약 컨텍스트.
    //   비어 있지 않으면 이번 파이프라인은 '통화 요약'이다 — 요약 양식은 phone 고정,
    //   Obsidian 저장은 00_Inbox, 파일명은 {인물}_YYYYMMDD_전화통화 가 기본값으로 들어간다.
    //   saveResults 가 끝나면 해제된다(다음 녹음에 새지 않도록).
    private var pendingCallRecording: CallRecording? = null
    // v4.0.3: 통화 요약 양식 — 기본은 phone 이지만, 파일 선택 옆 요약방식 버튼으로 사용자가 바꿀 수 있음
    private var pendingCallSummaryMode: String = CALL_SUMMARY_MODE
    private val callRepo by lazy { CallRecordingRepository(getApplication()) }

    // ── 변환 전 입력값 (파일 제목 · 참석자) ───────────────────

    /** 저장을 마친 뒤 참석자를 손대지 않았으면, 다음 녹음·파일에서 비운다 */
    private var metaUsed = false

    fun setFileTitle(title: String) { _uiState.value = _uiState.value.copy(fileTitle = title) }

    fun setAttendees(names: String) {
        metaUsed = false
        _uiState.value = _uiState.value.copy(attendees = names)
    }

    private fun onNewSource() {
        if (metaUsed) {
            metaUsed = false
            _uiState.value = _uiState.value.copy(attendees = "")
        }
    }

    /** 사용자가 미리 입력한 제목 (없으면 빈 문자열) */
    private fun customTitle(): String =
        _uiState.value.fileTitle.orEmpty().replace(Regex("""[\\/:*?"<>|]"""), "_").trim()

    /** 커스텀 프롬프트 + 참석자 → 요약 추가 지시 */
    private fun extraInstruction(request: String = ""): String = listOf(
        if (config.customPromptEnabled) config.customPromptText.trim() else "",
        request.trim(),
        FocusPerson.attendeeBlock(_uiState.value.attendees)
    ).filter { it.isNotEmpty() }.joinToString("\n")

    /** 묻지 않고 저장하므로, 같은 이름의 저장본(녹음·STT·회의록·Obsidian)이 있으면 _2, _3 … 을 붙인다 */
    private fun uniqueName(name: String): String {
        val localBases = listOf(config.audioSaveDir, config.sttSaveDir, config.summarySaveDir)
            .flatMap { it.listFiles()?.map { f -> f.nameWithoutExtension } ?: emptyList() }
            .toSet()
        val vault = config.obsidianVaultDir
        fun taken(n: String) = n in localBases ||
            (vault.isNotBlank() && config.readTextFromSafSubDir(vault, activeObsidianSubdir(), "$n.md") != null)
        var cand = name
        var i = 1
        while (taken(cand)) cand = "${name}_${++i}"
        return cand
    }

    private fun clearCallContext() {
        pendingCallRecording = null
        pendingCallSummaryMode = CALL_SUMMARY_MODE
    }

    /** 이번 파이프라인의 요약 양식 — 통화 요약이면 pendingCallSummaryMode(기본 phone), 아니면 설정값 */
    private fun activeSummaryMode(): String =
        if (pendingCallRecording != null) pendingCallSummaryMode else config.summaryMode

    /** 이번 파이프라인의 Obsidian 저장 서브폴더 — 통화 요약이면 00_Inbox, 아니면 08_회의록 */
    private fun activeObsidianSubdir(): String =
        if (pendingCallRecording != null) OBSIDIAN_CALL_SUBDIR else OBSIDIAN_MEETING_SUBDIR

    /**
     * UI 상태를 메인 스레드에서 안전하게 업데이트
     * Dispatchers.IO 코루틴에서 직접 _uiState.value를 변경하면
     * Compose Recomposer와 충돌하여 크래시 발생 (Android 16 확인)
     */
    private suspend fun updateUiState(update: (RecordingUiState) -> RecordingUiState) {
        withContext(Dispatchers.Main) {
            _uiState.value = update(_uiState.value)
        }
    }

    // 코루틴 예외 핸들러 — 앱 크래시 방지
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Coroutine exception: ${throwable.message}", throwable)
        viewModelScope.launch(Dispatchers.Main) {
            _uiState.value = _uiState.value.copy(
                isProcessing = false,
                error = "처리 중 오류가 발생했습니다: ${throwable.message?.take(200) ?: "알 수 없는 오류"}"
            )
        }
    }

    // 알림바 액션 버튼에서 오는 Broadcast 수신
    private val notificationActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            try {
                when (intent?.action) {
                    RecordingService.ACTION_PAUSE -> pauseRecording()
                    RecordingService.ACTION_RESUME -> resumeRecording()
                    RecordingService.ACTION_STOP -> stopRecording()
                    // 사용자가 최근 앱 목록에서 앱 스와이프 → 녹음파일 즉시 저장
                    RecordingService::class.java.name + ".TASK_REMOVED" -> {
                        Log.w(TAG, "App task removed by user. Saving recording immediately.")
                        currentAudioFile?.let { saveRecordingImmediately(it) }
                    }
                    // 시스템 저메모리 상태 → 녹음 일시정지
                    RecordingService::class.java.name + ".LOW_MEMORY" -> {
                        Log.w(TAG, "System low memory. Pausing recording to free resources.")
                        if (_uiState.value.recordingState == RecordingState.RECORDING) {
                            pauseRecording()
                            _uiState.value = _uiState.value.copy(
                                error = "⚠️ 시스템 메모리 부족으로 녹음을 일시정지했습니다. 메모리 정리 후 재개해주세요."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in notificationActionReceiver: ${e.message}", e)
            }
        }
    }

    init {
        config.ensureDirs()
        registerNotificationReceiver()
        checkPreviousCrashLog()

        // SAF 저장 폴더 미설정 경고 — 앱 시작 시 체크
        if (!hasSafConfigured()) {
            _uiState.value = _uiState.value.copy(safNotConfigured = true)
        }

        // Observe recorder state
        viewModelScope.launch {
            recorderManager.state.collect { state ->
                _uiState.value = _uiState.value.copy(recordingState = state)
            }
        }
        viewModelScope.launch {
            recorderManager.elapsedSeconds.collect {
                _uiState.value = _uiState.value.copy(elapsed = recorderManager.getElapsedString())
            }
        }
        viewModelScope.launch {
            recorderManager.amplitude.collect { amp ->
                _uiState.value = _uiState.value.copy(amplitude = amp)
            }
        }

        // 오디오 포커스 손실 감시 — 카메라, 비디오콜 등이 마이크 사용 시
        viewModelScope.launch {
            recorderManager.audioFocusLost.collect { focusLost ->
                if (focusLost) {
                    updateUiState { it.copy(
                        error = "⚠️ 다른 앱이 마이크를 사용 중입니다. 카메라, 비디오콜을 종료하면 녹음을 재개할 수 있습니다."
                    ) }
                }
            }
        }

        // ★ v3.0: 녹음 중 전화 수신 시에도 녹음 계속 진행 (인터럽트 완전 차단)
        // 전화 상태만 UI에 표시하고, 녹음은 절대 일시정지하지 않음
        viewModelScope.launch {
            callManager.callState.collect { callState ->
                when (callState) {
                    CallState.RINGING -> {
                        _uiState.value = _uiState.value.copy(
                            callState = callState,
                            callerNumber = callManager.callerNumber.value
                        )
                        Log.d(TAG, "v3.0: 전화 수신 — 녹음 계속 진행")
                    }
                    CallState.IN_CALL -> {
                        // ★ v3.0: 통화 수락해도 녹음 계속 (일시정지 안 함)
                        _uiState.value = _uiState.value.copy(callState = callState)
                        Log.d(TAG, "v3.0: 통화 중 — 녹음 계속 진행")
                    }
                    CallState.CALL_ENDED -> {
                        _uiState.value = _uiState.value.copy(
                            callState = CallState.NONE,
                            callAutoPaused = false,
                            callerNumber = ""
                        )
                        callManager.resetCallState()
                        Log.d(TAG, "v3.0: 통화 종료")
                    }
                    CallState.NONE -> {
                        _uiState.value = _uiState.value.copy(
                            callState = CallState.NONE,
                            callAutoPaused = false,
                            callerNumber = ""
                        )
                    }
                }
            }
        }
    }

    private fun registerNotificationReceiver() {
        val filter = IntentFilter().apply {
            addAction(RecordingService.ACTION_PAUSE)
            addAction(RecordingService.ACTION_RESUME)
            addAction(RecordingService.ACTION_STOP)
            // 서비스 자동 신호
            addAction(RecordingService::class.java.name + ".TASK_REMOVED")
            addAction(RecordingService::class.java.name + ".LOW_MEMORY")
        }
        val app = getApplication<MeetingApp>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(notificationActionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            app.registerReceiver(notificationActionReceiver, filter)
        }
    }

    // ── 녹음 제어 ────────────────────────────────────────────────

    fun startRecording() {
        onNewSource()
        clearCallContext()  // ★ v3.11: 직전 통화 요약 컨텍스트가 새 녹음에 적용되지 않도록
        // ★ Android 14+ (targetSdk 34+): 포그라운드 서비스가 먼저 실행되어야 마이크 접근 가능
        // 1) 서비스 시작 요청
        // 2) 서비스가 startForeground(MICROPHONE) 완료 후 FOREGROUND_READY 브로드캐스트 발송
        // 3) 수신 후 녹음 시작 — 딜레이 기반 방식보다 확실하게 동기화
        callManager.startMonitoring()

        // 포그라운드 Ready 수신 BroadcastReceiver 등록
        val foregroundReadyReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                // 즉시 등록 해제 (1회성)
                try { getApplication<MeetingApp>().unregisterReceiver(this) } catch (_: Exception) {}

                val error = intent?.getStringExtra("error")
                if (error != null) {
                    Log.e(TAG, "Foreground service failed: $error")
                    _uiState.value = _uiState.value.copy(error = "포그라운드 서비스 시작 실패: $error")
                    stopService()
                    callManager.stopMonitoring()
                    return
                }

                Log.d(TAG, "✅ Foreground READY 수신 — 녹음 시작")
                viewModelScope.launch {
                    // ★ 녹음은 항상 앱 전용 임시 디렉토리에서 수행 (SAF 폴더는 File API 직접 쓰기 불가)
                    // 녹음 완료 후 saveRecordingImmediately()에서 사용자 선택 폴더로 복사
                    val result = recorderManager.startRecording(config.tempRecordingDir)
                    result.onSuccess { file ->
                        currentAudioFile = file
                        // 녹음 중인 파일이 재생용 경로로 잘못 잡히지 않도록 비운다(파일 선택 플로우 전용)
                        _uiState.value = _uiState.value.copy(currentFile = file.name, currentFilePath = null)
                    }
                    result.onFailure { e ->
                        _uiState.value = _uiState.value.copy(error = e.message)
                        stopService()
                        callManager.stopMonitoring()
                    }
                }
            }
        }

        // BroadcastReceiver 등록
        val filter = android.content.IntentFilter(RecordingService.ACTION_FOREGROUND_READY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getApplication<MeetingApp>().registerReceiver(
                foregroundReadyReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            getApplication<MeetingApp>().registerReceiver(foregroundReadyReceiver, filter)
        }

        // 서비스 시작 (startForeground 완료 후 FOREGROUND_READY 브로드캐스트 발송됨)
        startService()

        // 타임아웃 안전장치: 3초 내 READY 신호 미수신 시 정리
        viewModelScope.launch {
            kotlinx.coroutines.delay(3000)
            try { getApplication<MeetingApp>().unregisterReceiver(foregroundReadyReceiver) } catch (_: Exception) {}
            // 녹음이 시작되지 않았으면 에러 처리
            if (recorderManager.state.value == RecordingState.IDLE && _uiState.value.currentFile == null) {
                Log.e(TAG, "Foreground ready timeout (3s)")
                _uiState.value = _uiState.value.copy(error = "녹음 시작 실패: 포그라운드 서비스 응답 없음\n\n설정 → 앱 → 회의녹음요약 → 알림 → 허용 확인")
                stopService()
                callManager.stopMonitoring()
            }
        }
    }

    fun pauseRecording() {
        recorderManager.pauseRecording()
        updateServiceNotification("녹음 일시정지 중", true)
    }

    fun resumeRecording() {
        recorderManager.resumeRecording()
        updateServiceNotification("녹음 중...", false)
    }

    fun stopRecording() {
        val result = recorderManager.stopRecording()
        result.onSuccess { file ->
            currentAudioFile = file
            _uiState.value = _uiState.value.copy(
                currentFile = file.name,
                currentFilePath = null,   // 최종 저장 위치는 saveRecordingImmediately에서 별도 경로로 이동됨
                saveStatus = "녹음 정지 — 파일 저장 중..."
            )
            // ★ V2.0: 녹음파일 즉시 저장 + Google Drive 업로드 (데이터 유실 방지)
            saveRecordingImmediately(file)
        }
        result.onFailure { e ->
            _uiState.value = _uiState.value.copy(error = e.message)
        }
        // 서비스 중지 및 전화 모니터링 중지
        stopService()
        callManager.stopMonitoring()
    }

    /**
     * V2.0: 녹음 정지 즉시 녹음파일을 저장 디렉토리에 복사하고 Drive에 업로드
     * 파이프라인(STT→요약)과 독립적으로 실행 — 앱 크래시/종료에도 녹음파일 보존
     */
    private fun saveRecordingImmediately(audioFile: File) {
        val prefix = if (_uiState.value.recordingMode == RecordingMode.VOICE_MEMO) "메모녹음" else "REC"
        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            try {
                // 1) 로컬 즉시 저장
                val saveResult = fileManager.saveRecordingImmediately(audioFile, config.audioSaveDir, prefix)
                val savedFile = saveResult.getOrNull()
                if (savedFile != null) {
                    savedRecordingFile = savedFile
                    Log.d(TAG, "Recording saved immediately: ${savedFile.absolutePath}")
                    updateUiState { it.copy(
                        saveStatus = "✅ 녹음파일 저장됨: ${savedFile.name}"
                    ) }

                    // 녹음 정지 즉시 DB insert → 회의 목록에 바로 표시 (두 모드 공통)
                    val currentMode = _uiState.value.recordingMode
                    Log.d(TAG, "saveRecordingImmediately — mode=$currentMode, file=${savedFile.name}")
                    try {
                        val created = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(Date())
                        val insertedId = dao.insert(Meeting(
                            createdAt = created,
                            fileName = savedFile.name,
                            mp3LocalPath = savedFile.absolutePath,
                            fileSizeMb = fileManager.getFileSizeMb(savedFile)
                        ))
                        if (currentMode == RecordingMode.VOICE_MEMO) {
                            pendingVoiceMemoId = insertedId
                        } else {
                            pendingMeetingId = insertedId
                        }
                        Log.d(TAG, "DB insert OK: id=$insertedId, mode=$currentMode, file=${savedFile.name}")
                        updateUiState { it.copy(saveStatus = "✅ 녹음파일 저장 + 목록 등록됨: ${savedFile.name}") }
                    } catch (e: Exception) {
                        Log.e(TAG, "DB insert FAILED", e)
                        updateUiState { it.copy(saveStatus = "⚠️ 녹음 저장됨: ${savedFile.name} (목록 등록 실패: ${e.message})") }
                    }

                    // 알림 표시
                    NotificationHelper.notifyRecordingSaved(getApplication(), savedFile.name)

                    // ★ v3.0.2: SAF 폴더에도 즉시 저장 (임시이름으로 저장, 나중에 saveResults에서 최종이름으로 다시 저장)
                    try {
                        val audioSafUri = config.getSafUriForAudio()
                        if (audioSafUri.isNotBlank()) {
                            val safResult = config.writeFileToSafDir(savedFile, audioSafUri)
                            Log.d(TAG, "Audio SAF immediate save: ${safResult != null}")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Audio SAF immediate save failed (non-critical)", e)
                    }

                    // 2) Google Drive 업로드 (녹음파일만 먼저)
                    if (config.driveAutoUpload) {
                        try {
                            updateUiState { it.copy(saveStatus = "✅ 녹음 저장 완료 — ☁ Drive 업로드 중...") }
                            val driveService = GoogleDriveService(getApplication())
                            if (driveService.initFromLastAccount()) {
                                val mp3FolderId = config.driveMp3FolderId
                                if (mp3FolderId.isNotBlank()) {
                                    val results = driveService.uploadMeetingFiles(
                                        mp3File = savedFile,
                                        sttFile = null,
                                        summaryFile = null,
                                        mp3FolderId = mp3FolderId,
                                        txtFolderId = ""
                                    )
                                    val ok = results.values.all { it.success }
                                    updateUiState { it.copy(
                                        saveStatus = if (ok) "✅ 녹음 저장 + Drive 업로드 완료"
                                                     else "✅ 녹음 저장 완료 (Drive 일부 실패)"
                                    ) }
                                    Log.d(TAG, "Drive upload (recording): ${results.entries.joinToString { "${it.key}=${it.value.success}" }}")
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Drive upload (recording) failed", e)
                            updateUiState { it.copy(
                                saveStatus = "✅ 녹음 저장 완료 (Drive 업로드 실패)"
                            ) }
                        }
                    }

                    // ★ v3.6: 음성메모 모드 — 녹음 정지 즉시 STT→요약→Obsidian 자동 파이프라인 실행
                    // (별도 "음성 메모 저장" 버튼 없이 정지만 누르면 메모 저장·요약·Obsidian 저장까지 모두 자동화)
                    if (currentMode == RecordingMode.VOICE_MEMO) {
                        val sttErr = sttKeyError()
                        val hasSummaryKey = config.claudeApiKey.isNotBlank() || config.geminiApiKey.isNotBlank()
                        when {
                            sttErr != null -> updateUiState { it.copy(error = sttErr) }
                            !hasSummaryKey -> updateUiState { it.copy(
                                error = "Claude 또는 Gemini API 키가 필요합니다.\n설정 탭에서 API 키를 입력해주세요."
                            ) }
                            else -> {
                                updateUiState { it.copy(isProcessing = true, error = null) }
                                Log.d(TAG, "VoiceMemo auto-pipeline starting — file: ${audioFile.name}")
                                runVoiceMemo(audioFile)
                            }
                        }
                    }
                } else {
                    Log.e(TAG, "saveRecordingImmediately failed: ${saveResult.exceptionOrNull()?.message}")
                    updateUiState { it.copy(
                        saveStatus = "⚠️ 녹음파일 즉시 저장 실패 — 파이프라인 완료 후 저장됩니다."
                    ) }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "saveRecordingImmediately error", e)
            }
        }
    }

    // ── 통화 제어 ────────────────────────────────────────────────

    fun acceptCall() {
        callManager.acceptCall()
        // IN_CALL 상태는 TelephonyCallback에서 자동 전환 → 녹음 자동 일시정지
    }

    fun rejectCall() {
        callManager.rejectCall()
        // IDLE 상태로 전환 → 녹음 계속 유지
    }

    // ── 서비스 관리 ──────────────────────────────────────────────

    private fun startService() {
        try {
            val app = getApplication<MeetingApp>()
            val intent = Intent(app, RecordingService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
            isServiceRunning = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start service", e)
        }
    }

    private fun stopService() {
        try {
            val app = getApplication<MeetingApp>()
            app.stopService(Intent(app, RecordingService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop service", e)
        } finally {
            isServiceRunning = false
        }
    }

    private fun updateServiceNotification(text: String, isPaused: Boolean) {
        // 서비스가 실행 중이 아니면 호출하지 않음 (Android 12+ 크래시 방지)
        if (!isServiceRunning) {
            Log.w(TAG, "Skipping notification update — service not running")
            return
        }
        try {
            val app = getApplication<MeetingApp>()
            val intent = Intent(app, RecordingService::class.java).apply {
                action = RecordingService.ACTION_UPDATE_NOTIFICATION
                putExtra(RecordingService.EXTRA_STATUS_TEXT, text)
                putExtra(RecordingService.EXTRA_IS_PAUSED, isPaused)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update service notification", e)
        }
    }

    // ── 파일 및 파이프라인 ───────────────────────────────────────

    fun setAudioFile(file: File) {
        onNewSource()
        clearCallContext()
        currentAudioFile = file
        _uiState.value = _uiState.value.copy(currentFile = file.name, currentFilePath = file.absolutePath)
    }

    /**
     * ★ v3.6.1: 앱에 저장된 녹음(오디오) 파일 목록 — 최신 날짜순(내림차순).
     * 인앱 파일 선택 다이얼로그에서 사용. listAudioFiles가 lastModified 내림차순 정렬을 보장.
     */
    fun listLocalAudioFiles(): List<File> = fileManager.listAudioFiles(config.audioSaveDir)

    /**
     * ★ v3.6.1: 앱에 저장된 STT 변환 텍스트 파일 목록 — 최신 날짜순(내림차순).
     */
    fun listLocalSttFiles(): List<File> = fileManager.listSummaryFiles(config.sttSaveDir)

    fun setAudioFileFromUri(uri: Uri) {
        onNewSource()
        clearCallContext()
        val context = getApplication<MeetingApp>()
        val inputStream = context.contentResolver.openInputStream(uri) ?: return
        val tempFile = File(config.tempRecordingDir, "imported_${System.currentTimeMillis()}.m4a")
        config.tempRecordingDir.mkdirs()
        tempFile.outputStream().use { inputStream.copyTo(it) }
        currentAudioFile = tempFile
        _uiState.value = _uiState.value.copy(currentFile = tempFile.name, currentFilePath = tempFile.absolutePath)
    }

    // ── ★ v3.11: 통화녹음 원클릭 요약 ──────────────────────────

    /** 통화녹음 폴더(Recordings/TPhoneCallRecords)가 등록돼 있는지 */
    fun hasCallRecordDir(): Boolean = config.callRecordDirUri.isNotBlank()

    /** SAF 폴더 선택 결과 저장 — 영구 권한을 받아 두면 이후엔 다시 묻지 않는다 */
    fun setCallRecordDir(uri: Uri) {
        try {
            getApplication<MeetingApp>().contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.e(TAG, "통화녹음 폴더 영구 권한 획득 실패", e)
        }
        config.callRecordDirUri = uri.toString()
        Log.d(TAG, "통화녹음 폴더 등록: $uri")
    }

    fun callRecordingFromUri(uri: Uri): CallRecording? = callRepo.fromUri(uri)

    /** 현재 등록된 통화녹음 폴더 (화면 표시용) */
    fun callRecordDirLabel(): String = config.safUriToDisplayPath(config.callRecordDirUri)

    /** 최근 통화녹음 목록 (최신순). 폴더 미등록·권한 만료 시 빈 목록 */
    fun listCallRecordings(limit: Int = 30): List<CallRecording> =
        callRepo.list(config.callRecordDirUri, config.processedCallRecordings, limit)

    /**
     * 통화녹음 1건을 원클릭으로 STT + 요약.
     * 회의 파이프라인(runStt → runSummary → 파일명 확인 → 저장)을 그대로 재사용하되,
     * pendingCallRecording 이 세팅돼 있어 Obsidian 폴더(00_Inbox)·기본 파일명이 달라진다.
     * 요약 양식은 기본 phone(전화통화메모)이지만, [summaryMode]로 사용자가 다른 양식을 지정할 수 있다
     * (v4.0.3 — 파일 선택 옆 요약방식 버튼에서 지정한 값을 그대로 전달받음).
     */
    fun startCallSummary(rec: CallRecording, summaryMode: String = CALL_SUMMARY_MODE) {
        if (_uiState.value.isProcessing) return
        _uiState.value = _uiState.value.copy(
            isProcessing = true,
            error = null,
            saveStatus = "📞 통화 녹음을 불러오는 중..."
        )
        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            val copied = try {
                val context = getApplication<MeetingApp>()
                config.tempRecordingDir.mkdirs()
                val ext = rec.fileName.substringAfterLast('.', "m4a")
                val temp = File(config.tempRecordingDir, "call_${rec.yyyymmdd}_${System.currentTimeMillis()}.$ext")
                context.contentResolver.openInputStream(rec.uri)?.use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                } ?: throw IllegalStateException("통화 녹음 파일을 열 수 없습니다.")
                temp
            } catch (e: Exception) {
                Log.e(TAG, "통화 녹음 복사 실패: ${rec.fileName}", e)
                updateUiState { it.copy(
                    isProcessing = false,
                    error = "통화 녹음을 불러오지 못했습니다.\n${e.message?.take(200)}\n\n" +
                            "폴더 권한이 만료됐을 수 있습니다. 설정에서 통화녹음 폴더를 다시 선택해주세요."
                ) }
                return@launch
            }

            withContext(Dispatchers.Main) {
                pendingCallRecording = rec
                pendingCallSummaryMode = summaryMode
                currentAudioFile = copied
                // 음성메모 모드였어도 통화는 회의 파이프라인(STT→요약→파일명 확인)으로 처리한다
                _uiState.value = _uiState.value.copy(
                    recordingMode = RecordingMode.MEETING,
                    currentFile = rec.fileName,
                    currentFilePath = null,   // 통화녹음은 바로 자동 처리되므로 미리듣기 대상 아님
                    isProcessing = false,   // startPipeline 이 다시 true 로 세운다
                    sttText = "",
                    summaryText = "",
                    metricsText = "",
                    saveStatus = "📞 ${rec.whoLabel} · ${rec.dateTimeLabel}"
                )
                startPipeline()
            }
        }
    }

    /**
     * 요약본의 '일 시'·'상 대 방' 칸을 파일명에서 확정한 값으로 덮어쓴다.
     *
     * 이 두 칸은 원래 AI가 녹취에서 추정하는데 — 전화에선 서로 이름을 안 밝히는 경우가 많아 자주 비고,
     * '일 시'는 프롬프트의 {dt}(= 요약을 돌린 시각)로 채워져 며칠 전 통화도 오늘 날짜로 찍힌다.
     * 통화녹음은 파일명에 상대방·소속·통화시각이 다 들어 있으므로 그 값이 정답이다.
     * 해당 행이 없으면(모델이 양식을 벗어난 경우) 아무 일도 하지 않는다.
     */
    private fun applyCallHeader(summary: String, rec: CallRecording): String {
        val dt = Regex("""^\|\s*일\s*시\s*\|[^\n|]*\|[ \t]*$""", RegexOption.MULTILINE)
        val who = Regex("""^\|\s*상\s*대\s*방\s*\|[^\n|]*\|[ \t]*$""", RegexOption.MULTILINE)
        // 람다 overload 사용 — 문자열 overload 는 replacement 의 '$'를 그룹 참조로 해석한다(이름에 $가 들어가면 깨짐)
        return summary
            .replace(dt) { "| 일 시 | ${rec.dateTimeLabel} |" }
            .replace(who) { "| 상 대 방 | ${rec.whoLabel} |" }
    }

    fun startPipeline() {
        val audioFile = currentAudioFile ?: run {
            _uiState.value = _uiState.value.copy(error = "오디오 파일을 먼저 선택하거나 녹음해주세요.")
            return
        }

        // ── API 키 사전 검증 ──────────────────────────────────────
        val sttEngine = config.sttEngine
        val aiEngine = config.aiEngine

        // STT 엔진 키 검증
        when (sttEngine) {
            "clova" -> {
                if (config.clovaInvokeUrl.isBlank() || config.clovaSecretKey.isBlank()) {
                    _uiState.value = _uiState.value.copy(
                        error = "CLOVA Speech API 키가 설정되지 않았습니다.\n\n" +
                                "설정 탭에서 CLOVA Speech Invoke URL과 Secret Key를 입력해주세요."
                    )
                    return
                }
            }
            "whisper" -> {
                if (config.chatGptApiKey.isBlank()) {
                    _uiState.value = _uiState.value.copy(
                        error = "OpenAI API 키가 설정되지 않았습니다.\n\n" +
                                "설정 탭에서 OpenAI API 키를 입력해주세요."
                    )
                    return
                }
            }
            else -> { // gemini
                if (config.geminiApiKey.isBlank()) {
                    _uiState.value = _uiState.value.copy(
                        error = "Gemini API 키가 설정되지 않았습니다.\n\n" +
                                "설정 탭에서 Gemini API 키를 입력해주세요."
                    )
                    return
                }
            }
        }

        // 요약 엔진 키 검증
        if (aiEngine == "claude" && config.claudeApiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(
                error = "Claude API 키가 설정되지 않았습니다.\n\n" +
                        "설정 탭에서 Claude API 키를 입력하거나,\n요약 엔진을 Gemini로 변경해주세요."
            )
            return
        }
        if (aiEngine == "chatgpt" && config.chatGptApiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(
                error = "OpenAI API 키가 설정되지 않았습니다.\n\n" +
                        "설정 탭에서 OpenAI API 키를 입력해주세요."
            )
            return
        }
        if (aiEngine == "gemini" && config.geminiApiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(
                error = "Gemini API 키가 설정되지 않았습니다.\n\n" +
                        "설정 탭에서 Gemini API 키를 입력해주세요."
            )
            return
        }

        // 기본 파일 존재 확인 (메인 스레드에서 가벼운 체크만)
        if (!audioFile.exists()) {
            _uiState.value = _uiState.value.copy(
                error = "녹음 파일을 찾을 수 없습니다: ${audioFile.name}\n\n" +
                        "다시 녹음하거나 파일을 선택해주세요."
            )
            return
        }

        // ── 음성메모 모드: 별도 파이프라인으로 분기 ──────────────────
        if (_uiState.value.recordingMode == RecordingMode.VOICE_MEMO) {
            val claudeKey = config.claudeApiKey
            val geminiKey = config.geminiApiKey
            if (claudeKey.isBlank() && geminiKey.isBlank()) {
                _uiState.value = _uiState.value.copy(
                    error = "Claude 또는 Gemini API 키가 필요합니다.\n설정 탭에서 API 키를 입력해주세요."
                )
                return
            }
            _uiState.value = _uiState.value.copy(isProcessing = true, error = null)
            viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
                runVoiceMemo(audioFile)
            }
            return
        }

        _uiState.value = _uiState.value.copy(isProcessing = true, error = null)
        Log.d(TAG, "Pipeline starting — file: ${audioFile.absolutePath}, size: ${audioFile.length()}")

        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            try {
                // 파일 접근성 검증 (IO 스레드에서 실행)
                if (!audioFile.canRead()) {
                    updateUiState { it.copy(
                        isProcessing = false,
                        error = "녹음 파일에 접근할 수 없습니다.\n잠시 후 다시 시도해주세요."
                    ) }
                    return@launch
                }
                try {
                    audioFile.inputStream().use { it.read() }
                } catch (e: Exception) {
                    Log.e(TAG, "File lock check failed: ${e.message}", e)
                    updateUiState { it.copy(
                        isProcessing = false,
                        error = "녹음 파일이 아직 처리 중입니다.\n2~3초 후 다시 시도해주세요.\n(${e.message})"
                    ) }
                    return@launch
                }
                Log.d(TAG, "File validation passed")
                // Step 1: STT
                Log.d(TAG, "Pipeline started — STT engine: $sttEngine, file: ${audioFile.name}")
                val sttResult = runStt(audioFile)
                if (!sttResult.first) {
                    updateUiState { it.copy(
                        isProcessing = false, error = "STT 변환 실패:\n${sttResult.second}"
                    ) }
                    return@launch
                }
                val sttText = sttResult.second
                updateUiState { it.copy(sttText = sttText) }
                Log.d(TAG, "STT completed — ${sttText.length} chars")

                // ★ V2.0: STT 변환 완료 알림
                NotificationHelper.notifySttComplete(getApplication(), audioFile.name)

                // ★ v3.0.2: STT 완료 즉시 앱 전용 디렉토리에 임시 저장 (데이터 유실 방지)
                val tempSttFileName = "STT_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())}"
                try {
                    val sttDir = config.sttSaveDir
                    val tempSttFile = fileManager.saveSttText(sttText, sttDir, tempSttFileName, config.sttExt)
                    Log.d(TAG, "STT immediate save: ${tempSttFile.getOrNull()?.absolutePath}")
                    // SAF에도 즉시 저장
                    val sttSafUriImmediate = config.getSafUriForStt()
                    if (sttSafUriImmediate.isNotBlank()) {
                        config.writeTextToSafDir(sttText, sttSafUriImmediate, "${tempSttFileName}.${config.sttExt}")
                        Log.d(TAG, "STT immediate SAF save done")
                    }
                    updateUiState { it.copy(saveStatus = "✅ STT 저장 완료 — AI 요약 진행 중...") }
                } catch (e: Exception) {
                    Log.e(TAG, "STT immediate save failed (non-critical)", e)
                }

                // Step 2: Summary
                val sumResult = runSummary(sttText)
                if (!sumResult.first) {
                    updateUiState { it.copy(
                        isProcessing = false, error = "요약 실패:\n${sumResult.second}"
                    ) }
                    return@launch
                }
                // ★ v3.7.22: 회의록 끝에 STT 엔진 표기
                // ★ v3.11: 통화 요약이면 '일 시'·'상 대 방'을 파일명에서 뽑은 확정값으로 교정
                val summaryText = (sumResult.second + sttEngineFooter()).let { s ->
                    pendingCallRecording?.let { rec -> applyCallHeader(s, rec) } ?: s
                }
                updateUiState { it.copy(summaryText = summaryText) }
                Log.d(TAG, "Summary completed — ${summaryText.length} chars (STT=$lastSttEngineUsed)")

                // ★ V2.0: AI 요약 완료 알림
                NotificationHelper.notifySummaryComplete(getApplication(), audioFile.name)

                // ★ v3.0.2: 회의록 완료 즉시 앱 전용 디렉토리에 임시 저장 (데이터 유실 방지)
                val tempSummaryFileName = "요약_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())}"
                try {
                    val summaryDir = config.summarySaveDir
                    val tempSummaryFile = fileManager.saveSummaryText(summaryText, summaryDir, tempSummaryFileName, config.summaryExt)
                    Log.d(TAG, "Summary immediate save: ${tempSummaryFile.getOrNull()?.absolutePath}")
                    // SAF에도 즉시 저장
                    val summarySafUriImmediate = config.getSafUriForSummary()
                    if (summarySafUriImmediate.isNotBlank()) {
                        config.writeTextToSafDir(summaryText, summarySafUriImmediate, "${tempSummaryFileName}.${config.summaryExt}")
                        Log.d(TAG, "Summary immediate SAF save done")
                    }
                    // Obsidian에도 즉시 저장 (★ v3.4.2: 08_회의록 / ★ v3.11: 통화는 00_Inbox)
                    val obsidianUriImmediate = config.obsidianVaultDir
                    if (obsidianUriImmediate.isNotBlank()) {
                        config.writeTextToSafSubDir(summaryText, obsidianUriImmediate, activeObsidianSubdir(), "${tempSummaryFileName}.md")
                        Log.d(TAG, "Obsidian immediate save done")
                    }
                    updateUiState { it.copy(saveStatus = "✅ 회의록 저장 완료 — 파일 정리 중...") }
                } catch (e: Exception) {
                    Log.e(TAG, "Summary immediate save failed (non-critical)", e)
                }

                // Step 3: Extract metrics (optional — 실패해도 무시, 저장 대기 전 실행)
                try {
                    if (config.geminiApiKey.isNotBlank()) {
                        val metricsResult = geminiService.extractKeyMetrics(summaryText, config.geminiApiKey)
                        if (metricsResult.success) {
                            updateUiState { it.copy(metricsText = metricsResult.text) }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Metrics extraction failed", e)
                }

                // Step 4: 파일이름 입력 다이얼로그 표시 → 사용자 확인 후 저장
                // ★ v3.2: 제목_날짜(요약모드) 형식으로 파일명 자동 생성
                // ★ v3.11: 통화 요약은 자동화가 인물 노트로 라우팅하는 `{인물}_YYYYMMDD_전화통화` 를 기본값으로
                val suggestedName = pendingCallRecording?.suggestedFileName
                    ?: fileManager.buildSuggestedFileName(summaryText, config.summaryMode)
                pendingSttText = sttText
                pendingSummaryText = summaryText
                pendingAudioFile = audioFile
                // 파일명은 묻지 않는다 — 미리 입력한 제목, 없으면 제안 이름. 저장+업로드는 saveResults()
                val finalName = uniqueName(customTitle().ifEmpty { suggestedName })
                withContext(Dispatchers.Main) { saveResults(finalName) }
            } catch (e: Throwable) {
                Log.e(TAG, "Pipeline error: ${e.javaClass.simpleName}", e)
                val errorMsg = when (e) {
                    is OutOfMemoryError -> "메모리 부족 오류가 발생했습니다.\n파일이 너무 크거나 기기 메모리가 부족합니다."
                    else -> "처리 중 오류 발생:\n${e.message?.take(300) ?: "알 수 없는 오류"}"
                }
                updateUiState { it.copy(
                    isProcessing = false,
                    error = errorMsg
                ) }
            }
        }
    }

    /**
     * 요약이 끝나면 정해진 파일이름으로 바로 호출
     * 파이프라인의 저장 + Drive 업로드를 이어서 실행
     */
    private fun saveResults(fileName: String) {
        val sttText = pendingSttText ?: return
        val summaryText = pendingSummaryText ?: return
        val audioFile = pendingAudioFile  // nullable — null in resummarize mode

        metaUsed = true
        _uiState.value = _uiState.value.copy(fileTitle = null)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // ★ V2.0: 즉시 저장된 녹음파일 이름 변경 (REC_임시이름 → 사용자 입력 이름)
                val finalAudioFile = if (audioFile != null) {
                    try {
                        val saved = savedRecordingFile
                        if (saved != null && saved.exists()) {
                            val renamed = fileManager.renameRecordingFile(saved, fileName)
                            renamed.getOrNull()?.also {
                                savedRecordingFile = it
                                Log.d(TAG, "Recording file renamed: ${saved.name} → ${it.name}")
                            } ?: saved
                        } else {
                            // 즉시 저장이 실패했던 경우 — 여기서 복사 저장
                            val copyResult = fileManager.copyAudioToSaveDir(audioFile, config.audioSaveDir, fileName)
                            copyResult.getOrNull() ?: audioFile
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Recording file rename failed", e)
                        audioFile  // 폴백: 원본 파일 사용
                    }
                } else {
                    null  // 재요약 모드: 오디오 파일 없음
                }

                // ★ 오디오 파일 SAF 직접 저장 (설정된 경우)
                var audioSafSaved = false
                val audioSafUri = config.getSafUriForAudio()
                if (audioSafUri.isNotBlank() && finalAudioFile != null) {
                    val safResult = config.writeFileToSafDir(finalAudioFile, audioSafUri)
                    audioSafSaved = safResult != null
                    Log.d(TAG, "Audio SAF direct save: $audioSafSaved (uri=$safResult)")
                }

                // Step 5: Save files separately (STT파일 + 회의록파일)
                // ★ SAF 폴더가 설정되어 있으면 SAF에 직접 저장 + 앱 전용 디렉토리에도 백업
                updateUiState { it.copy(saveStatus = "📝 STT/회의록 파일 저장 중...") }

                val sttSafUri = config.getSafUriForStt()
                val summarySafUri = config.getSafUriForSummary()

                // ── STT 파일 저장 ──
                // 1) 앱 전용 디렉토리에 항상 백업 저장
                val sttDir = config.sttSaveDir
                Log.d(TAG, "STT save dir: ${sttDir.absolutePath} (exists=${sttDir.exists()}, writable=${sttDir.canWrite()})")
                val sttFile = try {
                    fileManager.saveSttText(sttText, sttDir, fileName, config.sttExt)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to save STT file to ${sttDir.absolutePath}", e)
                    Result.failure(e)
                }
                Log.d(TAG, "STT file saved: ${sttFile.getOrNull()?.absolutePath} (exists=${sttFile.getOrNull()?.exists()})")

                // 2) SAF 폴더에 직접 저장 (설정된 경우)
                var sttSafSaved = false
                if (sttSafUri.isNotBlank()) {
                    val safResult = config.writeTextToSafDir(sttText, sttSafUri, "${fileName}.${config.sttExt}")
                    sttSafSaved = safResult != null
                    Log.d(TAG, "STT SAF direct save: $sttSafSaved (uri=$safResult)")
                }

                // ── 회의록(요약) 파일 저장 ──
                // 1) 앱 전용 디렉토리에 항상 백업 저장
                val summaryDir = config.summarySaveDir
                Log.d(TAG, "Summary save dir: ${summaryDir.absolutePath} (exists=${summaryDir.exists()}, writable=${summaryDir.canWrite()})")
                val summaryFile = try {
                    fileManager.saveSummaryText(summaryText, summaryDir, fileName, config.summaryExt)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to save summary file to ${summaryDir.absolutePath}", e)
                    Result.failure(e)
                }
                Log.d(TAG, "Summary file saved: ${summaryFile.getOrNull()?.absolutePath} (exists=${summaryFile.getOrNull()?.exists()})")

                // 2) SAF 폴더에 직접 저장 (설정된 경우)
                var summarySafSaved = false
                if (summarySafUri.isNotBlank()) {
                    val safResult = config.writeTextToSafDir(summaryText, summarySafUri, "${fileName}.${config.summaryExt}")
                    summarySafSaved = safResult != null
                    Log.d(TAG, "Summary SAF direct save: $summarySafSaved (uri=$safResult)")
                }

                // ★ v3.0: Obsidian vault에 회의록을 .md 파일로 저장
                // (★ v3.4.2: 08_회의록 서브폴더 / ★ v3.11: 통화 요약은 00_Inbox → 자동화가 인물 노트로 라우팅)
                var obsidianSaved = false
                val obsidianUri = config.obsidianVaultDir
                if (obsidianUri.isNotBlank() && summaryText.isNotBlank()) {
                    try {
                        val mdFileName = "${fileName}.md"
                        val obsResult = config.writeTextToSafSubDir(summaryText, obsidianUri, activeObsidianSubdir(), mdFileName)
                        obsidianSaved = obsResult != null
                        Log.d(TAG, "Obsidian vault save: $obsidianSaved (uri=$obsResult, dir=${activeObsidianSubdir()})")
                    } catch (e: Exception) {
                        Log.e(TAG, "Obsidian vault save failed", e)
                    }
                }

                // ★ v3.11: 통화 요약이 저장됐으면 '처리 완료'로 표시 → 목록에서 ✅ (중복 요약 방지)
                pendingCallRecording?.let { rec ->
                    config.markCallRecordingProcessed(rec.fileName)
                    Log.d(TAG, "통화녹음 처리 완료 표시: ${rec.fileName}")
                }

                // Step 6: Save to DB — preliminary insert된 레코드가 있으면 update, 없으면 insert
                try {
                    val mId = pendingMeetingId
                    if (mId > 0L) {
                        // 녹음 정지 시 이미 insert된 레코드 → update
                        val finalName = finalAudioFile?.name ?: fileName
                        dao.updateFileName(mId.toInt(), finalName)
                        dao.updateFilePaths(
                            mId.toInt(),
                            finalAudioFile?.absolutePath ?: "",
                            sttFile.getOrNull()?.absolutePath ?: "",
                            summaryFile.getOrNull()?.absolutePath ?: ""
                        )
                        dao.updateSummary(
                            mId.toInt(), sttText, summaryText,
                            summaryFile.getOrNull()?.absolutePath ?: ""
                        )
                        Log.d(TAG, "Meeting DB updated: id=$mId → $finalName")
                    } else {
                        // 재요약 등 preliminary insert 없는 경우 → 새로 insert
                        dao.insert(Meeting(
                            createdAt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
                            fileName = finalAudioFile?.name ?: fileName,
                            mp3LocalPath = finalAudioFile?.absolutePath ?: "",
                            sttLocalPath = sttFile.getOrNull()?.absolutePath ?: "",
                            summaryLocalPath = summaryFile.getOrNull()?.absolutePath ?: "",
                            sttText = sttText,
                            summaryText = summaryText,
                            fileSizeMb = if (finalAudioFile != null) fileManager.getFileSizeMb(finalAudioFile) else 0.0
                        ))
                        Log.d(TAG, "Meeting saved to DB (new insert)")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "DB insert/update failed", e)
                }

                // Step 6.5: SAF 직접 저장 결과 집계 (Step 5에서 이미 SAF에 직접 저장 완료)
                val safResults = mutableListOf<String>()
                if (audioSafUri.isNotBlank() && finalAudioFile != null) {
                    safResults.add(if (audioSafSaved) "✅녹음" else "❌녹음")
                }
                if (sttSafUri.isNotBlank()) {
                    safResults.add(if (sttSafSaved) "✅STT" else "❌STT")
                }
                if (summarySafUri.isNotBlank()) {
                    safResults.add(if (summarySafSaved) "✅회의록" else "❌회의록")
                }
                if (obsidianUri.isNotBlank()) {
                    safResults.add(if (obsidianSaved) "✅Obsidian" else "❌Obsidian")
                }
                if (safResults.isNotEmpty()) {
                    Log.d(TAG, "SAF direct save results: ${safResults.joinToString()}")
                }

                // ★ v3.7.5: 저장 경고 — 미설정 + 권한 만료(실패)를 모두 노출 (silent 실패 방지)
                //   지정폴더/Obsidian SAF 권한이 재설치 등으로 만료되면 write가 조용히 실패하므로 명확히 경고
                val noObsidianW = buildString {
                    if (obsidianUri.isBlank()) append("\n⚠️ Obsidian 미연결 — 설정에서 vault 폴더를 지정하세요")
                    else if (!obsidianSaved) append("\n⚠️ Obsidian 저장 실패 — 폴더 권한 만료. 설정에서 vault 폴더를 다시 선택하세요")
                    if (summarySafUri.isNotBlank() && !summarySafSaved)
                        append("\n⚠️ 지정폴더 저장 실패 — 폴더 권한 만료. 설정에서 저장 폴더를 다시 선택하세요")
                }

                // Step 7: Google Drive 자동 업로드 (STT + 회의록 파일 — 녹음파일은 stopRecording에서 이미 업로드)
                if (config.driveAutoUpload) {
                    try {
                        updateUiState { it.copy(saveStatus = "☁ 문서 Drive 업로드 중...") }
                        val driveService = GoogleDriveService(getApplication())
                        if (driveService.initFromLastAccount()) {
                            val txtFolderId = config.driveTxtFolderId
                            if (txtFolderId.isNotBlank()) {
                                val results = driveService.uploadMeetingFiles(
                                    mp3File = null,
                                    sttFile = sttFile.getOrNull(),
                                    summaryFile = summaryFile.getOrNull(),
                                    mp3FolderId = "",
                                    txtFolderId = txtFolderId
                                )
                                val uploadStatus = buildString {
                                    results.forEach { (key, result) ->
                                        if (result.success) append("✅ $key ") else append("❌ $key ")
                                    }
                                }
                                Log.d(TAG, "Drive upload results: $uploadStatus")
                                val safStatus = if (safResults.isNotEmpty()) " | 지정폴더: ${safResults.joinToString(" ")}" else ""
                                val noSafW = if (safResults.isEmpty() && !hasSafConfigured()) "\n⚠️ 저장 폴더 미지정 — 설정에서 폴더를 지정하세요" else ""
                                updateUiState { it.copy(
                                    saveStatus = "✅ 저장 완료 + Drive ($uploadStatus)$safStatus$noSafW$noObsidianW",
                                    isProcessing = false
                                ) }
                            } else {
                                val noSafW = if (!hasSafConfigured()) "\n⚠️ 저장 폴더 미지정 — 설정에서 폴더를 지정하세요" else ""
                                updateUiState { it.copy(
                                    saveStatus = "✅ 저장 완료 (Drive 폴더 미설정)$noSafW$noObsidianW",
                                    isProcessing = false
                                ) }
                            }
                        } else {
                            // ★ v3.0.7: Drive 미연결 사유 노출
                            val driveReason = driveService.diagnoseConnection() ?: "원인 미상"
                            val noSafW = if (!hasSafConfigured()) "\n⚠️ 저장 폴더 미지정 — 설정에서 폴더를 지정하세요" else ""
                            updateUiState { it.copy(
                                saveStatus = "✅ 저장 완료 (Drive 미연결: $driveReason)$noSafW$noObsidianW",
                                isProcessing = false
                            ) }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Drive upload failed", e)
                        updateUiState { it.copy(
                            saveStatus = "✅ 저장 완료 (Drive 업로드 실패: ${e.message?.take(100)})$noObsidianW",
                            isProcessing = false
                        ) }
                    }
                } else {
                    val safStatus = if (safResults.isNotEmpty()) " | 지정폴더: ${safResults.joinToString(" ")}" else ""
                    val noSafWarning = if (safResults.isEmpty() && !hasSafConfigured()) "\n⚠️ 저장 폴더 미지정 — 앱 전용 폴더에만 저장됨\n(설정 → 💾저장/Drive에서 폴더를 지정하세요)" else ""
                    updateUiState { it.copy(
                        saveStatus = "✅ 저장 완료$safStatus$noSafWarning$noObsidianW",
                        isProcessing = false
                    ) }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Save pipeline error", e)
                updateUiState { it.copy(
                    isProcessing = false,
                    error = "저장 중 오류 발생:\n${e.message?.take(300)}"
                ) }
            } finally {
                pendingSttText = null
                pendingSummaryText = null
                pendingAudioFile = null
                savedRecordingFile = null
                pendingMeetingId = -1L
                clearCallContext()  // ★ v3.11: 통화 컨텍스트가 다음 녹음으로 새지 않도록 해제
            }
        }
    }

    /**
     * 파일이름 다이얼로그에서 취소
     */
    // ★ v3.7.20: STT·요약 파이프라인 동안 네트워크가 절전으로 끊기지 않도록 유지하는 락
    private var pipelineWakeLock: PowerManager.WakeLock? = null
    private var pipelineWifiLock: WifiManager.WifiLock? = null
    // ★ v3.7.22: 실제로 STT를 수행한 엔진(회의록 표기용). 폴백 시 "Gemini (Clova 실패 자동 폴백)".
    private var lastSttEngineUsed: String = ""

    /** 회의록 끝에 붙일 STT 엔진 표기 */
    private fun sttEngineFooter(): String =
        if (lastSttEngineUsed.isNotBlank()) "\n\n---\n*STT 엔진: $lastSttEngineUsed*" else ""

    /** 화면 꺼짐/도즈에서도 네트워크 연결 유지 — CPU(PARTIAL) + Wi-Fi(FULL_HIGH_PERF) 락 */
    private fun acquirePipelineLocks() {
        try {
            val ctx = getApplication<Application>().applicationContext
            if (pipelineWakeLock == null) {
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                pipelineWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meetingrecorder:stt")
            }
            if (pipelineWakeLock?.isHeld != true) pipelineWakeLock?.acquire(60 * 60 * 1000L) // 최대 1시간 안전장치
            if (pipelineWifiLock == null) {
                val wm = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
                pipelineWifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "meetingrecorder:stt")
            }
            if (pipelineWifiLock?.isHeld != true) pipelineWifiLock?.acquire()
            Log.d(TAG, "STT 파이프라인 락 획득 (WakeLock+WifiLock)")
        } catch (e: Exception) { Log.w(TAG, "파이프라인 락 획득 실패(무시): ${e.message}") }
    }

    private fun releasePipelineLocks() {
        try { if (pipelineWakeLock?.isHeld == true) pipelineWakeLock?.release() } catch (_: Exception) {}
        try { if (pipelineWifiLock?.isHeld == true) pipelineWifiLock?.release() } catch (_: Exception) {}
        Log.d(TAG, "STT 파이프라인 락 해제")
    }

    /** 오류 메시지가 '네트워크성'(재시도 가치 있음)인지 판정 */
    private fun isNetworkError(msg: String): Boolean {
        val m = msg.lowercase()
        return listOf("abort", "socket", "timeout", "시간 초과", "네트워크", "연결", "reset",
            "ssl", "unable to resolve host", "unknownhost", "econn", "broken pipe").any { m.contains(it) }
    }

    /** STT 실행 + (옵션) 문맥 교정. 교정 실패 시 원문을 쓰되 엔진 표기에 사유를 남긴다(조용한 대체 금지). */
    private suspend fun runStt(audioFile: File): Pair<Boolean, String> {
        val r = runSttRaw(audioFile)
        if (!r.first || !config.sttRefine || config.geminiApiKey.isBlank() || r.second.isBlank()) return r
        updateUiState { it.copy(sttStatus = "STT 문맥 교정 중...") }
        return try {
            val fixed = withContext(Dispatchers.IO) {
                geminiService.correctTranscript(
                    sttText = r.second, apiKey = config.geminiApiKey,
                    context = FocusPerson.attendeeBlock(_uiState.value.attendees),
                    fixSpeakers = true,
                    onStatus = { s -> viewModelScope.launch(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(sttStatus = s) } }
                )
            }
            lastSttEngineUsed += " + 문맥교정"
            Pair(true, fixed)
        } catch (e: Exception) {
            Log.w(TAG, "문맥 교정 실패 — 원문 사용: ${e.message}")
            lastSttEngineUsed += " (문맥교정 실패 — 원문 사용)"
            updateUiState { it.copy(sttStatus = "⚠️ 문맥 교정 실패, 원문 사용") }
            r
        }
    }

    private suspend fun runSttRaw(audioFile: File): Pair<Boolean, String> {
        val engine = config.sttEngine
        val engineLabel = when (engine) {
            "clova" -> "CLOVA Speech"
            "whisper" -> "Whisper"
            else -> "Gemini"
        }
        updateUiState { it.copy(
            sttStatus = "$engineLabel STT 시작...",
            sttProgress = 0
        ) }

        val safeOnProgress: (Int) -> Unit = { p ->
            try {
                viewModelScope.launch(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(sttProgress = p)
                }
            } catch (e: Exception) { Log.e(TAG, "STT onProgress callback error", e) }
        }
        val safeOnStatus: (String) -> Unit = { s ->
            try {
                viewModelScope.launch(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(sttStatus = s)
                }
            } catch (e: Exception) { Log.e(TAG, "STT onStatus callback error", e) }
        }

        // ★ v3.7.20: STT 동안 WakeLock+WifiLock 유지(화면 꺼짐 시 유휴 연결 끊김=connection abort 방지)
        //   + 네트워크성 오류는 최대 3회 재시도(clova/whisper는 자체 재시도가 없어 여기서 흡수).
        acquirePipelineLocks()
        try {
            val maxTry = 3
            var lastErr = "알 수 없는 오류"
            for (attempt in 1..maxTry) {
                if (attempt > 1) {
                    updateUiState { it.copy(sttStatus = "$engineLabel STT 재시도 ($attempt/$maxTry)…") }
                    kotlinx.coroutines.delay(if (attempt == 2) 3000L else 8000L)
                }
                val r: Pair<Boolean, String> = try {
                    when (engine) {
                        "clova" -> clovaService.transcribe(
                            audioFile = audioFile, invokeUrl = config.clovaInvokeUrl,
                            secretKey = config.clovaSecretKey, numSpeakers = config.getEffectiveNumSpeakers(),
                            onProgress = safeOnProgress, onStatus = safeOnStatus
                        ).let { Pair(it.success, it.text) }
                        "whisper" -> chatGptService.transcribe(
                            audioFile = audioFile, apiKey = config.chatGptApiKey,
                            numSpeakers = config.getEffectiveNumSpeakers(),
                            onProgress = safeOnProgress, onStatus = safeOnStatus
                        ).let { Pair(it.success, it.text) }
                        else -> geminiService.transcribe(
                            audioFile = audioFile, apiKey = config.geminiApiKey,
                            numSpeakers = config.getEffectiveNumSpeakers(),
                            onProgress = safeOnProgress, onStatus = safeOnStatus
                        ).let { Pair(it.success, it.text) }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "STT execution failed (attempt $attempt): ${e.message}", e)
                    Pair(false, "STT 변환 중 오류: ${e.message?.take(200) ?: "알 수 없는 오류"}")
                }
                if (r.first) {
                    lastSttEngineUsed = if (engine == "gemini" && geminiService.lastSttModel.isNotBlank())
                        "Gemini (${geminiService.lastSttModel})" else engineLabel
                    return r
                }
                lastErr = r.second
                if (!isNetworkError(lastErr)) return r  // 키·형식 등 비네트워크 오류는 즉시 반환(재시도 무의미)
                Log.w(TAG, "STT 네트워크 오류 — 재시도 예정 (attempt $attempt/$maxTry): ${lastErr.take(120)}")
            }
            // ★ v3.7.21: Clova/Whisper 재시도 모두 실패 시 — Gemini STT로 자동 폴백.
            //   Gemini는 10분 청크로 전사(요청 하나가 짧음)해 '긴 유휴 연결' 취약성을 우회 → 긴 파일에 강함.
            //   (Clova 동기 STT는 87분 파일을 한 연결로 수십 분 붙잡아 간헐 abort. 수동 재시도 없이 자동 이어받음.)
            // ★ v3.14.2: 기본 엔진이 Gemini 이므로 반대 방향 폴백 추가 — Gemini 모든 시도 실패 시 Clova 가 키가 있으면 이어받음
            if (engine == "gemini" && config.clovaInvokeUrl.isNotBlank() && config.clovaSecretKey.isNotBlank()) {
                Log.w(TAG, "Gemini STT 실패 → CLOVA STT 자동 폴백")
                updateUiState { it.copy(sttStatus = "Gemini 실패 → CLOVA STT로 자동 전환 중…", sttProgress = 0) }
                val cr = try {
                    clovaService.transcribe(
                        audioFile = audioFile, invokeUrl = config.clovaInvokeUrl,
                        secretKey = config.clovaSecretKey, numSpeakers = config.getEffectiveNumSpeakers(),
                        onProgress = safeOnProgress, onStatus = safeOnStatus
                    ).let { Pair(it.success, it.text) }
                } catch (e: Exception) {
                    Log.e(TAG, "CLOVA STT 폴백 실패: ${e.message}", e); Pair(false, e.message ?: "")
                }
                if (cr.first && cr.second.isNotBlank()) {
                    lastSttEngineUsed = "CLOVA Speech (Gemini 실패 → 자동 폴백)"
                    return cr
                }
            }
            if (engine != "gemini" && config.geminiApiKey.isNotBlank()) {
                Log.w(TAG, "$engineLabel STT ${maxTry}회 실패 → Gemini STT 자동 폴백")
                updateUiState { it.copy(
                    sttStatus = "$engineLabel 실패 → Gemini STT로 자동 전환 중(10분 청크)…",
                    sttProgress = 0
                ) }
                val gr = try {
                    geminiService.transcribe(
                        audioFile = audioFile, apiKey = config.geminiApiKey,
                        numSpeakers = config.getEffectiveNumSpeakers(),
                        onProgress = safeOnProgress, onStatus = safeOnStatus
                    ).let { Pair(it.success, it.text) }
                } catch (e: Exception) {
                    Log.e(TAG, "Gemini STT 폴백 실패: ${e.message}", e); Pair(false, e.message ?: "")
                }
                if (gr.first && gr.second.isNotBlank()) {
                    Log.d(TAG, "Gemini STT 폴백 성공")
                    lastSttEngineUsed = "Gemini ($engineLabel 실패 → 자동 폴백)"
                    return gr
                }
                Log.w(TAG, "Gemini STT 폴백도 실패: ${gr.second.take(120)}")
            }
            return Pair(false, "STT 실패 — 네트워크 재시도 ${maxTry}회" +
                (if (engine != "gemini" && config.geminiApiKey.isNotBlank()) " + Gemini 폴백" else "") +
                "까지 모두 끊겼습니다.\n$lastErr\n\n" +
                "👉 안정적인 Wi-Fi에서 화면을 켜둔 채 잠시 후 다시 시도해주세요." +
                (if (config.geminiApiKey.isBlank()) "\n(설정에 Gemini 키를 넣으면 Clova 실패 시 자동으로 Gemini가 이어받습니다.)" else ""))
        } finally {
            releasePipelineLocks()
        }
    }

    private suspend fun runSummary(sttText: String): Pair<Boolean, String> {
        val aiEngine = config.aiEngine
        // ★ v3.11: 통화 요약이면 '전화통화 메모'(phone) 고정 — 설정의 기본 요약방식은 그대로 둔다
        val mode = activeSummaryMode()
        val engineLabel = when (aiEngine) {
            "claude" -> "Claude"
            "chatgpt" -> "GPT-4o"
            else -> "Gemini"
        }
        updateUiState { it.copy(
            summaryStatus = "$engineLabel 요약 시작...",
            summaryProgress = 0
        ) }

        val safeOnProgress: (Int) -> Unit = { p ->
            try {
                viewModelScope.launch(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(summaryProgress = p)
                }
            } catch (e: Exception) { Log.e(TAG, "Summary onProgress callback error", e) }
        }

        // ★ v3.7.24: 요약 단계에도 WakeLock+WifiLock 유지.
        //   기존엔 runStt만 락을 잡고 runSummary는 안 잡아, 요약(수 분 소요) 중 화면이 꺼지면
        //   OS가 유휴 Wi-Fi를 끊어 connection abort → 요약 실패하던 문제(STT v3.7.20과 동일 원인)를 흡수.
        acquirePipelineLocks()
        try {
            // ★ v3.0: 최대 2회 재시도 (타임아웃/네트워크 오류 시)
            val maxRetries = 2
            var lastError: String = ""
            for (attempt in 0..maxRetries) {
                if (attempt > 0) {
                    Log.w(TAG, "Summary retry attempt $attempt / $maxRetries")
                    updateUiState { it.copy(summaryStatus = "$engineLabel 요약 재시도 ($attempt/$maxRetries)...") }
                    kotlinx.coroutines.delay(if (attempt == 1) 3000L else 8000L)  // backoff 3s·8s
                }
                try {
                    val result = when (aiEngine) {
                        "claude" -> {
                            val r = claudeService.summarize(
                                sttText = sttText,
                                apiKey = config.claudeApiKey,
                                summaryMode = mode,
                                customInstruction = extraInstruction(),
                                onProgress = safeOnProgress
                            )
                            Pair(r.success, r.text)
                        }
                        "chatgpt" -> {
                            val r = chatGptService.summarize(
                                sttText = sttText,
                                apiKey = config.chatGptApiKey,
                                summaryMode = mode,
                                customInstruction = extraInstruction(),
                                onProgress = safeOnProgress
                            )
                            Pair(r.success, r.text)
                        }
                        else -> { // gemini
                            val r = geminiService.summarize(
                                sttText = sttText,
                                apiKey = config.geminiApiKey,
                                summaryMode = mode,
                                customInstruction = extraInstruction(),
                                onProgress = safeOnProgress
                            )
                            Pair(r.success, r.text)
                        }
                    }
                    if (result.first) return result  // 성공 시 즉시 반환
                    lastError = result.second
                    // ★ v3.7.24: STT와 동일한 튼튼한 네트워크 오류 판정 사용.
                    //   기존 한글 키워드 리스트는 Claude/GPT의 영문 "connection abort" 오류를 못 잡아
                    //   연결 끊김 시 재시도 없이 즉시 실패하던 문제가 있었음(isNetworkError는 abort/socket/reset 등 포함).
                    if (!isNetworkError(result.second)) {
                        return result  // 키·형식·안전필터 등 비네트워크 오류는 재시도 무의미
                    }
                    Log.w(TAG, "Summary failed (retryable): ${result.second.take(100)}")
                } catch (e: Exception) {
                    Log.e(TAG, "Summary attempt $attempt failed: ${e.message}", e)
                    lastError = "요약 중 오류: ${e.message?.take(200) ?: "알 수 없는 오류"}"
                    if (!isNetworkError(e.message ?: "")) {
                        return Pair(false, lastError)  // 네트워크 오류가 아니면 재시도 안 함
                    }
                }
            }
            return Pair(false, "$lastError\n(${maxRetries}회 재시도 후 실패)")
        } finally {
            releasePipelineLocks()
        }
    }

    // ── V2.0: 재요약 기능 ────────────────────────────────────────

    /**
     * STT 변환파일 목록 가져오기 (요약 저장 디렉토리 내 .md/.txt 파일)
     */
    fun getSttFileList(): List<File> {
        return fileManager.listSummaryFiles(config.summarySaveDir)
    }

    /**
     * STT 변환파일 선택 및 로드
     */
    fun selectSttFile(file: File) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val text = file.readText(Charsets.UTF_8)
                loadedSttFile = file
                updateUiState { it.copy(
                    selectedSttFile = file.name,
                    selectedSttText = text,
                    resummarizeStatus = "파일 로드 완료: ${file.name} (${text.length}자)"
                ) }
            } catch (e: Exception) {
                updateUiState { it.copy(
                    error = "파일 읽기 실패: ${e.message}"
                ) }
            }
        }
    }

    /**
     * URI에서 STT 파일 선택 (파일 선택기 사용 시)
     */
    fun selectSttFileFromUri(uri: Uri) {
        val context = getApplication<MeetingApp>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val inputStream = context.contentResolver.openInputStream(uri) ?: return@launch
                val text = inputStream.bufferedReader(Charsets.UTF_8).readText()
                inputStream.close()
                // 임시 파일로 저장
                val tempFile = File(config.summarySaveDir, "imported_stt_${System.currentTimeMillis()}.txt")
                tempFile.writeText(text, Charsets.UTF_8)
                loadedSttFile = tempFile
                updateUiState { it.copy(
                    selectedSttFile = uri.lastPathSegment ?: "선택된 파일",
                    selectedSttText = text,
                    resummarizeStatus = "파일 로드 완료 (${text.length}자)"
                ) }
            } catch (e: Exception) {
                updateUiState { it.copy(
                    error = "파일 읽기 실패: ${e.message}"
                ) }
            }
        }
    }

    /**
     * 재요약 BottomSheet 표시
     */
    fun showResummarizeSheet() {
        if (_uiState.value.selectedSttText.isBlank()) {
            _uiState.value = _uiState.value.copy(
                error = "STT 변환파일을 먼저 선택해주세요."
            )
            return
        }
        _uiState.value = _uiState.value.copy(showResummarizeSheet = true)
    }

    /**
     * ★ v3.0: 회의록 요약 시작 — STT 텍스트(현재 파이프라인 결과 또는 파일 선택)로 요약 시작
     * 현재 sttText가 있으면 이를 selectedSttText로 복사 후 요약 모드 선택 시트 표시
     */
    fun showResummarizeOptions() {
        val currentSttText = _uiState.value.sttText
        val selectedSttText = _uiState.value.selectedSttText
        // 현재 STT 텍스트가 있으면 그것을 우선 사용
        if (currentSttText.isNotBlank() && selectedSttText.isBlank()) {
            _uiState.value = _uiState.value.copy(selectedSttText = currentSttText)
        }
        if (_uiState.value.selectedSttText.isBlank()) {
            _uiState.value = _uiState.value.copy(
                error = "STT 변환 텍스트가 없습니다.\n먼저 STT 변환을 실행하거나 STT txt 파일을 선택해주세요."
            )
            return
        }
        _uiState.value = _uiState.value.copy(showResummarizeSheet = true)
    }

    fun dismissResummarizeSheet() {
        _uiState.value = _uiState.value.copy(showResummarizeSheet = false)
    }

    /**
     * V2.0: 재요약 실행 — STT 텍스트를 다른 요약방식으로 다시 요약
     * startPipeline()과 달리 STT 단계를 건너뛰고 요약만 실행
     */
    fun startResummarize(summaryMode: String, extraRequest: String = "") {
        val sttText = _uiState.value.selectedSttText
        if (sttText.isBlank()) {
            _uiState.value = _uiState.value.copy(error = "STT 텍스트가 비어 있습니다.")
            return
        }

        // 요약 엔진 키 검증
        val aiEngine = config.aiEngine
        if (aiEngine == "claude" && config.claudeApiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(error = "Claude API 키가 설정되지 않았습니다.")
            return
        }
        if (aiEngine == "chatgpt" && config.chatGptApiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(error = "OpenAI API 키가 설정되지 않았습니다.")
            return
        }
        if (aiEngine == "gemini" && config.geminiApiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(error = "Gemini API 키가 설정되지 않았습니다.")
            return
        }

        _uiState.value = _uiState.value.copy(
            showResummarizeSheet = false,
            isProcessing = true,
            error = null,
            resummarizeProgress = 0,
            resummarizeStatus = "재요약 시작..."
        )

        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            try {
                // 요약방식을 1회성으로 오버라이드하여 실행
                val engineLabel = when (aiEngine) {
                    "claude" -> "Claude"
                    "chatgpt" -> "GPT-4o"
                    else -> "Gemini"
                }
                val modeLabel = when (summaryMode) {
                    "topic" -> "다자간협의"
                    "formal_md" -> "회의록업무"
                    "ir_md" -> "IR미팅"
                    "phone" -> "전화메모"
                    "flow" -> "네트워킹"
                    "lecture_md" -> "강의요약"
                    "conference" -> "컨퍼런스"
                    "org" -> "단체회의"
                    "homily" -> "강론"
                    else -> "주간회의"
                }
                updateUiState { it.copy(
                    resummarizeStatus = "$engineLabel ($modeLabel) 요약 중...",
                    resummarizeProgress = 10
                ) }

                val safeOnProgress: (Int) -> Unit = { p ->
                    try {
                        viewModelScope.launch(Dispatchers.Main) {
                            _uiState.value = _uiState.value.copy(resummarizeProgress = p)
                        }
                    } catch (_: Exception) {}
                }

                // 요약 실행 (선택된 summaryMode로 실행)
                // ★ v3.7.24: 재요약도 WakeLock+WifiLock 유지 + 네트워크 오류 시 최대 3회 재시도
                //   (기존엔 락·재시도 없이 단발 호출 → 화면 꺼지면 connection abort로 그냥 실패)
                var result = Pair(false, "알 수 없는 오류")
                val instruction = extraInstruction(extraRequest)
                acquirePipelineLocks()
                try {
                    val maxTry = 3
                    for (attempt in 1..maxTry) {
                        if (attempt > 1) {
                            updateUiState { it.copy(resummarizeStatus = "$engineLabel ($modeLabel) 재시도 ($attempt/$maxTry)...") }
                            kotlinx.coroutines.delay(if (attempt == 2) 3000L else 8000L)
                        }
                        result = when (aiEngine) {
                            "claude" -> claudeService.summarize(sttText, config.claudeApiKey, summaryMode, customInstruction = instruction, onProgress = safeOnProgress).let { Pair(it.success, it.text) }
                            "chatgpt" -> chatGptService.summarize(sttText, config.chatGptApiKey, summaryMode, customInstruction = instruction, onProgress = safeOnProgress).let { Pair(it.success, it.text) }
                            else -> geminiService.summarize(sttText, config.geminiApiKey, summaryMode, customInstruction = instruction, onProgress = safeOnProgress).let { Pair(it.success, it.text) }
                        }
                        if (result.first) break
                        if (!isNetworkError(result.second)) break  // 비네트워크 오류는 재시도 무의미
                        Log.w(TAG, "재요약 실패(재시도 예정) $attempt/$maxTry: ${result.second.take(120)}")
                    }
                } finally {
                    releasePipelineLocks()
                }

                if (!result.first) {
                    updateUiState { it.copy(
                        isProcessing = false,
                        error = "재요약 실패:\n${result.second}"
                    ) }
                    return@launch
                }

                // Apply speaker map if available
                var summaryText = result.second
                try {
                    val selectedFileName = _uiState.value.selectedSttFile
                    val matchingMeeting = dao.getByFileName(selectedFileName)

                    if (matchingMeeting != null && !matchingMeeting.speakerMap.isNullOrBlank()) {
                        summaryText = applySpeakerMap(summaryText, matchingMeeting.speakerMap!!)
                        Log.d(TAG, "Speaker map applied to resummarize text")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error applying speaker map during resummarize", e)
                    // Continue with original text if speaker map lookup fails
                }

                updateUiState { it.copy(
                    resummarizeProgress = 90,
                    resummarizeStatus = "재요약 완료"
                ) }

                // 알림
                NotificationHelper.notifySummaryComplete(getApplication(), _uiState.value.selectedSttFile)

                // ★ v3.0.7: 재요약 완료 즉시 앱 전용 디렉토리 + SAF + Obsidian에 임시 저장 (데이터 유실 방지)
                // 사용자가 파일명 다이얼로그에서 취소해도 결과가 보존됨
                val tempSummaryFileName = "재요약_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())}"
                try {
                    val summaryDir = config.summarySaveDir
                    val tempSummaryFile = fileManager.saveSummaryText(summaryText, summaryDir, tempSummaryFileName, config.summaryExt)
                    Log.d(TAG, "Resummarize immediate save: ${tempSummaryFile.getOrNull()?.absolutePath}")
                    // SAF에도 즉시 저장
                    val summarySafUriImmediate = config.getSafUriForSummary()
                    if (summarySafUriImmediate.isNotBlank()) {
                        config.writeTextToSafDir(summaryText, summarySafUriImmediate, "${tempSummaryFileName}.${config.summaryExt}")
                        Log.d(TAG, "Resummarize immediate SAF save done")
                    }
                    // Obsidian에도 즉시 저장 (★ v3.4.2: 08_회의록 서브폴더)
                    val obsidianUriImmediate = config.obsidianVaultDir
                    if (obsidianUriImmediate.isNotBlank()) {
                        config.writeTextToSafSubDir(summaryText, obsidianUriImmediate, OBSIDIAN_MEETING_SUBDIR, "${tempSummaryFileName}.md")
                        Log.d(TAG, "Resummarize immediate Obsidian save done")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Resummarize immediate save failed (non-critical)", e)
                }

                // 파일이름 생성 (날짜_원본파일명_요약방식.md)
                val originalName = loadedSttFile?.name ?: "회의록"
                val suggestedName = fileManager.getResummarizeFileName(originalName, summaryMode)

                // pendingResummarize 저장
                pendingSttText = sttText
                pendingSummaryText = summaryText
                pendingAudioFile = null  // 재요약에는 오디오 파일 없음

                updateUiState { it.copy(summaryText = summaryText) }
                val finalName = uniqueName(customTitle().ifEmpty { suggestedName })
                withContext(Dispatchers.Main) { saveResults(finalName) }

            } catch (e: Throwable) {
                Log.e(TAG, "Resummarize error", e)
                updateUiState { it.copy(
                    isProcessing = false,
                    error = "재요약 오류:\n${e.message?.take(300)}"
                ) }
            }
        }
    }

    /**
     * 재요약 관련 상태 초기화
     */
    fun clearResummarize() {
        _uiState.value = _uiState.value.copy(
            selectedSttFile = "",
            selectedSttText = "",
            resummarizeProgress = 0,
            resummarizeStatus = ""
        )
        loadedSttFile = null
    }

    // ── ★ v3.14.0: 🔬 정밀 재변환 ─────────────────────────────────
    //   기획서: 회의녹음요약/docs/기획서_정밀재변환.md (PC v4.1.0 과 동일 흐름·프롬프트)
    //   ① 정밀 STT(음성 있을 때, 5분 구간 + 참고 문맥) → ② 문맥 교정 → ③ 정밀 요약. 엔진은 Gemini 고정.
    //   결과는 {원래이름}_정밀STT / {원래이름}_정밀요약 으로 '새로' 저장(기존 파일 덮어쓰지 않음),
    //   DB 해당 레코드는 새 STT·요약으로 갱신.

    /** 회의 레코드의 원래 이름(오디오 확장자 제거) */
    fun meetingBaseName(meeting: Meeting): String {
        val n = meeting.fileName.ifBlank { "회의록" }
        val ext = n.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("mp3", "m4a", "wav", "aac", "ogg", "flac", "txt", "md")) n.substringBeforeLast('.') else n
    }

    /** 그 회의의 원래 요약 양식 추정 — 파일명 끝의 양식 라벨(FileManager.getModeLabel 등)로 판별, 없으면 설정 기본값 */
    fun guessSummaryMode(meeting: Meeting): String {
        val base = meetingBaseName(meeting)
        val labels = listOf(
            "topic" to listOf("다자간협의", "회의록"),
            "formal_md" to listOf("회의록업무", "업무미팅"),
            "ir_md" to listOf("IR미팅"),
            "phone" to listOf("전화메모", "전화통화메모", "전화통화"),
            "flow" to listOf("네트워킹", "티타임"),
            "lecture_md" to listOf("강의요약"),
            "conference" to listOf("컨퍼런스"),
            "org" to listOf("단체회의"),
            "homily" to listOf("강론"),
            "speaker" to listOf("주간회의")
        )
        // 긴 라벨부터 비교('회의록업무'가 '회의록'보다 먼저 잡히도록)
        val flat = labels.flatMap { (mode, ls) -> ls.map { it to mode } }.sortedByDescending { it.first.length }
        for ((label, mode) in flat) {
            if (base.endsWith("_$label") || base.endsWith("($label)")) return mode
        }
        return config.summaryMode
    }

    /** 이 회의에 정밀 STT용 음성 파일이 있는지 */
    fun hasAudioForPrecise(meeting: Meeting): Boolean =
        meeting.mp3LocalPath.isNotBlank() && File(meeting.mp3LocalPath).let { it.exists() && it.length() > 0 }

    fun clearPreciseResult() {
        _uiState.value = _uiState.value.copy(preciseResult = "", preciseFailed = false)
    }

    fun startPreciseRedo(meeting: Meeting, context: String, useAudio: Boolean, summaryMode: String) {
        if (_uiState.value.isProcessing) {
            _uiState.value = _uiState.value.copy(
                preciseResult = "❌ 다른 작업(STT/요약)이 진행 중입니다. 끝난 뒤 다시 실행해주세요.",
                preciseFailed = true
            )
            return
        }
        val apiKey = config.geminiApiKey
        if (apiKey.isBlank()) {
            _uiState.value = _uiState.value.copy(
                preciseResult = "❌ Gemini API 키가 설정되지 않았습니다.\n정밀 재변환은 Gemini 엔진 고정입니다. 설정 탭에서 Gemini API 키를 입력해주세요.",
                preciseFailed = true
            )
            return
        }
        val audioFile = if (useAudio && hasAudioForPrecise(meeting)) File(meeting.mp3LocalPath) else null

        _uiState.value = _uiState.value.copy(
            isProcessing = true,          // MainActivity 가 관찰 → 처리 중 화면 꺼짐 방지 자동 적용
            preciseRunning = true,
            preciseStatus = "🔬 정밀 재변환 시작...",
            preciseProgress = 0,
            preciseResult = "",
            preciseFailed = false
        )

        val setStatus: (String) -> Unit = { s ->
            viewModelScope.launch(Dispatchers.Main) { _uiState.value = _uiState.value.copy(preciseStatus = s) }
        }
        // 전체 진행률: ① 0~40 / ② 40~75 / ③ 75~95 / 저장 95~100 (음성 없으면 ② 0~60, ③ 60~95)
        fun progressIn(from: Int, to: Int): (Int) -> Unit = { p ->
            viewModelScope.launch(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(preciseProgress = from + (to - from) * p.coerceIn(0, 100) / 100)
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            acquirePipelineLocks()
            try {
                // ── ① 정밀 STT (또는 기존 STT 사용) ──
                val baseStt: String
                val sttSourceLabel: String
                if (audioFile != null) {
                    val r = geminiService.transcribePrecise(
                        audioFile = audioFile, apiKey = apiKey, context = context,
                        numSpeakers = config.getEffectiveNumSpeakers(),
                        onProgress = progressIn(0, 40), onStatus = setStatus
                    )
                    if (!r.success) throw GeminiService.PreciseStepException("① 정밀 STT 실패\n${r.text}")
                    baseStt = r.text
                    sttSourceLabel = "Gemini 정밀 STT(5분 구간)"
                } else {
                    var existing = meeting.sttText
                    if (existing.isBlank() && meeting.sttLocalPath.isNotBlank()) {
                        existing = runCatching { File(meeting.sttLocalPath).readText(Charsets.UTF_8) }.getOrDefault("")
                    }
                    if (existing.isBlank()) {
                        throw GeminiService.PreciseStepException(
                            "음성 파일도, 기존 STT 텍스트도 없어 정밀 재변환을 할 수 없습니다.")
                    }
                    baseStt = existing
                    sttSourceLabel = "기존 STT"
                    setStatus("음성 없이 기존 STT를 교정합니다...")
                }

                // ── ② 문맥 교정 ──
                val corrected = geminiService.correctTranscript(
                    sttText = baseStt, apiKey = apiKey, context = context,
                    onProgress = if (audioFile != null) progressIn(40, 75) else progressIn(0, 60),
                    onStatus = setStatus
                )

                // ── ③ 정밀 요약 (기존 양식 템플릿 + 정밀 요약 지시) ──
                val modeLabel = fileManager.getModeLabel(summaryMode)
                val instruction = geminiService.preciseSummaryInstruction(context)
                var summary: Pair<Boolean, String> = Pair(false, "알 수 없는 오류")
                val maxTry = 3
                for (attempt in 1..maxTry) {
                    setStatus("③ 정밀 요약 중 ($modeLabel)..." + if (attempt > 1) " (재시도 ${attempt - 1})" else "")
                    if (attempt > 1) kotlinx.coroutines.delay(if (attempt == 2) 3000L else 8000L)
                    summary = geminiService.summarize(
                        sttText = corrected, apiKey = apiKey, summaryMode = summaryMode,
                        customInstruction = instruction,
                        onProgress = if (audioFile != null) progressIn(75, 95) else progressIn(60, 95),
                        precise = true
                    ).let { Pair(it.success, it.text) }
                    if (summary.first) break
                    if (!isNetworkError(summary.second)) break
                }
                if (!summary.first) throw GeminiService.PreciseStepException("③ 정밀 요약 실패\n${summary.second}")

                var summaryText = summary.second
                val hasCheckSection = summaryText.contains("📌 확인 필요")
                if (!meeting.speakerMap.isNullOrBlank()) {
                    summaryText = applySpeakerMap(summaryText, meeting.speakerMap)
                }
                summaryText += "\n\n---\n*STT 엔진: $sttSourceLabel + Gemini 문맥 교정 (🔬 정밀 재변환)*"

                // ── 저장 (새 이름, 기존 파일 보존) ──
                setStatus("💾 저장 중...")
                val base = meetingBaseName(meeting)
                val sttName = "${base}_정밀STT"
                val sumName = "${base}_정밀요약"

                val sttFile = fileManager.saveSttText(corrected, config.sttSaveDir, sttName, config.sttExt)
                val sumFile = fileManager.saveSummaryText(summaryText, config.summarySaveDir, sumName, config.summaryExt)
                if (sttFile.isFailure || sumFile.isFailure) {
                    throw GeminiService.PreciseStepException("로컬 저장 실패: " +
                        listOfNotNull(sttFile.exceptionOrNull()?.message, sumFile.exceptionOrNull()?.message).joinToString(" / "))
                }

                val results = mutableListOf("✅로컬")
                val sttSafUri = config.getSafUriForStt()
                if (sttSafUri.isNotBlank()) {
                    results.add(if (config.writeTextToSafDir(corrected, sttSafUri, "$sttName.${config.sttExt}") != null) "✅STT폴더" else "❌STT폴더(권한 만료?)")
                }
                val sumSafUri = config.getSafUriForSummary()
                if (sumSafUri.isNotBlank()) {
                    results.add(if (config.writeTextToSafDir(summaryText, sumSafUri, "$sumName.${config.summaryExt}") != null) "✅회의록폴더" else "❌회의록폴더(권한 만료?)")
                }
                val obsidianUri = config.obsidianVaultDir
                if (obsidianUri.isNotBlank()) {
                    val ok = try {
                        config.writeTextToSafSubDir(summaryText, obsidianUri, OBSIDIAN_MEETING_SUBDIR, "$sumName.md") != null
                    } catch (e: Exception) { Log.e(TAG, "정밀 요약 Obsidian 저장 실패", e); false }
                    results.add(if (ok) "✅Obsidian" else "❌Obsidian(권한 만료?)")
                }
                if (config.driveAutoUpload) {
                    try {
                        val drive = GoogleDriveService(getApplication())
                        val txtFolderId = config.driveTxtFolderId
                        if (!drive.initFromLastAccount()) {
                            results.add("❌Drive(미연결: ${drive.diagnoseConnection() ?: "원인 미상"})")
                        } else if (txtFolderId.isBlank()) {
                            results.add("⚠️Drive(폴더 미설정)")
                        } else {
                            val up = drive.uploadMeetingFiles(null, sttFile.getOrNull(), sumFile.getOrNull(), "", txtFolderId)
                            results.add("Drive(" + up.entries.joinToString(" ") { (k, v) -> if (v.success) "✅$k" else "❌$k" } + ")")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "정밀 재변환 Drive 업로드 실패", e)
                        results.add("❌Drive(${e.message?.take(60)})")
                    }
                }

                // DB 갱신 — 목록 항목이 새 STT·요약을 보여주도록 (오디오 경로는 유지)
                dao.updateFilePaths(meeting.id, meeting.mp3LocalPath,
                    sttFile.getOrNull()?.absolutePath ?: meeting.sttLocalPath,
                    sumFile.getOrNull()?.absolutePath ?: meeting.summaryLocalPath)
                dao.updateSummary(meeting.id, corrected, summaryText, sumFile.getOrNull()?.absolutePath ?: "")

                NotificationHelper.notifySummaryComplete(getApplication(), sumName)
                updateUiState { it.copy(
                    isProcessing = false, preciseRunning = false, preciseProgress = 100,
                    preciseStatus = "",
                    preciseResult = "🔬 정밀 재변환 완료 — $sumName\n" +
                        "STT: $sttSourceLabel → 문맥 교정 / 양식: $modeLabel\n" +
                        "저장: ${results.joinToString(" ")}" +
                        (if (hasCheckSection) "" else "\n⚠️ 요약에 「📌 확인 필요」 섹션이 없습니다 — 모델이 지시를 따르지 않았을 수 있으니 내용을 직접 확인해주세요."),
                    preciseFailed = results.any { r -> r.startsWith("❌") } || !hasCheckSection
                ) }
            } catch (e: Throwable) {
                Log.e(TAG, "정밀 재변환 실패", e)
                updateUiState { it.copy(
                    isProcessing = false, preciseRunning = false, preciseStatus = "",
                    preciseResult = "❌ 정밀 재변환 실패 — 기존 STT·회의록은 그대로입니다.\n${e.message?.take(400) ?: e.javaClass.simpleName}",
                    preciseFailed = true
                ) }
            } finally {
                releasePipelineLocks()
            }
        }
    }

    fun setRecordingMode(mode: RecordingMode) {
        _uiState.value = _uiState.value.copy(recordingMode = mode)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    /**
     * 이전 크래시 로그가 있으면 앱 실행 시 에러 다이얼로그로 표시
     * 표시 후 로그 파일을 삭제하여 다음 실행 시 중복 표시 방지
     */
    private fun checkPreviousCrashLog() {
        try {
            val app = getApplication<MeetingApp>()
            val logDir = app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS) ?: app.filesDir
            val logFile = File(logDir, "crash_log.txt")
            if (logFile.exists() && logFile.length() > 0) {
                // 앞부분(예외 종류 + 메시지)을 먼저 표시
                val logContent = logFile.readText().take(3000)
                _uiState.value = _uiState.value.copy(
                    error = "⚠️ 이전 실행에서 크래시가 발생했습니다.\n\n$logContent"
                )
                logFile.delete()
                Log.w(TAG, "Previous crash log displayed and deleted")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to check crash log", e)
        }
    }

    /**
     * Apply speaker map to summary text by replacing speaker labels with mapped names
     * Handles patterns like [화자1], 화자1:, 화자1 → mapped name
     */
    private fun applySpeakerMap(text: String, speakerMapJson: String): String {
        return try {
            val json = JSONObject(speakerMapJson)
            var result = text
            json.keys().forEach { key ->
                val name = json.getString(key)
                // Replace patterns: [화자1] → [김대표], 화자1: → 김대표:, 화자1  → 김대표
                result = result.replace("[$key]", "[$name]")
                    .replace("$key:", "$name:")
                    .replace("$key ", "$name ")
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Failed to apply speaker map", e)
            text  // Return original text if parsing fails
        }
    }

    /**
     * 음성메모 파이프라인:
     * 1) 녹음 정지 즉시 → 메모녹음_YYYYMMDD_HHmmss.mp3 (saveRecordingImmediately에서 처리)
     * 2) STT → 메모녹음_YYYYMMDD.txt (sttSaveDir + SAF)
     * 3) 요약(2~3문장) → 메모녹음_YYYYMMDD.md (summarySaveDir + SAF + Obsidian)
     * 파일명 다이얼로그 없음 — 자동 저장
     */
    private suspend fun runVoiceMemo(audioFile: File, presetStt: String? = null) {
        try {
            // Step 1: STT
            // ★ v3.7.9: presetStt 가 있으면(요약 단계 실패 후 재개) STT를 재변환하지 않고 재사용한다.
            val sttText: String
            if (!presetStt.isNullOrBlank()) {
                sttText = presetStt
                updateUiState { it.copy(sttText = sttText, sttStatus = "STT 재사용(이전 변환 결과)") }
            } else {
                // ★ v3.7.9: 일시적 오류(네트워크/429/타임아웃)로 전체 파이프라인이 죽지 않도록 STT를 재시도.
                //   (Gemini는 내부 청크 재시도가 있으나, 최상위 하드 실패는 여기서 한 번 더 흡수)
                var sttText0 = ""
                var sttErr = ""
                var sttOk = false
                val maxTry = 3
                for (attempt in 1..maxTry) {
                    updateUiState { it.copy(sttStatus = if (attempt == 1) "STT 변환 중..." else "STT 재시도 ($attempt/$maxTry)...") }
                    if (attempt > 1) kotlinx.coroutines.delay(if (attempt == 2) 2000L else 5000L)
                    val r = runStt(audioFile)
                    if (r.first && r.second.isNotBlank()) { sttOk = true; sttText0 = r.second; break }
                    sttErr = r.second
                    Log.w(TAG, "VoiceMemo STT 시도 $attempt/$maxTry 실패: ${sttErr.take(160)}")
                }
                if (!sttOk) {
                    // 하드 실패 — 녹음(m4a)·목록 등록은 이미 완료된 상태이므로 데이터 손실 없음.
                    //   같은 녹음으로 즉시 이어서 재시도할 수 있도록 resume 컨텍스트를 남기고 깔끔히 중단.
                    resumableVoiceMemoAudio = audioFile
                    resumableVoiceMemoStt = null
                    updateUiState { it.copy(
                        isProcessing = false,
                        voiceMemoResumeFile = audioFile.absolutePath,
                        error = "STT 변환에 실패했습니다.\n(녹음 파일은 안전하게 저장되었고 회의 목록에 등록되어 있음)\n\n$sttErr\n\n👉 네트워크·API 키를 확인한 뒤 '🔁 STT부터 다시 시도'를 누르면 이 녹음으로 이어서 진행합니다."
                    ) }
                    return
                }
                sttText = sttText0
                updateUiState { it.copy(sttText = sttText, sttStatus = "STT 완료") }
            }

            // Step 2: 2~3문장 간단 요약 (voice_memo 모드)
            updateUiState { it.copy(summaryStatus = "요약 중...") }
            val aiEngine = config.aiEngine
            val safeOnProgress: (Int) -> Unit = { p ->
                viewModelScope.launch(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(summaryProgress = p)
                }
            }
            // ★ v3.7.9: 요약도 일시 오류 대비 재시도. 실패해도 STT는 보존했으므로 재개 시 재-STT 없이 요약부터.
            var rawSummary = ""
            var sumErr = ""
            var sumOk = false
            val sumMaxTry = 3
            // ★ v3.7.24: 음성메모 요약 중에도 WakeLock+WifiLock 유지(화면 꺼짐 시 connection abort 방지)
            acquirePipelineLocks()
            try {
                for (attempt in 1..sumMaxTry) {
                    updateUiState { it.copy(summaryStatus = if (attempt == 1) "요약 중..." else "요약 재시도 ($attempt/$sumMaxTry)...") }
                    if (attempt > 1) kotlinx.coroutines.delay(if (attempt == 2) 3000L else 8000L)
                    val r = when {
                        aiEngine == "claude" && config.claudeApiKey.isNotBlank() ->
                            claudeService.summarize(sttText, config.claudeApiKey, "voice_memo", onProgress = safeOnProgress)
                                .let { Pair(it.success, it.text) }
                        config.geminiApiKey.isNotBlank() ->
                            geminiService.summarize(sttText, config.geminiApiKey, "voice_memo", onProgress = safeOnProgress)
                                .let { Pair(it.success, it.text) }
                        else ->
                            claudeService.summarize(sttText, config.claudeApiKey, "voice_memo", onProgress = safeOnProgress)
                                .let { Pair(it.success, it.text) }
                    }
                    if (r.first && r.second.isNotBlank()) { sumOk = true; rawSummary = r.second; break }
                    sumErr = r.second
                    Log.w(TAG, "VoiceMemo 요약 시도 $attempt/$sumMaxTry 실패: ${sumErr.take(160)}")
                    if (!isNetworkError(sumErr)) break  // 비네트워크 오류는 재시도 무의미
                }
            } finally {
                releasePipelineLocks()
            }
            if (!sumOk) {
                // STT는 성공했으므로 재개 시 STT를 건너뛰고 요약부터 — 재변환 비용·시간 절약.
                resumableVoiceMemoAudio = audioFile
                resumableVoiceMemoStt = sttText
                updateUiState { it.copy(
                    isProcessing = false,
                    voiceMemoResumeFile = audioFile.absolutePath,
                    error = "AI 요약에 실패했습니다.\n(STT 변환은 완료되어 보존됨)\n\n$sumErr\n\n👉 '🔁 다시 시도'를 누르면 STT 재변환 없이 요약부터 이어서 진행합니다."
                ) }
                return
            }

            // ★ v3.7: 음성 메모 JSON(요약 + 날짜별 액션 아이템) 파싱
            val (parsedSummary, parsedItems) = parseVoiceMemoJson(rawSummary)
            // 액션 아이템이 있으면 그것을, 없으면 요약(또는 원문 첫 줄)을 날짜 없는 단일 항목으로 폴백
            val items: List<MemoItem> = when {
                parsedItems.isNotEmpty() -> parsedItems
                parsedSummary.isNotBlank() -> listOf(MemoItem(null, parsedSummary))
                else -> listOf(MemoItem(null,
                    rawSummary.trim().lines().firstOrNull { it.isNotBlank() }?.trim() ?: "음성 메모"))
            }
            // 사람이 읽는 요약 본문(## 요약 / UI 표시용)
            val summaryDisplay = items.joinToString("\n") { renderMemoItemLine(it) }
            updateUiState { it.copy(summaryText = summaryDisplay, summaryStatus = "요약 완료") }

            // Step 3: 파일 저장
            // ⚠️ 파일명 규칙: 음성메모_YYYYMMDD_HHmmss
            // → Obsidian 자동화 voice_memo_inject 의 정규식과 매칭 (^(?:음성메모|요약|회의록\d*|voice_memo)_\d{8}_\d{6}$)
            //   및 inbox_router 의 VOICE_MEMO_PREFIX_RE 와도 매칭됨
            val dateStr = SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(Date())
            val baseName = "음성메모_$dateStr"
            val created = SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.KOREAN).format(Date())

            // STT → 음성메모_YYYYMMDD_HHmmss.txt
            var sttSavedPath = ""
            try {
                val sttResult2 = fileManager.saveSttText(sttText, config.sttSaveDir, baseName, config.sttExt)
                sttSavedPath = sttResult2.getOrNull()?.absolutePath ?: ""
                val sttSafUri = config.getSafUriForStt()
                if (sttSafUri.isNotBlank()) {
                    config.writeTextToSafDir(sttText, sttSafUri, "${baseName}.${config.sttExt}")
                }
                Log.d(TAG, "VoiceMemo STT saved: $sttSavedPath")
            } catch (e: Exception) {
                Log.e(TAG, "VoiceMemo STT save failed", e)
            }

            // 요약 → .md (frontmatter[action_items] + 요약 + STT 원문)
            //  summaryItems = ## 요약(사람이 읽는 전체 기록), routeItems = 자동화가 라우팅할 항목(frontmatter)
            //  자동화 voice_memo_inject 가 frontmatter action_items 의 date 로 날짜별 라우팅
            fun buildMemoMd(summaryItems: List<MemoItem>, routeItems: List<MemoItem>): String = buildString {
                appendLine("---")
                appendLine("created: $created")
                appendLine("type: voice_memo")
                appendLine(yamlActionItems(routeItems))
                appendLine("---")
                appendLine()
                appendLine("## 요약")
                appendLine(summaryItems.joinToString("\n") { renderMemoItemLine(it) })
                appendLine()
                appendLine("## STT 원문")
                append(sttText.trim())
            }
            val mdContent = buildMemoMd(items, items)  // 로컬 전체 보관본 (전 항목)
            // ★ v3.9.0: Drive 릴레이용 업로드 본문 — vault 저장본(자동화 대상 frontmatter)과 동일하게.
            //  obsidian 미설정 시엔 전체 보관본으로 폴백.
            var driveMemoMd = mdContent

            var summarySavedPath = ""
            try {
                val summaryDir = config.summarySaveDir
                summaryDir.mkdirs()
                val mdFile = File(summaryDir, "${baseName}.md")
                mdFile.writeText(mdContent, Charsets.UTF_8)
                summarySavedPath = mdFile.absolutePath
                val summarySafUri = config.getSafUriForSummary()
                if (summarySafUri.isNotBlank()) {
                    config.writeTextToSafDir(mdContent, summarySafUri, "${baseName}.md")
                }
                Log.d(TAG, "VoiceMemo summary saved: $summarySavedPath")
            } catch (e: Exception) {
                Log.e(TAG, "VoiceMemo summary save failed", e)
            }

            // ★ v3.7.1: Obsidian 저장 — 날짜 인식 라우팅 + 메모 본문을 vault에 두어 위키링크 연결
            //  - 메모 본문(.md)은 항상 vault 06_Resources/음성메모/ 에 저장 → 데일리노트에서 [[링크]]로 참조
            //  - 날짜 없음 / 오늘 항목: 당일 데일리노트가 있으면 즉시 오늘 ## ✅ Action Items 주입(링크 포함)
            //  - 나머지(미래·과거 날짜 항목, 또는 당일 노트 없을 때): frontmatter action_items 로 남겨
            //    자동화 voice_memo_inject 가 날짜대로 라우팅. 즉시 주입분은 frontmatter에서 제외해 중복 방지
            val obsidianUri = config.obsidianVaultDir
            var savedToDailyNote = false
            val obsidianSaved: String? = if (obsidianUri.isNotBlank()) {
                try {
                    val todayYmd = SimpleDateFormat("yyyyMMdd", java.util.Locale.getDefault()).format(Date())
                    val todayIso = SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(Date())
                    val dailyName = "daily_$todayYmd.md"
                    val dailyContent = config.readTextFromSafSubDir(obsidianUri, "01_Daily", dailyName)
                    val memoLink = "[[$VOICE_MEMO_VAULT_DIR/$baseName]]"

                    val todayOrNull = items.filter { it.date == null || it.date == todayIso }
                    val otherDated = items.filter { it.date != null && it.date != todayIso }

                    // 즉시 주입(당일 노트 존재) 시 자동화 대상은 otherDated 뿐, 아니면 전 항목
                    val itemsForAutomation: List<MemoItem>
                    if (dailyContent != null && todayOrNull.isNotEmpty()) {
                        val updated = injectIntoDailyNoteActionItems(dailyContent, baseName, todayOrNull, memoLink)
                        val res = config.writeTextToSafSubDir(updated, obsidianUri, "01_Daily", dailyName)
                        savedToDailyNote = res != null
                        itemsForAutomation = otherDated
                        Log.d(TAG, "VoiceMemo → 오늘 데일리노트 주입 ${todayOrNull.size}건 (success=$savedToDailyNote)")
                    } else {
                        itemsForAutomation = items
                        Log.d(TAG, "당일 노트 없음 → 전 항목 자동화 라우팅 대상")
                    }

                    // 메모 본문을 vault 06_Resources/음성메모/ 에 저장 (요약=전 항목, frontmatter=자동화 대상만)
                    val vaultMd = buildMemoMd(items, itemsForAutomation)
                    driveMemoMd = vaultMd  // ★ v3.9.0: Drive 릴레이도 vault 저장본과 동일 본문 사용
                    val res = config.writeTextToSafSubDir(vaultMd, obsidianUri, VOICE_MEMO_VAULT_DIR, "${baseName}.md")
                    if (res != null || savedToDailyNote) "ok" else null
                } catch (e: Exception) {
                    Log.e(TAG, "VoiceMemo Obsidian save failed", e); null
                }
            } else null

            // ★ v3.9.0: 음성메모 요약본을 Drive 전용 폴더(Obsidian_VoiceMemos)에 추가 업로드.
            //  PC 자동화 voice_memo_pull 이 30분마다 폴링해 모바일 Obsidian 을 켜지 않아도 PC vault 로 릴레이.
            //  로컬 vault 저장(위)과 별개의 '추가' 경로 — 실패해도 기존 흐름(Obsidian Sync)은 그대로 보존.
            if (config.driveAutoUpload) {
                try {
                    val driveService = GoogleDriveService(getApplication())
                    if (driveService.initFromLastAccount()) {
                        var folderId = config.driveVoiceMemoFolderId
                        if (folderId.isBlank()) {
                            val ensured = driveService.ensureFolder("Obsidian_VoiceMemos")
                            if (ensured.success && ensured.id.isNotBlank()) {
                                folderId = ensured.id
                                config.driveVoiceMemoFolderId = folderId
                            }
                        }
                        if (folderId.isNotBlank()) {
                            val tmp = File(getApplication<MeetingApp>().cacheDir, "${baseName}.md")
                            tmp.writeText(driveMemoMd, Charsets.UTF_8)
                            val up = driveService.uploadFile(tmp, folderId)
                            tmp.delete()
                            Log.d(TAG, "VoiceMemo Drive relay: success=${up.success} ${up.message}")
                        } else {
                            Log.w(TAG, "VoiceMemo Drive relay: 폴더 확보 실패 — 스킵(로컬 vault 저장은 유지)")
                        }
                    } else {
                        Log.d(TAG, "VoiceMemo Drive relay: Drive 미연결 — 스킵(로컬 vault 저장은 유지)")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "VoiceMemo Drive relay upload failed (non-critical)", e)
                }
            }

            // DB 저장: 녹음 정지 시 이미 insert된 레코드를 update, 없으면 새로 insert
            val audioSaved = savedRecordingFile
            val mp3Path = audioSaved?.absolutePath ?: audioFile.absolutePath
            try {
                val memoId = pendingVoiceMemoId
                if (memoId > 0L) {
                    // 기존 레코드 update (STT + 요약 + 파일경로 + 파일명 갱신)
                    dao.updateSummary(memoId.toInt(), sttText, summaryDisplay, summarySavedPath)
                    dao.updateFilePaths(memoId.toInt(), mp3Path, sttSavedPath, summarySavedPath)
                    dao.updateFileName(memoId.toInt(), "${baseName}.md")
                    Log.d(TAG, "VoiceMemo DB updated: id=$memoId → ${baseName}.md")
                } else {
                    // 예비 insert가 없었던 경우 (외부 파일 선택 등) — 새로 insert
                    dao.insert(Meeting(
                        createdAt = created,
                        fileName = "${baseName}.md",
                        mp3LocalPath = mp3Path,
                        sttLocalPath = sttSavedPath,
                        summaryLocalPath = summarySavedPath,
                        sttText = sttText,
                        summaryText = summaryDisplay,
                        fileSizeMb = (audioSaved ?: audioFile).length() / (1024.0 * 1024.0)
                    ))
                    Log.d(TAG, "VoiceMemo inserted into DB: ${baseName}.md")
                }
            } catch (e: Exception) {
                Log.e(TAG, "VoiceMemo DB save failed", e)
            } finally {
                pendingVoiceMemoId = -1L
            }

            val status = buildString {
                append("✅ 음성메모 저장 완료")
                append("\n📝 ${baseName}.${config.sttExt} / 📋 ${baseName}.md")
                if (obsidianSaved != null) {
                    append(if (savedToDailyNote) "\n📓 데일리 노트 Action Items 주입 완료"
                           else "\n📓 Obsidian voice_memos 저장 완료")
                }
            }
            // ★ v3.7.9: 정상 완료 — 재처리(resume) 컨텍스트 해제
            resumableVoiceMemoAudio = null
            resumableVoiceMemoStt = null
            updateUiState { it.copy(isProcessing = false, saveStatus = status, voiceMemoResumeFile = "") }
            NotificationHelper.notifySummaryComplete(getApplication(), "${baseName}.md")
            Log.d(TAG, "VoiceMemo complete: $baseName")

        } catch (e: Throwable) {
            Log.e(TAG, "VoiceMemo pipeline error", e)
            // ★ v3.7.9: 예기치 못한 오류도 같은 녹음으로 재시도 가능하게 — 녹음 자체는 이미 저장됨
            resumableVoiceMemoAudio = audioFile
            updateUiState { it.copy(
                isProcessing = false,
                voiceMemoResumeFile = audioFile.absolutePath,
                error = "음성메모 처리 중 오류가 발생했습니다.\n(녹음 파일은 저장됨)\n\n${e.message?.take(300)}\n\n👉 '🔁 다시 시도'를 누르면 이 녹음으로 이어서 진행합니다."
            ) }
        }
    }

    /**
     * ★ v3.7.9: 음성메모 파이프라인이 STT/요약에서 실패해 중단됐을 때, 같은 녹음으로 이어서 재처리한다.
     *   - resumableVoiceMemoStt 가 있으면(요약 단계 실패) STT를 건너뛰고 요약부터 재개
     *   - 없으면(STT 단계 실패) STT부터 재개
     */
    fun resumeVoiceMemo() {
        val audio = resumableVoiceMemoAudio
        if (audio == null || !audio.exists()) {
            _uiState.value = _uiState.value.copy(
                voiceMemoResumeFile = "",
                error = "다시 시도할 녹음 파일을 찾을 수 없습니다.\n회의 목록에서 해당 녹음을 선택해 수동으로 STT·요약을 실행해주세요."
            )
            return
        }
        val preset = resumableVoiceMemoStt
        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            updateUiState { it.copy(isProcessing = true, error = null, voiceMemoResumeFile = "") }
            Log.d(TAG, "VoiceMemo resume — file=${audio.name}, presetStt=${preset != null}")
            runVoiceMemo(audio, preset)
        }
    }

    /**
     * ★ v3.7: 음성 메모 액션 아이템(날짜 + 할 일).
     * date 는 절대 날짜(YYYY-MM-DD) 또는 null(날짜 없음).
     */
    private data class MemoItem(val date: String?, val text: String)

    /**
     * ★ v3.7: 음성 메모 요약 AI 응답(JSON)을 파싱한다.
     * 반환: Pair(summary, action_items). 파싱 실패 시 ("", emptyList()).
     */
    private fun parseVoiceMemoJson(raw: String): Pair<String, List<MemoItem>> {
        return try {
            // 코드펜스/잡텍스트 방어 — 첫 '{' ~ 마지막 '}' 만 추출
            val s = raw.indexOf('{')
            val e = raw.lastIndexOf('}')
            if (s < 0 || e <= s) return Pair("", emptyList())
            val obj = JSONObject(raw.substring(s, e + 1))
            val summary = obj.optString("summary", "").trim()
            val list = mutableListOf<MemoItem>()
            val arr = obj.optJSONArray("action_items")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val text = o.optString("text", "").trim()
                    if (text.isEmpty()) continue
                    var date: String? = o.optString("date", "").trim()
                    // null/빈값/형식불일치는 날짜 없음 처리
                    if (date.isNullOrEmpty() || date.equals("null", ignoreCase = true)
                        || !Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(date)) {
                        date = null
                    }
                    list.add(MemoItem(date, text))
                }
            }
            Pair(summary, list)
        } catch (ex: Exception) {
            Log.w(TAG, "voice memo JSON parse failed: ${ex.message}")
            Pair("", emptyList())
        }
    }

    /** 사람이 읽는 요약/데일리노트 표시용 한 줄 렌더 */
    private fun renderMemoItemLine(item: MemoItem): String =
        if (item.date != null) "- 📅 ${item.date} — ${item.text}" else "- ${item.text}"

    /** frontmatter action_items YAML 블록 생성 (text 는 따옴표·역슬래시 이스케이프) */
    private fun yamlActionItems(items: List<MemoItem>): String {
        if (items.isEmpty()) return "action_items: []"
        val sb = StringBuilder("action_items:\n")
        for (it in items) {
            val d = if (it.date != null) "\"${it.date}\"" else "null"
            val t = it.text.replace("\\", "\\\\").replace("\"", "\\\"")
            sb.append("  - date: $d\n")
            sb.append("    text: \"$t\"\n")
        }
        return sb.toString().trimEnd()
    }

    /**
     * ★ v3.7.1: 데일리 노트의 `## ✅ Action Items` 섹션에 음성메모 액션 아이템(들)을 주입한다.
     * - 형식: `- 🔜 음성메모 : {할 일} [[메모링크]]` (자동화 주입 형식과 통일)
     * - 항목 단위 마커(`<!-- 🤖 from-mobile-voicememo | baseName#i -->`)로 멱등 보장
     * - 섹션 헤더 바로 다음에 삽입. 섹션이 없으면 문서 끝에 새로 만들어 추가
     */
    private fun injectIntoDailyNoteActionItems(
        content: String, baseName: String, items: List<MemoItem>, memoLink: String
    ): String {
        val blocks = mutableListOf<String>()
        items.forEachIndexed { i, item ->
            val marker = "<!-- 🤖 from-mobile-voicememo | $baseName#$i -->"
            if (content.contains(marker)) return@forEachIndexed  // 이미 주입됨
            blocks.add("- 🔜 음성메모 : ${item.text} $memoLink $marker")
        }
        if (blocks.isEmpty()) return content

        val lines = content.split("\n").toMutableList()
        val headerIdx = lines.indexOfFirst { it.trimStart().startsWith("## ") && it.contains("Action Items") }
        return if (headerIdx < 0) {
            content.trimEnd() + "\n\n## ✅ Action Items\n" + blocks.joinToString("\n") + "\n"
        } else {
            lines.addAll(headerIdx + 1, blocks)
            lines.joinToString("\n")
        }
    }

    override fun onCleared() {
        try {
            getApplication<MeetingApp>().unregisterReceiver(notificationActionReceiver)
        } catch (_: Exception) {}
        callManager.release()
        recorderManager.release()
        super.onCleared()
    }
}