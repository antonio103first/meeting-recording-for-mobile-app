# 회의녹음요약 모바일 앱 — 개발 히스토리

**프로젝트:** meeting-recording-mobile
**개발 기간:** 2026-03-19 ~ 2026-03-22
**개발 도구:** Claude AI (Cowork 모드) + Android Studio

---

## Phase 1: 초기 개발 (2026-03-19 ~ 03-20)

### v1.0.0 — 최초 릴리스

PC 버전 회의녹음요약 프로그램(Python/Tkinter)을 Android 네이티브 앱으로 전환하는 프로젝트로 시작.

**구현 내용:**
- Kotlin + Jetpack Compose + Material3 기반 UI 구축
- 3탭 구조: 녹음 / 회의목록 / 설정
- Foreground Service 기반 안정 녹음 (백그라운드 유지)
- CLOVA Speech API 연동 (한국어 STT)
- Gemini API 연동 (AI 요약) — Google AI SDK 사용
- Room Database로 회의 메타데이터 저장
- 5가지 요약 방식 (화자중심, 주제중심, 공식양식 MD/Text, 강의요약)

**첫 빌드 결과:** APK 생성 성공, Galaxy S25에 설치 확인

---

## Phase 2: 크래시 수정 및 안정화 (2026-03-20)

### 1차 수정 — 앱 크래시 수정

**문제:** 변환 시작 버튼 클릭 시 앱 즉시 크래시

**원인 (6건 발견):**
1. API 키 미설정 상태에서 예외 미처리
2. 녹음 서비스 중지 후 `startForegroundService()` 재호출 (Android 12+ 크래시)
3. 코루틴 예외 핸들러 부재
4. ClovaService `response.body?.string()` 이중 호출 → NPE (치명)
5. GeminiService JSON 파싱 시 null 체크 부재
6. STT/요약 콜백에서 예외 전파

**수정:** RecordingViewModel에 CoroutineExceptionHandler 추가, 각 서비스에 null-safe 처리 적용

### 2차 수정 — Gemini API 404 에러

**문제:** Gemini 연결 테스트 시 404 에러

**원인:** Google AI Android SDK가 `v1beta` API를 사용하며, 일부 모델 접근 불가

**5차 시도 끝에 해결:**
- Google AI SDK 완전 제거
- OkHttp + `x-goog-api-key` 헤더로 REST API 직접 호출
- 모델 자동 감지: gemini-2.5-flash → 2.0-flash → 1.5-flash → pro 순서

### 3차 수정 — 4개 에이전트 병렬 분석

4개 에이전트가 동시에 STT 파이프라인, ViewModel 흐름, 매니페스트/권한, UI/Compose를 분석하여 6건의 추가 취약점 발견 및 수정.

주요: Base64 OOM 방지(50MB 제한), `catch(Exception)` → `catch(Throwable)` 변경, `collectAsStateWithLifecycle()` 적용

### 4차 수정 — Android 16 호환성 (Galaxy S25 특화)

**문제:** 파일 저장 실패

**근본 원인:** `Environment.getExternalStoragePublicDirectory()`가 Android 16에서 Scoped Storage 엄격 적용으로 접근 차단됨

**수정:** 저장 경로를 `getExternalFilesDir()` (앱 전용 디렉토리)로 전면 변경 + 글로벌 크래시 핸들러 추가

---

## Phase 3: 빌드 환경 안정화 (2026-03-20)

Android Studio Upgrade Assistant가 AGP 9.1.0으로 자동 업그레이드하여 빌드가 반복적으로 깨지는 문제 발생. 3차례에 걸쳐 버전을 안정화:

**최종 안정 버전:** AGP 8.7.3 / Kotlin 2.0.21 / KSP 2.0.21-1.0.28 / Gradle 8.9

---

## Phase 4: 백그라운드 녹음 및 통화 제어 (2026-03-20)

**추가 기능:**
- `CallManager.kt` — 통화 수신 감지, 녹음 자동 일시정지/통화 종료 후 재개
- 위젯 `widget_recording_info.xml` — 홈스크린 위젯 (녹음 상태 표시)

---

## Phase 5: 신규 기능 일괄 추가 (2026-03-21)

### 5차 수정 — 요약파일 통합 + Google Drive 자동 업로드

**주요 변경:**
- `FileManager.kt`에 `saveCombinedSummary()` 추가 — 회의록요약 + STT원문을 1개 파일로 통합
- `GoogleDriveService.kt` 구현 완료 — Google Sign-In + Drive API 업로드
- `SettingsViewModel.kt` 전면 재작성 — Drive 로그인/로그아웃, 폴더 관리
- `SettingsScreen.kt` 전면 재작성 — Drive 설정 카드 UI

### 6차 수정 — 텍스트 복사, 폴더 하드코딩, 파일이름 다이얼로그

**주요 변경:**
- `SelectionContainer`로 STT/요약/지표 텍스트 영역선택 복사 가능
- Drive 폴더 ID를 `ConfigManager.kt`에 기본값 하드코딩
- 저장 전 파일이름 입력 다이얼로그 — 파이프라인 중단/재개 패턴

### 7차 수정 — 파일 관리 기능

**주요 변경:**
- `MeetingListViewModel.kt` 전면 재작성 — 삭제/이름변경/공유/파일만삭제
- `MeetingListScreen.kt` 전면 재작성 — 액션 메뉴, 파일상태 표시(✅/❌)
- `AndroidManifest.xml`에 FileProvider 추가
- `res/xml/file_paths.xml` 신규 생성

---

## Phase 6: Google Drive 로그인 문제 해결 (2026-03-21 ~ 03-22)

### 문제 상황

Google Drive 로그인이 작동하지 않음 — `google-services.json`의 `oauth_client`가 비어있음

### 원인 추적 과정

1. **google-services 플러그인 누락 발견** — `build.gradle.kts`에 플러그인 추가
2. **google-services.json 미존재** — Firebase Console에서 생성 필요
3. **SHA-1 지문 등록** — `keytool` 명령어로 디버그 키 추출 (Windows PowerShell 경로 문제 해결)
4. **프로젝트 불일치 발견** — Firebase 프로젝트(meeting-recorder-afa0e, 408124928848)와 OAuth가 설정된 GCP 프로젝트(MeetRecordSummary, 673495310643)가 다른 프로젝트
5. **Firebase 프로젝트 삭제됨** — 사용자가 meeting-recorder-afa0e를 실수로 삭제 예약
6. **MeetRecordSummary에서 재설정** — Firebase Console에서 이미 연결된 MeetRecordSummary 프로젝트 확인, SHA-1 지문 등록
7. **oauth_client 확인** — 재다운로드한 google-services.json에 Android OAuth 클라이언트 정상 포함 확인

### 핵심 교훈

- Firebase 프로젝트와 GCP 프로젝트가 1:1 매칭되어야 함
- OAuth 클라이언트는 GCP에서 생성하되, Firebase Android 앱에 SHA-1을 등록해야 google-services.json에 포함됨

---

## Phase 7: UI 개선 및 최종 마무리 (2026-03-22)

### 8차 수정 — 앱 아이콘 변경

- 사용자 제공 커스텀 아이콘 이미지 적용
- Android Adaptive Icon 설정 (foreground + background 분리)
- 5개 해상도(mdpi~xxxhdpi) + Play Store용(512px) 생성

### 9차 수정 — Drive 하위 폴더 탐색 + 설정 메뉴 재배치

- `DriveFolderPickerDialog` 전면 재작성 — Breadcrumb 경로, 하위 폴더 진입, 상위 이동, 현재 폴더 선택
- 설정 메뉴에서 "엔진 설정"을 맨 상단으로 이동

---

## 수정 파일 전체 목록 (누적)

| 파일 | 수정 유형 | 최종 상태 |
|------|-----------|-----------|
| `MeetingApp.kt` | 수정 | 글로벌 크래시 핸들러 |
| `MainActivity.kt` | 수정 | Compose NavHost |
| `service/ClovaService.kt` | 수정 (3회) | body 이중읽기 수정, JSON null-safe |
| `service/GeminiService.kt` | **전면 재작성** | OkHttp REST API, 모델 자동감지 |
| `service/ClaudeService.kt` | 유지 | Anthropic API |
| `service/GoogleDriveService.kt` | 유지 | Drive 업로드/폴더 관리 |
| `service/FileManager.kt` | 수정 | saveCombinedSummary() 추가 |
| `service/RecordingService.kt` | 수정 | Foreground Service 안정화 |
| `service/CallManager.kt` | **신규** | 통화 감지 |
| `data/ConfigManager.kt` | 수정 | Drive 폴더 ID 하드코딩, 저장경로 변경 |
| `data/MeetingDao.kt` | 수정 | updateFileName, updateFilePaths |
| `viewmodel/RecordingViewModel.kt` | 수정 (6회) | 파이프라인 안정화, 통합저장, 파일이름 다이얼로그, Drive 업로드 |
| `viewmodel/SettingsViewModel.kt` | **전면 재작성** | Drive 연동, 하위폴더 탐색 |
| `viewmodel/MeetingListViewModel.kt` | **전면 재작성** | 파일 관리 |
| `ui/screens/RecordingScreen.kt` | 수정 | SelectionContainer, FileNameInputDialog |
| `ui/screens/SettingsScreen.kt` | **전면 재작성** | Drive UI, 폴더 선택, 엔진설정 상단 배치 |
| `ui/screens/MeetingListScreen.kt` | **전면 재작성** | 파일 관리 UI |
| `AndroidManifest.xml` | 수정 | FileProvider, 권한 추가 |
| `build.gradle.kts` (app) | 수정 | 의존성 정리, google-services 플러그인 |
| `build.gradle.kts` (project) | 수정 | AGP/Kotlin/KSP 안정 버전 |
| `gradle.properties` | 수정 | JVM 메모리 설정 |
| `gradle-wrapper.properties` | 수정 | Gradle 8.9 |
| `proguard-rules.pro` | 수정 | 난독화 제외 규칙 |
| `res/xml/file_paths.xml` | **신규** | FileProvider 경로 |
| `res/mipmap-anydpi-v26/` | **신규** | Adaptive Icon XML |
| `res/values/ic_launcher_background.xml` | **신규** | 아이콘 배경색 |
| `res/mipmap-*/ic_launcher*.png` | 교체 | 커스텀 아이콘 |

---

## Phase 8: 음성메모 모드 + 회의목록 즉시 등록 (2026-05-24)

### v3.4 — 녹음 정지 즉시 회의목록 자동 등록

**배경:**
기존에는 녹음 정지 → STT/요약 파이프라인 완료 → 파일명 입력 후에야 회의목록에 등록되었음.
사용자가 녹음만 하고 변환을 나중에 실행하는 패턴에서 목록이 비어있어 파일을 찾을 수 없는 문제 발생.

**문제 (logcat 확인):**
```
saveRecordingImmediately — mode=MEETING, file=REC_20260524_122846.m4a
```
MEETING 모드는 preliminary DB insert가 없어 목록에 미표시 → 수동 "가져오기" 필요

**수정 내용:**

1. **`RecordingViewModel.kt`**
   - `pendingMeetingId: Long = -1L` 필드 추가
   - `saveRecordingImmediately()`: VOICE_MEMO/MEETING 모두 녹음 정지 즉시 `dao.insert()` → 각각 `pendingVoiceMemoId` / `pendingMeetingId`에 ID 저장
   - `confirmFileName()`: `pendingMeetingId > 0`이면 `dao.update*()`으로 기존 레코드 갱신 (update-or-insert 패턴)
   - `cancelFileName()` / `confirmFileName.finally`: `pendingMeetingId = -1L` 리셋

2. **음성메모 파이프라인 (`runVoiceMemo()`)**
   - 별도 경량 파이프라인: 파일명 다이얼로그 없이 자동 저장
   - 파일명 고정: `메모녹음_YYYYMMDD_HHmmss.m4a` (녹음), `메모녹음_YYYYMMDD.txt/.md` (STT/요약)
   - 2~3문장 간단 요약 템플릿 (`SUMMARY_VOICE_MEMO`)
   - Obsidian `00_Inbox/voice_memos/` 자동 저장

3. **`SettingsScreen.kt`**
   - DB 백업 카드에 "🔍 로컬 파일 스캔" 버튼 추가 (`listVm.scanLocalFiles()`)

4. **`MeetingListViewModel.kt`**
   - `scanLocalFiles()`: 앱 전용 오디오 디렉토리 + SAF 오디오 디렉토리 스캔, STT/요약 파일 자동 매핑 후 DB 일괄 등록

**결과:** 녹음 정지 즉시 회의목록에 `REC_YYYYMMDD_HHmmss.m4a` / `메모녹음_YYYYMMDD_HHmmss.m4a` 표시, 파이프라인 완료 후 파일명 자동 업데이트

---

## Phase 4: Obsidian 저장 폴더 정리 (2026-05-29 ~ 05-31)

### v3.4.1 — 음성메모 저장 폴더 회귀 수정 (2026-05-29)

음성메모가 의도와 달리 Obsidian vault 루트에 저장되던 회귀를 수정. `writeTextToSafDir()` → `writeTextToSafSubDir(uri, "00_Inbox/voice_memos", ...)`. 자동화 `voice_memo_inject` 모듈이 정상 픽업하도록 복구.

### v3.4.2 — 회의록 요약본 저장 폴더 수정 (2026-05-31)

**문제:** 회의록 요약본(.md)이 모든 양식에서 Obsidian vault 루트에 저장됨 → vault 최상위가 회의록 파일로 어지럽혀짐.

**수정:** `RecordingViewModel.kt` 의 Obsidian 저장 3개 지점을 모두 `08_회의록/` 서브폴더 저장으로 변경.

1. **`RecordingViewModel.kt`**
   - companion object에 상수 `OBSIDIAN_MEETING_SUBDIR = "08_회의록"` 추가
   - L704 (`runSummary` 즉시 저장), L848 (`confirmFileName` 최종 저장), L1363 (재요약 즉시 저장) 모두 `writeTextToSafDir()` → `writeTextToSafSubDir(uri, OBSIDIAN_MEETING_SUBDIR, ...)`
2. **`build.gradle.kts`** — versionCode 7→8, versionName 3.4.1→3.4.2

**결과:** 7개 양식(주간회의/다자간협의/회의록업무/IR미팅/전화통화메모/네트워킹/강의요약) 요약본이 파일명·양식과 무관하게 항상 `{vault}/08_회의록/` 에 저장됨. 음성메모는 `00_Inbox/voice_memos/` 유지.

---

## 개발 통계

| 항목 | 수치 |
|------|------|
| 총 개발 기간 | 4일 (2026-03-19 ~ 03-22) |
| 수정 차수 | 9차 |
| 수정/신규 파일 | 27개 |
| 전면 재작성 파일 | 7개 |
| 발견 및 수정된 버그 | 18건 이상 |
| 크래시 원인 분석 | 6건 (1~2차), 6건 (3차), 4건 (4차) |
| 외부 API 연동 | 4개 (CLOVA, Gemini, Claude, Google Drive) |

---

*본 문서는 2026-03-22 기준으로 작성되었습니다.*

## v3.14.8 (versionCode 61, 2026-12-29)

- 본당/단체회의를 상임위(조직도 7개 위원회 순 정렬)·단체회의 판단 방식으로 개편, 성당 강론 양식(`homily`) 신설, STT 재요약 추가 요청, 요약 중심 인물 설정(기본 공란), 본당 조직도 설정(인명은 기기에만 저장), STT·회의록 txt/md 선택 (PC v4.1.9와 동일 프롬프트)
- 직원 공유용은 `./gradlew assembleDebug -Pstaff` 로 빌드해 본당·단체회의를 제외 (`BuildConfig.PARISH`)
- 공유용 APK 초기 시드(`assets/seed_config.json`, git 제외) 지원
- 미검증: 실기기 설치·실행

---

## v3.15.0 ~ v3.17.1 (2026-12-30)

v3.17.1 (2026-12-30, PC v4.2.3 동시): **요약설정 카드·파일명 자동 저장·접기·PDF 출력/공유·자동 업데이트 (versionCode 66).** 자동 업데이트는 `util/AppUpdater.kt`+`ui/components/UpdatePrompt.kt`, 채널 ID는 `update_channels.properties`(git 제외), 배포는 `release_mobile.py --upload full|staff`(같거나 낮은 versionCode 거부, 업데이트 APK는 `-Pnoseed`). 직원 빌드(`-Pstaff`)는 중심 인물 기본 공란. **검증**: 에뮬레이터에서 업데이트 알림→다운로드→설치(versionCode 1→65, Play Protect 검사 창 있음), PDF 3쪽 렌더링. 본인용 3.17.0 휴대폰 설치. **미검증**: 실녹음 요약, 실기기 인쇄·카톡 공유.
