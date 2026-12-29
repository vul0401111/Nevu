package com.example.esp32navibridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

class NaviAccessibilityService : AccessibilityService() {

    private var lastRunMs = 0L
    private var scanScheduled = false
    private val pollHandler = Handler(Looper.getMainLooper())
    private var polling = false
    // 하단 바에서 남은 거리를 못 읽기 시작한 시각 (15초 넘으면 보드 값을 지운다)
    private var emptyBottomSince = 0L

    data class TextNode(val top: Int, val left: Int, val text: String, val right: Int = 0, val bottom: Int = 0)

    companion object {
        @Volatile
        var instance: NaviAccessibilityService? = null
            private set

        // 같은 패키지의 접근성 이벤트를 묶어서 전달받는 최대 지연 (XML notificationTimeout과 같은 값, 이전 300ms)
        private const val EVENT_TIMEOUT_MS = 60L
        // 이벤트가 몰려도 노드 읽기를 이 간격보다 자주 돌리지 않는다
        private const val SCAN_MIN_INTERVAL_MS = 50L

        private const val PKG_MELON = "com.iloen.melon"
        private const val LOG_TAG = "NevuNowPlaying"

        // 멜론 재생 버튼 viewId 후보 (btn_play, play_btn, miniplayer_play, btnPlay 등)
        private val MELON_PLAY_ID_REGEX = Regex(
            "(?:^|[_/:])(?:btn_?play|play_?btn|mini_?player_?play|mini_?play|player_?play|play_?button|ib_?play|ic_?play|btnplay|play_?pause)(?:[_0-9]|$)",
            RegexOption.IGNORE_CASE
        )
        // 영어 'play' 단독 단어 (playlist, player, playing 등은 제외)
        private val MELON_PLAY_WORD_REGEX = Regex("(?:^|[^a-z])play(?:[^a-z]|$)", RegexOption.IGNORE_CASE)
        // 재생 버튼이 아닌 라벨을 거르는 단어
        private val MELON_PLAY_EXCLUDE = listOf(
            "일시정지", "정지", "중지", "목록", "반복", "셔플", "이전", "다음", "담기", "좋아요", "북마크",
            "pause", "stop", "list", "repeat", "shuffle", "prev", "next", "queue", "bookmark", "like"
        )
    }

    fun launchPackage(pkg: String, extraFlags: Int = 0): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or extraFlags)
        startActivity(intent)
        return true
    }

    // ---------------- 멜론 재생 버튼 자동 클릭 ----------------

    private data class MelonPlayCandidate(
        val clickTarget: AccessibilityNodeInfo,
        val viewId: String,
        val desc: String,
        val text: String,
        val bounds: Rect,
        val score: Int
    )

    /**
     * 멜론(com.iloen.melon) 화면에서 '재생' 버튼을 찾아 누른다.
     * 멜론을 콜드 스타트한 직후에는 MediaSession·미디어 키로 재생이 시작되지 않는 경우가 있어
     * 접근성 트리의 재생 버튼을 직접 클릭한다. 버튼을 눌렀으면 true.
     */
    fun clickMelonPlayButton(): Boolean {
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            val wins = windows
            if (wins != null) {
                for (w in wins) {
                    val r = w.root ?: continue
                    if (r.packageName?.toString() == PKG_MELON) roots.add(r)
                }
            }
        } catch (_: Throwable) {
        }
        if (roots.isEmpty()) {
            try {
                val r = rootInActiveWindow
                if (r != null && r.packageName?.toString() == PKG_MELON) roots.add(r)
            } catch (_: Throwable) {
            }
        }
        if (roots.isEmpty()) {
            Log.i(LOG_TAG, "멜론 재생 버튼 클릭: 멜론 창 없음")
            return false
        }

        val candidates = ArrayList<MelonPlayCandidate>()
        val counter = IntArray(1)
        for (r in roots) {
            try {
                collectMelonPlayCandidates(r, screenW, screenH, candidates, counter)
            } catch (_: Throwable) {
            }
        }
        val best = candidates.maxByOrNull { it.score }
        if (best == null) {
            Log.i(LOG_TAG, "멜론 재생 버튼 클릭: 일치하는 재생 버튼 없음 (노드 ${counter[0]}개)")
            return false
        }
        val clicked = try {
            best.clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Throwable) {
            false
        }
        Log.i(
            LOG_TAG,
            "멜론 재생 버튼 클릭 ${if (clicked) "성공" else "실패"}: id=${best.viewId} desc=${best.desc} " +
                "text=${best.text} bounds=${best.bounds} score=${best.score}"
        )
        if (clicked) BleNaviManager.updateDebugLog("멜론 재생 버튼 클릭 시도")
        return clicked
    }

    private fun collectMelonPlayCandidates(
        node: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        out: MutableList<MelonPlayCandidate>,
        counter: IntArray
    ) {
        counter[0]++
        val vid = node.viewIdResourceName.orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val txt = node.text?.toString()?.trim().orEmpty()
        val idMatch = MELON_PLAY_ID_REGEX.containsMatchIn(vid)
        val labelMatch = isMelonPlayLabel(desc) || isMelonPlayLabel(txt)
        if (idMatch || labelMatch) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0 && !isWholeScreenRect(rect, screenW, screenH)) {
                val target = findClickableTarget(node)
                if (target != null) {
                    val tRect = Rect()
                    target.getBoundsInScreen(tRect)
                    if (!isWholeScreenRect(tRect, screenW, screenH)) {
                        var score = 0
                        if (idMatch) score += 100
                        if (labelMatch) score += 60
                        // 하단 미니 플레이어 영역을 우선한다
                        if (rect.centerY() >= (screenH * 0.65f).toInt()) score += 50
                        // 화면 가운데의 큰 재생 버튼(플레이어 화면)도 선호
                        val cx = rect.centerX()
                        if (cx in (screenW * 0.38f).toInt()..(screenW * 0.62f).toInt() &&
                            rect.width() in (screenW * 0.10f).toInt()..(screenW * 0.32f).toInt()
                        ) score += 30
                        if (node.isClickable && node.isEnabled) score += 5
                        if (rect.width() <= (screenW * 0.5f).toInt() &&
                            rect.height() <= (screenH * 0.25f).toInt()
                        ) score += 5
                        out.add(MelonPlayCandidate(target, vid, desc, txt, rect, score))
                    }
                }
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectMelonPlayCandidates(child, screenW, screenH, out, counter)
        }
    }

    /** contentDescription/text가 재생 버튼을 가리키는지. 일시정지·목록·반복·셔플·이전·다음 등은 제외한다. */
    private fun isMelonPlayLabel(raw: String): Boolean {
        if (raw.isEmpty() || raw.length > 24) return false
        val label = raw.lowercase()
        if (label.contains("재생 중") || label.contains("재생중")) return false
        if (MELON_PLAY_EXCLUDE.any { label.contains(it) }) return false
        if (raw.contains("재생")) return true
        return MELON_PLAY_WORD_REGEX.containsMatchIn(label)
    }

    private fun isWholeScreenRect(rect: Rect, screenW: Int, screenH: Int): Boolean {
        return rect.width().toLong() * rect.height() > (screenW.toLong() * screenH * 80L / 100L)
    }

    private fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops <= 3) {
            if (cur.isClickable && cur.isEnabled) return cur
            cur = cur.parent
            hops++
        }
        return null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo = serviceInfo?.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            notificationTimeout = EVENT_TIMEOUT_MS
        }
        if (!polling) {
            polling = true
            pollHandler.post(object : Runnable {
                override fun run() {
                    requestScan()
                    pollHandler.postDelayed(this, 250L)
                }
            })
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        polling = false
        scanScheduled = false
        pollHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        val pkg = event.packageName?.toString().orEmpty()
        val fromNavi = pkg.contains("tmap") || pkg.contains("nmap")
        if (fromNavi) {
            // 1차 거리·화살표 글자가 바뀐 순간이므로 500ms 캡처 틱을 기다리지 않고 바로 캡처한다
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
            ) {
                ScreenCaptureManager.requestImmediateCapture()
            }
            requestScan()
        } else if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            // 내비 밖으로 나간 순간(캡처 중지 판단)만 확인한다
            requestScan()
        }
    }

    private val scheduledScan = Runnable {
        scanScheduled = false
        scanNaviWindows()
    }

    /**
     * 접근성 이벤트·250ms 폴링이 몰려도 노드 읽기가 SCAN_MIN_INTERVAL_MS보다 자주 돌지 않게 한다.
     * 간격 안에 들어온 요청은 버리지 않고 남은 시간 뒤로 예약해서 반드시 한 번 읽는다
     * (이전에는 60ms 안에 들어온 이벤트를 그냥 버려서 최대 250ms 폴링까지 늦어질 수 있었다).
     */
    private fun requestScan() {
        val now = SystemClock.uptimeMillis()
        val sinceLast = now - lastRunMs
        if (sinceLast >= SCAN_MIN_INTERVAL_MS) {
            if (scanScheduled) {
                pollHandler.removeCallbacks(scheduledScan)
                scanScheduled = false
            }
            scanNaviWindows()
        } else if (!scanScheduled) {
            scanScheduled = true
            pollHandler.postDelayed(scheduledScan, SCAN_MIN_INTERVAL_MS - sinceLast)
        }
    }

    private fun scanNaviWindows() {
        val now = SystemClock.uptimeMillis()
        lastRunMs = now

        val rawNodes = mutableListOf<TextNode>()
        // 앱 화면의 '최근 안내 원문' 디버그 칸에 보여 줄 원문(글자 + contentDescription) 목록
        val rawDebug = mutableListOf<Pair<Int, String>>()
        var foundPkg: String? = null
        var winBounds = Rect()
        var bestArea = 0

        val allWindows = windows
        if (allWindows != null) {
            for (win in allWindows) {
                val root = win.root ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg.contains("tmap") || pkg.contains("nmap")) {
                    // 네이버지도는 작은 오버레이 창을 같이 올려 둔다. 마지막 창으로 덮어쓰면
                    // 전체화면 판정(fullForeground)이 false로 망가지므로 면적이 가장 큰 창을 고른다 (Build #33)
                    val b = Rect()
                    win.getBoundsInScreen(b)
                    val area = b.width().coerceAtLeast(0) * b.height().coerceAtLeast(0)
                    if (foundPkg == null || area > bestArea) {
                        foundPkg = pkg
                        winBounds = b
                        bestArea = area
                    }
                    collectTextNodes(root, rawNodes, rawDebug)
                }
                root.recycle()
            }
        }

        if (rawNodes.isEmpty()) {
            val root = rootInActiveWindow ?: return
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.contains("tmap") || pkg.contains("nmap")) {
                val b = Rect()
                root.getBoundsInScreen(b)
                val area = b.width().coerceAtLeast(0) * b.height().coerceAtLeast(0)
                if (foundPkg == null || area > bestArea) {
                    foundPkg = pkg
                    winBounds = b
                    bestArea = area
                }
                collectTextNodes(root, rawNodes, rawDebug)
            }
            root.recycle()
        }

        val pkg = foundPkg
        if (pkg == null) {
            try {
                ScreenCaptureManager.setFullNaviVisible(false)
            } catch (t: Throwable) {
            }
            return
        }
        val appCode = if (pkg.contains("tmap")) "TMAP" else "NAVER"
        if (rawNodes.isEmpty()) {
            // 내비 창은 떠 있지만 글자 노드를 하나도 못 읽는 순간에도 창 위치·전체화면 여부와
            // '내비 화면에 있음' 시각은 갱신한다 (layoutAtMs 2.5초·isNaviOnScreen 10초 만료로 화면 캡처가 끊기지 않게)
            if (winBounds.width() > 0 && winBounds.height() > 0) {
                val sh = resources.displayMetrics.heightPixels.coerceAtLeast(1)
                val pipNow = winBounds.height() in 100..(sh * 0.45f).toInt()
                try {
                    ScreenCaptureManager.updateLayout(
                        left = winBounds.left,
                        top = winBounds.top,
                        width = winBounds.width(),
                        height = winBounds.height(),
                        pip = pipNow,
                        cameraTextRect = null,
                        fullForeground = !pipNow && winBounds.height() >= (sh * 0.60f).toInt()
                    )
                    BleNaviManager.noteNaviAccessibilitySeen(appCode)
                } catch (t: Throwable) {
                }
            }
            return
        }
        if (rawDebug.isNotEmpty()) {
            rawDebug.sortBy { it.first }
            val sample = rawDebug.take(30).joinToString(" | ") { "${it.first}:${it.second}" }
            BleNaviManager.updateNaviRawDebug(appCode, sample)
        }
        rawNodes.sortWith(compareBy<TextNode> { it.top }.thenBy { it.left })
        val nodes = mergeSplitUnits(rawNodes)

        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val isPipWindow = winBounds.height() in 100..(screenH * 0.45f).toInt()

        var turnDist = ""
        var dist2 = ""
        var road = ""
        var camSpd = ""
        var camDist = ""
        var camSpdRect: Rect? = null
        var camDistRect: Rect? = null
        var remDist = ""
        var eta = ""
        var screenSpd = -1

        val sortedNodes = nodes.sortedBy { it.top }
        val bannerMaxY = if (isPipWindow) winBounds.top + winBounds.height() / 2 else (screenH * 0.22f).toInt()
        val bannerNodes = sortedNodes.filter { it.top <= bannerMaxY }
        var dir: String? = null
        // 배너에 '지하차도 옆길' 문구가 있으면 다른 노드의 '유턴'·회전 판정보다 우선한다
        // (문구가 노드 하나에 있으면 그 노드 안에서, 여러 노드로 쪼개져 있으면 배너 전체 문구에서 방향을 본다)
        var underpassRaw: String? = null
        var underpassSide: String? = null
        for (n in bannerNodes) {
            val side = UnderpassSide.detect(n.text, appCode)
            if (side != null) {
                dir = side
                underpassRaw = n.text
                underpassSide = side
                break
            }
        }
        if (underpassRaw == null) {
            val bannerText = bannerNodes.joinToString(" ") { it.text }
            val side = UnderpassSide.detect(bannerText, appCode)
            if (side != null) {
                dir = side
                underpassRaw = bannerText
                underpassSide = side
            } else if (UnderpassSide.hasMention(bannerText)) {
                // 방향어가 없는 '지하차도 옆길' 안내 (네이버는 추측하지 않는다)
                underpassRaw = bannerText
            }
        }
        val underpassMentioned = underpassRaw != null
        if (underpassMentioned) {
            BleNaviManager.noteUnderpassEvent(appCode, "화면", underpassRaw.orEmpty(), underpassSide)
        }
        if (dir == null && !underpassMentioned) {
            for (n in bannerNodes) {
                dir = detectDirectionOrNull(n.text, appCode)
                if (dir != null) break
            }
        }
        if (dir == null && !underpassMentioned) {
            val allText = sortedNodes.joinToString(" ") { it.text }
            dir = detectDirectionOrNull(allText, appCode)
        }

        val distRegex = Regex("""(\d+(?:\.\d+)?\s*(?:km|m|Km|M|KM))""")
        val speedLimitRegex = Regex("""^(30|40|50|60|70|80|90|100|110)$""")
        val etaRegex = Regex("""(?:(?:오전|오후)?\s*\d{1,2}:\d{2}\s*(?:AM|PM|도착)?|\d+\s*시간\s*\d+\s*분|\d+\s*분)""")

        if (isPipWindow) {
            // Compact PiP window: top half = turnDist, bottom half = camera + camDist
            val midY = winBounds.top + winBounds.height() / 2
            for (node in nodes) {
                val clean = node.text.replace("\n", " ").trim()
                if (clean.isEmpty()) continue
                if (node.top <= midY) {
                    val m = distRegex.find(clean)
                    if (m != null && turnDist.isEmpty()) turnDist = m.value.replace(" ", "")
                } else {
                    if (speedLimitRegex.matches(clean) && camSpd.isEmpty()) {
                        camSpd = clean
                    } else {
                        val m = distRegex.find(clean)
                        if (m != null && camDist.isEmpty()) camDist = m.value.replace(" ", "")
                    }
                }
            }
        } else {
            // Fullscreen TMAP / Naver Map layout zones
            // 네이버지도는 현재 속도가 y≈0.316~0.351, 제한속도 표지(빨간 원 숫자)가 y≈0.365~0.433에 따로 떠서
            // 티맵 좌표(camMaxY=0.385, spdMinY=0.34)를 그대로 쓰면 제한속도를 현재 속도로 읽는다 (Build #34)
            val isNaver = appCode == "NAVER"
            val mainTurnMaxY = (screenH * 0.165f).toInt()
            val subTurnMaxY = (screenH * 0.225f).toInt()
            val camMinY = (screenH * if (isNaver) 0.36f else 0.22f).toInt()
            val camMaxY = (screenH * if (isNaver) 0.50f else 0.385f).toInt()
            val spdMinY = (screenH * if (isNaver) 0.28f else 0.34f).toInt()
            val spdMaxY = (screenH * if (isNaver) 0.36f else 0.46f).toInt()
            val camMaxX = (screenW * 0.35f).toInt()
            // 창 실제 좌표(winBounds) 기준으로 하단 바를 읽어 내비바/상태바 높이 차이를 피한다
            val bottomStartY = winBounds.top + (winBounds.height() * 0.83f).toInt()
            val bottomMaxY = winBounds.bottom

            for (node in nodes) {
                val y = node.top
                val x = node.left
                val clean = node.text.replace("\n", " ").trim()
                if (clean.isEmpty()) continue

                if (y <= mainTurnMaxY) {
                    val distMatch = distRegex.find(clean)
                    if (distMatch != null && !clean.contains("km/h", ignoreCase = true) && turnDist.isEmpty()) {
                        turnDist = distMatch.value.replace(" ", "")
                    } else if (road.isEmpty() && isValidRoadLabel(clean)) {
                        road = clean
                    }
                } else if (y <= subTurnMaxY) {
                    val distMatch = distRegex.find(clean)
                    if (distMatch != null && !clean.contains("km/h", ignoreCase = true) && dist2.isEmpty()) {
                        dist2 = distMatch.value.replace(" ", "")
                    }
                } else if (isNaver && y in spdMinY..spdMaxY && x <= camMaxX) {
                    // 네이버지도 전용: 현재 속도 구간을 제한속도 구간보다 먼저 읽는다
                    val spdVal = clean.toIntOrNull()
                    if (spdVal != null && spdVal in 0..250 && screenSpd < 0) {
                        screenSpd = spdVal
                    }
                } else if (y in camMinY..camMaxY && x <= camMaxX) {
                    if (speedLimitRegex.matches(clean) && camSpd.isEmpty() && camDist.isEmpty()) {
                        camSpd = clean
                        camSpdRect = Rect(node.left, node.top, node.right, node.bottom)
                    } else {
                        val distMatch = distRegex.find(clean)
                        if (distMatch != null && camDist.isEmpty() && !clean.contains("km/h", ignoreCase = true)) {
                            camDist = distMatch.value.replace(" ", "")
                            camDistRect = Rect(node.left, node.top, node.right, node.bottom)
                        } else if (!isNaver) {
                            // 네이버지도는 제한속도 표지를 현재 속도로 폴백하지 않는다
                            val spdVal = clean.toIntOrNull()
                            if (spdVal != null && spdVal in 0..250 && y >= spdMinY && screenSpd < 0) {
                                screenSpd = spdVal
                            }
                        }
                    }
                } else if (!isNaver && y in spdMinY..spdMaxY && x <= camMaxX) {
                    val spdVal = clean.toIntOrNull()
                    if (spdVal != null && spdVal in 0..250 && screenSpd < 0) {
                        screenSpd = spdVal
                    }
                }
            }

            // ---- 하단 바(남은 거리·도착 시각) ----
            // 하단 바 영역에서 가장 아래쪽에 있는 거리 글자를 남은 거리로 본다.
            // "도착"/"분"이 있는 줄이 있으면 그 줄(35px 이내)을 우선한다.
            val bottomCandidates = mutableListOf<Pair<Int, String>>()
            var arrivalLineY = -1
            for (i in nodes.indices) {
                val node = nodes[i]
                if (node.top !in bottomStartY..bottomMaxY) continue
                val merged = mergedTextAt(nodes, i).replace("\n", " ").trim()
                if (merged.isEmpty()) continue
                if (node.text.contains("도착") || node.text.contains("분")) {
                    if (arrivalLineY < 0 || node.top < arrivalLineY) arrivalLineY = node.top
                }
                val distMatch = distRegex.find(merged)
                if (distMatch != null && !merged.contains("km/h", ignoreCase = true)) {
                    bottomCandidates.add(node.top to distMatch.value.replace(" ", ""))
                }
                if (eta.isEmpty()) {
                    val etaMatch = etaRegex.find(merged)
                    if (etaMatch != null) eta = etaMatch.value.trim()
                }
            }
            if (bottomCandidates.isNotEmpty()) {
                val picked = if (arrivalLineY >= 0) {
                    val sameLine = bottomCandidates.filter { abs(it.first - arrivalLineY) <= 35 }
                    val pool = if (sameLine.isNotEmpty()) sameLine else bottomCandidates
                    pool.maxByOrNull { it.first }
                } else {
                    bottomCandidates.maxByOrNull { it.first }
                }
                if (picked != null) remDist = picked.second
            }

            if (camDist.isNotEmpty() && camSpd.isEmpty()) {
                camSpd = "!"
            }
        }

        val sample = nodes.take(15).joinToString(" | ") { "${it.top}:${it.text}" }
        BleNaviManager.updateDebugLog("읽은 글씨($appCode): $sample")

        // 안내가 끝났거나 하단 바를 15초 넘게 못 읽으면 보드에 남아 있는 옛 남은 거리를 지운다
        if (turnDist.isEmpty() && remDist.isEmpty()) {
            if (emptyBottomSince == 0L) emptyBottomSince = now
        } else {
            emptyBottomSince = 0L
        }
        if (emptyBottomSince > 0L && (now - emptyBottomSince) > 15000L) {
            BleNaviManager.clearRemaining(applicationContext)
        }

        val resolvedCamRect = camSpdRect ?: camDistRect?.let { dr ->
            val side = (screenW * 0.210f).toInt().coerceAtLeast(100)
            val cx = dr.centerX()
            // 실제 티맵 스샷 실측: 아이콘 중심이 거리 알약 상단(dr.top)보다 side*0.42 위에 있음
            val cy = (dr.top - (side * 0.42f).toInt()).coerceAtLeast(side / 2)
            Rect(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
        }

        // 화면 캡처(옵션 1)가 자를 위치를 정확히 잡을 수 있게 창 위치와 카메라 표지 위치를 넘긴다.
        // 조기 return 보다 먼저 호출해야 한다: 네이버지도처럼 거리·방향 글자가 안 읽히는 순간에도
        // fullNaviVisible이 유지돼 화살표(IMG1/IMG2) 캡처가 끊기지 않는다 (Build #32 수정)
        try {
            val isFullScreenNavi = !isPipWindow && winBounds.height() >= (screenH * 0.60f).toInt()
            ScreenCaptureManager.updateLayout(
                left = winBounds.left,
                top = winBounds.top,
                width = winBounds.width(),
                height = winBounds.height(),
                pip = isPipWindow,
                cameraTextRect = resolvedCamRect,
                fullForeground = isFullScreenNavi
            )
        } catch (t: Throwable) {
        }

        if (turnDist.isEmpty() && camSpd.isEmpty() && camDist.isEmpty() && remDist.isEmpty() && dir == null) {
            // 글자는 비었지만 내비 화면은 떠 있다 — 화면 캡처의 isNaviOnScreen(10초)이 만료되지 않게 시각만 갱신
            try {
                BleNaviManager.noteNaviAccessibilitySeen(appCode)
            } catch (t: Throwable) {
            }
            return
        }

        BleNaviManager.updateFromAccessibility(
            context = applicationContext,
            appCode = appCode,
            dir = dir,
            dist = turnDist,
            dist2 = dist2,
            road = sanitize(road),
            eta = sanitize(eta),
            rem = sanitize(remDist),
            camSpd = camSpd,
            camDist = camDist,
            screenSpd = screenSpd
        )
    }

    override fun onInterrupt() {}

    /**
     * "5.2" + "km", "500" + "m" 처럼 숫자와 단위가 다른 노드로 내려오면
     * 같은 줄(y 차이 25px 이내)의 바로 오른쪽 단위 글자를 붙여서 돌려준다.
     */
    private fun mergedTextAt(nodes: List<TextNode>, index: Int): String {
        val base = nodes[index]
        val numRegex = Regex("""^\d+(?:\.\d+)?$""")
        val unitRegex = Regex("""^(?:km|m|Km|M|KM|분|시간)$""")
        if (!numRegex.matches(base.text)) return base.text
        var bestIdx = -1
        var bestDist = Int.MAX_VALUE
        for (j in nodes.indices) {
            if (j == index) continue
            val other = nodes[j]
            if (!unitRegex.matches(other.text)) continue
            if (abs(other.top - base.top) > 25) continue
            if (other.left < base.left) continue
            val d = other.left - base.left
            if (d > 200) continue
            // 중간에 다른 숫자나 글자("분", "3.5" 등)가 끼어 있으면 합치지 않는다
            val hasBetween = nodes.indices.any { k ->
                k != index && k != j &&
                    abs(nodes[k].top - base.top) <= 30 &&
                    nodes[k].left > base.left && nodes[k].left < other.left
            }
            if (!hasBetween && d < bestDist) {
                bestDist = d
                bestIdx = j
            }
        }
        return if (bestIdx >= 0) base.text + nodes[bestIdx].text else base.text
    }

    private fun mergeSplitUnits(raw: List<TextNode>): List<TextNode> {
        val out = mutableListOf<TextNode>()
        val used = BooleanArray(raw.size)
        val numRegex = Regex("""^\d+(?:\.\d+)?$""")
        val unitRegex = Regex("""^(?:km|m|Km|M|KM|분|시간)$""")
        for (i in raw.indices) {
            if (used[i]) continue
            val cur = raw[i]
            if (numRegex.matches(cur.text)) {
                var bestJ = -1
                var bestDist = Int.MAX_VALUE
                for (j in raw.indices) {
                    if (i == j || used[j]) continue
                    val nxt = raw[j]
                    if (unitRegex.matches(nxt.text) &&
                        abs(cur.top - nxt.top) <= 90 &&
                        nxt.left >= cur.left &&
                        (nxt.left - cur.left) <= 220
                    ) {
                        // cur과 nxt 사이에 다른 노드가 있으면("6" ... "분" "3.5" "km") 건너뛴다
                        val hasBetween = raw.indices.any { k ->
                            k != i && k != j && !used[k] &&
                                abs(raw[k].top - cur.top) <= 60 &&
                                raw[k].left > cur.left && raw[k].left < nxt.left
                        }
                        val d = nxt.left - cur.left
                        if (!hasBetween && d < bestDist) {
                            bestDist = d
                            bestJ = j
                        }
                    }
                }
                if (bestJ >= 0) {
                    val nxt = raw[bestJ]
                    out.add(TextNode(cur.top, cur.left, cur.text + nxt.text, nxt.right, nxt.bottom))
                    used[i] = true
                    used[bestJ] = true
                    continue
                }
            }
            used[i] = true
            out.add(cur)
        }
        return out
    }

    private fun isValidRoadLabel(clean: String): Boolean {
        if (clean.length !in 2..20) return false
        if (clean.all { it.isDigit() || it == '.' || it == ',' }) return false
        if (clean.all { it.isLetter() && it.code < 128 }) return false
        val ignore = listOf("신호과속", "구간단속", "이동식", "고정식", "안내 중")
        if (ignore.any { clean == it }) return false
        return true
    }

    private fun collectTextNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<TextNode>,
        debug: MutableList<Pair<Int, String>>? = null
    ) {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val rect = Rect()
        node.getBoundsInScreen(rect)

        if (text.isNotEmpty()) {
            out.add(TextNode(rect.top, rect.left, text, rect.right, rect.bottom))
            if (debug != null) {
                val descPart = if (desc.isNotEmpty() && desc != text) " [desc:$desc]" else ""
                debug.add(rect.top to (text + descPart))
            }
        } else if (desc.isNotEmpty()) {
            out.add(TextNode(rect.top, rect.left, desc, rect.right, rect.bottom))
            if (debug != null) debug.add(rect.top to "[desc]$desc")
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectTextNodes(child, out, debug)
            child.recycle()
        }
    }

    private fun detectDirectionOrNull(txt: String, appCode: String): String? {
        // 지하차도 옆길 전용 판정 — 기존 유턴·회전 후보보다 먼저 본다 (일반 유턴/좌회전은 그대로)
        UnderpassSide.detect(txt, appCode)?.let { return it }
        val candidates = listOf(
            "유턴" to "UTURN",
            "U턴" to "UTURN",
            "회전교차로" to "ROUNDABOUT",
            "좌회전" to "LEFT",
            "우회전" to "RIGHT",
            "왼쪽 방향" to "SLIGHT_LEFT",
            "좌측" to "SLIGHT_LEFT",
            "오른쪽 방향" to "SLIGHT_RIGHT",
            "우측" to "SLIGHT_RIGHT",
            "직진" to "STRAIGHT",
            "목적지 부근" to "ARRIVE",
            "목적지 도착" to "ARRIVE",
            "도착했습니다" to "ARRIVE"
        )
        var bestIdx = Int.MAX_VALUE
        var bestDir: String? = null
        for ((kw, code) in candidates) {
            val idx = txt.indexOf(kw)
            if (idx >= 0 && idx < bestIdx) {
                bestIdx = idx
                bestDir = code
            }
        }
        return bestDir
    }

    private fun sanitize(s: String): String {
        return s.replace("|", " ").replace("\n", " ").trim()
    }
}
