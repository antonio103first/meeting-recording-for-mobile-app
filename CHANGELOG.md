# Changelog

모든 주요 변경사항을 이 파일에 기록합니다.

---

## [v3.14.7] — 2026-12-26

### 수정 (Fixed)
- **전체보기 창의 마지막 줄이 가려지는 문제** — 3버튼 내비게이션 폰에서 창 하단이 버튼과 겹쳤음. 다이얼로그 안에서는 인셋이 0으로 읽혀, 창 바깥에서 `navigationBars` 높이를 읽어 아래 여백으로 적용(`RecordingScreen`·`MeetingListScreen`).

### 추가 (Added)
- **통화녹음 「파일 직접 선택」** — 폴더 목록을 거치지 않고 녹음 1건을 골라 요약. 현재 폴더 표시, 폴더 선택 결과 알림(Toast) 추가.

에뮬레이터(폰과 같은 화면 크기)에서 회의목록 전체보기로 재현·수정 확인, 폰 설치 후 사용자 확인. 녹음 화면의 전체보기는 별도 화면 확인 없음. 폴더 선택 후 파일을 못 고르던 현상은 재현하지 못해 원인 미확인. 버전 번호(3.14.7/60) 변경은 작업 중인 다른 변경과 함께 있어 이번 커밋에 미포함.

## [v3.14.6] — 2026-11-05 (versionCode 59)

### 변경 (Changed)
- **`[케이런]` 표기를 `[김정현 대표]` 로 변경**(요약 프롬프트 전 양식, 한글 조사 `는/가/를/와/로` 보정) + **인물 지칭·귀속 규칙(`REFERENT_CAUTION`)** 추가 — "그 회장님"·"자기" 같은 대명사를 직전 이름에 붙이지 않고, 비판·책임 발언은 대상이 확인될 때만 귀속, STT 이름 변형은 단정하지 않음. PC v4.1.5 동시. 인명 사전은 PC만. 빌드만 확인(폰 연결 끊겨 설치 미실시), 실녹음 미검증.

## [v3.14.5] — 2026-11-05 (versionCode 58)

### 변경 (Changed)
- **화자 혼선 대응 (PC v4.1.4 동시)** — ① 문맥 교정 시 화자 태그도 교정(`correctTranscript(fixSpeakers=true)`: 질문 뒤 짧은 대답·한 줄에 섞인 두 사람·끊긴 문장 기준, 확신 없으면 유지) + 태그 손상(`[화2]`)/없던 번호 검증(`normalizeSpeakerTags`·`speakerTagsOk`, 실패 시 블록 재시도). ② 요약: speaker·ir_md·org·voice_memo·raw 외 양식에 `SPEAKER_CAUTION` 추가 — 화자 번호별 역할명 지어내기 금지, 불분명하면 `[상대방]` 통칭·주어 생략. PC 실측(Clova 전사 id 348): 지어낸 역할 4종 → `[상대방]` 수렴. 태그 교정 효과 자체는 작음(1~2곳). 컴파일·설치만 확인, 실녹음 동작 미검증.

## [v3.14.4] — 2026-11-05 (versionCode 57)

### 추가 (Added)
- **STT 후 문맥 교정** — 전사 직후 `correctTranscript`(정밀 재변환 ② 단계)를 일반 파이프라인에도 적용. `ConfigManager.sttRefine`(기본 켜짐). thinkingBudget=1024(PC 실측: 기본 113초 → 25초, 교정 품질 동급). 실패 시 원문 사용 + 회의록 STT 엔진 표기에 사유 명시. 화자 태그는 교정하지 못함. PC v4.1.3 동시. 실기기 설치·동작은 미검증.

## [v3.14.3] — 2026-11-05 (versionCode 56)

### 변경 (Changed)
- **STT 기본 엔진을 Clova 로 환원** — v3.14.2 의 Gemini 3.1 pro 기본이 너무 느림. `ConfigManager.sttEngine` 기본 clova, `STT_MODEL`=2.5-flash(폴백 동일 → 재호출 없음). 빈 전사 감지·Clova 폴백은 유지.

## [v3.14.2] — 2026-11-05 (versionCode 55)

### 변경 (Changed)
- **STT 기본 엔진 Clova → Gemini** (`ConfigManager.sttEngine` 기본값). 1차 모델 `gemini-3.1-pro-preview`, 실패·빈 결과 시 `gemini-2.5-flash` 폴백(`GeminiService.transcribeOne`). Gemini 모든 시도 실패 시 Clova 키가 있으면 자동 폴백(`RecordingViewModel.runStt`). 회의록 말미에 실제 사용 모델 표기.
- pro 계열은 thinking 을 끌 수 없어(`thinkingBudget=0` → 400) flash 에만 `thinkingBudget=0` 적용.
- 빈 전사 감지 `isEmptyStt` — 화자 태그·`[불명확]`만 있고 본문 30자 미만이면 실패로 간주. 사유: 2026-11-05 PC 실측에서 pro 가 7.7MB 파일에 `[화자1]: [불명확]` 12자만 반환하고 성공 처리된 사례.
- 근거: Clova 대비 고유명사·전문용어·발언자 구분이 4건 모두 우수(PC 비교). 단 모바일 STT 프롬프트는 v3.7.4 의 '화자 태그 없는 줄글' 그대로(반복 루프 방지) — 화자 구분은 요약 단계 추론에 의존.

## [v3.14.1] — 2026-11-05 (versionCode 54)

### 변경 (Changed)
- **다자간협의 요약(`SUMMARY_TOPIC`)** — `배경/주요 내용/논의 및 합의` 3단 칸 폐지. 안건→소제목 구조, 소제목은 논점별 짧은 문단(1~3문장, 빈 줄 구분), 결정은 소제목 끝 `→ 결정:`, 한 사실은 한 소제목에만.
- **네트워킹(티타임) 요약(`SUMMARY_FLOW`)** — 고정 3그룹(상대방측/본인 공유/사적 환담) 폐지, AI가 대제목(`###`)·소제목(`####`)을 직접 도출, 같은 짧은 문단 규칙. `한눈에`·`후속/메모` 유지.
- 양식 선택창의 티타임 설명 문구 갱신(`RecordingScreen.kt`).
- PC 앱(Roundtable)과 프롬프트 글자 단위 동일. **검증**: 동일성 비교 + `assembleDebug` 빌드 성공(3.14.1/54 확인). **미검증**: 실기기 설치(연결 기기 없었음)·실제 요약 출력.

---

## [v3.13.0] — 2026-09-28

### 추가 (Added)
- **AI 요약 창구 `AiGatewayProvider`** — 같은 서명의 앱(통합검색 앱 `com.krunventures.peoplefinder`)이 이 앱에 설정된 AI 엔진(Gemini/Claude/GPT-4o)·API 키로 텍스트를 요약하게 하는 `ContentProvider.call()` 창구 (`content://com.krunventures.meetingrecorder.ai`)
  - 메서드 `status`(엔진·키 유무) / `summarize`(extras `prompt` → 결과 `text` 또는 `error`)
  - 커스텀 권한 `com.krunventures.meetingrecorder.permission.AI_GATEWAY` (`protectionLevel="signature"`) — 같은 키로 서명된 앱만 호출 가능. adb shell 등 권한 없는 호출은 `Permission Denial` 로 거부됨을 실기기 확인
  - 상시 실행 없음: 호출될 때만 시스템이 프로세스를 띄움 (배터리 영향 없음)
- 세 엔진 `summarize()` 에 `raw` 양식 추가 — 템플릿 없이 호출 앱이 보낸 프롬프트 그대로 전달 (기존 요약 양식 영향 없음)

### 변경 (Changed)
- versionCode 51→52, versionName 3.12.0→3.13.0

### 검증
- 실기기(SM-S938N) `adb install -r` 업데이트 — 기존 설정·API 키 유지
- 통합검색 앱 → 창구 → Gemini 요약 성공 (`AiGateway: summarize by com.krunventures.peoplefinder via Gemini ok=true 16139ms`)

---

## [v3.6.0] — 2026-06-27

### 추가 (Added)
- **음성 메모 완전 자동화** — 음성 메모 모드에서 **녹음 정지만 누르면** 메모 저장 → STT 변환 → 회의록 요약 → Obsidian 저장까지 모두 자동 진행 (별도 "음성 메모 저장" 버튼 불필요)
  - `RecordingViewModel.saveRecordingImmediately()` 에서 녹음 저장·DB 등록·Drive 업로드 직후 VOICE_MEMO 모드면 `runVoiceMemo()` 를 자동 호출 (동일 IO 코루틴 내 순차 실행 → `pendingVoiceMemoId` 순서 보장, 중복 insert 없음)
  - 자동 실행 전 STT 엔진 키 사전검증 헬퍼 `sttKeyError()` 신설 — 키 누락 시 명확한 안내, 정상 시에만 파이프라인 진입

### 변경 (Changed)
- **음성 메모 화면 간소화** (`RecordingScreen.kt`) — 음성 메모 모드에서는 **STT 변환 결과·회의록 요약 결과만** 표시
  - `isVoiceMemo` 플래그로 부가 기능 숨김: 파일 선택 줄, MP3 선택 버튼, 수동 실행 버튼(자동 처리 안내로 대체), STT txt 선택 버튼, "회의록 요약 시작" 버튼, 핵심지표 카드, 재요약 카드
  - 회의 녹음 모드는 기존 기능 전부 유지
- versionCode 11→12, versionName 3.5.1→3.6.0

### 참고 (Notes)
- 앱 내 "회의 목록"(MP3/STT/회의록 탭)은 기존대로 `createdAt DESC`(최신 저장 순) 유지
- 휴대폰 기본 파일 관리자의 정렬 기준은 앱/빌드에서 변경 불가 (해당 파일 관리자 앱 설정에서 사용자가 직접 "날짜순"으로 지정해야 함)

---

## [v3.4.2] — 2026-05-31

### 수정 (Fixed)
- **회의록 요약본이 Obsidian vault 루트에 저장되던 문제 해결** — 이제 항상 `{vault}/08_회의록/` 서브폴더에 저장
  - `RecordingViewModel.kt` 의 3개 저장 지점 (요약 완료 즉시 저장 / 메인 vault 저장 / 재요약 즉시 저장) 모두 `writeTextToSafDir()` → `writeTextToSafSubDir(uri, "08_회의록", ...)` 로 변경
  - 모든 양식(주간회의/다자간협의/회의록업무/IR미팅/전화통화메모/네트워킹/강의요약)의 요약본이 동일하게 `08_회의록/` 으로 들어감
  - 음성메모는 기존대로 `00_Inbox/voice_memos/` 유지 (별도 파이프라인)
  - 신규 상수 `OBSIDIAN_MEETING_SUBDIR = "08_회의록"`

---

## [v3.4.1] — 2026-05-29

### 수정 (Fixed)
- 음성메모(VOICE_MEMO 모드)가 Obsidian vault 루트에 저장되던 회귀 문제 해결 — `00_Inbox/voice_memos/` 서브폴더에 정확히 저장 (`writeTextToSafDir()` → `writeTextToSafSubDir()`)

---

## [v3.4] — 2026-05-24

### 추가 (Added)
- 녹음 정지 즉시 회의목록 자동 등록 — MEETING/VOICE_MEMO 공통 (가져오기 불필요)
- `pendingMeetingId` 필드 신설 — 회의녹음 preliminary DB insert ID 추적
- 설정 화면 "🔍 로컬 파일 스캔 (기존 파일 DB 등록)" 버튼
- 음성메모 파이프라인 (`RecordingMode.VOICE_MEMO`): 파일명 다이얼로그 없이 자동 저장
  - 녹음: `메모녹음_YYYYMMDD_HHmmss.m4a`
  - STT: `메모녹음_YYYYMMDD.txt`, 요약: `메모녹음_YYYYMMDD.md`
  - 2~3문장 간단 요약 (`SUMMARY_VOICE_MEMO` 템플릿 — GeminiService/ClaudeService)
  - Obsidian `00_Inbox/voice_memos/` 자동 저장

### 변경 (Changed)
- `confirmFileName()`: update-or-insert 패턴 — preliminary insert 레코드가 있으면 `dao.update*()`으로 갱신, 없으면 `dao.insert()`

### 수정 (Fixed)
- 녹음 후 파이프라인 미실행 시 회의목록 미표시 문제 해결 (두 모드 모두 즉시 등록)
- 음성메모 DB 레코드가 STT 완료 후 중복 insert되는 버그 수정 (update로 변경)

---

## [V1.5] — 2026-03-23

### 추가 (Added)
- CLOVA Speech STT 엔진 통합 (한국어 특화, 화자분리 최대 8명 지원)
- Claude AI 요약 엔진 추가 (claude-sonnet-4-6)
- Google Drive 자동 업로드 (녹음파일/회의록 2개 폴더 지정)
- WebView 기반 마크다운 렌더링 (표, 헤더, 볼드, 리스트 정상 표시)
- 전체화면 보기 다이얼로그 (스크롤 + 텍스트 선택/복사)
- 회의목록 상세 뷰 (요약 미리보기 6줄, STT 미리보기 4줄)
- "전체 내용 보기" 통합 버튼
- 앱 아이콘 업데이트 (ic_launcher, ic_launcher_round)

### 변경 (Changed)
- 저장 파일 형식 .txt → .md (마크다운) 전환
- Divider → HorizontalDivider (Material3 마이그레이션)
- 요약 결과/STT 결과 개별 "전체보기" 버튼 추가

### 수정 (Fixed)
- 마크다운 테이블이 깨져 보이는 문제 해결 (WebView 렌더링)
- 전체화면에서 스크롤/복사 충돌 문제 해결
- Compose 제스처 충돌로 인한 텍스트 선택 불가 문제 해결

---

## [V1.0] — 2026-02-15

### 추가 (Added)
- 실시간 회의 녹음 (MP3 형식)
- 녹음 일시정지/재개 기능
- Gemini STT 음성인식 변환
- Gemini AI 회의록 요약 (5가지 방식)
  - 화자 중심, 주제 중심, 공식 양식(MD), 공식 양식(텍스트), 강의 요약
- 핵심 지표 자동 추출 (결정사항, 액션 아이템, 주요 논점)
- 기존 오디오 파일 임포트 (MP3, WAV, M4A, OGG)
- Room Database 기반 회의록 저장/관리
- 회의목록 조회/삭제
- 설정 화면 (API 키 관리, 엔진 선택, 요약 방식)
- 홈 화면 녹음 위젯 (원터치 녹음 시작)
- Jetpack Compose + Material3 UI

---

## 향후 계획 (V2.0) — 개발계획서 확정 (2026-03-24)

- 멀티엔진 지원 확장 (ChatGPT Whisper STT, GPT-4o 요약)
- STT 변환파일 기반 재요약 기능
- 화자이름 변경 (일괄 치환)
- 공유 기능 (카카오톡, 이메일, 클립보드 복사)
- 탭 기반 설정 UI 재설계
- 저장경로 사용자 지정 (SAF)
- 흐름 중심 요약 방식 추가
- **변환 완료 알림** — STT/AI 요약 완료 시 시스템 Notification 표시 (백그라운드 대응)
- **녹음파일 우선 저장** — 녹음 정지 즉시 .mp3 파일 로컬 저장 및 Drive 업로드 (데이터 유실 방지)
