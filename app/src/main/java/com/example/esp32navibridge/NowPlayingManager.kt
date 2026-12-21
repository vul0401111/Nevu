package com.example.esp32navibridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * 멜론(없으면 재생 중인 다른 음악 앱)의 지금 재생 상태를 읽어 보드로 보낸다.
 *
 *  MEDIA|제목|아티스트|재생중(1/0)|현재초|전체초
 *  LYRIC|이전|지금|다음       (LRCLIB에서 받은 동기화 가사를 재생 위치에 맞춰 고른다. 없으면 빈 값)
 *  IMGB|idx|total|base64         96x96 RGB565 앨범 커버 (곡이 바뀔 때 한 번만)
 *
 * 알림 접근 권한이 있어야 MediaSession 목록을 읽을 수 있다.
 */
object NowPlayingManager {
    private const val TAG = "NevuNowPlaying"
    private const val PKG_MELON = "com.iloen.melon"
    // 활성 세션이 없을 때 멜론을 실행하고 첫 재생 명령을 보낼 때까지 기다리는 시간
    private const val AUTO_PLAY_FIRST_DELAY_MS = 1500L
    // 첫 명령 뒤에도 아직 재생 중이 아니면 다시 시도하는 간격 (1.5s ~ 6.5s, 최대 6회)
    private const val AUTO_PLAY_RETRY_INTERVAL_MS = 1000L
    private const val AUTO_PLAY_MAX_ATTEMPTS = 6
    private const val TICK_MS = 150L
    // 재생/일시정지 명령 뒤 실제 상태가 바뀌었는지 확인하는 지연 (1차 확인 → 1차 재시도 → 2차 확인)
    private const val TOGGLE_VERIFY_DELAY_MS = 450L
    private const val TOGGLE_RETRY_VERIFY_DELAY_MS = 500L
    private const val COVER_SIZE = 96
    private const val ART_WAIT_MS = 4000L
    private const val LYRIC_MAX_CHARS = 24
    private const val LYRIC_LEAD_MS = 0L
    private const val LYRIC_GAP_CLEAR_MS = 12000L

    private var appContext: Context? = null
    private var component: ComponentName? = null
    private var sessionManager: MediaSessionManager? = null
    private var handler: Handler? = null
    private val main = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor()
    private val lyricExecutor = Executors.newSingleThreadExecutor()

    private var controller: MediaController? = null

    private var currentTrackKey = ""
    private var trackStartedMs = 0L
    private var artHandledForTrack = false
    private var lastMediaPacket = ""
    private var lastLyricKey: String? = null

    private var lyricLines: List<Pair<Long, String>> = emptyList()
    private var lyricApprox = false          // 일반 가사를 곡 길이에 비례해 대충 배치한 경우
    private var lyricRequestKey = ""
    private var notificationArt: Bitmap? = null

    private var started = false
    private var lastScanMs = 0L
    // 멜론 자동 실행 뒤 예약된 재생 시도를 무효화하는 토큰 (새 버튼 입력·다른 명령이 오면 증가)
    private var autoPlayToken = 0
    // 자동 재생 중 재생 버튼을 마지막으로 누른 시도 번호 (재생 버튼은 토글이라 연속 클릭 방지용)
    private var autoPlayClickedAt = -1

    var lastTrackLabel: String = ""
        private set

    /** 서비스나 액티비티에서 한 번 호출한다. 알림 접근 권한이 필요하다. */
    fun start(context: Context, componentName: ComponentName) {
        val app = context.applicationContext
        appContext = app
        if (started) return
        started = true
        component = componentName
        sessionManager = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        handler = main
        try {
            sessionManager?.addOnActiveSessionsChangedListener({ list ->
                if (list != null) main.post { pickSession(list) }
            }, componentName)
        } catch (_: Throwable) {
        }
        main.post(ticker)
    }

    fun onBleConnected() {
        // 다시 붙으면 지금 상태를 한 번 더 보낸다
        lastMediaPacket = ""
        lastLyricKey = null
        artHandledForTrack = false
    }

    /** 알림의 큰 아이콘을 앨범 커버 대신 쓸 수 있게 보관한다 (멜론 알림). */
    fun onNotificationArt(bmp: Bitmap) {
        notificationArt = bmp
        if (!artHandledForTrack) main.post { sendArtIfReady() }
    }

    // ---------------- 재생 상태 폴링 ----------------

    private val ticker = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (t: Throwable) {
                BleNaviManager.updateDebugLog("멜론 상태 읽기 오류: ${t.javaClass.simpleName}")
            }
            handler?.postDelayed(this, TICK_MS)
        }
    }

    private fun tick() {
        val app = appContext ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastScanMs > 3000L) {
            lastScanMs = now
            refreshSessions()
        }

        val c = controller
        val md = c?.metadata
        val ps = c?.playbackState
        if (c == null || md == null) {
            if (currentTrackKey.isNotEmpty()) clearEverything(app)
            return
        }

        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
        val artist = (md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))?.trim().orEmpty()
        val album = md.getString(MediaMetadata.METADATA_KEY_ALBUM)?.trim().orEmpty()
        val durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val playing = ps?.state == PlaybackState.STATE_PLAYING
        var posMs = ps?.position ?: 0L
        if (playing && ps != null) {
            val drift = SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime
            val speed = if (ps.playbackSpeed > 0f) ps.playbackSpeed else 1f
            if (drift > 0L) posMs += (drift * speed).toLong()
            if (durationMs > 0L && posMs > durationMs) posMs = durationMs
        }
        if (posMs < 0) posMs = 0
        val posSec = (posMs / 1000L).toInt()
        val durSec = ((durationMs / 1000L).toInt()).coerceAtLeast(0)

        if (title.isEmpty()) {
            if (currentTrackKey.isNotEmpty()) clearEverything(app)
            return
        }

        val trackKey = "$title|$artist|$album|$durSec"
        if (trackKey != currentTrackKey) {
            currentTrackKey = trackKey
            trackStartedMs = SystemClock.elapsedRealtime()
            artHandledForTrack = false
            notificationArt = null
            lastMediaPacket = ""
            lastLyricKey = null
            lyricLines = emptyList()
            lyricApprox = false
            lastTrackLabel = if (artist.isEmpty()) title else "$title · $artist"
            requestLyrics(title, artist, album, durSec)
        }

        // ---- MEDIA 패킷 (값이 바뀔 때만) ----
        val packet = "$title|$artist|${if (playing) 1 else 0}|$posSec|$durSec"
        if (packet != lastMediaPacket) {
            lastMediaPacket = packet
            BleNaviManager.sendMedia(app, title, artist, playing, posSec, durSec)
        }

        // ---- 앨범 커버 전송 생략 (사용자 요청: 빠른 반응 우선) ----

        // ---- 가사 3줄 (BLE·렌더 지연 보정 위해 LYRIC_LEAD_MS만큼 먼저 띄운다) ----
        val win = lyricWindowAt(posMs + LYRIC_LEAD_MS)
        val winKey = "${win.first}\u0001${win.second}\u0001${win.third}"
        if (winKey != lastLyricKey) {
            lastLyricKey = winKey
            BleNaviManager.sendLyric(app, win.first, win.second, win.third)
        }
    }

    private fun clearEverything(app: Context) {
        currentTrackKey = ""
        lyricRequestKey = ""
        lyricLines = emptyList()
        lyricApprox = false
        lastLyricKey = null
        lastMediaPacket = "CLEARED"
        lastTrackLabel = ""
        artHandledForTrack = true
        notificationArt = null
        BleNaviManager.sendMedia(app, "", "", false, 0, 0)
        BleNaviManager.sendLyric(app, "", "", "")
        BleNaviManager.clearAlbumCover(app)
    }

    // ---------------- MediaSession 선택 ----------------

    private fun refreshSessions() {
        val msm = sessionManager ?: return
        val comp = component ?: return
        val list = try {
            msm.getActiveSessions(comp)
        } catch (_: SecurityException) {
            null
        }
        if (list != null) pickSession(list)
    }

    private fun pickSession(list: List<MediaController>) {
        // 1) 멜론(살아 있는 세션이거나 제목이 있는 세션)  2) 실제 재생 중인 세션  3) 제목이라도 있는 세션
        var best = list.firstOrNull { c ->
            c.packageName == PKG_MELON &&
                (isLiveSession(c) || c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) != null)
        }
        if (best == null) {
            best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        }
        if (best == null) {
            best = list.firstOrNull {
                it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) != null
            }
        }
        if (best?.sessionToken != controller?.sessionToken) {
            controller = best
            lastMediaPacket = ""
            lastLyricKey = null
        }
    }

    // ---------------- 앨범 커버 ----------------

    private fun sendArtIfReady() {
        if (artHandledForTrack) return
        val app = appContext ?: return
        val md = controller?.metadata
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: notificationArt
        if (art == null) {
            // 멜론이 커버를 늦게 주는 경우가 있어 조금 기다렸다가 없으면 지운다
            if (SystemClock.elapsedRealtime() - trackStartedMs > ART_WAIT_MS) {
                artHandledForTrack = true
                BleNaviManager.clearAlbumCover(app)
            }
            return
        }
        artHandledForTrack = true
        val label = lastTrackLabel
        artExecutor.execute {
            try {
                val rgb565 = toRgb565Le(art, COVER_SIZE)
                BleNaviManager.sendIcon(app, "IMGB", rgb565)
                BleNaviManager.updateDebugLog("앨범 커버 전송: $label")
            } catch (t: Throwable) {
                BleNaviManager.updateDebugLog("앨범 커버 변환 실패: ${t.javaClass.simpleName}")
            }
        }
    }

    /** 비트맵을 96x96 RGB565(little-endian) 바이트로 만든다. 보드가 그대로 화면에 찍는다. */
    private fun toRgb565Le(src: Bitmap, size: Int): ByteArray {
        val scaled = if (src.width == size && src.height == size) src
        else Bitmap.createScaledBitmap(src, size, size, true)
        val px = IntArray(size * size)
        scaled.getPixels(px, 0, size, 0, 0, size, size)
        val out = ByteArray(size * size * 2)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val v = ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        if (scaled !== src) scaled.recycle()
        return out
    }

    // ---------------- 동기화 가사 (LRCLIB) ----------------

    private fun requestLyrics(title: String, artist: String, album: String, durationSec: Int) {
        val key = "$title|$artist|$album|$durationSec"
        if (lyricRequestKey == key) return
        lyricRequestKey = key
        lyricLines = emptyList()
        lyricApprox = false
        lastLyricKey = null
        lyricExecutor.execute {
            val result = try {
                fetchLyrics(title, artist, album, durationSec)
            } catch (t: Throwable) {
                LyricResult(emptyList(), false)
            }
            main.post {
                if (lyricRequestKey == key) {
                    lyricLines = result.lines
                    lyricApprox = result.approximate
                    lastLyricKey = null
                    BleNaviManager.updateDebugLog(
                        when {
                            result.lines.isEmpty() -> "가사 없음: $title"
                            result.approximate -> "가사(일반·시간 근사) ${result.lines.size}줄: $title"
                            else -> "가사 ${result.lines.size}줄: $title"
                        }
                    )
                }
            }
        }
    }

    private fun cleanTitle(s: String): String {
        return s.replace(Regex("\\s*[\\(\\[](?:feat\\.?|ft\\.?|with|prod\\.?|inst\\.?|ver\\.?|remaster(?:ed)?|official|live)[^\\)\\]]*[\\)\\]]", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+-\\s+.*$"), "")
            .trim()
    }

    private fun mainArtist(s: String): String {
        val first = s.split(',', '&', '×', '/').firstOrNull()?.trim().orEmpty()
        // "비비 (BIBI)"·"로제 (ROSÉ)" 처럼 괄호 안에 영문명이 있으면 우선 뽑고, 아니면 앞 이름 사용
        val inner = Regex("\\(([^()]{2,})\\)").find(first)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (inner.isNotEmpty() && inner.any { it in 'A'..'Z' || it in 'a'..'z' }) return inner
        return first.replace(Regex("\\s*\\([^)]*\\)"), "").trim()
    }

    /** 정규화 비교용: 꺾쇠·괄호 내용·" - ..." 꼬리를 지우고 소문자로 (영어 제목 검색 실패 방지) */
    private fun normalizeKey(s: String): String {
        return s.replace(Regex("<[^>]*>|＜[^＞]*＞"), " ")
            .replace(Regex("[<>＜＞]"), " ")
            .replace(Regex("[\\(\\[（【][^\\)\\]）】]*[\\)\\]）】]"), " ")
            .replace(Regex("\\s+-\\s+.*$"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()
    }

    /** 표시·전송용 가사 한 줄: 파이프·탭·줄바꿈을 공백으로 */
    private fun cleanLyricLine(s: String): String =
        s.replace('|', ' ').replace(Regex("[\\r\\n\\t]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** 24자 제한. 영어는 단어 중간에서 끊지 않고 마지막 공백에서 자른다. */
    private fun lineForDisplay(raw: String): String {
        val s = cleanLyricLine(raw)
        if (s.length <= LYRIC_MAX_CHARS) return s
        val head = s.substring(0, LYRIC_MAX_CHARS + 1)
        val sp = head.lastIndexOf(' ')
        if (sp >= 8) return head.substring(0, sp).trim()
        return s.substring(0, LYRIC_MAX_CHARS).trim()
    }

    private data class LyricResult(val lines: List<Pair<Long, String>>, val approximate: Boolean)

    private fun fetchLyrics(title: String, artist: String, album: String, durationSec: Int): LyricResult {
        val cTitle = cleanTitle(title).ifEmpty { title }
        val cArtist = mainArtist(artist).ifEmpty { artist }
        val nTitleClean = normalizeKey(cTitle).ifEmpty { normalizeKey(title) }
        val nTitle = normalizeKey(title).ifEmpty { nTitleClean }
        val nArtistClean = normalizeKey(cArtist).ifEmpty { normalizeKey(artist) }
        val nArtist = normalizeKey(artist).ifEmpty { nArtistClean }
        val nAlbum = normalizeKey(album)

        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }

        // 검색 쌍: 멜론 메타 원문 → 괄호·feat 정리 → 소문자·기호 정규화
        val pairs = ArrayList<Pair<String, String>>()
        fun addPair(t: String, a: String) {
            val tt = t.trim()
            val aa = a.trim()
            if (tt.isEmpty()) return
            if (pairs.none { it.first.equals(tt, true) && it.second.equals(aa, true) }) pairs.add(tt to aa)
        }
        addPair(title, artist)
        addPair(cTitle, cArtist)
        addPair(nTitleClean, nArtistClean)
        if (nTitle != nTitleClean) addPair(nTitle, nArtist)

        val urls = LinkedHashSet<String>()
        // 1) 곡 길이까지 맞춘 정확 조회 (/api/get) — 정확도가 가장 높다
        if (durationSec > 0) {
            for ((t, a) in pairs) {
                if (a.isEmpty()) continue
                urls.add("https://lrclib.net/api/get?artist_name=${enc(a)}&track_name=${enc(t)}&duration=$durationSec")
            }
        }
        // 2) artist_name + track_name 검색 (/api/search)
        for ((t, a) in pairs) {
            if (a.isEmpty()) continue
            urls.add("https://lrclib.net/api/search?artist_name=${enc(a)}&track_name=${enc(t)}")
        }
        // 3) 제목만으로 한 번 더 (가수 표기가 달라 못 찾는 경우)
        if (nTitleClean.isNotEmpty()) {
            urls.add("https://lrclib.net/api/search?q=${enc(nTitleClean)}")
            urls.add("https://lrclib.net/api/search?q=${enc("$nTitleClean $nArtistClean".trim())}")
        }
        // 4) 앨범명 포함 마지막 시도
        if (nAlbum.isNotEmpty() && nTitleClean.isNotEmpty()) {
            urls.add("https://lrclib.net/api/search?q=${enc("$nTitleClean $nAlbum")}")
        }

        var plainFallback: String? = null
        for (u in urls) {
            val body = httpGet(u) ?: continue
            val synced = extractSyncedLyrics(body, durationSec)
            if (synced != null) {
                val parsed = parseLrc(synced)
                if (parsed.isNotEmpty()) return LyricResult(parsed, false)
            }
            if (plainFallback == null) {
                plainFallback = extractFieldLyrics(body, "plainLyrics", durationSec)
            }
        }
        // 동기화 가사가 없으면 일반(비동기) 가사를 곡 길이에 비례해 배치해 보여 준다
        if (plainFallback != null) {
            val approx = parsePlainFallback(plainFallback, durationSec)
            if (approx.isNotEmpty()) return LyricResult(approx, true)
        }
        return LyricResult(emptyList(), false)
    }

    /** 응답(객체 또는 배열)에서 field(syncedLyrics/plainLyrics)를 꺼낸다. 배열은 곡 길이가 비슷한 것 우선. */
    private fun extractFieldLyrics(body: String, field: String, durationSec: Int): String? {
        val text = body.trim()
        if (text.isEmpty()) return null
        return try {
            if (text.startsWith("[")) {
                val arr = JSONArray(text)
                var best: String? = null
                var bestDiff = Int.MAX_VALUE
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val s = o.optString(field, "")
                    if (s.isBlank() || s == "null") continue
                    if (durationSec > 0) {
                        val d = o.optDouble("duration", -1.0)
                        if (d > 0) {
                            val diff = kotlin.math.abs(d.toInt() - durationSec)
                            if (diff <= 15 && diff < bestDiff) {
                                bestDiff = diff
                                best = s
                            }
                            continue
                        }
                    }
                    if (best == null) best = s
                }
                best
            } else {
                val o = JSONObject(text)
                val s = o.optString(field, "")
                if (s.isBlank() || s == "null") null else s
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractSyncedLyrics(body: String, durationSec: Int): String? =
        extractFieldLyrics(body, "syncedLyrics", durationSec)

    /** 일반 가사(시간 정보 없음)를 곡 앞 6% ~ 뒤 96% 구간에 고르게 배치한다. 길이를 모르면 쓰지 않는다. */
    private fun parsePlainFallback(plain: String, durationSec: Int): List<Pair<Long, String>> {
        if (durationSec <= 0) return emptyList()
        val lines = plain.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !(it.startsWith("[") && it.endsWith("]")) }
            .map { cleanLyricLine(it) }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val startMs = durationSec * 1000L * 6L / 100L
        val endMs = durationSec * 1000L * 96L / 100L
        val step = ((endMs - startMs).coerceAtLeast(1L)) / lines.size
        val out = ArrayList<Pair<Long, String>>(lines.size)
        for (i in lines.indices) out.add((startMs + step * i) to lines[i])
        return out
    }

    private val tsRegex = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]")

    /** "[01:23.45] 가사" 형태를 (재생ms, 가사) 목록으로 바꾼다. */
    private fun parseLrc(raw: String): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        for (line in raw.split('\n')) {
            val stamps = tsRegex.findAll(line).toList()
            if (stamps.isEmpty()) continue
            val lyric = line.substring(stamps.last().range.last + 1).trim()
            if (lyric.isEmpty()) continue
            for (m in stamps) {
                val mm = m.groupValues[1].toLongOrNull() ?: 0L
                val ss = m.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = m.groupValues[3]
                val frac = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                out.add((mm * 60000L + ss * 1000L + frac) to lyric)
            }
        }
        out.sortBy { it.first }
        return out
    }

    /** posMs까지 시작된 마지막 가사 줄 번호. 아직 첫 줄 전이면 -1. */
    private fun lyricIndexAt(posMs: Long): Int {
        val lines = lyricLines
        if (lines.isEmpty()) return -1
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lines[mid].first <= posMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    /** (이전 줄, 지금 줄, 다음 줄). 간주처럼 12초 넘게 지난 줄은 지금 줄을 비우고 다음 줄만 남긴다. */
    private fun lyricWindowAt(posMs: Long): Triple<String, String, String> {
        val lines = lyricLines
        if (lines.isEmpty()) return Triple("", "", "")
        val idx = lyricIndexAt(posMs)
        if (idx < 0) {
            val next = lines.firstOrNull()?.let { lineForDisplay(it.second) } ?: ""
            return Triple("", "", next)
        }
        // 일반 가사를 비례 배치한 경우는 줄 간격이 12초를 넘어도 지우지 않는다
        val expired = !lyricApprox && posMs - lines[idx].first > LYRIC_GAP_CLEAR_MS
        if (expired) {
            val next = if (idx + 1 < lines.size) lineForDisplay(lines[idx + 1].second) else ""
            return Triple("", "", next)
        }
        val cur = lineForDisplay(lines[idx].second)
        val prev = if (idx - 1 >= 0) lineForDisplay(lines[idx - 1].second) else ""
        val next = if (idx + 1 < lines.size) lineForDisplay(lines[idx + 1].second) else ""
        return Triple(prev, cur, next)
    }

    private fun httpGet(url: String): String? {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (_: Throwable) {
            return null
        }
        return try {
            conn.connectTimeout = 2000
            conn.readTimeout = 2000
            conn.setRequestProperty("User-Agent", "Esp32NaviBridge/1.1 (Android HUD bridge)")
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                conn.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------- 보드 터치 버튼 -> 폰 재생 제어 ----------------

    fun toggle() = main.post { handleToggle() }
    fun next() = main.post {
        autoPlayToken++
        sendKey(KeyEvent.KEYCODE_MEDIA_NEXT)
    }
    fun prev() = main.post {
        autoPlayToken++
        sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    /**
     * 재생 버튼:
     *  - 활성 미디어 세션(멜론이나 지금 재생/일시정지 중인 다른 음악 앱)이 있으면 기존처럼 재생/일시정지.
     *  - 세션이 없으면(멜론을 아직 안 켰거나 스와이프로 닫은 경우) 멜론을 실행한 뒤 재생을 보낸다.
     */
    private fun handleToggle() {
        val token = ++autoPlayToken  // 앞서 예약된 자동 재생·이전 토글 검증 취소
        autoPlayClickedAt = -1
        refreshSessions()
        val c = controller
        if (!isLiveSession(c)) {
            Log.i(TAG, "MEDIA_TOGGLE: 활성 미디어 세션 없음 → 멜론 자동 실행")
            BleNaviManager.updateDebugLog("재생 버튼 → 멜론 자동 실행")
            startMelonAutoPlay()
            return
        }
        val ctrl = c!!
        val wantPlaying = ctrl.playbackState?.state != PlaybackState.STATE_PLAYING
        toggleOnController(ctrl, wantPlaying)
        main.postDelayed({ verifyToggle(token, wantPlaying, attempt = 1) }, TOGGLE_VERIFY_DELAY_MS)
    }

    /** 실제로 살아 있는(재생·일시정지·버퍼링·탐색 중) 세션인지. NONE·STOPPED·ERROR·null은 죽은 세션으로 본다. */
    private fun isLiveSession(c: MediaController?): Boolean {
        val state = c?.playbackState?.state ?: return false
        return when (state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_PAUSED,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
            else -> false
        }
    }

    private fun toggleOnController(c: MediaController, wantPlaying: Boolean) {
        try {
            if (wantPlaying) {
                c.transportControls.play()
                Log.i(TAG, "MEDIA_TOGGLE: play ${c.packageName}")
            } else {
                c.transportControls.pause()
                Log.i(TAG, "MEDIA_TOGGLE: pause ${c.packageName}")
            }
        } catch (t: Throwable) {
            Log.i(TAG, "MEDIA_TOGGLE: transportControls 실패 ${t.javaClass.simpleName}")
        }
        lastMediaPacket = ""
        lastLyricKey = null
    }

    /**
     * 명령 뒤 실제 상태가 wantPlaying이 됐는지 확인한다.
     *  1차 실패: 같은 세션에 명시적 play()/pause() 한 번 재시도 후 500ms 뒤 2차 확인
     *  2차 실패: 재생이면 멜론 자동 실행 경로, 일시정지면 토글 아닌 KEYCODE_MEDIA_PAUSE(마지막 수단)
     */
    private fun verifyToggle(token: Int, wantPlaying: Boolean, attempt: Int) {
        if (token != autoPlayToken) return  // 다른 버튼 입력이 들어와 무효화됨
        refreshSessions()
        val cur = controller
        val isNowPlaying = cur?.playbackState?.state == PlaybackState.STATE_PLAYING
        if (cur != null && isNowPlaying == wantPlaying) {
            lastMediaPacket = ""  // 보드 표시가 실제 상태와 어긋나지 않게 다음 틱에 다시 보내게 한다
            Log.i(TAG, "MEDIA_TOGGLE 검증 성공(${attempt}차): ${cur.packageName} playing=$isNowPlaying")
            return
        }
        if (attempt == 1) {
            val live = cur?.takeIf { isLiveSession(it) }
            if (live != null) {
                try {
                    if (wantPlaying) live.transportControls.play() else live.transportControls.pause()
                    Log.i(TAG, "MEDIA_TOGGLE 검증 실패 → 재시도 ${if (wantPlaying) "play" else "pause"} ${live.packageName}")
                } catch (t: Throwable) {
                    Log.i(TAG, "MEDIA_TOGGLE 재시도 실패 ${t.javaClass.simpleName}")
                }
                BleNaviManager.updateDebugLog("재생/정지 재시도: ${if (wantPlaying) "재생" else "일시정지"}")
            }
            lastMediaPacket = ""
            main.postDelayed({ verifyToggle(token, wantPlaying, attempt = 2) }, TOGGLE_RETRY_VERIFY_DELAY_MS)
            return
        }
        if (wantPlaying) {
            Log.i(TAG, "MEDIA_TOGGLE 검증 2차 실패 → 멜론 자동 실행")
            BleNaviManager.updateDebugLog("재생 실패 → 멜론 자동 실행")
            startMelonAutoPlay()  // autoPlayToken이 증가해 이 검증을 대체한다
        } else {
            Log.i(TAG, "MEDIA_TOGGLE 검증 2차 실패 → KEYCODE_MEDIA_PAUSE 전송")
            BleNaviManager.updateDebugLog("일시정지 실패 → 미디어 일시정지 키")
            dispatchMediaPause()
            lastMediaPacket = ""
            lastLyricKey = null
        }
    }

    /** 토글이 아닌 명시적 일시정지 키. 재생을 되살릴 수 없어 마지막 수단으로만 쓴다. */
    private fun dispatchMediaPause() {
        val app = appContext ?: return
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (t: Throwable) {
            Log.i(TAG, "MEDIA_TOGGLE: KEYCODE_MEDIA_PAUSE dispatch 실패 ${t.javaClass.simpleName}")
        }
    }

    private fun startMelonAutoPlay() {
        val app = appContext ?: return
        val token = ++autoPlayToken
        autoPlayClickedAt = -1
        if (!launchMelon(app)) {
            Log.i(TAG, "Melon 자동 실행 실패: 실행 인텐트 없음")
            BleNaviManager.updateDebugLog("멜론 실행 실패")
            return
        }
        Log.i(TAG, "Melon 자동 실행 요청 완료 → ${AUTO_PLAY_FIRST_DELAY_MS}ms 뒤 재생 전송")
        main.postDelayed({ autoPlayStep(token, attempt = 1) }, AUTO_PLAY_FIRST_DELAY_MS)
    }

    private fun launchMelon(app: Context): Boolean {
        // 접근성 서비스가 살아 있으면 그쪽 startActivity가 백그라운드 액티비티 시작 제한을 받지 않는다
        try {
            val svc = NaviAccessibilityService.instance
            if (svc != null && svc.launchPackage(PKG_MELON, Intent.FLAG_ACTIVITY_SINGLE_TOP)) {
                Log.i(TAG, "Melon launch via accessibility service")
                return true
            }
        } catch (t: Throwable) {
            Log.i(TAG, "Melon accessibility launch 실패: ${t.javaClass.simpleName}")
        }
        val intent = app.packageManager.getLaunchIntentForPackage(PKG_MELON)
        if (intent == null) {
            Log.i(TAG, "Melon launch intent null (설치 안 됨?)")
            return false
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return try {
            app.startActivity(intent)
            Log.i(TAG, "Melon launch via startActivity")
            true
        } catch (t: Throwable) {
            Log.i(TAG, "Melon startActivity 실패: ${t.javaClass.simpleName}")
            false
        }
    }

    private fun autoPlayStep(token: Int, attempt: Int) {
        if (token != autoPlayToken) return
        refreshSessions()
        val c = controller
        if (c?.playbackState?.state == PlaybackState.STATE_PLAYING) {
            Log.i(TAG, "Melon auto-play: 이미 재생 중 (시도 $attempt)")
            if (attempt > 1) BleNaviManager.updateDebugLog("멜론 재생 시작됨")
            autoPlayClickedAt = -1
            return
        }
        // 새로 올라온 멜론 세션(없으면 살아 있는 다른 세션)에 직접 재생을 보낸다
        val melon = c?.takeIf { it.packageName == PKG_MELON && isLiveSession(it) }
            ?: c?.takeIf { isLiveSession(it) }
        if (melon != null) {
            try {
                melon.transportControls.play()
                Log.i(TAG, "Melon auto-play: ${melon.packageName} transportControls.play() (시도 $attempt)")
            } catch (t: Throwable) {
                Log.i(TAG, "Melon auto-play: transportControls.play 실패 ${t.javaClass.simpleName}")
            }
        }
        dispatchMediaPlay()
        lastMediaPacket = ""
        lastLyricKey = null

        // 미디어 세션·미디어 키로 재생이 시작되지 않으면(특히 멜론 콜드 스타트)
        // 접근성 트리에서 멜론 화면의 재생 버튼을 직접 누른다. 1차(1.5초)는 아직 화면 전일 수 있어 2차부터.
        // 재생 버튼은 토글이라 상태 반영 시간을 주려 한 번 누른 뒤에는 두 번의 시도(2초)를 건너뛰고 다시 누른다.
        if (attempt >= 2 && attempt - autoPlayClickedAt >= 2) {
            val clicked = try {
                NaviAccessibilityService.instance?.clickMelonPlayButton() == true
            } catch (t: Throwable) {
                Log.i(TAG, "Melon auto-play: 재생 버튼 클릭 오류 ${t.javaClass.simpleName}")
                false
            }
            if (clicked) {
                autoPlayClickedAt = attempt
                Log.i(TAG, "Melon auto-play: 재생 버튼 클릭 완료 (시도 $attempt)")
            }
        }

        if (attempt < AUTO_PLAY_MAX_ATTEMPTS) {
            Log.i(TAG, "Melon auto-play: ${attempt}차 전송 완료 → ${AUTO_PLAY_RETRY_INTERVAL_MS}ms 뒤 재시도")
            main.postDelayed({ autoPlayStep(token, attempt + 1) }, AUTO_PLAY_RETRY_INTERVAL_MS)
        } else {
            Log.i(TAG, "Melon auto-play: 최대 시도(${AUTO_PLAY_MAX_ATTEMPTS}회) 종료")
        }
    }

    private fun dispatchMediaPlay() {
        val app = appContext ?: return
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            Log.i(TAG, "Melon auto-play: KEYCODE_MEDIA_PLAY dispatch")
        } catch (t: Throwable) {
            Log.i(TAG, "Melon auto-play: dispatchMediaKeyEvent 실패 ${t.javaClass.simpleName}")
        }
    }

    private fun sendKey(keyCode: Int) {
        if (controller == null) refreshSessions()
        val c = controller ?: return
        try {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (c.playbackState?.state == PlaybackState.STATE_PLAYING) {
                        c.transportControls.pause()
                    } else {
                        c.transportControls.play()
                    }
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> c.transportControls.skipToNext()
                else -> c.transportControls.skipToPrevious()
            }
        } catch (_: Throwable) {
        }
        lastMediaPacket = ""
        lastLyricKey = null
    }
}
