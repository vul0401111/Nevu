package com.example.esp32navibridge

/**
 * "지하차도 옆길" 안내 문구에서 좌/우 옆길 화살표를 판정한다.
 *
 * 실제 문구 예:
 *  - 티맵: "우측에 지하차도 옆길", "지하차도 옆길 우회전", "왼쪽 지하차도 옆길"
 *  - 네이버: "지하차도 오른쪽 옆길", "지하차도 왼쪽 옆길"
 *           (방향어가 '지하차도'와 '옆길' 사이에 끼어 있어 "지하차도 옆길" 연속 문자열로는 안 잡힌다)
 *
 * 네이버는 방향어가 없으면(아이콘 모양만으로 좌/우를 보여 주는 경우) 추측하지 않고 null을 돌려준다.
 * 티맵은 기존 동작(방향어가 없으면 오른쪽)을 그대로 유지한다.
 */
object UnderpassSide {
    const val LEFT = "UNDERPASS_SIDE_LEFT"
    const val RIGHT = "UNDERPASS_SIDE_RIGHT"

    private val WS_REGEX = Regex("""\s+""")
    // '지하차도'와 '옆길' 사이에 방향어가 끼어도(최대 10자) 잡는다. 공백은 무시한다.
    private val MENTION_REGEX = Regex("""지하차도.{0,10}?옆길""")
    private val LEFT_REGEX = Regex("""왼쪽|좌측|좌회전|왼편""")
    private val RIGHT_REGEX = Regex("""오른쪽|우측|우회전|오른편""")

    private fun compact(txt: String): String = WS_REGEX.replace(txt, "")

    fun hasMention(txt: String): Boolean = MENTION_REGEX.containsMatchIn(compact(txt))

    /** 0 없음, 1 왼쪽 단어, 2 오른쪽 단어 (비트 합) */
    private fun sideBits(part: String): Int {
        var bits = 0
        if (LEFT_REGEX.containsMatchIn(part)) bits = bits or 1
        if (RIGHT_REGEX.containsMatchIn(part)) bits = bits or 2
        return bits
    }

    /**
     * @param appCode "NAVER" 또는 "TMAP"
     * @return UNDERPASS_SIDE_LEFT / UNDERPASS_SIDE_RIGHT, 판정할 수 없으면 null
     */
    fun detect(txt: String, appCode: String?): String? {
        val c = compact(txt)
        val m = MENTION_REGEX.find(c) ?: return null
        val inside = c.substring(m.range.first, m.range.last + 1)
        val pre = c.substring((m.range.first - 4).coerceAtLeast(0), m.range.first)
        val post = c.substring(m.range.last + 1, (m.range.last + 5).coerceAtMost(c.length))

        // 1순위: '지하차도 … 옆길' 사이의 방향어, 2순위: 바로 앞(예: "오른쪽에 지하차도 옆길"),
        // 3순위: 바로 뒤(예: "지하차도 옆길 우회전")
        var bits = 0
        for (part in listOf(inside, pre, post)) {
            bits = sideBits(part)
            if (bits != 0) break
        }
        val left = (bits and 1) != 0
        val right = (bits and 2) != 0
        if (left != right) return if (left) LEFT else RIGHT
        if (appCode == "NAVER") return null
        // 티맵 기존 동작 유지: 왼쪽 단어가 있으면 왼쪽, 없으면 오른쪽
        return if (left) LEFT else RIGHT
    }
}
