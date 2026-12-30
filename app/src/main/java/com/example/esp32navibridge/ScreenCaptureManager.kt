package com.example.esp32navibridge

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.WindowManager
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * 티맵 화면을 0.5초에 한 번 캡처해서
 *  - 회전 아이콘(IMG1), 다음 안내 화살표(IMG2), 과속카메라 표지(IMGC)
 *  - 내 위치 주변 지도(IMGM, 2.5초에 한 번)
 * 를 RGB332로 만들어 ESP32 보드로 보낸다.
 * 화면 캡처가 꺼져 있으면 아무 것도 보내지 않고, 보드는 기존 화살표(벡터) 모드로 그린다.
 */
object ScreenCaptureManager {

    private const val TAG_IMG1 = "IMG1"
    private const val TAG_IMG2 = "IMG2"
    private const val TAG_IMGC = "IMGC"
    private const val TAG_IMGM = "IMGM"

    // ---- 화면 캡처 의도(capture_wanted) 영구 저장 (Build #35) ----
    // 사용자가 화면 공유를 한 번 허용하면 켜짐으로 저장하고,
    // 4번 버튼으로 직접 끌 때만 꺼짐으로 바꾼다.
    // 시스템이 캡처를 끊어도(화면 꺼짐 등) 이 값은 지우지 않아 앱을 다시 열면 자동으로 복구한다.
    private const val PREFS_NAME = "navi_prefs"
    private const val KEY_CAPTURE_WANTED = "capture_wanted"

    fun isCaptureWanted(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CAPTURE_WANTED, false)

    fun setCaptureWanted(context: Context, wanted: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CAPTURE_WANTED, wanted).apply()
    }

    // 캡처 해상도 배율 (화면의 절반 크기로 받아 메모리/발열을 줄인다)
    private const val CAPTURE_SCALE = 0.5f

    // 보드로 보낼 이미지 크기
    private const val IMG1_SIZE = 48
    private const val IMG2_SIZE = 24
    // 과속카메라 표지는 보드 출력(62x62)과 1:1 원본으로 받아 숫자가 선명하게 나오게 한다
    private const val IMGC_SIZE = 62
    // 미니맵은 80x60으로 받아 보드에서 160x120으로 2배 확대해 그린다
    private const val IMGM_W = 80
    private const val IMGM_H = 60

    // ---- 티맵 세로 화면 기준 자르기 위치 (전체 화면 대비 비율) ----
    // 1번(큰 화살표) : 초록 안내판 왼쪽 위
    private const val IMG1_CX = 0.145f
    private const val IMG1_CY = 0.105f
    private const val IMG1_SIDE = 0.18f
    // 2번(다음 안내 작은 화살표) : 안내판 아래 두 번째 줄 왼쪽
    // 네이버지도 스크린샷 실측(2026-12-29): 작은 화살표 cx=0.1002, cy=0.1880 → CY만 0.193 → 0.188 보정
    private const val IMG2_CX = 0.10f
    private const val IMG2_CY = 0.188f
    private const val IMG2_SIDE = 0.075f
    // 과속카메라 표지 (글자 위치를 못 읽었을 때 쓰는 기본값)
    // CY: 표지 원이 위로 잘리지 않도록 0.298 → 0.306으로 조금 내렸다
    private const val IMGC_CX = 0.150f
    private const val IMGC_CY = 0.285f
    private const val IMGC_SIDE = 0.210f

    // ---- 미니맵 자르기 영역 ----
    // 내 위치 화살표와 앞쪽 경로가 함께 보이도록 창 아래쪽 가운데를 자른다.
    // (화살표가 잘리면 MINIMAP_CY 를 0.73~0.75 쪽으로 조금 내리면 된다)
    private const val MINIMAP_CX = 0.50f
    private const val MINIMAP_CY = 0.715f
    private const val MINIMAP_WFRAC = 0.58f

    // 티맵이 작은 화면(PiP)으로 떠 있을 때 : 창의 왼쪽 위 40% 안에 화살표가 있다
    private const val PIP_CX = 0.20f
    private const val PIP_CY = 0.20f
    private const val PIP_SIDE = 0.38f

    private const val SAMPLE_PERIOD_MS = 500L
    // 접근성 이벤트로 바로 캡처할 때의 최소 간격. 이벤트가 몰려도 120ms에 한 번만 캡처한다
    private const val IMMEDIATE_MIN_INTERVAL_MS = 120L
    private const val LAYOUT_FRESH_MS = 20000L
    // 접근성 이벤트가 신호 대기 등으로 2.5초 넘게 안 와도 캡처가 멈추지 않게 10초로 완화 (Build #33)
    private const val LAYOUT_EXPIRE_MS = 10000L
    // 디버그 칸 표시용 captureOnce() 결과 사유
    private const val REASON_NOT_FULL = "전체내비=false"
    private const val SEND_SENT = 1
    private const val SEND_SAME = 0
    private const val SEND_NONE = -1
    // 미니맵 전송 간격 (0.25초 틱 기준 8틱 = 2.0초). BLE 대역폭을 글자에 양보한다
    private const val MINIMAP_EVERY_TICKS = 8
    // 전송 큐가 이만큼 밀려 있으면 이번 미니맵은 건너뛴다
    private const val MINIMAP_BACKLOG_LIMIT = 15

    @Volatile
    var isRunning: Boolean = false
        private set

    // 시스템(MediaProjection.Callback.onStop)이 캡처를 끊었는지 (디버그 표시용)
    @Volatile
    private var stoppedBySystem: Boolean = false

    private val stateListeners = mutableListOf<(Boolean) -> Unit>()

    fun addStateListener(listener: (Boolean) -> Unit) {
        synchronized(stateListeners) {
            if (!stateListeners.contains(listener)) stateListeners.add(listener)
        }
    }

    fun removeStateListener(listener: (Boolean) -> Unit) {
        synchronized(stateListeners) {
            stateListeners.remove(listener)
        }
    }

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    @Volatile
    private var worker: Handler? = null
    // 이벤트 즉시 캡처 디바운스(메인 스레드 요청 + 캡처 스레드 실행)
    private val immediateLock = Any()
    private val immediateThrottle = CaptureThrottle(IMMEDIATE_MIN_INTERVAL_MS)

    private var appCtx: Context? = null
    private var fullW = 0
    private var fullH = 0
    private var capW = 0
    private var capH = 0

    // 접근성 서비스가 알려준 내비 창 위치 (화면 픽셀 좌표)
    private var winLeft = 0
    private var winTop = 0
    private var winW = 0
    private var winH = 0
    private var isPip = false
    private var hasCamRect = false
    private val camRect = Rect()
    private var layoutAtMs = 0L

    private var hash1 = -1
    private var hash2 = -1
    private var hashC = -1
    private var hashM = -1
    private var ticksSinceResend = 0
    private var minimapTick = 0
    // 마지막으로 IMG1(1차 회전 화살표)을 실제로 보낸 시각 (디버그 칸 표시용)
    @Volatile
    private var lastImg1SentMs = 0L
    // 디버그 칸 표시용: captureOnce()의 마지막 사유와, '전체내비=false'를 빼고 마지막으로 막힌/성공한 사유
    @Volatile
    private var lastReason = ""
    @Volatile
    private var lastNonNavReason = ""

    // ---------------- 시작 / 종료 ----------------

    fun start(context: Context, resultCode: Int, data: Intent?): Boolean {
        if (data == null) return false
        val ctx = context.applicationContext
        releaseProjection()

        val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return false
        val proj: MediaProjection? = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (t: Throwable) {
            null
        }
        if (proj == null) return false

        val size = screenSize(ctx)
        fullW = size.first
        fullH = size.second
        capW = ((fullW * CAPTURE_SCALE).toInt() / 2) * 2
        capH = ((fullH * CAPTURE_SCALE).toInt() / 2) * 2
        if (capW < 64 || capH < 64) {
            try {
                proj.stop()
            } catch (t: Throwable) {
            }
            return false
        }
        val dpi = (ctx.resources.displayMetrics.densityDpi * CAPTURE_SCALE).toInt().coerceAtLeast(72)

        val thread = HandlerThread("esp32navi-capture")
        thread.start()
        val h = Handler(thread.looper)

        val reader = try {
            ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        } catch (t: Throwable) {
            thread.quitSafely()
            try {
                proj.stop()
            } catch (t2: Throwable) {
            }
            return false
        }

        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                // 시스템이 화면 공유를 끊으면(화면 꺼짐·시스템 종료 등) 세션만 정리하고
                // capture_wanted 는 절대 지우지 않는다 (Build #35 — 앱을 다시 열면 자동 복구)
                stoppedBySystem = true
                stop(true)
            }
        }
        try {
            proj.registerCallback(cb, h)
        } catch (t: Throwable) {
        }

        var vd: VirtualDisplay? = null
        try {
            vd = proj.createVirtualDisplay(
                "esp32navi-capture",
                capW,
                capH,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                h
            )
        } catch (t: Throwable) {
            vd = null
        }
        if (vd == null) {
            try {
                reader.close()
            } catch (t: Throwable) {
            }
            thread.quitSafely()
            try {
                proj.stop()
            } catch (t: Throwable) {
            }
            return false
        }

        projection = proj
        projectionCallback = cb
        virtualDisplay = vd
        imageReader = reader
        workerThread = thread
        worker = h
        appCtx = ctx
        hash1 = -1
        hash2 = -1
        hashC = -1
        hashM = -1
        minimapTick = 0
        lastImg1SentMs = 0L
        lastReason = ""
        lastNonNavReason = ""
        stoppedBySystem = false
        synchronized(immediateLock) { immediateThrottle.reset() }
        isRunning = true
        h.postDelayed(tick, 1200L)
        notifyState()
        notifyCaptureDebug()
        return true
    }

    fun stop(clearIcons: Boolean) {
        val wasRunning = isRunning
        isRunning = false
        val h = worker
        h?.removeCallbacksAndMessages(null)
        synchronized(immediateLock) { immediateThrottle.reset() }
        try {
            virtualDisplay?.release()
        } catch (t: Throwable) {
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (t: Throwable) {
        }
        imageReader = null
        releaseProjection()
        try {
            workerThread?.quitSafely()
        } catch (t: Throwable) {
        }
        workerThread = null
        worker = null

        if (clearIcons) {
            val ctx = appCtx
            if (ctx != null) BleNaviManager.sendIconReset(ctx)
        }
        hash1 = -1
        hash2 = -1
        hashC = -1
        hashM = -1
        minimapTick = 0
        lastImg1SentMs = 0L
        if (wasRunning) notifyState()
        notifyCaptureDebug()
    }

    private fun releaseProjection() {
        val p = projection
        projection = null
        val cb = projectionCallback
        projectionCallback = null
        if (p == null) return
        if (cb != null) {
            try {
                p.unregisterCallback(cb)
            } catch (t: Throwable) {
            }
        }
        try {
            p.stop()
        } catch (t: Throwable) {
        }
    }

    private fun notifyState() {
        val running = isRunning
        val snapshot = synchronized(stateListeners) { stateListeners.toList() }
        for (listener in snapshot) {
            try {
                listener(running)
            } catch (t: Throwable) {
            }
        }
    }

    /**
     * BLE 가 새로 연결되면 그림을 한 번 더 보내 준다.
     */
    fun onBleConnected() {
        hash1 = -1
        hash2 = -1
        hashC = -1
        hashM = -1
        minimapTick = 0
    }

    @Volatile
    private var fullNaviVisible: Boolean = false

    /** 디버그 칸 표시용: 전체 화면 내비가 보인다고 판정 중인지 */
    fun isFullNaviVisible(): Boolean = fullNaviVisible

    /** 디버그 칸 표시용: 마지막 IMG1 전송 시각(ms). 보낸 적 없으면 0 */
    fun lastImg1SentMs(): Long = lastImg1SentMs

    /**
     * 디버그 칸 표시용: captureOnce()가 마지막으로 막혔거나 성공한 사유.
     * 사용자가 Nevu 앱으로 돌아오면 fullNaviVisible이 false로 바뀌지만,
     * 직전 주행 중 가장 최근 사유(lastNonNavReason)는 보존해서 함께 보여 준다.
     */
    fun lastCaptureStatus(): String {
        if (!isRunning) {
            val wanted = appCtx?.let { isCaptureWanted(it) } ?: false
            return when {
                stoppedBySystem && wanted -> "꺼짐(시스템 중지·자동복구 대기)"
                wanted -> "꺼짐(자동복구 대기)"
                else -> "꺼짐"
            }
        }
        val r = lastReason
        if (r.isEmpty()) return "대기"
        if (r == REASON_NOT_FULL && lastNonNavReason.isNotEmpty()) return "$lastNonNavReason (지금 전체내비=false)"
        return r
    }

    /** 디버그 칸 표시용: 접근성 서비스가 마지막으로 알려준 내비 창 크기 */
    fun lastWinSize(): String = if (winW > 0 && winH > 0) "${winW}x${winH}" else "-"

    // 사유가 바뀔 때만 디버그 칸을 갱신한다 (500ms 틱마다 호출하지 않도록)
    private fun setCaptureReason(reason: String) {
        val changed = lastReason != reason
        lastReason = reason
        if (reason != REASON_NOT_FULL) lastNonNavReason = reason
        if (changed) notifyCaptureDebug()
    }

    private fun notifyCaptureDebug() {
        try {
            BleNaviManager.notifyRawDebug()
        } catch (t: Throwable) {
        }
    }

    fun setFullNaviVisible(visible: Boolean) {
        if (fullNaviVisible != visible) {
            fullNaviVisible = visible
            notifyCaptureDebug()
        }
    }

    /**
     * 접근성 서비스가 읽은 내비 창 위치를 받아 자르기 위치를 더 정확하게 잡는다.
     */
    fun updateLayout(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        pip: Boolean,
        cameraTextRect: Rect?,
        fullForeground: Boolean = !pip
    ) {
        if (width <= 0 || height <= 0) return
        winLeft = left
        winTop = top
        winW = width
        winH = height
        isPip = pip
        val newFull = fullForeground && !pip
        val fullChanged = fullNaviVisible != newFull
        fullNaviVisible = newFull
        hasCamRect = cameraTextRect != null
        if (cameraTextRect != null) camRect.set(cameraTextRect) else camRect.setEmpty()
        layoutAtMs = System.currentTimeMillis()
        if (fullChanged) notifyCaptureDebug()
    }

    // ---------------- 캡처 루프 ----------------

    private val tick = object : Runnable {
        override fun run() {
            if (!isRunning) return
            // 20초에 한 번은 같은 그림이라도 다시 보낸다 (블루투스에서 한 장 놓쳤을 때 복구용)
            ticksSinceResend++
            if (ticksSinceResend >= 80) {
                ticksSinceResend = 0
                hash1 = -1
                hash2 = -1
                hashC = -1
                hashM = -1
            }
            runCapture()
            synchronized(immediateLock) { immediateThrottle.markRun(SystemClock.uptimeMillis()) }
            worker?.postDelayed(this, SAMPLE_PERIOD_MS)
        }
    }

    /**
     * 접근성 이벤트(티맵 창 내용 변경)가 오면 500ms tick을 기다리지 않고 바로 한 번 캡처한다.
     * - 120ms 최소 간격, 이미 예약된 캡처가 있으면 새로 걸지 않는다(이벤트 폭주 방지)
     * - 전송은 기존 captureOnce()의 해시 비교를 그대로 타므로 그림이 바뀔 때만 BLE로 나간다
     */
    fun requestImmediateCapture() {
        if (!isRunning) return
        val h = worker ?: return
        val delay = synchronized(immediateLock) {
            immediateThrottle.onRequest(SystemClock.uptimeMillis())
        } ?: return
        h.postDelayed(immediateCaptureRunnable, delay)
    }

    private val immediateCaptureRunnable = Runnable {
        if (!isRunning) {
            synchronized(immediateLock) { immediateThrottle.reset() }
            return@Runnable
        }
        val run = synchronized(immediateLock) {
            immediateThrottle.onRun(SystemClock.uptimeMillis())
        }
        if (run) runCapture()
    }

    private fun runCapture() {
        try {
            captureOnce()
        } catch (t: Throwable) {
            setCaptureReason("오류:${t.javaClass.simpleName}")
            BleNaviManager.updateDebugLog("캡처 오류: ${t.javaClass.simpleName}")
        }
    }

    private fun captureOnce() {
        if (!fullNaviVisible) {
            setCaptureReason(REASON_NOT_FULL)
            return
        }
        if ((System.currentTimeMillis() - layoutAtMs) > LAYOUT_EXPIRE_MS) {
            setCaptureReason("레이아웃만료")
            return
        }
        if (!BleNaviManager.isNaviOnScreen()) {
            setCaptureReason("내비화면아님")
            return
        }
        if (!BleNaviManager.isEspConnected()) {
            setCaptureReason("보드미연결")
            return
        }
        if (BleNaviManager.txBacklog() > 15) {
            setCaptureReason("BLE대기초과")
            return
        }
        val reader = imageReader
        if (reader == null) {
            setCaptureReason("이미지없음")
            return
        }

        val image = try {
            reader.acquireLatestImage()
        } catch (t: Throwable) {
            null
        }
        if (image == null) {
            setCaptureReason("이미지없음")
            return
        }

        try {
            val planes = image.planes
            if (planes.isEmpty()) {
                setCaptureReason("이미지없음")
                return
            }
            val plane = planes[0]
            val buf: ByteBuffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            val fresh = (System.currentTimeMillis() - layoutAtMs) < LAYOUT_FRESH_MS && winW > 0
            val base = if (fresh) Rect(winLeft, winTop, winLeft + winW, winTop + winH)
            else Rect(0, 0, fullW, fullH)
            val pipNow = fresh && isPip

            // 1차 회전 아이콘 (배경 투명 처리)
            val r1 = sendIfChanged(
                TAG_IMG1, IMG1_SIZE, IMG1_SIZE,
                squareRect(base, IMG1_CX, IMG1_CY, IMG1_SIDE),
                false, true, 1.0f,
                buf, rowStride, pixelStride
            )

            if (!pipNow) {
                sendIfChanged(
                    TAG_IMG2, IMG2_SIZE, IMG2_SIZE,
                    squareRect(base, IMG2_CX, IMG2_CY, IMG2_SIDE),
                    false, true, 1.0f,
                    buf, rowStride, pixelStride
                )

                // 과속카메라 표지: 원 안의 숫자가 읽히도록 불투명 + 대비 보정
                if (BleNaviManager.hasCamera()) {
                    sendIfChanged(
                        TAG_IMGC, IMGC_SIZE, IMGC_SIZE,
                        cameraRect(base, pipNow),
                        true, false, 1.35f,
                        buf, rowStride, pixelStride
                    )
                }

                // 미니맵(IMGM)은 사용자 요청으로 전송하지 않는다 (BLE 글자 반응 속도 우선)
            }
            setCaptureReason(
                when (r1) {
                    SEND_SENT -> "전송성공"
                    SEND_SAME -> "해시동일"
                    else -> "이미지없음"
                }
            )
        } finally {
            try {
                image.close()
            } catch (t: Throwable) {
            }
        }
    }

    private fun squareRect(base: Rect, cxFraction: Float, cyFraction: Float, sideFraction: Float): Rect {
        val side = (base.width() * sideFraction).toInt().coerceAtLeast(16)
        val cx = base.left + (base.width() * cxFraction).toInt()
        val cy = base.top + (base.height() * cyFraction).toInt()
        val half = side / 2
        val l = (cx - half).coerceAtLeast(0)
        val t = (cy - half).coerceAtLeast(0)
        val r = (cx + half).coerceAtMost(fullW)
        val b = (cy + half).coerceAtMost(fullH)
        return Rect(l, t, r, b)
    }

    /**
     * 내 위치 화살표 주변 지도 영역. 결과 이미지 비율(80x60)에 맞춰
     * 가로/세로 비율이 찌그러지지 않게 높이를 계산한다.
     */
    private fun minimapRect(base: Rect): Rect {
        val w = (base.width() * MINIMAP_WFRAC).toInt().coerceAtLeast(IMGM_W * 2)
        val h = (w.toFloat() * IMGM_H / IMGM_W).toInt().coerceAtLeast(IMGM_H * 2)
        val cx = base.left + (base.width() * MINIMAP_CX).toInt()
        val cy = base.top + (base.height() * MINIMAP_CY).toInt()
        return Rect(
            (cx - w / 2).coerceAtLeast(0),
            (cy - h / 2).coerceAtLeast(0),
            (cx + w / 2).coerceAtMost(fullW),
            (cy + h / 2).coerceAtMost(fullH)
        )
    }

    private fun cameraRect(base: Rect, pip: Boolean): Rect {
        if (pip) return squareRect(base, PIP_CX, PIP_CY, PIP_SIDE)
        if (hasCamRect && camRect.width() > 0 && camRect.height() > 0) {
            val side = if (camRect.width() >= (base.width() * 0.14f).toInt()) {
                camRect.width()
            } else {
                (camRect.height() * 3).coerceAtLeast((base.width() * 0.16f).toInt())
            }
            val cx = camRect.centerX()
            val cy = camRect.centerY()
            val half = side / 2
            return Rect(
                (cx - half).coerceAtLeast(0),
                (cy - half).coerceAtLeast(0),
                (cx + half).coerceAtMost(fullW),
                (cy + half).coerceAtMost(fullH)
            )
        }
        return squareRect(base, IMGC_CX, IMGC_CY, IMGC_SIDE)
    }

    private fun sendIfChanged(
        tag: String,
        outW: Int,
        outH: Int,
        rectFull: Rect,
        circular: Boolean,
        keyBackground: Boolean,
        contrast: Float,
        buf: ByteBuffer,
        rowStride: Int,
        pixelStride: Int
    ): Int {
        if (rectFull.width() < 8 || rectFull.height() < 8) return SEND_NONE

        val sx0 = (rectFull.left.toLong() * capW / fullW).toInt().coerceIn(0, capW - 1)
        val sx1 = (rectFull.right.toLong() * capW / fullW).toInt().coerceIn(sx0 + 1, capW)
        val sy0 = (rectFull.top.toLong() * capH / fullH).toInt().coerceIn(0, capH - 1)
        val sy1 = (rectFull.bottom.toLong() * capH / fullH).toInt().coerceIn(sy0 + 1, capH)

        val bytes = encodeRegion(
            buf, rowStride, pixelStride,
            sx0, sy0, sx1, sy1,
            outW, outH, circular, keyBackground, contrast
        ) ?: return SEND_NONE
        val h = fnv1a(bytes)

        val stored = when (tag) {
            TAG_IMG1 -> hash1
            TAG_IMG2 -> hash2
            TAG_IMGC -> hashC
            else -> hashM
        }
        if (h == stored) return SEND_SAME

        when (tag) {
            TAG_IMG1 -> hash1 = h
            TAG_IMG2 -> hash2 = h
            TAG_IMGC -> hashC = h
            else -> hashM = h
        }

        val ctx = appCtx ?: return SEND_NONE
        BleNaviManager.sendIcon(ctx, tag, bytes)
        if (tag == TAG_IMG1) {
            val prev = lastImg1SentMs
            lastImg1SentMs = System.currentTimeMillis()
            // 0 → 양수로 바뀐 순간에만 디버그 칸 갱신 (매 전송마다 갱신하지 않는다, Build #33)
            if (prev == 0L) notifyCaptureDebug()
        }
        return SEND_SENT
    }

    // ---------------- RGB332 변환 ----------------

    /**
     * 화면 영역을 outW x outH 로 줄여 RGB332 로 만든다.
     *  - keyBackground = true  : 아이콘용. 가장 많은 색(뒤 배경)과 어두운 배경을 투명(0)으로 뺀다.
     *  - keyBackground = false : 카메라 표지·지도용. 모든 픽셀을 그대로 쓴다(검정도 진짜 검정).
     *  - contrast              : 축소하면서 흐려진 대비를 되살린다(카메라 표지 숫자용).
     */
    private fun encodeRegion(
        buf: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        sx0: Int,
        sy0: Int,
        sx1: Int,
        sy1: Int,
        outW: Int,
        outH: Int,
        circular: Boolean,
        keyBackground: Boolean,
        contrast: Float
    ): ByteArray? {
        val rw = sx1 - sx0
        val rh = sy1 - sy0
        if (rw < 4 || rh < 4 || outW < 2 || outH < 2) return null

        val n = outW * outH
        val rgb = IntArray(n)
        val masked = BooleanArray(n)
        val blockW = rw.toFloat() / outW
        val blockH = rh.toFloat() / outH
        // 한 픽셀을 만들 때 원본에서 몇 점을 평균낼지 (작은 글씨 획을 살리려면 많을수록 좋다)
        val ssx = (blockW * 1.2f).toInt().coerceIn(2, 4)
        val ssy = (blockH * 1.2f).toInt().coerceIn(2, 4)
        val cap = buf.capacity()

        for (oy in 0 until outH) {
            for (ox in 0 until outW) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                var cnt = 0
                for (k in 0 until ssy) {
                    for (m in 0 until ssx) {
                        val px = (sx0 + (ox + (m + 0.5f) / ssx) * blockW).toInt().coerceIn(sx0, sx1 - 1)
                        val py = (sy0 + (oy + (k + 0.5f) / ssy) * blockH).toInt().coerceIn(sy0, sy1 - 1)
                        val idx = py * rowStride + px * pixelStride
                        if (idx < 0 || idx + 3 >= cap) continue
                        val a = buf.get(idx + 3).toInt() and 0xFF
                        if (a < 16) continue
                        rSum += buf.get(idx).toInt() and 0xFF
                        gSum += buf.get(idx + 1).toInt() and 0xFF
                        bSum += buf.get(idx + 2).toInt() and 0xFF
                        cnt++
                    }
                }
                val i = oy * outW + ox
                if (cnt == 0) {
                    masked[i] = true
                } else {
                    rgb[i] = ((rSum / cnt) shl 16) or ((gSum / cnt) shl 8) or (bSum / cnt)
                }
            }
        }

        // 아이콘: 가장 많은 색 = 아이콘 뒤 배경 → 투명 처리
        var useDominant = false
        var domR = 0
        var domG = 0
        var domB = 0
        if (keyBackground) {
            val hist = IntArray(4096)
            var counted = 0
            for (i in 0 until n) {
                if (masked[i]) continue
                val c = rgb[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                hist[((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)]++
                counted++
            }
            var domKey = 0
            var domCount = 0
            for (k in hist.indices) {
                if (hist[k] > domCount) {
                    domCount = hist[k]
                    domKey = k
                }
            }
            domR = ((domKey shr 8) and 0xF) * 17
            domG = ((domKey shr 4) and 0xF) * 17
            domB = (domKey and 0xF) * 17
            val domBright = maxOf(domR, domG, domB)
            useDominant = counted > 0 && domCount * 100 / counted >= 35 && domBright < 210
        }

        val out = ByteArray(n)
        var kept = 0
        val cxf = (outW - 1) / 2f
        val cyf = (outH - 1) / 2f
        val radX = outW / 2f
        val radY = outH / 2f
        for (oy in 0 until outH) {
            for (ox in 0 until outW) {
                val i = oy * outW + ox
                if (masked[i]) continue
                if (circular) {
                    val dx = (ox - cxf) / radX
                    val dy = (oy - cyf) / radY
                    if (dx * dx + dy * dy > 1f) continue
                }
                val c = rgb[i]
                var r = (c shr 16) and 0xFF
                var g = (c shr 8) and 0xFF
                var b = c and 0xFF
                if (contrast != 1.0f) {
                    r = applyContrast(r, contrast)
                    g = applyContrast(g, contrast)
                    b = applyContrast(b, contrast)
                }
                if (keyBackground) {
                    if (useDominant) {
                        if (abs(r - domR) + abs(g - domG) + abs(b - domB) < 90) continue
                    } else if (maxOf(r, g, b) < 90) {
                        continue
                    }
                }
                out[i] = (((r shr 5) shl 5) or ((g shr 5) shl 2) or (b shr 6)).toByte()
                kept++
            }
        }

        // 거의 빈 화면(화면 꺼짐·안내 없음)이면 보내지 않는다
        if (keyBackground && kept * 100 / n < 4) return null
        return out
    }

    private fun applyContrast(v: Int, k: Float): Int {
        val out = (((v - 128) * k) + 128).toInt()
        return out.coerceIn(0, 255)
    }

    private fun fnv1a(bytes: ByteArray): Int {
        var h = -0x7EE3623B // 2166136261
        for (b in bytes) {
            h = h xor (b.toInt() and 0xFF)
            h *= 16777619
        }
        return h
    }

    private fun screenSize(ctx: Context): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return Pair(bounds.width(), bounds.height())
            }
        }
        val dm = ctx.resources.displayMetrics
        return Pair(dm.widthPixels, dm.heightPixels)
    }
}
