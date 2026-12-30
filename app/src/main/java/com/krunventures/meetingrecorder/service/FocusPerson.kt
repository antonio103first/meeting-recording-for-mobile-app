package com.krunventures.meetingrecorder.service

/**
 * 요약 중심 인물 (녹음/변환 화면) — PC gemini_service.apply_focus_person 대응.
 * 값은 ConfigManager 가 채운다. 빈 문자열이면 중심 인물 없음(중립 표기).
 */
object FocusPerson {
    /** 입력하지 않으면 이 인물 중심으로 요약. 직원 배포본(-Pstaff)은 공란 */
    val DEFAULT_NAME: String = if (com.krunventures.meetingrecorder.BuildConfig.PARISH) "김정현 대표" else ""

    @Volatile
    var name: String = DEFAULT_NAME

    /** 본당 조직도(인명) — 기기에만 저장, 본당·단체회의 양식에만 덧붙임 */
    @Volatile
    var parishRoster: String = ""

    /** 화면에 입력한 참석자 → 교정·요약에 덧붙일 블록 (비어 있으면 AI가 자동 판단) — PC attendee_block 과 동일 문구 */
    fun attendeeBlock(attendees: String): String {
        val names = attendees.trim()
        if (names.isEmpty()) return ""
        return "[참석자 — 사용자가 직접 입력]\n" + names + "\n" +
            "※ 참석자 칸은 이 명단을 따른다. STT에서 이름이 다르게 나오면 이 표기로 바로잡는다. " +
            "명단에 있다는 이유만으로 누가 어떤 발언을 했다고 추정하지 않는다."
    }

    private val ROSTER_HEAD = """

[본당 조직도 — 인명 참고]
- 녹취의 이름·세례명·직책을 아래 명단과 대조해 소속 주체를 판단하고, STT 오인식이 명백하면 명단의 표기로 바로잡음.
- 명단에 있다는 이유만으로 참석했거나 발언했다고 적지 않음.
"""

    private val NO_FOCUS_MODES = setOf("org", "lecture_md", "conference", "homily")

    /** 반환: (인물 표기를 바꾼 양식, 덧붙일 지시문) */
    fun apply(template: String, mode: String): Pair<String, String> {
        if (mode == "org") {
            val roster = parishRoster.trim()
            return template to (if (roster.isEmpty()) "" else ROSTER_HEAD + roster)
        }
        if (mode == "voice_memo" || mode == "raw") return template to ""
        val who = name.replace(Regex("[\\[\\]{}\\r\\n]"), "").trim()
        val label = who.ifEmpty { "우리측" }
        val replaced = template
            .replace("동석자 → [김정현 대표]", "동석자 → [동석자]")
            .replace("[김정현 대표]", "[$label]")
            .replace("본인(케이런 대표, Antonio)", "본인($label)")
            .replace("[Antonio]", "[$label]")
        if (who.isEmpty() || mode in NO_FOCUS_MODES) return replaced to ""
        val suffix = """

[요약 중심 인물 — $who]
- 이 회의록은 $who 이(가) 보고 후속 조치를 하기 위한 것입니다. $who 의 발언·판단·결정·지시와 $who 에게 요청되거나 $who 이(가) 맡은 일을 우선해 분명하게 정리합니다.
- 다른 참석자의 내용도 빠뜨리지 않습니다. 녹취에서 $who 의 발언인지 확실하지 않은 내용을 $who 에게 붙이지 않습니다.
- $who 이(가) 녹취에 없으면 이 지시는 무시하고, 참석한 것처럼 적지 않습니다."""
        return replaced to suffix
    }
}
