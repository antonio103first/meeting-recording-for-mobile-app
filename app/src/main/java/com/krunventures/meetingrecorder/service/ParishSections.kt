package com.krunventures.meetingrecorder.service

/** 상임위원회 회의록의 '## N. 주체' 대제목을 조직도 순서로 정렬 — PC _sort_parish_sections 대응 */
object ParishSections {
    private val ORDER = listOf("재정", "소공동체", "평신도", "제분과", "청소년", "전례", "시설",
        "총회장", "주임", "보좌", "총무")
    private val NUMBERED = Regex("^## \\d+\\. ")

    fun sort(text: String): String {
        val title = text.lineSequence().firstOrNull { it.startsWith("# ") } ?: return text
        if ("상임위원회" !in title) return text
        val parts = text.split(Regex("(?m)^(?=## )"))
        val idx = parts.indices.filter { NUMBERED.containsMatchIn(parts[it]) }
        if (idx.isEmpty() || idx != (idx.first()..idx.last()).toList()) return text
        val blocks = idx.map { parts[it] }.toMutableList()
        var tail = ""
        val cut = blocks.last().indexOf("\n---")   // 마지막 대제목 뒤의 구분선·꼬리말은 제자리에
        if (cut >= 0) {
            tail = blocks.last().substring(cut).trimStart('\n')
            blocks[blocks.lastIndex] = blocks.last().substring(0, cut)
        }
        fun rank(block: String): Int {
            val head = block.lineSequence().first().substringBefore("*(")
            val n = ORDER.indexOfFirst { it in head }
            return if (n < 0) ORDER.size else n
        }
        val ordered = blocks.sortedBy { rank(it) }.mapIndexed { i, b ->
            b.replaceFirst(Regex("^## \\d+\\."), "## ${i + 1}.").trimEnd() + "\n\n"
        }
        return parts.take(idx.first()).joinToString("") + ordered.joinToString("") + tail +
            parts.drop(idx.last() + 1).joinToString("")
    }
}
