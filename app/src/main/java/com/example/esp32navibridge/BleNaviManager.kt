package com.example.esp32navibridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Base64
import androidx.core.app.ActivityCompat
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

object BleNaviManager {
    private val SERVICE_UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    private val RX_CHAR_UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    private val TX_CHAR_UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private const val TARGET_NAME = "ESP32-S3-Navi"
    private const val TEXT_TAG = "TEXT"
    private const val MEDIA_TAG = "MEDIA"
    private const val LYRIC_TAG = "LYRIC"
    private const val OTA_TAG = "OTA"
    private const val LYRIC_PACKET_MAX_BYTES = 200   // 요청 MTU 256(한 번에 253바이트)에서 여유를 둔 한계

    private var appContext: Context? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var isScanning = false
    private var isConnected = false
    private var lastSentPacket = ""
    private var currentSpeedKmh = 0
    private var telemetryStarted = false
    private var heartbeatStarted = false
    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.KOREA)

    // BLE 쓰기 큐 (아이콘 청크는 MTU에 맞춰 나눠 천천히 보낸다)
    private data class WriteItem(val data: ByteArray, val tag: String)
    private val queueLock = Any()
    private val writeQueue = ArrayDeque<WriteItem>()
    private var mtu = 23

    @Volatile
    private var writing = false

    // Merged navigation state from NotificationListener + AccessibilityService
    private var activeApp = "WAIT"
    private var activeDir = "NONE"
    private var activeDist = ""
    private var activeRoad = ""
    private var activeEta = ""
    private var activeRem = ""
    private var activeCamSpd = ""
    private var activeCamDist = ""
    private var activeDist2 = ""
    private var activeNotifKey: String? = null
    private var lastAccTimeMs = 0L
    private var lastNotifTimeMs = 0L
    private var screenSpeedKmh = -1
    private var lastScreenSpeedMs = 0L

    // ---- 주행 통계 (GPS) ----
    // 주행 시간: 실제로 움직인 시간만 누적한다(신호 대기·주차 시간은 빠진다).
    // 누적 거리: 위치가 5m 이상 움직였을 때만 더한다(정지 상태 GPS 흔들림 무시).
    private var tripMovingMs = 0L
    private var tripMeters = 0.0
    private var tripAltM = -9999
    private var lastFixLat = 0.0
    private var lastFixLon = 0.0
    private var lastFixMs = 0L
    private var lastDisconnectMs = 0L
    private val tripLock = Any()
    private val distBuf = FloatArray(1)

    // ---- 현재 온도 (Open-Meteo, 폰 GPS 위치 기준) ----
    // 10분마다, 또는 1km 이상 이동했을 때(최소 60초 간격)만 새로 받아온다.
    private const val TEMP_REFRESH_INTERVAL_MS = 10 * 60 * 1000L
    private const val TEMP_MIN_RETRY_MS = 60 * 1000L
    private const val TEMP_MOVE_REFRESH_M = 1000f
    private val weatherLock = Any()
    private val weatherExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "nevu-weather").apply { isDaemon = true }
    }

    @Volatile private var gpsLat = 0.0
    @Volatile private var gpsLon = 0.0
    @Volatile private var hasGpsFix = false
    @Volatile private var tempC: Int? = null
    private var tempFetching = false
    private var tempLastFailed = false
    private var tempLastAttemptMs = 0L
    private var tempFetchedMs = 0L
    private var tempFetchedLat = 0.0
    private var tempFetchedLon = 0.0

    var onStatusChanged: ((String) -> Unit)? = null
    var onDebugLogChanged: ((String) -> Unit)? = null
    /** 보드가 TX로 보낸 OK|... / ERR|... 응답 한 줄을 MainActivity로 전달한다 */
    var onOtaResponse: ((String) -> Unit)? = null
    /** 앱 화면의 '최근 안내 원문' 디버그 칸 갱신 */
    var onRawDebugChanged: ((String) -> Unit)? = null
    var lastDebugLog: String = "아직 읽은 내비 화면 없음"
        private set

    // ---- 최근 안내 원문 디버그 (지하차도 옆길 좌/우 판정 확인용) ----
    private val rawDebugLock = Any()
    private var rawAccApp = ""
    private var rawAccText = ""
    private var rawAccAtMs = 0L
    private var rawNotiApp = ""
    private var rawNotiText = ""
    private var rawNotiAtMs = 0L
    private var rawUnderpassLine = ""
    private var rawUnderpassSig = ""

    private fun fmtDebugTime(ms: Long): String {
        if (ms <= 0L) return "--:--:--"
        return SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date(ms))
    }

    fun rawDebugText(): String = synchronized(rawDebugLock) {
        val acc = if (rawAccText.isEmpty()) "아직 없음" else "${fmtDebugTime(rawAccAtMs)} $rawAccApp $rawAccText"
        val noti = if (rawNotiText.isEmpty()) "아직 없음" else "${fmtDebugTime(rawNotiAtMs)} $rawNotiApp $rawNotiText"
        val up = rawUnderpassLine.ifEmpty { "기록 없음" }
        val capOn = if (ScreenCaptureManager.isRunning) "ON" else "OFF"
        val fullNavi = ScreenCaptureManager.isFullNaviVisible()
        val img1At = ScreenCaptureManager.lastImg1SentMs()
        val img1 = if (img1At > 0L) fmtDebugTime(img1At) else "--:--:--"
        val winSize = ScreenCaptureManager.lastWinSize()
        val capStatus = ScreenCaptureManager.lastCaptureStatus()
        "최근 안내 원문 (디버그)\n· 캡처: $capOn | 창=$winSize | 전체내비=$fullNavi | 상태=$capStatus | IMG1=$img1\n· 지하차도 옆길 판정: $up\n· 화면(접근성): $acc\n· 알림: $noti"
    }

    fun notifyRawDebug() {
        val text = rawDebugText()
        handler.post { onRawDebugChanged?.invoke(text) }
    }

    /** 접근성 서비스가 읽은 화면 원문(글자·contentDescription)을 기록한다 */
    fun updateNaviRawDebug(appCode: String, sample: String) {
        val line = sample.take(300)
        val changed = synchronized(rawDebugLock) {
            if (rawAccApp == appCode && rawAccText == line) {
                false
            } else {
                rawAccApp = appCode
                rawAccText = line
                rawAccAtMs = System.currentTimeMillis()
                true
            }
        }
        if (changed) notifyRawDebug()
    }

    /** 네이버/티맵 알림 원문(제목·본문·긴 본문·보조)을 기록한다 */
    fun updateNotifRawDebug(appCode: String, combined: String) {
        val line = combined.take(180)
        val changed = synchronized(rawDebugLock) {
            if (rawNotiApp == appCode && rawNotiText == line) {
                false
            } else {
                rawNotiApp = appCode
                rawNotiText = line
                rawNotiAtMs = System.currentTimeMillis()
                true
            }
        }
        if (changed) notifyRawDebug()
    }

    /** '지하차도 옆길' 안내를 읽었을 때 그 원문과 판정 결과를 기록한다 */
    fun noteUnderpassEvent(appCode: String, source: String, raw: String, side: String?) {
        val clean = raw.replace("\n", " ").trim().take(140)
        val sig = "$appCode|$source|$clean|$side"
        val verdict = when (side) {
            UnderpassSide.LEFT -> "왼쪽 옆길 화살표"
            UnderpassSide.RIGHT -> "오른쪽 옆길 화살표"
            else -> "방향어 없음 → 추측 안 함(이전 화살표 유지)"
        }
        val changed = synchronized(rawDebugLock) {
            if (rawUnderpassSig == sig) {
                false
            } else {
                rawUnderpassSig = sig
                rawUnderpassLine = "${fmtDebugTime(System.currentTimeMillis())} $appCode($source) \"$clean\" → $verdict"
                true
            }
        }
        if (changed) notifyRawDebug()
    }

    private fun notifyStatus(msg: String) {
        handler.post { onStatusChanged?.invoke(msg) }
    }

    fun updateDebugLog(msg: String) {
        lastDebugLog = msg
        handler.post { onDebugLogChanged?.invoke(msg) }
    }

    fun currentTimeStr(): String = timeFmt.format(Date())

    fun effectiveSpeed(): Int {
        if (currentSpeedKmh > 0) return currentSpeedKmh
        if (screenSpeedKmh >= 0 && (System.currentTimeMillis() - lastScreenSpeedMs) < 4000L) {
            return screenSpeedKmh
        }
        return 0
    }

    fun isNaviActive(): Boolean = activeApp == "TMAP" || activeApp == "NAVER"

    /**
     * 지금 화면에 내비가 떠 있는지. 화면 캡처는 이때만 돌린다
     * (다른 앱을 보고 있을 때 티맵이 아닌 화면을 잘라 보내지 않도록).
     */
    fun isNaviOnScreen(): Boolean {
        if (!isNaviActive()) return false
        val now = System.currentTimeMillis()
        if (lastAccTimeMs > 0L) return (now - lastAccTimeMs) < 10000L
        return (now - lastNotifTimeMs) < 60000L
    }

    fun hasCamera(): Boolean = activeCamSpd.isNotEmpty() || activeCamDist.isNotEmpty()

    /** 전송 큐에 남아 있는 패킷 수. 미니맵을 보낼지 판단할 때 쓴다. */
    fun txBacklog(): Int = synchronized(queueLock) { writeQueue.size }

    /**
     * GPS 한 점을 받을 때마다 주행 시간·누적 거리·고도를 갱신한다.
     */
    private fun onLocation(loc: Location) {
        if (loc.hasSpeed()) {
            currentSpeedKmh = (loc.speed * 3.6f).roundToInt().coerceAtLeast(0)
        }
        val fixMs = if (loc.time > 0L) loc.time else System.currentTimeMillis()
        val acc = if (loc.hasAccuracy()) loc.accuracy else 999f

        // 날씨 조회에는 정확도가 너무 나쁘지 않은 고정만 쓴다 (네트워크 요청은 백그라운드 스레드)
        if (acc <= 200f && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
            gpsLat = loc.latitude
            gpsLon = loc.longitude
            hasGpsFix = true
            maybeRefreshTemperature()
        }

        synchronized(tripLock) {
            if (loc.hasAltitude()) {
                val a = loc.altitude.roundToInt()
                if (a in -500..9000) tripAltM = a
            }
            if (acc > 60f) return

            val lat = loc.latitude
            val lon = loc.longitude
            if (lastFixLat == 0.0 && lastFixLon == 0.0) {
                lastFixLat = lat
                lastFixLon = lon
                lastFixMs = fixMs
                return
            }

            Location.distanceBetween(lastFixLat, lastFixLon, lat, lon, distBuf)
            val d = distBuf[0].toDouble()
            val dt = (fixMs - lastFixMs).coerceIn(0L, 3000L)
            val moving = (loc.hasSpeed() && loc.speed >= 1.2f) || d >= 5.0

            // 5m ~ 300m 사이 이동만 거리로 인정한다 (튀는 좌표·정지 흔들림 제외)
            if (d in 5.0..300.0) tripMeters += d
            if (moving) tripMovingMs += dt

            // 기준점은 5m 이상 움직였거나 크게 튄 경우에만 옮긴다
            if (d >= 5.0) {
                lastFixLat = lat
                lastFixLon = lon
            }
            lastFixMs = fixMs
        }
    }

    private fun tripMinutes(): Int = synchronized(tripLock) { (tripMovingMs / 60000L).toInt() }

    private fun tripMeters(): Int = synchronized(tripLock) { tripMeters.roundToInt() }

    private fun tripAlt(): Int = synchronized(tripLock) { tripAltM }

    /** 보드로 보낼 온도 필드. 아직 받아온 값이 없으면 빈 문자열 */
    private fun temperatureField(): String = tempC?.toString() ?: ""

    /** STAT|TIME|SPEED|TRIP_MIN|DIST_M|ALT_M|TEMP */
    private fun statPacket(): String =
        "STAT|${currentTimeStr()}|${effectiveSpeed()}|${tripMinutes()}|${tripMeters()}|${tripAlt()}|${temperatureField()}"

    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, out)
        return out[0]
    }

    /** GPS 고정이 들어올 때마다 불린다. 조건(10분 경과 · 1km 이동 · 실패 후 60초)이 맞을 때만 새로 받아온다. */
    private fun maybeRefreshTemperature() {
        if (!hasGpsFix) return
        val now = System.currentTimeMillis()
        val lat: Double
        val lon: Double
        synchronized(weatherLock) {
            if (tempFetching) return
            val neverTried = tempLastAttemptMs == 0L
            val sinceAttempt = now - tempLastAttemptMs
            val sinceSuccess = if (tempFetchedMs == 0L) Long.MAX_VALUE else now - tempFetchedMs
            val moved = if (tempFetchedMs == 0L) 0f else distanceMeters(tempFetchedLat, tempFetchedLon, gpsLat, gpsLon)
            val due = neverTried ||
                sinceSuccess >= TEMP_REFRESH_INTERVAL_MS ||
                (tempLastFailed && sinceAttempt >= TEMP_MIN_RETRY_MS) ||
                (sinceAttempt >= TEMP_MIN_RETRY_MS && moved >= TEMP_MOVE_REFRESH_M)
            if (!due) return
            tempFetching = true
            tempLastFailed = false
            tempLastAttemptMs = now
            lat = gpsLat
            lon = gpsLon
        }
        weatherExecutor.execute {
            val fetched = fetchTemperature(lat, lon)
            synchronized(weatherLock) {
                tempFetching = false
                if (fetched != null) {
                    tempC = fetched
                    tempFetchedMs = System.currentTimeMillis()
                    tempFetchedLat = lat
                    tempFetchedLon = lon
                } else {
                    tempLastFailed = true
                }
            }
        }
    }

    /** Open-Meteo 현재 기온(°C, 정수 반올림). 실패하면 null을 돌려주고 이전 값은 그대로 둔다. */
    private fun fetchTemperature(lat: Double, lon: Double): Int? {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(
                String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.5f&longitude=%.5f&current=temperature_2m&timezone=Asia%%2FSeoul",
                    lat, lon
                )
            )
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            // "current_units"의 "temperature_2m":"°C"가 아니라 숫자가 들어 있는 "current" 블록만 본다
            val curIdx = body.indexOf("\"current\":")
            val curPart = if (curIdx >= 0) body.substring(curIdx) else body
            val m = Regex("\"temperature_2m\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(curPart) ?: return null
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            if (v < -90.0 || v > 70.0) return null
            return v.roundToInt()
        } catch (_: Exception) {
            return null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 주행 통계 초기화. BLE가 끊긴 뒤 5분 안에 다시 붙으면 이어서 계산한다.
     */
    private fun resetTrip() {
        synchronized(tripLock) {
            tripMovingMs = 0L
            tripMeters = 0.0
            tripAltM = -9999
            lastFixLat = 0.0
            lastFixLon = 0.0
            lastFixMs = 0L
        }
    }

    /**
     * 하단 바에서 남은 거리를 오랫동안 못 읽었을 때 보드에 남아 있는 옛 값을 지운다.
     */
    fun clearRemaining(context: Context) {
        if (activeRem.isEmpty()) return
        activeRem = ""
        flushMergedPacket(context)
    }

    fun isEspConnected(): Boolean = isConnected

    @SuppressLint("MissingPermission")
    fun startTelemetry(context: Context) {
        val appCtx = context.applicationContext
        if (!telemetryStarted &&
            ActivityCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED
        ) {
            telemetryStarted = true
            val lm = appCtx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val listener = LocationListener { loc: Location -> onLocation(loc) }
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, Looper.getMainLooper())
            }
            // Also listen to PASSIVE_PROVIDER so TMAP/Naver GPS updates reach us in background
            try {
                lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 500L, 0f, listener, Looper.getMainLooper())
            } catch (_: Exception) {
            }
        }

        if (!heartbeatStarted) {
            heartbeatStarted = true
            handler.post(object : Runnable {
                override fun run() {
                    if (isConnected && rxChar != null) {
                        maybeRefreshTemperature()
                        writeRaw(statPacket())
                    }
                    handler.postDelayed(this, 500L)
                }
            })
        }
    }

    @Volatile
    private var autoReconnect = false

    @Volatile
    private var isConnecting = false

    @SuppressLint("MissingPermission")
    fun ensureConnected(context: Context) {
        autoReconnect = true
        appContext = context.applicationContext
        startTelemetry(context)
        if (isConnected || isScanning || isConnecting) return
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter ?: return
        if (!adapter.isEnabled) {
            notifyStatus("블루투스가 꺼져 있습니다")
            return
        }

        val scanner = adapter.bluetoothLeScanner ?: return
        isScanning = true
        notifyStatus("ESP32-S3-Navi 검색 중...")

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!isScanning) return
                val device = result.device
                if (device.name == TARGET_NAME || result.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE_UUID)) == true) {
                    isScanning = false
                    scanner.stopScan(this)
                    connectDevice(context, device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                isScanning = false
                notifyStatus("스캔 실패 ($errorCode)")
            }
        }

        scanner.startScan(listOf(filter), settings, callback)
        handler.postDelayed({
            if (isScanning) {
                isScanning = false
                scanner.stopScan(callback)
                notifyStatus("기기 미발견 · 재검색 중...")
                if (autoReconnect) {
                    handler.postDelayed({ appContext?.let { ensureConnected(it) } }, 2000L)
                }
            }
        }, 10000)
    }

    @SuppressLint("MissingPermission")
    private fun connectDevice(context: Context, device: BluetoothDevice) {
        appContext = context.applicationContext
        isConnecting = true
        try {
            bluetoothGatt?.close()
        } catch (_: Throwable) {
        }
        bluetoothGatt = null
        notifyStatus("연결 중...")
        val gattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    isConnecting = false
                    isConnected = true
                    notifyStatus("연결됨 · 서비스 탐색 중")
                    gatt.requestMtu(256)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    isConnecting = false
                    isConnected = false
                    rxChar = null
                    lastSentPacket = ""
                    writing = false
                    lastDisconnectMs = System.currentTimeMillis()
                    synchronized(queueLock) { writeQueue.clear() }
                    try {
                        gatt.close()
                    } catch (_: Throwable) {
                    }
                    bluetoothGatt = null
                    updateDebugLog("BLE 끊김 (status=$status)")
                    notifyStatus(if (autoReconnect) "연결 끊김 · 자동 재연결 중..." else "연결 끊김")
                    if (autoReconnect) {
                        handler.postDelayed({
                            appContext?.let { ensureConnected(it) }
                        }, 1000L)
                    }
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, newMtu: Int, status: Int) {
                mtu = newMtu
                gatt.discoverServices()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val service = gatt.getService(SERVICE_UUID)
                rxChar = service?.getCharacteristic(RX_CHAR_UUID)
                if (rxChar != null) {
                    gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    notifyStatus("ESP32-S3 연결 완료")
                    writing = false
                    synchronized(queueLock) { writeQueue.clear() }
                    // 5분 넘게 끊겨 있었다면 새 주행으로 본다(아니면 이어서 계산)
                    if (lastDisconnectMs == 0L ||
                        System.currentTimeMillis() - lastDisconnectMs > 300000L
                    ) {
                        resetTrip()
                    }
                    NowPlayingManager.onBleConnected()
                    ScreenCaptureManager.onBleConnected()

                    val txChar = service?.getCharacteristic(TX_CHAR_UUID)
                    val cccd = txChar?.getDescriptor(CCCD_UUID)
                    if (txChar != null && cccd != null) {
                        gatt.setCharacteristicNotification(txChar, true)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            @Suppress("DEPRECATION")
                            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            gatt.writeDescriptor(cccd)
                        }
                    } else {
                        writeRaw(statPacket())
                    }
                } else {
                    notifyStatus("RX 특성 없음")
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                writeRaw(statPacket())
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                if (characteristic.uuid == TX_CHAR_UUID) {
                    handleBoardCommand(String(value, Charsets.UTF_8))
                }
            }

            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == TX_CHAR_UUID) {
                    val v = characteristic.value ?: return
                    handleBoardCommand(String(v, Charsets.UTF_8))
                }
            }
        }
        bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun handleBoardCommand(raw: String) {
        // 보드가 여러 줄을 한 번에 보내거나 \n/\r\n이 섞여도 줄 단위로 처리한다.
        for (line in raw.split('\n', '\r')) {
            val msg = line.trim()
            if (msg.isEmpty()) continue
            // ---- 무선 업데이트(OTA) 응답: OK|... / ERR|... ----
            if (msg.startsWith("OK|") || msg.startsWith("ERR|")) {
                updateDebugLog("보드 응답: $msg")
                handler.post { onOtaResponse?.invoke(msg) }
                continue
            }
            when {
                msg.contains("CMD|MEDIA_TOGGLE") -> {
                    clearMediaBacklog()
                    NowPlayingManager.toggle()
                    updateDebugLog("보드 터치 → 재생/일시정지")
                }
                msg.contains("CMD|MEDIA_NEXT") -> {
                    clearMediaBacklog()
                    NowPlayingManager.next()
                    updateDebugLog("보드 터치 → 다음 곡")
                }
                msg.contains("CMD|MEDIA_PREV") -> {
                    clearMediaBacklog()
                    NowPlayingManager.prev()
                    updateDebugLog("보드 터치 → 이전 곡")
                }
                msg.contains("CMD|LAUNCH_MELON") || msg.contains("CMD|LAUNCH_TMAP") -> {
                    val isMelon = msg.contains("CMD|LAUNCH_MELON")
                    val targetPkg = if (isMelon) "com.iloen.melon" else "com.skt.tmap.ku"
                    val label = if (isMelon) "멜론" else "티맵"
                    handler.post {
                        val ok = NaviAccessibilityService.instance?.launchPackage(targetPkg) ?: false
                        if (!ok) {
                            val ctx = appContext
                            val intent = ctx?.packageManager?.getLaunchIntentForPackage(targetPkg)
                            if (intent != null && ctx != null) {
                                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                                ctx.startActivity(intent)
                            }
                        }
                        updateDebugLog("보드 버튼 → $label 실행")
                    }
                }
            }
        }
    }

    // ---------------- 보드 무선 업데이트 (OTA) ----------------
    // 펌웨어 ota_update.h 프로토콜:
    //   OTA|SETWIFI|ssid|pass  → OK|WIFI_SAVED / ERR|WIFI_FORMAT
    //   OTA|CLEARWIFI          → OK|WIFI_CLEARED
    //   OTA|START              → 저장된 Wi-Fi로 즉시 업데이트
    //   OTA|START|ssid|pass    → Wi-Fi 저장 후 즉시 업데이트
    // 비밀번호는 디버그 로그에 절대 남기지 않는다(마스킹).

    /** '|'·줄바꿈이 들어간 값은 보드 프로토콜을 깨뜨리므로 null을 돌려준다 */
    private fun otaFieldOrNull(value: String): String? {
        val v = value.trim()
        if (v.any { it == '|' || it == '\n' || it == '\r' }) return null
        return v
    }

    fun sendOtaSetWifi(ssid: String, pass: String): Boolean {
        val s = otaFieldOrNull(ssid) ?: return false
        val p = otaFieldOrNull(pass) ?: return false
        if (s.isEmpty()) return false
        if (!isConnected || rxChar == null) return false
        writeRaw("OTA|SETWIFI|$s|$p", OTA_TAG)
        updateDebugLog("전송: OTA|SETWIFI|$s|****")
        return true
    }

    fun sendOtaClearWifi(): Boolean {
        if (!isConnected || rxChar == null) return false
        writeRaw("OTA|CLEARWIFI", OTA_TAG)
        updateDebugLog("전송: OTA|CLEARWIFI")
        return true
    }

    /** ssid가 비어 있으면 보드에 저장된 Wi-Fi로 OTA|START만 보낸다 */
    fun sendOtaStart(ssid: String?, pass: String?): Boolean {
        if (!isConnected || rxChar == null) return false
        val s = ssid?.let { otaFieldOrNull(it) }
        val p = pass?.let { otaFieldOrNull(it) }
        if (s == null || p == null) return false
        if (s.isEmpty()) {
            writeRaw("OTA|START", OTA_TAG)
            updateDebugLog("전송: OTA|START")
        } else {
            writeRaw("OTA|START|$s|$p", OTA_TAG)
            updateDebugLog("전송: OTA|START|$s|****")
        }
        return true
    }

    // ---------------- 멜론 플레이어 ----------------

    private fun cleanField(s: String): String =
        s.replace("|", " ").replace("\n", " ").replace("\r", " ").trim()

    /** MEDIA|제목|아티스트|재생중|현재초|전체초 */
    fun sendMedia(context: Context, title: String, artist: String, playing: Boolean, posSec: Int, durSec: Int) {
        if (!isConnected || rxChar == null) return
        writeRaw("MEDIA|${cleanField(title)}|${cleanField(artist)}|${if (playing) 1 else 0}|$posSec|$durSec", MEDIA_TAG)
    }

    /** LYRIC|이전|지금|다음 (없으면 빈 값). 한 패킷이 200바이트를 넘지 않게 줄여서 보낸다. */
    fun sendLyric(context: Context, line: String) = sendLyric(context, "", line, "")

    fun sendLyric(context: Context, prev: String, current: String, next: String) {
        if (!isConnected || rxChar == null) return
        var p = cleanField(prev)
        var c = cleanField(current)
        var n = cleanField(next)
        var packet = "LYRIC|$p|$c|$n"
        // writeChar는 MTU로 쪼개지지 않으므로(요청 MTU 256 → 253바이트) 200바이트를 넘으면 긴 줄부터 줄인다
        while (packet.toByteArray(Charsets.UTF_8).size > LYRIC_PACKET_MAX_BYTES) {
            if (p.length >= c.length && p.length >= n.length && p.isNotEmpty()) {
                p = dropLastCodePoint(p)
            } else if (n.length >= c.length && n.isNotEmpty()) {
                n = dropLastCodePoint(n)
            } else if (c.isNotEmpty()) {
                c = dropLastCodePoint(c)
            } else {
                break
            }
            packet = "LYRIC|$p|$c|$n"
        }
        writeRaw(packet, LYRIC_TAG)
    }

    private fun dropLastCodePoint(s: String): String {
        if (s.isEmpty()) return s
        val cut = s.offsetByCodePoints(s.length, -1)
        return s.substring(0, cut).trimEnd()
    }

    /** 앨범 커버 자리 표시로 돌리기 */
    fun clearAlbumCover(context: Context) {
        if (!isConnected || rxChar == null) return
        writeRaw("IMGB|0|1|", "IMGBRESET")
    }

    fun updateFromNotification(
        context: Context,
        notifKey: String,
        appCode: String,
        dir: String?,
        dist: String,
        road: String,
        eta: String,
        rem: String
    ) {
        activeNotifKey = notifKey
        activeApp = appCode
        lastNotifTimeMs = System.currentTimeMillis()
        if (!dir.isNullOrEmpty()) activeDir = dir
        val accActive = (System.currentTimeMillis() - lastAccTimeMs) < 4000L
        if (!accActive) {
            if (dist.isNotEmpty()) activeDist = dist
            if (road.isNotEmpty()) activeRoad = road
            if (eta.isNotEmpty()) activeEta = eta
            if (rem.isNotEmpty()) activeRem = rem
        } else if (activeRoad.isEmpty() && road.isNotEmpty()) {
            activeRoad = road
        }
        flushMergedPacket(context)
    }

    /**
     * 접근성으로 내비 창을 보고 있다는 사실만 갱신한다.
     * 네이버지도처럼 거리·방향 글자가 안 읽히는 순간에도 화면 캡처(isNaviOnScreen)가 10초 만에 끊기지 않게 한다.
     */
    fun noteNaviAccessibilitySeen(appCode: String) {
        lastAccTimeMs = System.currentTimeMillis()
        activeApp = appCode
    }

    fun updateFromAccessibility(
        context: Context,
        appCode: String,
        dir: String?,
        dist: String,
        dist2: String,
        road: String,
        eta: String,
        rem: String,
        camSpd: String,
        camDist: String,
        screenSpd: Int
    ) {
        lastAccTimeMs = System.currentTimeMillis()
        if (screenSpd >= 0) {
            screenSpeedKmh = screenSpd
            lastScreenSpeedMs = lastAccTimeMs
        }
        activeApp = appCode
        if (!dir.isNullOrEmpty()) {
            activeDir = dir
        } else if (activeDir == "NONE") {
            activeDir = "STRAIGHT"
        }
        if (dist.isNotEmpty()) activeDist = dist
        activeDist2 = dist2
        if (road.isNotEmpty() && road != "안내 중") {
            activeRoad = road
        } else if (activeRoad.isEmpty()) {
            activeRoad = "안내 중"
        }
        if (eta.isNotEmpty()) activeEta = eta
        if (rem.isNotEmpty()) activeRem = rem
        activeCamSpd = camSpd
        activeCamDist = camDist
        flushMergedPacket(context)
    }

    fun clearIfNotifKeyMatches(context: Context, notifKey: String) {
        if (activeNotifKey != null && activeNotifKey == notifKey) {
            activeNotifKey = null
            activeApp = "WAIT"
            activeDir = "NONE"
            activeDist = ""
            activeDist2 = ""
            activeRoad = "안내 종료"
            activeEta = ""
            activeRem = ""
            activeCamSpd = ""
            activeCamDist = ""
            screenSpeedKmh = -1
            sendPacket(context, "WAIT|NONE||안내 종료||||")
        }
    }

    private fun flushMergedPacket(context: Context) {
        val base = "$activeApp|$activeDir|$activeDist|$activeRoad|$activeEta|$activeRem|$activeCamSpd|$activeCamDist"
        sendPacketWithExtra(context, base, activeDist2)
    }

    @SuppressLint("MissingPermission")
    fun sendPacket(context: Context, basePacket: String) {
        sendPacketWithExtra(context, basePacket, "")
    }

    /**
     * 테스트 버튼 전용 강제 전송.
     * 같은 버튼을 연속으로 눌러도(lastSentPacket와 같아도) 매번 보드로 내보낸다.
     * 일반 내비 패킷(sendPacket)의 중복 억제는 건드리지 않는다.
     * @return 전송 큐에 넣었으면 true, 블루투스 미연결이면 false
     */
    @SuppressLint("MissingPermission")
    fun sendTestPacket(context: Context, basePacket: String): Boolean {
        startTelemetry(context)
        if (!isConnected || rxChar == null || bluetoothGatt == null) {
            ensureConnected(context)
            return false
        }

        val spd = effectiveSpeed()
        val fullPacket = "$basePacket|${currentTimeStr()}|$spd||${tripMinutes()}|${tripMeters()}|${tripAlt()}|${temperatureField()}"
        lastSentPacket = fullPacket

        writeRaw(fullPacket)
        updateDebugLog("테스트 전송: $fullPacket\n$lastDebugLog")
        return true
    }

    @SuppressLint("MissingPermission")
    private fun sendPacketWithExtra(context: Context, basePacket: String, dist2: String) {
        startTelemetry(context)
        if (!isConnected || rxChar == null || bluetoothGatt == null) {
            ensureConnected(context)
            return
        }

        val spd = effectiveSpeed()
        val fullPacket = "$basePacket|${currentTimeStr()}|$spd|$dist2|${tripMinutes()}|${tripMeters()}|${tripAlt()}|${temperatureField()}"
        if (fullPacket == lastSentPacket) return
        lastSentPacket = fullPacket

        writeRaw(fullPacket)
        updateDebugLog("전송: $fullPacket\n$lastDebugLog")
    }

    // ---------------- 화면 캡처 아이콘 전송 ----------------

    /**
     * RGB332 아이콘을 base64로 바꿔 IMG1|idx|total|data 청크로 나눠 보낸다.
     * 같은 종류의 아이콘이 아직 대기 중이면 이전 것을 버리고 새 것으로 바꾼다.
     */
    fun sendIcon(context: Context, tag: String, rgb332: ByteArray) {
        if (!isConnected || rxChar == null) {
            ensureConnected(context)
            return
        }
        val b64 = Base64.encodeToString(rgb332, Base64.NO_WRAP)
        if (b64.isEmpty()) return

        val maxPacket = (mtu - 3).coerceAtLeast(20)
        var chunk = ((maxPacket - 18) / 4) * 4
        if (chunk < 4) chunk = 4
        // MTU 256 기준 236자까지 한 번에 보낼 수 있다(미니맵 6400자를 빨리 보내기 위해 224자)
        if (chunk > 224) chunk = 224

        val total = (b64.length + chunk - 1) / chunk
        if (total <= 0) return

        synchronized(queueLock) {
            purgeTagLocked(tag)
            for (i in 0 until total) {
                val from = i * chunk
                val to = if (from + chunk < b64.length) from + chunk else b64.length
                val line = "$tag|$i|$total|" + b64.substring(from, to) + "\n"
                writeQueue.addLast(WriteItem(line.toByteArray(Charsets.UTF_8), tag))
            }
            trimQueueLocked()
        }
        drain()
    }

    /**
     * 화면 캡처를 껐을 때 보드에 켜져 있던 그림을 지운다.
     */
    fun sendIconReset(context: Context) {
        if (!isConnected || rxChar == null) return
        synchronized(queueLock) {
            purgeTagLocked("IMG1")
            purgeTagLocked("IMG2")
            purgeTagLocked("IMGC")
            purgeTagLocked("IMGM")
            writeQueue.addLast(WriteItem("IMGRESET\n".toByteArray(Charsets.UTF_8), "IMGX"))
            trimQueueLocked()
        }
        drain()
    }

    fun clearMediaBacklog() {
        synchronized(queueLock) {
            purgeTagLocked("IMGB")
            purgeTagLocked(LYRIC_TAG)
        }
    }

    private fun purgeTagLocked(tag: String) {
        val it = writeQueue.iterator()
        while (it.hasNext()) {
            if (it.next().tag == tag) it.remove()
        }
    }

    private fun trimQueueLocked() {
        while (writeQueue.size > 400) {
            writeQueue.pollFirst()
        }
    }

    private fun writeRaw(packet: String, tag: String = TEXT_TAG) {
        if (!isConnected || rxChar == null) return
        synchronized(queueLock) {
            purgeTagLocked(tag)
            // 글자 패킷은 큐 맨 앞에 넣어 미니맵 청크 사이에서도 바로 나가게 한다
            writeQueue.addFirst(WriteItem((packet + "\n").toByteArray(Charsets.UTF_8), tag))
            trimQueueLocked()
        }
        drain()
    }

    @SuppressLint("MissingPermission")
    private fun drain() {
        val gatt = bluetoothGatt ?: return
        val ch = rxChar ?: return
        if (writing) return

        var item: WriteItem? = null
        synchronized(queueLock) { item = writeQueue.pollFirst() }
        val next = item ?: return

        writing = true
        val ok = writeChar(gatt, ch, next.data)
        if (!ok) {
            // 스택이 아직 바쁘면 잠시 뒤 다시 시도한다
            synchronized(queueLock) { writeQueue.addFirst(next) }
        }
        val waitMs = if (ok) {
            if (next.tag == TEXT_TAG || next.tag == MEDIA_TAG || next.tag == LYRIC_TAG || next.tag == OTA_TAG) 12L else 22L
        } else 50L
        handler.postDelayed({
            writing = false
            drain()
        }, waitMs)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun writeChar(
        gatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        data: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(ch, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            ch.value = data
            gatt.writeCharacteristic(ch)
        }
    }
}
