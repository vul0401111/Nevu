package com.example.esp32navibridge

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
 *  LYRIC|지금 가사 한 줄          (LRCLIB에서 받은 동기화 가사를 재생 위치에 맞춰 고른다)
 *  IMGB|idx|total|base64         96x96 RGB565 앨범 커버 (곡이 바뀔 때 한 번만)
 *
 * 알림 접근 권한이 있어야 MediaSession 목록을 읽을 수 있다.
 */
object NowPlayingManager {
    private const val PKG_MELON = "com.iloen.melon"
    private const val TICK_MS = 150L
    private const val COVER_SIZE = 96
    private const val ART_WAIT_MS = 4000L
    private const val LYRIC_MAX_CHARS = 40
    private const val LYRIC_LEAD_MS = 1100L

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
    private var lastLyric: String? = null

    private var lyricLines: List<Pair<Long, String>> = emptyList()
    private var lyricRequestKey = ""
    private var notificationArt: Bitmap? = null

    private var started = false
    private var lastScanMs = 0L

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
        lastLyric = null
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

        val trackKey = "$title|$artist|$durSec"
        if (trackKey != currentTrackKey) {
            currentTrackKey = trackKey
            trackStartedMs = SystemClock.elapsedRealtime()
            artHandledForTrack = false
            notificationArt = null
            lastMediaPacket = ""
            lastLyric = null
            lastTrackLabel = if (artist.isEmpty()) title else "$title · $artist"
            requestLyrics(title, artist, durSec)
        }

        // ---- MEDIA 패킷 (값이 바뀔 때만) ----
        val packet = "$title|$artist|${if (playing) 1 else 0}|$posSec|$durSec"
        if (packet != lastMediaPacket) {
            lastMediaPacket = packet
            BleNaviManager.sendMedia(app, title, artist, playing, posSec, durSec)
        }

        // ---- 앨범 커버 (곡마다 한 번) ----
        sendArtIfReady()

        // ---- 가사 (BLE·렌더 지연 보정 위해 LYRIC_LEAD_MS만큼 먼저 띄운다) ----
        val line = lyricAt(posMs + LYRIC_LEAD_MS).take(LYRIC_MAX_CHARS)
        if (line != lastLyric) {
            lastLyric = line
            BleNaviManager.sendLyric(app, line)
        }
    }

    private fun clearEverything(app: Context) {
        currentTrackKey = ""
        lyricRequestKey = ""
        lyricLines = emptyList()
        lastLyric = null
        lastMediaPacket = "CLEARED"
        lastTrackLabel = ""
        artHandledForTrack = true
        notificationArt = null
        BleNaviManager.sendMedia(app, "", "", false, 0, 0)
        BleNaviManager.sendLyric(app, "")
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
        // 1) 멜론  2) 실제 재생 중인 세션  3) 제목이라도 있는 세션
        var best = list.firstOrNull { c ->
            c.packageName == PKG_MELON && c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) != null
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
            lastLyric = null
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

    private fun requestLyrics(title: String, artist: String, durationSec: Int) {
        val key = "$title|$artist|$durationSec"
        if (lyricRequestKey == key) return
        lyricRequestKey = key
        lyricLines = emptyList()
        lastLyric = null
        lyricExecutor.execute {
            val parsed = try {
                fetchLyrics(title, artist, durationSec)
            } catch (t: Throwable) {
                emptyList()
            }
            main.post {
                if (lyricRequestKey == key) {
                    lyricLines = parsed
                    lastLyric = null
                    BleNaviManager.updateDebugLog(
                        if (parsed.isEmpty()) "가사 없음: $title" else "가사 ${parsed.size}줄: $title"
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
        // "비비 (BIBI)" 처럼 괄호 안에 영문명이 있으면 우선 뽑고, 아니면 앞 이름 사용
        val m = Regex("\\(([A-Za-z0-9 .'-]{2,})\\)").find(first)
        return m?.groupValues?.getOrNull(1)?.trim()
            ?: first.replace(Regex("\\s*\\([^)]*\\)"), "").trim()
    }

    private fun fetchLyrics(title: String, artist: String, durationSec: Int): List<Pair<Long, String>> {
        val cTitle = cleanTitle(title).ifEmpty { title }
        val noParenTitle = cTitle.replace(Regex("\\s*\\([^)]*\\)"), "").trim()
        val parenSubTitle = Regex("\\(([^)]{2,})\\)").find(cTitle)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val cArtist = mainArtist(artist).ifEmpty { artist }

        val encArtist = URLEncoder.encode(artist, "UTF-8")
        val encTitle = URLEncoder.encode(title, "UTF-8")
        val encQ1 = URLEncoder.encode("$cTitle $cArtist".trim(), "UTF-8")
        val encQ2 = URLEncoder.encode(cTitle, "UTF-8")

        val urls = ArrayList<String>()
        if (durationSec > 0) {
            urls.add("https://lrclib.net/api/get?artist_name=$encArtist&track_name=$encTitle&duration=$durationSec")
        } else {
            urls.add("https://lrclib.net/api/get?artist_name=$encArtist&track_name=$encTitle")
        }
        urls.add("https://lrclib.net/api/search?artist_name=$encArtist&track_name=$encTitle")
        if (cArtist.isNotEmpty()) {
            urls.add("https://lrclib.net/api/search?q=$encQ1")
        }
        urls.add("https://lrclib.net/api/search?q=$encQ2")
        if (noParenTitle.isNotEmpty() && noParenTitle != cTitle) {
            urls.add("https://lrclib.net/api/search?q=" + URLEncoder.encode("$noParenTitle $cArtist".trim(), "UTF-8"))
            urls.add("https://lrclib.net/api/search?q=" + URLEncoder.encode(noParenTitle, "UTF-8"))
        }
        if (parenSubTitle.isNotEmpty()) {
            urls.add("https://lrclib.net/api/search?q=" + URLEncoder.encode("$parenSubTitle $cArtist".trim(), "UTF-8"))
        }

        for (u in urls) {
            val body = httpGet(u) ?: continue
            val synced = extractSyncedLyrics(body, durationSec) ?: continue
            val parsed = parseLrc(synced)
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun extractSyncedLyrics(body: String, durationSec: Int): String? {
        val text = body.trim()
        if (text.isEmpty()) return null
        return try {
            if (text.startsWith("[")) {
                val arr = JSONArray(text)
                var best: String? = null
                var bestDiff = Int.MAX_VALUE
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val s = o.optString("syncedLyrics", "")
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
                val s = o.optString("syncedLyrics", "")
                if (s.isBlank() || s == "null") null else s
            }
        } catch (_: Throwable) {
            null
        }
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

    private fun lyricAt(posMs: Long): String {
        val lines = lyricLines
        if (lines.isEmpty()) return ""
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
        if (found < 0) return ""
        // 간주처럼 12초 넘게 지난 가사는 화면에서 지운다
        if (posMs - lines[found].first > 12000L) return ""
        return lines[found].second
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

    fun toggle() = sendKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    fun next() = sendKey(KeyEvent.KEYCODE_MEDIA_NEXT)
    fun prev() = sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    private fun sendKey(keyCode: Int) {
        main.post {
            if (controller == null) refreshSessions()
            val c = controller ?: return@post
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
            lastLyric = null
        }
    }
}
