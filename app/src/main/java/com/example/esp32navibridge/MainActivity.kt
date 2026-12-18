package com.example.esp32navibridge

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private lateinit var statusView: TextView
    private lateinit var debugView: TextView
    private lateinit var nowPlayingView: TextView
    private lateinit var notiBtn: Button
    private lateinit var captureBtn: Button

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
            if (result.resultCode == RESULT_OK && data != null) {
                val intent = Intent(this, NaviForegroundService::class.java).apply {
                    action = NaviForegroundService.ACTION_START_CAPTURE
                    putExtra(NaviForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(NaviForegroundService.EXTRA_RESULT_DATA, data)
                }
                ContextCompat.startForegroundService(this, intent)
                statusView.text = "상태: 화면 캡처를 켜는 중..."
            } else {
                statusView.text = "상태: 화면 공유를 취소했습니다 · 화살표/글자 모드로 동작"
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
                    startService(
                        Intent(this@MainActivity, NaviForegroundService::class.java).apply {
                            action = NaviForegroundService.ACTION_STOP_CAPTURE
                        }
                    )
                    statusView.text = "상태: 화면 캡처를 껐습니다 · 화살표/글자 모드"
                    updateCaptureButton()
                } else {
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    if (mpm == null) {
                        statusView.text = "상태: 이 폰은 화면 캡처를 지원하지 않습니다"
                    } else {
                        try {
                            projectionLauncher.launch(mpm.createScreenCaptureIntent())
                        } catch (t: Throwable) {
                            statusView.text = "상태: 화면 공유 창을 열 수 없습니다"
                        }
                    }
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

        val scroll = ScrollView(this).apply {
            addView(debugView)
        }

        layout.addView(statusView)
        layout.addView(btnPerm)
        layout.addView(btnNoti)
        layout.addView(btnAcc)
        layout.addView(btnConnect)
        layout.addView(captureBtn)
        layout.addView(nowPlayingView)
        layout.addView(btnTest)
        layout.addView(scroll)
        setContentView(layout)

        BleNaviManager.onStatusChanged = { msg ->
            statusView.text = "상태: $msg"
        }
        BleNaviManager.onDebugLogChanged = { msg ->
            debugView.text = msg
        }
        ScreenCaptureManager.addStateListener(captureStateListener)
    }

    override fun onResume() {
        super.onResume()
        updateCaptureButton()
        updateNotificationAccessUi()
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
        super.onDestroy()
    }

    private fun updateCaptureButton() {
        captureBtn.text = if (ScreenCaptureManager.isRunning) {
            "4. 화면 캡처 끄기 (지금 켜짐)"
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
