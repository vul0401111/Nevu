package com.example.esp32navibridge

import android.app.Notification
import android.content.ComponentName
import android.graphics.Bitmap
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NaviNotificationListener : NotificationListenerService() {

    companion object {
        private const val PKG_TMAP = "com.skt.tmap.ku"
        private const val PKG_TMAP_ALT = "com.skt.tmap"
        private const val PKG_NAVER = "com.nhn.android.nmap"
        private const val PKG_MELON = "com.iloen.melon"
    }

    override fun onCreate() {
        super.onCreate()
        // 알림 접근 권한이 생기면 멜론 재생 상태 감시를 시작한다
        NowPlayingManager.start(applicationContext, ComponentName(this, NaviNotificationListener::class.java))
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NowPlayingManager.start(applicationContext, ComponentName(this, NaviNotificationListener::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName

        // 멜론 알림의 큰 아이콘은 앨범 커버 대신 쓸 수 있다
        if (pkg == PKG_MELON) {
            val extras = sbn.notification.extras
            val art = pickLargeIcon(extras)
            if (art != null) NowPlayingManager.onNotificationArt(art)
        }

        val appCode = when {
            pkg == PKG_TMAP || pkg == PKG_TMAP_ALT || pkg.contains("tmap") -> "TMAP"
            pkg == PKG_NAVER || pkg.contains("nmap") -> "NAVER"
            else -> return
        }

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        val combined = listOf(title, bigText, text, subText).filter { it.isNotEmpty() }.joinToString(" ")
        if (combined.isEmpty()) return

        // 앱 화면의 '최근 안내 원문' 디버그 칸에 보여 줄 알림 원문
        BleNaviManager.updateNotifRawDebug(appCode, combined)

        // Ignore non-navigation status/promo notifications so they don't overwrite active nav
        val dir = detectDirectionOrNull(combined, appCode)
        val distances = extractAllDistances(combined)
        val hasNavInfo = dir != null || distances.isNotEmpty() ||
            combined.contains("안내") || combined.contains("방면") || combined.contains("도착")
        if (!hasNavInfo) return

        val turnDist = distances.firstOrNull().orEmpty()
        val remDist = if (distances.size >= 2) distances.last() else extractRemainingDistance(combined)
        val road = cleanRoadText(if (bigText.isNotEmpty()) bigText else text, title)
        val eta = subText.ifEmpty { extractEta(combined) }

        BleNaviManager.updateFromNotification(
            context = applicationContext,
            notifKey = sbn.key,
            appCode = appCode,
            dir = dir,
            dist = turnDist,
            road = sanitize(road),
            eta = sanitize(eta),
            rem = sanitize(remDist)
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg.contains("tmap") || pkg.contains("nmap")) {
            BleNaviManager.clearIfNotifKeyMatches(applicationContext, sbn.key)
        }
    }

    private fun detectDirectionOrNull(txt: String, appCode: String): String? {
        // 지하차도 옆길 안내 문구는 기존 유턴 판정보다 먼저 전용 화살표로 보낸다.
        // 방향어가 없는 '지하차도 옆길'이면(네이버) 다른 회전 문구로 대신하지 않고 null로 둔다.
        if (UnderpassSide.hasMention(txt)) {
            val side = UnderpassSide.detect(txt, appCode)
            BleNaviManager.noteUnderpassEvent(appCode, "알림", txt, side)
            return side
        }
        return when {
            txt.contains("유턴") || txt.contains("U턴") -> "UTURN"
            txt.contains("회전교차로") -> "ROUNDABOUT"
            txt.contains("왼쪽 방향") || txt.contains("좌측") -> "SLIGHT_LEFT"
            txt.contains("오른쪽 방향") || txt.contains("우측") -> "SLIGHT_RIGHT"
            txt.contains("좌회전") -> "LEFT"
            txt.contains("우회전") -> "RIGHT"
            txt.contains("직진") -> "STRAIGHT"
            txt.contains("목적지 부근") || txt.contains("목적지 도착") || txt.contains("도착했습니다") -> "ARRIVE"
            else -> null
        }
    }

    private fun extractAllDistances(txt: String): List<String> {
        val regex = Regex("""(\d+(?:\.\d+)?\s*(?:km|m|Km|M))""")
        return regex.findAll(txt).map { it.value.replace(" ", "") }.toList()
    }

    private fun extractRemainingDistance(txt: String): String {
        val regex = Regex("""(?:남은\s*거리|전체|총)\s*[:：]?\s*(\d+(?:\.\d+)?\s*(?:km|m|Km|M))""")
        return regex.find(txt)?.groupValues?.getOrNull(1)?.replace(" ", "").orEmpty()
    }

    private fun extractEta(txt: String): String {
        val regex = Regex("""(\d{1,2}:\d{2}\s*(?:도착)?|\d+\s*분\s*(?:남음)?)""")
        return regex.find(txt)?.value.orEmpty()
    }

    private fun cleanRoadText(primary: String, fallback: String): String {
        val raw = primary.ifEmpty { fallback }
        return raw.replace("\n", " ").take(42)
    }

    private fun sanitize(s: String): String {
        return s.replace("|", " ").replace("\n", " ").trim()
    }

    @Suppress("DEPRECATION")
    private fun pickLargeIcon(extras: android.os.Bundle): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(Notification.EXTRA_LARGE_ICON_BIG, Bitmap::class.java)
                    ?: extras.getParcelable(Notification.EXTRA_LARGE_ICON, Bitmap::class.java)
            } else {
                (extras.getParcelable(Notification.EXTRA_LARGE_ICON_BIG) as? Bitmap)
                    ?: (extras.getParcelable(Notification.EXTRA_LARGE_ICON) as? Bitmap)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
