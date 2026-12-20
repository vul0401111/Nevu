/*
 * Waveshare ESP32-S3-Touch-AMOLED-1.75 (466x466 CO5300)
 * BLE Navigation HUD for Naver Map & TMAP
 *
 * Layout: "Rich" (esp32-s3-navi/hud_preview_opt1_rich.png)
 *  - Left round speed gauge arc
 *  - Top status line: time / trip time / trip distance / altitude
 *  - Green 1st guidance sign (IMG1 icon + distance + road name)
 *  - 2nd guidance tab (IMG2 + distance)
 *  - Bottom left: live TMAP minimap (IMGM) inside a rounded box
 *  - Bottom right: speed camera sign (IMGC + red distance badge) and big speed
 *  - Bottom: remaining distance + arrival time
 *
 * Phone -> board packets (fields added at the end, old formats still work):
 *  STAT|TIME|SPEED|TRIP_MIN|DIST_M|ALT_M
 *  APP|DIR|DIST|ROAD|ETA|REM|CAM_SPD|CAM_DIST|TIME|SPEED|DIST2|TRIP_MIN|DIST_M|ALT_M
 *  IMG1|idx|total|b64   48x48 turn icon
 *  IMG2|idx|total|b64   24x24 next turn icon
 *  IMGC|idx|total|b64   48x48 speed camera sign (opaque)
 *  IMGM|idx|total|b64   80x60 minimap (opaque, drawn 160x120)
 *  IMGB|idx|total|b64   96x96 album cover for the Melon player (RGB565 little-endian)
 *  IMGRESET
 *
 * Phone -> board, Melon player (멜론 모드):
 *  MEDIA|title|artist|isPlaying|posSec|durSec     now playing (1초마다 갱신)
 *  LYRIC|prev|current|next                      동기화 가사 3줄 (없으면 빈 값, 옛 형식 LYRIC|current 도 허용)
 *
 * Board -> phone commands (BLE TX notify):
 *  CMD|MEDIA_PREV / CMD|MEDIA_TOGGLE / CMD|MEDIA_NEXT   터치 버튼
 *  CMD|LAUNCH_MELON / CMD|LAUNCH_TMAP                   BOOT 버튼 화면 전환
 *  OK|WIFI_SAVED / OK|WIFI_CLEARED                       OTA Wi-Fi 설정 응답
 *
 * Phone -> board, 무선 업데이트 (ota_update.h):
 *  OTA|SETWIFI|ssid|pass   Wi-Fi를 NVS에 저장
 *  OTA|CLEARWIFI           저장된 Wi-Fi 삭제
 *  OTA|START[|ssid|pass]   지금 바로 펌웨어 업데이트 확인/설치
 *
 * Board settings (Arduino IDE -> Tools):
 * - Board: ESP32S3 Dev Module
 * - USB CDC On Boot: Enabled
 * - Flash Size: 16MB (128Mb)
 * - Partition Scheme: 16M Flash (3MB APP / 9.9MB FATFS)   <- OTA 듀얼 앱 파티션 (Huge APP는 OTA 불가)
 * - PSRAM: OPI PSRAM
 */

#include <U8g2lib.h>
#include <Wire.h>
#include <Arduino_GFX_Library.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include "korean_font.h"
#include "delivery_img.h"

// ---------------- Pinout: Waveshare ESP32-S3-Touch-AMOLED-1.75 ----------------
#define LCD_SDIO0 4
#define LCD_SDIO1 5
#define LCD_SDIO2 6
#define LCD_SDIO3 7
#define LCD_SCLK  38
#define LCD_CS    12
#define LCD_RESET 39
#define LCD_WIDTH  466
#define LCD_HEIGHT 466
#define BTN_BOOT_PIN 0

// ---------------- Pinout: CST9217 touch (same I2C bus as AXP2101/IMU) ----------------
#define TP_SDA  15
#define TP_SCL  14
#define TP_INT  11
#define TP_RST  40
#define TP_ADDR 0x5A

typedef enum { SCREEN_NAVI = 0, SCREEN_MELON = 1 } ScreenMode;

// ---------------- BLE Nordic UART Service (NUS) ----------------
#define BLE_DEVICE_NAME        "ESP32-S3-Navi"
#define SERVICE_UUID           "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHARACTERISTIC_UUID_RX "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHARACTERISTIC_UUID_TX "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

// ---------------- Display Objects ----------------
Arduino_DataBus *bus = new Arduino_ESP32QSPI(
  LCD_CS, LCD_SCLK, LCD_SDIO0, LCD_SDIO1, LCD_SDIO2, LCD_SDIO3
);

Arduino_CO5300 *gfx = new Arduino_CO5300(
  bus, LCD_RESET, 0, LCD_WIDTH, LCD_HEIGHT,
  6, 0, 0, 0
);

Arduino_Canvas *canvas = new Arduino_Canvas(LCD_WIDTH, LCD_HEIGHT, gfx, 0, 0);

// ---------------- Navigation State ----------------
struct NaviState {
  String app     = "WAIT";
  String dir     = "NONE";
  String dist    = "";
  String road    = "내비 연결 대기 중";
  String eta     = "폰에서 실행하세요";
  String rem     = "";
  String camSpd  = "";
  String camDist = "";
  String time    = "--:--";
  String speed   = "0";
  String dist2   = "";
  int    tripMin = -1;      // 주행 시간(분), -1 = 아직 없음
  int    distM   = -1;      // 누적 거리(m), -1 = 아직 없음
  int    altM    = -9999;   // 고도(m), -1000 이하면 모름
  bool dirty     = true;
};

NaviState navi;

// ---------------- Melon Player State ----------------
struct MelonState {
  String title    = "";
  String artist   = "";
  String lyric    = "";
  String lyricPrev = "";
  String lyricNext = "";
  bool   playing  = false;
  int    posSec   = 0;
  int    durSec   = 0;
  bool   hasTrack = false;
  bool   dirty    = true;
};

MelonState melon;
ScreenMode screenMode = SCREEN_NAVI;

bool bleConnected = false;
BLECharacteristic *pTxChar = nullptr;
String rxBuffer = "";
portMUX_TYPE naviMux = portMUX_INITIALIZER_UNLOCKED;

// ---------------- Colors ----------------
#define COL_BG         RGB565_BLACK
#define COL_SIGN_GREEN 0x03C8   // TMAP Sign Dark Green
#define COL_SIGN_TAB   0x0307   // TMAP 2nd Turn Darker Green
#define COL_SIGN_LINE  0x2CEB   // Subtle green divider
#define COL_NAVER      0x07E8   // Naver Green
#define COL_ARROW      RGB565_WHITE
#define COL_ACCENT     0xFFE0   // Yellow
#define COL_SPEED      0x07FF   // Cyan
#define COL_CAM_RED    0xF800   // Bright Red
#define COL_MUTED      0xAD55   // Light Gray
#define COL_SUB_WHITE  0xCE79   // Soft White
#define COL_CARD       0x2945   // Wait ring gray
#define COL_RIM        0x18C3   // Outer circle rim
#define COL_GAUGE      0x06B0   // Speed gauge green (0,215,135)
#define COL_GAUGE_BG   0x2124   // Speed gauge track
#define COL_MAP_BG     0x1082   // Minimap placeholder box
#define COL_MELON      0x072E   // 멜론 플레이어 초록 (#00E676)
#define COL_COVER_BG   0x0A45   // 앨범 커버 자리 배경 (짙은 초록)
#define COL_LYRIC      0xCFF9   // 가사 현재 줄 (연한 연두)
#define COL_LYRIC_DIM  0x5B8B   // 가사 전·다음 줄 (COL_LYRIC의 약 45% 밝기)
#define COL_BTN        0x2945   // 이전/다음 버튼 회색

// ---------------- Sketch tabs (split from single file; behavior unchanged) ----------------
#include "gfx_text.h"
#include "ota_update.h"
#include "ble_comm.h"
#include "navi_ui.h"
#include "melon_ui.h"
#include "touch_cst9217.h"

void setup() {
  Serial.begin(115200);
  pinMode(BTN_BOOT_PIN, INPUT_PULLUP);

  // 터치(CST9217)·AXP2101·IMU가 같이 쓰는 I2C 버스
  Wire.begin(TP_SDA, TP_SCL);
  Wire.setClock(400000);
  Wire.setTimeOut(25);
  pinMode(TP_INT, INPUT_PULLUP);

  if (!gfx->begin()) {
    Serial.println("gfx->begin() failed!");
    while (true) delay(1000);
  }
  gfx->fillScreen(COL_BG);
  gfx->setBrightness(240);

  if (!canvas->begin(GFX_SKIP_OUTPUT_BEGIN)) {
    Serial.println("canvas->begin() failed! Check PSRAM = OPI PSRAM");
    while (true) delay(1000);
  }
  canvas->setUTF8Print(true);
  canvas->setTextWrap(false);

  tpReady = tpInit();
  if (!tpReady) {
    Serial.println("CST9217 init failed - 터치 없이 동작합니다");
  }

  // 저장된 Wi-Fi가 있으면 부팅 시 한 번 새 펌웨어를 확인한다 (없거나 최신이면 바로 진행)
  otaSetup();

  BLEDevice::init(BLE_DEVICE_NAME);
  BLEDevice::setPower(ESP_PWR_LVL_P9);
  BLEDevice::setMTU(512);
  BLEServer *pServer = BLEDevice::createServer();
  pServer->setCallbacks(new MyServerCallbacks());

  BLEService *pService = pServer->createService(SERVICE_UUID);
  BLECharacteristic *pRxChar = pService->createCharacteristic(
    CHARACTERISTIC_UUID_RX,
    BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR
  );
  pRxChar->setCallbacks(new MyRxCallbacks());

  pTxChar = pService->createCharacteristic(
    CHARACTERISTIC_UUID_TX,
    BLECharacteristic::PROPERTY_NOTIFY
  );
  pTxChar->addDescriptor(new BLE2902());

  pService->start();

  BLEAdvertising *pAdvertising = BLEDevice::getAdvertising();
  pAdvertising->addServiceUUID(SERVICE_UUID);
  pAdvertising->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.println("ESP32-S3 Navi HUD Ready!");
}

void loop() {
  // BLE 콜백 스택에서 바로 파싱하지 않고 메인 loop()에서 안전하게 처리한다
  for (int i = 0; i < 8; i++) {
    String line;
    bool hasLine = false;
    portENTER_CRITICAL(&naviMux);
    if (rxQueueTail != rxQueueHead) {
      line = rxQueue[rxQueueTail];
      rxQueue[rxQueueTail] = "";
      rxQueueTail = (rxQueueTail + 1) % RX_QUEUE_MAX;
      hasLine = true;
    }
    portEXIT_CRITICAL(&naviMux);
    if (!hasLine) break;
    parseNaviPacket(line);
  }

  // ---- 무선 업데이트 요청 (BLE OTA|START) ----
  if (otaPendingStart) {
    bool force = otaPendingForce;
    otaPendingStart = false;
    otaPendingForce = false;
    otaRunUpdate(force);
    portENTER_CRITICAL(&naviMux);
    navi.dirty = true;
    melon.dirty = true;
    portEXIT_CRITICAL(&naviMux);
  }

  static uint8_t bootLaunchPending = 0;   // 0=없음, 1=MELON, 2=Tmap (화면을 다 그린 뒤 전송)
  bool naviReady = false;
  bool melonReady = false;
  NaviState snapshot;
  MelonState melonSnapshot;

  portENTER_CRITICAL(&naviMux);
  if (navi.dirty) {
    snapshot = navi;
    navi.dirty = false;
    naviReady = true;
  }
  if (melon.dirty) {
    melonSnapshot = melon;
    melon.dirty = false;
    melonReady = true;
  }
  portEXIT_CRITICAL(&naviMux);

  if (!bleConnected) {
    // 끊김 화면(잠시 배달 중입니다)은 두 화면 공통 + 깜빡임 (1.5초 켜짐 / 0.7초 꺼짐)
    static unsigned long lastBlinkMs = 0;
    unsigned long nowMs = millis();
    unsigned long interval = deliveryBlinkOn ? 1500UL : 700UL;
    if (nowMs - lastBlinkMs >= interval) {
      lastBlinkMs = nowMs;
      deliveryBlinkOn = !deliveryBlinkOn;
      naviReady = true;
    }
    if (naviReady || melonReady) renderHud(snapshot);
  } else if (screenMode == SCREEN_MELON) {
    if (melonReady) renderMelon(melonSnapshot);
  } else if (naviReady) {
    renderHud(snapshot);
  }

  // ---- BOOT 버튼으로 바꾼 화면을 다 그린 뒤 폰에 앱 실행 명령을 보낸다 ----
  if (bootLaunchPending != 0) {
    uint8_t which = bootLaunchPending;
    bootLaunchPending = 0;
    delay(10);   // 화면 플러시가 끝난 뒤 BLE 알림을 보낸다
    if (which == 1) {
      sendBoardCmd("CMD|LAUNCH_MELON\n");
    } else {
      sendBoardCmd("CMD|LAUNCH_TMAP\n");
    }
  }

  // ---- BOOT 버튼(GPIO 0): 내비 ↔ 멜론 화면 전환 ----
  static bool lastBtnReading = HIGH;
  static bool btnState = HIGH;
  static unsigned long lastDebounceMs = 0;
  static unsigned long lastCmdSentMs = 0;
  bool reading = digitalRead(BTN_BOOT_PIN);
  if (reading != lastBtnReading) {
    lastDebounceMs = millis();
    lastBtnReading = reading;
  }
  if ((millis() - lastDebounceMs) > 40) {
    if (reading != btnState) {
      btnState = reading;
      if (btnState == LOW && (millis() - lastCmdSentMs) > 600) {
        lastCmdSentMs = millis();
        if (screenMode == SCREEN_NAVI) {
          screenMode = SCREEN_MELON;
          bootLaunchPending = 1;
          Serial.println("BOOT -> MELON");
        } else {
          screenMode = SCREEN_NAVI;
          bootLaunchPending = 2;
          Serial.println("BOOT -> NAVI");
        }
        portENTER_CRITICAL(&naviMux);
        navi.dirty = true;
        melon.dirty = true;
        portEXIT_CRITICAL(&naviMux);
      }
    }
  }

  // ---- 멜론 화면 터치 (CST9217, TP_INT LOW일 때만 100ms 간격 폴링 + 연속 오류 시 자동 중지) ----
  static bool touchWasDown = false;
  static unsigned long lastTapMs = 0;
  static unsigned long lastTouchPollMs = 0;
  static uint8_t tpErrCount = 0;
  if (tpReady && screenMode == SCREEN_MELON && bleConnected) {
    unsigned long nowMs = millis();
    if (digitalRead(TP_INT) == HIGH) {
      // 터치가 없으면 CST9217 공유 I2C 버스(AXP2101·IMU와 공유)에 아무 트랜잭션도 하지 않는다.
      // 상시 50ms 폴링이 I2C를 붙잡아 BLE가 끊기던 문제를 막는다.
      touchWasDown = false;
      tpErrCount = 0;
    } else if (nowMs - lastTouchPollMs >= 100) {
      // 터치 중(TP_INT LOW)일 때만 100ms 간격으로 읽는다 — AXP2101/IMU 공유 I2C 버스 보호 및 BLE 안정화
      lastTouchPollMs = nowMs;
      int16_t xs[2] = { 0 };
      int16_t ys[2] = { 0 };
      int n = tpReadPoints(xs, ys);
      if (n < 0) {
        if (++tpErrCount >= 10) {
          tpReady = false;
          Serial.println("CST9217 I2C errors - touch polling disabled to protect BLE");
        }
        touchWasDown = false;
      } else {
        tpErrCount = 0;
        bool down = (n > 0);
        if (down && !touchWasDown && (nowMs - lastTapMs) > 350) {
          lastTapMs = nowMs;
          handleMelonTap(xs[0], ys[0]);
        }
        touchWasDown = down;
      }
    }
  } else {
    touchWasDown = false;
    tpErrCount = 0;
  }

  delay(5);
}
