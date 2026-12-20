// ---------------- 무선 펌웨어 업데이트 (OTA) ----------------
// GitHub Actions가 빌드한 펌웨어를 GitHub Pages(https://vul0401111.github.io/Nevu/fw/)에
// 올려 두면, 보드가 저장된 Wi-Fi로 접속해 version.json을 확인하고 새 firmware.bin을 받아
// 듀얼 앱 파티션(app0/app1)에 스트리밍으로 써넣은 뒤 재부팅한다.
//
//  * 평상시(주행 중)에는 Wi-Fi를 항상 끈 상태로 둔다 — BLE 안정성과 배터리 보호.
//  * Wi-Fi 비밀번호는 소스가 아니라 보드 NVS(Preferences "ota")에만 저장한다.
//  * 펌웨어 버전을 올릴 때는 아래 FW_VERSION만 바꿔 커밋한다 (워크플로가 읽어 version.json에 기록).
//
// BLE 명령 (폰 -> 보드):
//   OTA|SETWIFI|ssid|pass   Wi-Fi를 NVS에 저장, TX로 OK|WIFI_SAVED 전송
//   OTA|CLEARWIFI           저장된 Wi-Fi 삭제, TX로 OK|WIFI_CLEARED 전송
//   OTA|START               NVS에 run_ota=true 저장, TX로 OK|OTA_REBOOT 전송 후 재부팅
//   OTA|START|ssid|pass     Wi-Fi 저장 후 위와 동일
//
// 2단계 안전 재부팅 방식 (FW 1.0.2):
//   1단계: BLE로 OTA|START를 받으면 Wi-Fi/TLS를 절대 건드리지 않는다 (BLE 활성 중 Wi-Fi 실행이 보드 리셋 원인).
//          NVS에 run_ota=true만 남기고 재부팅한다.
//   2단계: 다음 부팅 때 setup()이 BLEDevice::init() 전에 otaSetup()을 부른다.
//          run_ota를 읽는 즉시 false로 지워(크래시·정전이 나도 다음 부팅은 항상 정상 HUD)
//          BLE가 없는 상태에서 20KB 스택 전용 태스크로 업데이트를 실행한다.
//          실패하면 화면에 이유를 보여주고 정상 HUD 부팅으로 이어간다.

#pragma once

#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <Update.h>
#include <Preferences.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#if __has_include(<mbedtls/sha256.h>)
#include <mbedtls/sha256.h>
#define OTA_HAS_SHA256 1
#else
#define OTA_HAS_SHA256 0
#endif

#define FW_VERSION "1.0.3"

// GitHub Pages 직행 HTTPS 주소 (리다이렉트 없음). NVS의 "url" 키로 바꿀 수 있다.
static const char *OTA_DEFAULT_VERSION_URL = "https://vul0401111.github.io/Nevu/fw/version.json";

String otaSsid = "";
String otaPass = "";
String otaVersionUrl = OTA_DEFAULT_VERSION_URL;
volatile bool otaPendingStart = false;   // loop()에서 처리할 업데이트 요청
volatile bool otaPendingForce = false;   // 버전이 같아도 강제 설치

// touch_cst9217.h에 정의되어 있다 (BLE TX 알림 전송)
void sendBoardCmd(const char *cmd);

// ---------------- NVS (Wi-Fi 설정) ----------------
void otaLoadPrefs() {
  Preferences prefs;
  if (prefs.begin("ota", true)) {
    otaSsid = prefs.getString("ssid", "");
    otaPass = prefs.getString("pass", "");
    otaVersionUrl = prefs.getString("url", OTA_DEFAULT_VERSION_URL);
    prefs.end();
  }
  if (otaVersionUrl.length() == 0) otaVersionUrl = OTA_DEFAULT_VERSION_URL;
}

void otaSaveWifi(const String &ssid, const String &pass) {
  Preferences prefs;
  if (prefs.begin("ota", false)) {
    prefs.putString("ssid", ssid);
    prefs.putString("pass", pass);
    prefs.end();
  }
  otaSsid = ssid;
  otaPass = pass;
}

void otaClearWifi() {
  Preferences prefs;
  if (prefs.begin("ota", false)) {
    prefs.remove("ssid");
    prefs.remove("pass");
    prefs.end();
  }
  otaSsid = "";
  otaPass = "";
}

// ---------------- NVS (OTA 실행 플래그) ----------------
// 1단계(BLE 명령)에서 run_ota=true를 남기고 재부팅하면, 2단계(다음 부팅 otaSetup)가
// 이 값을 읽는 즉시 false로 지운다. OTA 도중 크래시/정전이 나도 다음 부팅은 항상 정상 HUD로 뜬다.
bool otaWriteRunFlag(bool run) {
  Preferences prefs;
  if (!prefs.begin("ota", false)) return false;
  prefs.putBool("run_ota", run);
  prefs.end();
  return true;
}

bool otaFlagReadAndClear() {
  Preferences prefs;
  if (!prefs.begin("ota", false)) return false;
  bool run = prefs.getBool("run_ota", false);
  if (run) {
    prefs.putBool("run_ota", false);
  }
  prefs.end();
  return run;
}

// ---------------- 화면 표시 (AMOLED 캔버스) ----------------
void otaDrawStatus(const String &title, const String &sub) {
  canvas->fillScreen(COL_BG);
  drawKoreanCenteredAtPct(title, LCD_WIDTH / 2, 205, 60, COL_SUB_WHITE, COL_BG);
  if (sub.length() > 0) {
    drawKoreanCenteredAtPct(sub, LCD_WIDTH / 2, 260, 42, COL_MUTED, COL_BG);
  }
  canvas->flush();
}

void otaShowStatus(const String &title, unsigned long holdMs) {
  otaDrawStatus(title, "");
  if (holdMs > 0) delay(holdMs);
}

void otaDrawProgress(int pct, const String &title) {
  if (pct < 0) pct = 0;
  if (pct > 100) pct = 100;
  canvas->fillScreen(COL_BG);
  drawKoreanCenteredAtPct(title, LCD_WIDTH / 2, 165, 70, RGB565_WHITE, COL_BG);

  const int barW = 300;
  const int barH = 24;
  const int bx = (LCD_WIDTH - barW) / 2;
  const int by = 236;
  canvas->fillRoundRect(bx - 3, by - 3, barW + 6, barH + 6, 15, COL_GAUGE_BG);
  int fillW = barW * pct / 100;
  if (fillW > 0) canvas->fillRect(bx, by, fillW, barH, COL_NAVER);

  char buf[8];
  snprintf(buf, sizeof(buf), "%d%%", pct);
  drawCenteredU8g2At(String(buf), LCD_WIDTH / 2, 296, u8g2_font_fub30_tr, COL_SUB_WHITE);
  drawKoreanCenteredAtPct("잠시만 기다려주세요", LCD_WIDTH / 2, 356, 42, COL_MUTED, COL_BG);
  canvas->flush();
}

// ---------------- Wi-Fi ----------------
void otaWifiOff() {
  WiFi.disconnect(true);
  WiFi.mode(WIFI_OFF);
}

bool otaConnectWifi(uint32_t timeoutMs) {
  Serial.println("OTA: connecting Wi-Fi...");
  WiFi.persistent(false);
  WiFi.setAutoReconnect(false);
  WiFi.mode(WIFI_STA);
  // Waveshare 1.75 AMOLED 보드는 Wi-Fi 출력이 높으면 USB 전류가 튀어 브라운아웃/블랙스크린이 난다.
  // OTA 중에는 8.5dBm까지 낮춰 화면과 보드가 버티게 한다 (이 시점에 BLE는 꺼져 있다).
  WiFi.setTxPower(WIFI_POWER_8_5dBm);
  WiFi.begin(otaSsid.c_str(), otaPass.c_str());
  unsigned long start = millis();
  while (WiFi.status() != WL_CONNECTED && (millis() - start) < timeoutMs) {
    delay(100);
    yield();
  }
  return WiFi.status() == WL_CONNECTED;
}

// ---------------- version.json 파싱 (ArduinoJson 없이 간단히) ----------------
String otaJsonString(const String &json, const char *key) {
  String pat = String("\"") + key + "\"";
  int k = json.indexOf(pat);
  if (k < 0) return "";
  int colon = json.indexOf(':', k + pat.length());
  if (colon < 0) return "";
  int q1 = json.indexOf('"', colon + 1);
  if (q1 < 0) return "";
  int q2 = json.indexOf('"', q1 + 1);
  if (q2 < 0) return "";
  return json.substring(q1 + 1, q2);
}

long otaJsonNumber(const String &json, const char *key) {
  String pat = String("\"") + key + "\"";
  int k = json.indexOf(pat);
  if (k < 0) return -1;
  int colon = json.indexOf(':', k + pat.length());
  if (colon < 0) return -1;
  int i = colon + 1;
  while (i < (int)json.length() && (json[i] == ' ' || json[i] == '\t' || json[i] == '\r' || json[i] == '\n')) i++;
  long v = 0;
  bool any = false;
  while (i < (int)json.length() && json[i] >= '0' && json[i] <= '9') {
    v = v * 10 + (json[i] - '0');
    any = true;
    i++;
  }
  return any ? v : -1;
}

void otaParseVersion(const String &s, int out[3]) {
  out[0] = out[1] = out[2] = 0;
  int part = 0;
  int val = 0;
  bool any = false;
  for (int i = 0; i <= (int)s.length() && part < 3; i++) {
    char c = (i < (int)s.length()) ? s[i] : '.';
    if (c >= '0' && c <= '9') {
      val = val * 10 + (c - '0');
      any = true;
    } else if (c == '.') {
      if (any) { out[part++] = val; val = 0; any = false; }
    } else if (c == '-' || c == '+') {
      if (any) { out[part++] = val; }
      break;
    } else if (any) {
      out[part++] = val;
      break;
    }
  }
}

// remote가 local보다 새 버전이면 true (예: 1.2.0 > 1.0.9)
bool otaVersionNewer(const String &remote, const String &local) {
  int r[3], l[3];
  otaParseVersion(remote, r);
  otaParseVersion(local, l);
  for (int i = 0; i < 3; i++) {
    if (r[i] != l[i]) return r[i] > l[i];
  }
  return false;
}

// GitHub Pages는 max-age=600으로 캐시되므로 매번 다른 쿼리를 붙여 최신 파일을 받는다
String otaWithCacheBust(const String &url) {
  String u = url;
  u += (u.indexOf('?') >= 0) ? "&t=" : "?t=";
  u += String(millis());
  return u;
}

// ---------------- HTTPS 다운로드 ----------------
// GitHub Pages 공개 파일이므로 비싼 인증서 번들 대신 setInsecure()를 쓴다.
// 대신 받은 firmware.bin의 sha256과 version.json의 sha256, Content-Length를 모두 대조한다.
bool otaFetchText(const String &url, String &out) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setConnectTimeout(8000);
  http.setTimeout(10000);
  if (!http.begin(client, otaWithCacheBust(url))) return false;
  int code = http.GET();
  if (code != HTTP_CODE_OK) {
    Serial.printf("OTA: version.json HTTP %d\n", code);
    http.end();
    return false;
  }
  out = http.getString();
  http.end();
  return out.length() > 0;
}

bool otaShaEquals(const String &a, const String &b) {
  if (a.length() != b.length()) return false;
  for (unsigned int i = 0; i < a.length(); i++) {
    char ca = a[i];
    char cb = b[i];
    if (ca >= 'A' && ca <= 'F') ca = ca - 'A' + 'a';
    if (cb >= 'A' && cb <= 'F') cb = cb - 'A' + 'a';
    if (ca != cb) return false;
  }
  return true;
}

bool otaDownloadAndFlash(const String &fwUrl, long expectedSize, const String &expectedSha) {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;
  http.setConnectTimeout(10000);
  http.setTimeout(15000);
  if (!http.begin(client, otaWithCacheBust(fwUrl))) return false;
  int code = http.GET();
  if (code != HTTP_CODE_OK) {
    Serial.printf("OTA: firmware.bin HTTP %d\n", code);
    http.end();
    return false;
  }
  int contentLen = http.getSize();
  // GitHub Pages는 항상 Content-Length를 준다. 없거나 version.json의 size와 다르면 중단.
  if (contentLen <= 0 || (expectedSize > 0 && contentLen != (int)expectedSize)) {
    Serial.printf("OTA: size mismatch (header=%d json=%ld)\n", contentLen, expectedSize);
    http.end();
    return false;
  }

  if (!Update.begin(contentLen, U_FLASH)) {
    Update.printError(Serial);
    http.end();
    return false;
  }

#if OTA_HAS_SHA256
  mbedtls_sha256_context shaCtx;
  mbedtls_sha256_init(&shaCtx);
  mbedtls_sha256_starts(&shaCtx, 0);
#endif

  static uint8_t buf[2048];
  WiFiClient *stream = http.getStreamPtr();
  int written = 0;
  int lastPct = -1;
  unsigned long lastDataMs = millis();
  bool ioError = false;

  while (written < contentLen) {
    int avail = stream->available();
    if (avail > 0) {
      size_t want = (size_t)avail;
      if (want > sizeof(buf)) want = sizeof(buf);
      if (want > (size_t)(contentLen - written)) want = (size_t)(contentLen - written);
      int n = stream->readBytes(buf, want);
      if (n <= 0) { ioError = true; break; }
      if (Update.write(buf, n) != (size_t)n) {
        Update.printError(Serial);
        ioError = true;
        break;
      }
#if OTA_HAS_SHA256
      mbedtls_sha256_update(&shaCtx, buf, n);
#endif
      written += n;
      lastDataMs = millis();
      int pct = (int)((long)written * 100 / contentLen);
      if (pct != lastPct) {
        lastPct = pct;
        otaDrawProgress(pct, "펌웨어 업데이트");
      }
    } else {
      if (!http.connected() && written < contentLen) { ioError = true; break; }
      if (millis() - lastDataMs > 10000) { ioError = true; break; }
      delay(1);
    }
  }
  http.end();

  if (ioError || written != contentLen) {
    Serial.printf("OTA: download failed (%d/%d)\n", written, contentLen);
    Update.abort();
#if OTA_HAS_SHA256
    mbedtls_sha256_free(&shaCtx);
#endif
    return false;
  }

#if OTA_HAS_SHA256
  uint8_t digest[32];
  mbedtls_sha256_finish(&shaCtx, digest);
  mbedtls_sha256_free(&shaCtx);
  if (expectedSha.length() == 64) {
    char hex[65];
    for (int i = 0; i < 32; i++) snprintf(hex + i * 2, 3, "%02x", digest[i]);
    hex[64] = 0;
    if (!otaShaEquals(String(hex), expectedSha)) {
      Serial.println("OTA: sha256 mismatch");
      Update.abort();
      return false;
    }
  }
#endif

  if (!Update.end(true)) {
    Update.printError(Serial);
    return false;
  }
  return true;
}

// ---------------- 업데이트 실행 ----------------
static bool otaInSetup = false;
static volatile bool otaTaskDone = false;

// 실제 업데이트 작업. setup()에서 20KB 스택 전용 태스크로 실행된다 (BLE는 아직 시작 전).
// force = true: 버전이 같아도 다시 설치. false: 원격 버전이 더 새로울 때만 설치.
void otaRunUpdateWorker(bool force) {
  if (otaSsid.length() == 0) {
    otaWifiOff();
    otaShowStatus("Wi-Fi 설정 없음", 1500);
    return;
  }

  // Wi-Fi를 켜기 전에 "확인 중" 화면을 먼저 실제로 띄워 둔다 (연결 실패해도 화면이 보이도록)
  otaDrawStatus("업데이트 확인 중...", "");
  delay(120);
  if (bleConnected) delay(50);   // BLE ACK/알림이 빠져나갈 틈을 준다 (BLE는 끄지 않는다)
  Serial.println("[OTA] wifi");
  if (!otaConnectWifi(8000)) {
    Serial.println("OTA: Wi-Fi connect timeout");
    otaWifiOff();
    otaShowStatus("Wi-Fi 연결 실패", 1200);
    return;
  }
  Serial.println("OTA: Wi-Fi connected");

  String json;
  Serial.println("[OTA] http");
  if (!otaFetchText(otaVersionUrl, json)) {
    otaWifiOff();
    otaShowStatus("업데이트 확인 실패", 1500);
    return;
  }

  String remoteVer = otaJsonString(json, "version");
  String sha = otaJsonString(json, "sha256");
  long size = otaJsonNumber(json, "size");
  String fwUrl = otaJsonString(json, "url");
  if (fwUrl.length() == 0) {
    // version.json과 같은 폴더의 firmware.bin으로 대체
    int slash = otaVersionUrl.lastIndexOf('/');
    fwUrl = (slash > 0 ? otaVersionUrl.substring(0, slash + 1) : otaVersionUrl) + "firmware.bin";
  }

  Serial.printf("OTA: local=%s remote=%s size=%ld\n", FW_VERSION, remoteVer.c_str(), size);

  if (remoteVer.length() == 0) {
    otaWifiOff();
    otaShowStatus("업데이트 확인 실패", 1500);
    return;
  }
  if (!force && !otaVersionNewer(remoteVer, FW_VERSION)) {
    otaWifiOff();
    Serial.println("OTA: already latest");
    otaShowStatus("최신 버전입니다", 1200);
    return;
  }

  otaDrawProgress(0, "펌웨어 업데이트");
  Serial.println("[OTA] flash");
  bool ok = otaDownloadAndFlash(fwUrl, size, sha);
  otaWifiOff();

  if (!ok) {
    Serial.println("OTA: update failed - keeping current firmware");
    otaShowStatus("업데이트 실패", 1800);
    return;
  }

  Serial.println("OTA: update OK - restarting");
  otaDrawProgress(100, "펌웨어 업데이트");
  delay(400);
  otaDrawStatus("업데이트 완료", "재시작합니다");
  delay(600);
  otaWifiOff();
  delay(200);
  otaTaskDone = true;
  ESP.restart();
  delay(200);
}

// loop()에서 호출되는 진입점 (esp32_s3_navi_hud.ino의 otaRunUpdate(force) 호출 그대로 동작).
// loop()는 BLE가 살아 있는 상태이므로 여기서는 Wi-Fi/TLS를 절대 시작하지 않는다.
// NVS에 run_ota=true만 남기고 재부팅하면, 다음 부팅의 otaSetup()이 BLE 시작 전에 실행한다.
void otaRunUpdate(bool force) {
  if (!otaInSetup) {
    Serial.println("[OTA] reboot requested from loop()");
    otaWriteRunFlag(true);
    otaDrawStatus("업데이트 재시작...", "");
    delay(200);
    otaWifiOff();
    ESP.restart();
    delay(200);
    return;
  }
  otaRunUpdateWorker(force);
}

void otaTaskEntry(void *param) {
  otaRunUpdateWorker(true);
  otaTaskDone = true;
  vTaskDelete(NULL);
}

// ---------------- BLE 명령 처리 ----------------
// parseNaviPacket()에서 호출한다. OTA 명령이면 true를 돌려주고 내비 패킷으로 흘리지 않는다.
bool otaHandleBleCommand(const String *parts, int count) {
  if (count < 1 || parts[0] != "OTA") return false;
  String sub = (count >= 2) ? parts[1] : "";
  if (sub == "SETWIFI") {
    if (count >= 4 && parts[2].length() > 0) {
      otaSaveWifi(parts[2], parts[3]);
      sendBoardCmd("OK|WIFI_SAVED\n");
      Serial.println("OTA: Wi-Fi saved to NVS");   // 비밀번호는 로그에 남기지 않는다
    } else {
      sendBoardCmd("ERR|WIFI_FORMAT\n");
    }
    return true;
  }
  if (sub == "CLEARWIFI") {
    otaClearWifi();
    sendBoardCmd("OK|WIFI_CLEARED\n");
    Serial.println("OTA: Wi-Fi cleared from NVS");
    return true;
  }
  if (sub == "START") {
    if (count >= 4 && parts[2].length() > 0) {
      otaSaveWifi(parts[2], parts[3]);
      Serial.println("OTA: Wi-Fi saved to NVS");
    }
    // 1단계: BLE가 살아 있는 동안에는 Wi-Fi/TLS를 절대 시작하지 않는다.
    // NVS에 run_ota=true만 남기고 재부팅하면 setup()의 otaSetup()이 이어받는다.
    otaWriteRunFlag(true);
    sendBoardCmd("OK|OTA_REBOOT\n");
    Serial.println("OTA: START received - run_ota flag set, rebooting");
    otaPendingForce = true;
    otaPendingStart = true;
    return true;
  }
  return true;
}

// ---------------- setup()에서 1회 호출 ----------------
// setup()의 맨 앞, BLEDevice::init() 보다 먼저 호출한다.
//  * run_ota 플래그가 없으면 저장된 설정만 읽고 Wi-Fi를 켜지 않은 채 즉시 반환한다 (평상시 부팅).
//  * 플래그가 있으면 읽자마자 지우고, BLE가 아직 없는 이 시점에만 20KB 스택 전용 태스크로
//    업데이트를 실행한다. 실패하면 이유를 화면에 보여주고 setup()으로 돌아가 정상 HUD로 계속 부팅한다.
void otaSetup() {
  otaLoadPrefs();
  bool shouldRunOta = otaFlagReadAndClear();
  if (!shouldRunOta) {
    WiFi.mode(WIFI_OFF); // 평상시/부팅 시 Wi-Fi는 항상 끈 상태 유지 (부팅 블랙스크린 방지)
    return;
  }

  Serial.printf("[OTA] flag=1 version=%s\n", FW_VERSION);
  otaInSetup = true;
  otaTaskDone = false;

  otaDrawStatus("업데이트 준비 중...", "");
  delay(200);

  // WiFiClientSecure + HTTPClient + Update + mbedtls 스택을 기본 loopTask 스택에서 떼어낸다.
  BaseType_t created = xTaskCreatePinnedToCore(otaTaskEntry, "ota_update", 20480, NULL, 1, NULL, 1);
  if (created != pdPASS) {
    Serial.println("[OTA] task create failed");
    otaShowStatus("업데이트 실패", 1500);
  } else {
    while (!otaTaskDone) {
      delay(50);
      yield();
    }
  }

  otaInSetup = false;
  otaWifiOff();   // 어떤 경로로 끝나도 Wi-Fi는 항상 끈다
  Serial.println("[OTA] finished - continuing normal boot");
  delay(1200);    // 결과 화면("업데이트 실패", "Wi-Fi 연결 실패" 등)을 읽을 시간을 준다
}
