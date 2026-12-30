package com.example.esp32navibridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

class NaviForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "esp32_navi_hud_channel"
        private const val NOTIF_ID = 1001
        // Build #35: 서비스가 START_STICKY 로 재시작됐는데 화면 공유가 꺼져 있을 때 복구 알림
        private const val CHANNEL_RECOVERY_ID = "esp32_navi_capture_recovery"
        private const val NOTIF_ID_RECOVERY = 1002

        const val ACTION_START_CAPTURE = "com.example.esp32navibridge.START_CAPTURE"
        const val ACTION_STOP_CAPTURE = "com.example.esp32navibridge.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "media_projection_result_code"
        const val EXTRA_RESULT_DATA = "media_projection_result_data"
    }

    private var pendingCapture = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureStateListener: (Boolean) -> Unit = { running ->
        mainHandler.post {
            if (running) cancelRecoveryNotification()
            refreshForeground()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ScreenCaptureManager.addStateListener(captureStateListener)
        // 멜론/음악 앱 재생 상태를 계속 보드로 보낸다 (알림 접근 권한이 있어야 동작)
        NowPlayingManager.start(
            applicationContext,
            android.content.ComponentName(this, NaviNotificationListener::class.java)
        )
        refreshForeground()
    }

    override fun onDestroy() {
        ScreenCaptureManager.removeStateListener(captureStateListener)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CAPTURE -> handleStartCapture(intent)
            ACTION_STOP_CAPTURE -> {
                ScreenCaptureManager.stop(true)
                refreshForeground()
            }
            else -> {
                refreshForeground()
            }
        }
        // START_STICKY 재시작(intent == null)이고 화면 캡처를 원했는데 꺼져 있으면
        // 한 번의 탭으로 복구할 수 있게 알림을 띄운다 (Build #35)
        if (intent == null) maybeNotifyCaptureRecovery()
        BleNaviManager.ensureConnected(applicationContext)
        return START_STICKY
    }

    private fun maybeNotifyCaptureRecovery() {
        if (pendingCapture || ScreenCaptureManager.isRunning) return
        if (!ScreenCaptureManager.isCaptureWanted(applicationContext)) return
        try {
            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pending = PendingIntent.getActivity(
                this,
                1002,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_RECOVERY_ID)
                .setContentTitle("화면 공유가 꺼졌어요")
                .setContentText("눌러서 다시 켜기")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIF_ID_RECOVERY, notification)
        } catch (t: Throwable) {
            BleNaviManager.updateDebugLog("복구 알림 실패: ${t.javaClass.simpleName}")
        }
    }

    private fun cancelRecoveryNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID_RECOVERY)
        } catch (t: Throwable) {
        }
    }

    private fun handleStartCapture(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        // 안드로이드 14부터는 화면 캡처를 시작하기 전에
        // mediaProjection 타입의 포그라운드 서비스가 먼저 떠 있어야 한다.
        pendingCapture = true
        refreshForeground()

        val ok = ScreenCaptureManager.start(applicationContext, resultCode, data)
        pendingCapture = false
        if (ok) {
            BleNaviManager.updateDebugLog("화면 캡처 시작 · 티맵 아이콘을 보냅니다")
        } else {
            BleNaviManager.updateDebugLog("화면 캡처를 시작하지 못했습니다 (화면 공유를 다시 허용해 주세요)")
        }
        refreshForeground()
    }

    private fun refreshForeground() {
        val capturing = pendingCapture || ScreenCaptureManager.isRunning
        val notification = buildNotification(capturing)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (capturing) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            try {
                startForeground(NOTIF_ID, notification, type)
            } catch (t: Throwable) {
                BleNaviManager.updateDebugLog("포그라운드 서비스 시작 실패: ${t.javaClass.simpleName}")
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            }
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(capturing: Boolean): Notification {
        val content = if (capturing) {
            "화면 캡처 켜짐 · 티맵 아이콘을 HUD로 전송 중"
        } else {
            "블루투스 및 GPS 속도를 HUD로 전송하고 있습니다"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ESP32 내비 브릿지 실행 중")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ESP32 내비 HUD 연결 유지",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
            val recovery = NotificationChannel(
                CHANNEL_RECOVERY_ID,
                "화면 공유 복구 알림",
                NotificationManager.IMPORTANCE_HIGH
            )
            recovery.description = "화면 공유가 꺼졌을 때 눌러서 다시 켜는 알림"
            manager.createNotificationChannel(recovery)
        }
    }
}
