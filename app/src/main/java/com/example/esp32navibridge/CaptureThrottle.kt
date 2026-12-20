package com.example.esp32navibridge

/**
 * 이벤트 기반 즉시 캡처의 디바운스 판단만 떼어낸 순수 로직(Android API 없음).
 * - 최소 간격(minIntervalMs) 안에 들어온 요청은 남은 시간 뒤로 한 번만 예약한다.
 * - 이미 예약된 실행이 있으면 새 요청은 무시한다(onRequest → null).
 * - 예약 시각에 주기 tick이 먼저 캡처했으면 onRun이 false를 돌려 스킵한다.
 */
internal class CaptureThrottle(private val minIntervalMs: Long) {
    private var lastRunMs = -1L
    private var pending = false

    /** 요청을 받았을 때 실행까지 기다릴 시간(ms). 이미 예약돼 있으면 null. */
    fun onRequest(nowMs: Long): Long? {
        if (pending) return null
        pending = true
        if (lastRunMs < 0L) return 0L
        val wait = lastRunMs + minIntervalMs - nowMs
        return if (wait > 0L) wait else 0L
    }

    /** 예약한 실행 시점. 최소 간격이 지났으면 true(실행) + 시각 기록, 아니면 false(건너뜀). */
    fun onRun(nowMs: Long): Boolean {
        pending = false
        if (lastRunMs >= 0L && nowMs - lastRunMs < minIntervalMs) return false
        lastRunMs = nowMs
        return true
    }

    /** 주기 tick처럼 밖에서 캡처가 끝났을 때 시각만 기록한다. */
    fun markRun(nowMs: Long) {
        lastRunMs = nowMs
    }

    fun reset() {
        lastRunMs = -1L
        pending = false
    }
}
