package com.example.esp32navibridge

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView

class MainActivity : ComponentActivity() {

    private lateinit var statusView: TextView
    private lateinit var debugView: TextView
    private lateinit var rawDebugView: TextView
    private lateinit var nowPlayingView: TextView
    private lateinit var notiBtn: Button
    private lateinit var captureBtn: Button
    private lateinit var otaSsidEdit: EditText
    private lateinit var otaPassEdit: EditText
    private lateinit var otaStatusView: TextView

    // Wi-Fi 정보는 이 기기의 앱 전용 저장소(private)에만 보관한다
    private val otaPrefs by lazy { getSharedPreferences("ota_wifi", Context.MODE_PRIVATE) }

    // ---- 화면 캡처 자동 복구 상태 (Build #35) ----
    // promptInFlight   : 화면 공유 확인창을 띄워 결과를 기다리는 중
    // promptWasAuto    : 지금 뜬 확인창이 자동 요청인지
    // suppressAutoPrompt: 사용자가 확인창을 취소하면 이 화면 세션에서는 자동 요청을 다시 하지 않는다(무한 팝업 방지)
    // captureStarting  : 허용 직후 서비스가 캡처를 켜는 중 (onResume 에서 재요청하지 않도록)
    private var promptInFlight = false
    private var promptWasAuto = false
    private var suppressAutoPrompt = false
    private var captureStarting = false

    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val nowPlayingTick = object : Runnable {
        override fun run() {
            if (::nowPlayingView.isInitialized) {
                val label = NowPlayingManager.lastTrackLabel
                nowPlayingView.text = if (label.isEmpty()) "멜론: 재생 중인 곡 없음" else "멜론: $label"
            }
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private val captureStateListener: (Boolean) -> Unit = { running ->
        runOnUiThread {
            if (running) captureStarting = false
            if (::captureBtn.isInitialized) {
                updateCaptureButton()
            }
            if (::statusView.isInitialized) {
                statusView.text = if (running) {
                    "상태: 화면 캡처 켜짐 · 티맵 아이콘 전송 중"
                } else {
                    "상태: 화면 캡처 꺼짐 · 화살표/글자 모드"
                }
            }
        }
    }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            val wasAuto = promptWasAuto
            promptInFlight = false
            promptWasAuto = false
            if (result.resultCode == RESULT_OK && data != null) {
                // 사용자가 화면 공유를 허용하면 '캡처를 원함'으로 영구 저장한다 (Build #35)
                ScreenCaptureManager.setCaptureWanted(this, true)
                suppressAutoPrompt = false
                captureStarting = true
                val intent = Intent(this, NaviForegroundService::class.java).apply {
                    action = NaviForegroundService.ACTION_START_CAPTURE
                    putExtra(NaviForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(NaviForegroundService.EXTRA_RESULT_DATA, data)
                }
                ContextCompat.startForegroundService(this, intent)
                statusView.text = "상태: 화면 캡처를 켜는 중..."
            } else {
                // 취소(거부)하면 이 화면 세션에서는 자동 요청을 멈춘다 (무한 팝업 루프 방지)
                if (wasAuto) suppressAutoPrompt = true
                statusView.text = if (wasAuto) {
                    "상태: 화면 공유를 취소했습니다 · 4번 버튼으로 다시 켤 수 있어요"
                } else {
                    "상태: 화면 공유를 취소했습니다 · 화살표/글자 모드로 동작"
                }
            }
            updateCaptureButton()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        statusView = TextView(this).apply {
            text = "상태: 대기 중"
            textSize = 18f
            setPadding(0, 0, 0, 32)
        }

        val btnPerm = Button(this).apply {
            text = "1. 블루투스 권한 허용"
            setOnClickListener { requestBlePermissions() }
        }

        val btnNoti = Button(this).apply {
            text = "2. 알림 접근 권한 켜기"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        notiBtn = btnNoti

        val btnAcc = Button(this).apply {
            text = "2-1. 화면 읽기(접근성) 권한 켜기"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnConnect = Button(this).apply {
            text = "3. ESP32-S3 연결 & 백그라운드 유지 시작"
            setOnClickListener {
                ContextCompat.startForegroundService(
                    this@MainActivity,
                    Intent(this@MainActivity, NaviForegroundService::class.java)
                )
                BleNaviManager.ensureConnected(this@MainActivity)
            }
        }

        // 화면 캡처(티맵 그림 그대로) 켜기/끄기
        captureBtn = Button(this).apply {
            text = "4. 화면 캡처 켜기 (화살표·카메라·미니맵)"
            setOnClickListener {
                if (ScreenCaptureManager.isRunning) {
                    // 사용자가 4번 버튼으로 '직접' 끌 때만 capture_wanted = false 로 저장한다
                    ScreenCaptureManager.setCaptureWanted(this@MainActivity, false)
                    captureStarting = false
                    startService(
                        Intent(this@MainActivity, NaviForegroundService::class.java).apply {
                            action = NaviForegroundService.ACTION_STOP_CAPTURE
                        }
                    )
                    statusView.text = "상태: 화면 캡처를 껐습니다 · 화살표/글자 모드"
                    updateCaptureButton()
                } else {
                    // 직접 눌렀을 때는 자동 요청 억제를 풀고 확인창을 띄운다
                    suppressAutoPrompt = false
                    captureStarting = false
                    launchCapturePrompt(auto = false)
                }
            }
        }

        debugView = TextView(this).apply {
            text = BleNaviManager.lastDebugLog
            textSize = 13f
            setPadding(0, 32, 0, 0)
        }

        nowPlayingView = TextView(this).apply {
            text = "멜론: 재생 중인 곡 없음"
            textSize = 15f
            setPadding(0, 24, 0, 0)
        }

        // 보드 화면만 따로 확인하고 싶을 때 (내비 없이)
        val btnTest = Button(this).apply {
            text = "테스트 화면 한 번 보내기 (내비 없이 확인용)"
            setOnClickListener {
                BleNaviManager.sendPacket(
                    this@MainActivity,
                    "TMAP|RIGHT|62m|강남대로 우회전|20:30 도착|7.1km|50|374m"
                )
            }
        }

        // 지하차도 옆길 화살표(펌웨어 1.0.8+) 테스트 — 좌/우 각각 강제 전송
        val btnTestUnderpassRight = Button(this).apply {
            text = "지하차도 옆길 테스트: 우회전 (오른쪽 옆길 화살표)"
            setOnClickListener { sendUnderpassTest("UNDERPASS_SIDE_RIGHT", "오른쪽 옆길 화살표") }
        }
        val btnTestUnderpassLeft = Button(this).apply {
            text = "지하차도 옆길 테스트: 좌회전 (왼쪽 옆길 화살표)"
            setOnClickListener { sendUnderpassTest("UNDERPASS_SIDE_LEFT", "왼쪽 옆길 화살표") }
        }
        val testUnderpassRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btnTestUnderpassRight, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(btnTestUnderpassLeft, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val testUnderpassHint = TextView(this).apply {
            text = "※ 지하차도 옆길 화살표는 화면 캡처(4번)가 켜져 있으면 티맵 아이콘이 우선되어 안 보여요. 4번 버튼으로 화면 캡처를 끈 상태에서 눌러 확인하세요."
            textSize = 12f
            setPadding(0, 0, 0, 16)
        }

        // 네이버·티맵이 실제로 내려 주는 안내 원문(화면 글자·알림)을 그대로 보여 주는 디버그 칸
        rawDebugView = TextView(this).apply {
            text = BleNaviManager.rawDebugText()
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
            setBackgroundColor(0x14000000)
            maxLines = 16
        }

        // ---- 보드 무선 업데이트 (OTA) 카드 ----
        val otaTitle = TextView(this).apply {
            text = "보드 무선 업데이트 (OTA)"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }

        val otaHint = TextView(this).apply {
            text = "보드에 OTA 펌웨어를 USB로 한 번 올린 뒤 사용할 수 있어요."
            textSize = 13f
            setPadding(0, 8, 0, 16)
        }

        otaSsidEdit = EditText(this).apply {
            hint = "Wi-Fi 이름 (SSID)"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            textSize = 15f
            setText(otaPrefs.getString("ssid", "") ?: "")
        }

        otaPassEdit = EditText(this).apply {
            hint = "Wi-Fi 비밀번호"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            textSize = 15f
            setText(otaPrefs.getString("pass", "") ?: "")
        }

        val btnOtaSave = Button(this).apply {
            text = "와이파이 저장"
            setOnClickListener { onOtaSaveWifi() }
        }

        val btnOtaStart = Button(this).apply {
            text = "보드 업데이트"
            setOnClickListener { onOtaBoardUpdate() }
        }

        val btnOtaClear = Button(this).apply {
            text = "와이파이 지우기"
            textSize = 13f
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setOnClickListener { onOtaClearWifi() }
        }

        otaStatusView = TextView(this).apply {
            text = "보드 무선 업데이트 대기 중"
            textSize = 14f
            setPadding(0, 16, 0, 0)
        }

        val otaInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(otaTitle)
            addView(otaHint)
            addView(otaSsidEdit)
            addView(otaPassEdit)
            addView(btnOtaSave)
            addView(btnOtaStart)
            addView(btnOtaClear)
            addView(otaStatusView)
        }

        val otaCard = MaterialCardView(this).apply {
            radius = 24f
            cardElevation = 0f
            setContentPadding(32, 24, 32, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 }
            addView(otaInner)
        }

        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(otaCard)
            addView(debugView)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(scrollContent)
        }

        layout.addView(statusView)
        layout.addView(btnPerm)
        layout.addView(btnNoti)
        layout.addView(btnAcc)
        layout.addView(btnConnect)
        layout.addView(captureBtn)
        layout.addView(nowPlayingView)
        layout.addView(btnTest)
        layout.addView(testUnderpassRow)
        layout.addView(testUnderpassHint)
        layout.addView(rawDebugView)
        layout.addView(scroll)
        setContentView(layout)

        BleNaviManager.onStatusChanged = { msg ->
            statusView.text = "상태: $msg"
        }
        BleNaviManager.onDebugLogChanged = { msg ->
            debugView.text = msg
        }
        BleNaviManager.onRawDebugChanged = { msg ->
            if (::rawDebugView.isInitialized) rawDebugView.text = msg
        }
        BleNaviManager.onOtaResponse = { msg ->
            val text = when (msg) {
                "OK|WIFI_SAVED" -> "보드에 와이파이 저장됨"
                "OK|WIFI_CLEARED" -> "보드의 와이파이 설정 삭제됨"
                "ERR|WIFI_FORMAT" -> "보드가 와이파이 형식을 거부했습니다 (SSID·비밀번호 확인)"
                else -> if (msg.startsWith("OK|")) "보드 응답: ${msg.removePrefix("OK|")}" else "보드 오류: ${msg.removePrefix("ERR|")}"
            }
            if (::otaStatusView.isInitialized) showOtaStatus(text)
        }
        ScreenCaptureManager.addStateListener(captureStateListener)
    }

    /** 지하차도 옆길 화살표 테스트 패킷을 강제로 보낸다 (같은 버튼 연타해도 매번 전송) */
    private fun sendUnderpassTest(dir: String, label: String) {
        if (!BleNaviManager.isEspConnected()) {
            Toast.makeText(this, "보드와 블루투스 연결이 안 돼 있어요 · 먼저 3번 버튼으로 연결해 주세요", Toast.LENGTH_LONG).show()
            BleNaviManager.ensureConnected(this)
            return
        }
        val road = if (dir == "UNDERPASS_SIDE_LEFT") "지하차도 옆길 좌회전" else "지하차도 옆길 우회전"
        val ok = BleNaviManager.sendTestPacket(
            this,
            "TMAP|$dir|62m|$road|20:30 도착|7.1km|50|374m"
        )
        if (!ok) {
            Toast.makeText(this, "보내지 못했어요 · 블루투스 연결을 확인해 주세요", Toast.LENGTH_LONG).show()
            return
        }
        val captureNote = if (ScreenCaptureManager.isRunning) {
            " · 화면 캡처가 켜져 있어 티맵 아이콘이 우선될 수 있어요. 4번으로 캡처를 끄고 다시 눌러 주세요"
        } else {
            " · 보드 화면에서 ${label}를 확인하세요"
        }
        Toast.makeText(this, "지하차도 옆길 테스트 보냄$captureNote", Toast.LENGTH_LONG).show()
    }

    // ---- 보드 무선 업데이트 (OTA) ----

    private fun showOtaStatus(msg: String) {
        if (::otaStatusView.isInitialized) otaStatusView.text = msg
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** 입력값 검증. 문제가 없으면 null, 있으면 안내 문구를 돌려준다 */
    private fun otaValidationError(ssid: String, pass: String): String? {
        if (ssid.isEmpty()) return "Wi-Fi 이름(SSID)을 입력해 주세요"
        if (ssid.contains('|') || pass.contains('|')) return "Wi-Fi 이름·비밀번호에는 | 문자를 쓸 수 없습니다"
        if (ssid.contains('\n') || ssid.contains('\r') || pass.contains('\n') || pass.contains('\r')) {
            return "Wi-Fi 이름·비밀번호에는 줄바꿈을 쓸 수 없습니다"
        }
        return null
    }

    private fun onOtaSaveWifi() {
        val ssid = otaSsidEdit.text.toString().trim()
        val pass = otaPassEdit.text.toString().trim()
        val err = otaValidationError(ssid, pass)
        if (err != null) {
            showOtaStatus(err)
            return
        }
        otaPrefs.edit().putString("ssid", ssid).putString("pass", pass).apply()
        if (!BleNaviManager.isEspConnected()) {
            showOtaStatus("폰에 저장됨 · 먼저 보드와 블루투스로 연결해 주세요")
            return
        }
        if (BleNaviManager.sendOtaSetWifi(ssid, pass)) {
            showOtaStatus("보드에 와이파이 저장 요청을 보냈어요...")
        } else {
            showOtaStatus("와이파이 정보를 보낼 수 없습니다 (SSID·비밀번호 확인)")
        }
    }

    private fun onOtaBoardUpdate() {
        if (!BleNaviManager.isEspConnected()) {
            showOtaStatus("먼저 보드와 블루투스로 연결해 주세요")
            return
        }
        val ssid = otaSsidEdit.text.toString().trim()
        val pass = otaPassEdit.text.toString().trim()
        if (ssid.isNotEmpty()) {
            val err = otaValidationError(ssid, pass)
            if (err != null) {
                showOtaStatus(err)
                return
            }
            otaPrefs.edit().putString("ssid", ssid).putString("pass", pass).apply()
            if (BleNaviManager.sendOtaStart(ssid, pass)) {
                showOtaStatus("업데이트 확인 시작됨 (보드 화면을 확인하세요)")
            } else {
                showOtaStatus("업데이트 명령을 보낼 수 없습니다")
            }
        } else {
            if (BleNaviManager.sendOtaStart(null, null)) {
                showOtaStatus("업데이트 확인 시작됨 (보드 화면을 확인하세요)")
            } else {
                showOtaStatus("업데이트 명령을 보낼 수 없습니다")
            }
        }
    }

    private fun onOtaClearWifi() {
        otaPrefs.edit().clear().apply()
        otaSsidEdit.setText("")
        otaPassEdit.setText("")
        if (!BleNaviManager.isEspConnected()) {
            showOtaStatus("폰에 저장된 와이파이를 지웠어요 · 보드와 연결되면 다시 눌러 지워주세요")
            return
        }
        if (BleNaviManager.sendOtaClearWifi()) {
            showOtaStatus("보드의 와이파이 설정 삭제 요청을 보냈어요...")
        } else {
            showOtaStatus("삭제 명령을 보낼 수 없습니다")
        }
    }

    private fun launchCapturePrompt(auto: Boolean) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            statusView.text = "상태: 이 폰은 화면 캡처를 지원하지 않습니다"
            return
        }
        promptInFlight = true
        promptWasAuto = auto
        try {
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (t: Throwable) {
            promptInFlight = false
            promptWasAuto = false
            statusView.text = "상태: 화면 공유 창을 열 수 없습니다"
        }
    }

    override fun onResume() {
        super.onResume()
        updateCaptureButton()
        updateNotificationAccessUi()
        if (::rawDebugView.isInitialized) rawDebugView.text = BleNaviManager.rawDebugText()
        // 화면 캡처 자동 복구 (Build #35): 캡처를 원했는데 꺼져 있으면 시스템 확인창을 한 번 띄운다
        if (!ScreenCaptureManager.isRunning && !promptInFlight && !captureStarting && !suppressAutoPrompt
            && ScreenCaptureManager.isCaptureWanted(this)
        ) {
            launchCapturePrompt(auto = true)
        }
        // 알림 접근 권한이 있으면 멜론 재생 상태 감시를 시작한다
        if (isNotificationAccessEnabled()) {
            NowPlayingManager.start(
                applicationContext,
                ComponentName(this, NaviNotificationListener::class.java)
            )
        }
        uiHandler.removeCallbacks(nowPlayingTick)
        uiHandler.post(nowPlayingTick)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(nowPlayingTick)
        super.onPause()
    }

    private fun isNotificationAccessEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val target = ComponentName(this, NaviNotificationListener::class.java)
        return flat.split(":").any { ComponentName.unflattenFromString(it) == target }
    }

    private fun updateNotificationAccessUi() {
        if (!::notiBtn.isInitialized) return
        notiBtn.text = if (isNotificationAccessEnabled()) {
            "2. 알림 접근 권한 켜짐 · 멜론 정보를 읽을 수 있음"
        } else {
            "2. 알림 접근 권한 켜기 (지금 꺼짐 · 멜론 연동에 필요)"
        }
    }

    override fun onDestroy() {
        ScreenCaptureManager.removeStateListener(captureStateListener)
        BleNaviManager.onRawDebugChanged = null
        BleNaviManager.onOtaResponse = null
        super.onDestroy()
    }

    private fun updateCaptureButton() {
        captureBtn.text = if (ScreenCaptureManager.isRunning) {
            "4. 화면 캡처 끄기 (지금 켜짐)"
        } else if (ScreenCaptureManager.isCaptureWanted(this)) {
            "4. 화면 캡처 켜기 (꺼짐 · 다시 켜면 자동 복구)"
        } else {
            "4. 화면 캡처 켜기 (화살표·카메라·미니맵)"
        }
    }

    private fun requestBlePermissions() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = perms.filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 100)
        } else {
            ContextCompat.startForegroundService(
                this,
                Intent(this, NaviForegroundService::class.java)
            )
            BleNaviManager.ensureConnected(this)
        }
    }
}
