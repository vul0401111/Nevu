// ---------------- Screen-capture images from the phone (RGB332) ----------------
#define IMG1_W 48
#define IMG1_H 48
#define IMG2_W 24
#define IMG2_H 24
#define IMGC_W 62   // 과속카메라 표지: 화면 출력(62x62)과 1:1 원본 해상도로 숫자 선명화
#define IMGC_H 62
#define IMGM_W 80   // 티맵 미니맵 (2배 확대해 160x120으로 그린다)
#define IMGM_H 60
#define IMGB_W 96   // 멜론 앨범 커버 (RGB565 = 픽셀당 2바이트)
#define IMGB_H 96

#define IMG_COVER 4
#define IMG_SLOTS 5

uint8_t imgBuf1[IMG1_W * IMG1_H];
uint8_t imgBuf2[IMG2_W * IMG2_H];
uint8_t imgBufC[IMGC_W * IMGC_H];
uint8_t imgBufM[IMGM_W * IMGM_H];
uint8_t imgBufB[IMGB_W * IMGB_H * 2];

const int IMG_LEN[IMG_SLOTS]      = { (IMG1_W * IMG1_H), (IMG2_W * IMG2_H), (IMGC_W * IMGC_H), (IMGM_W * IMGM_H), (IMGB_W * IMGB_H * 2) };
const int IMG_ACC_MAX[IMG_SLOTS]  = { 4200, 1600, 5400, 7000, 26000 };
uint8_t * const imgPtr[IMG_SLOTS] = { imgBuf1, imgBuf2, imgBufC, imgBufM, imgBufB };
volatile bool imgHas[IMG_SLOTS]   = { false, false, false, false, false };
String imgAcc[IMG_SLOTS];
int imgNextChunk[IMG_SLOTS] = { -1, -1, -1, -1, -1 };

int imgSlotForTag(const String &tag) {
  if (tag == "IMG1") return 0;
  if (tag == "IMG2") return 1;
  if (tag == "IMGC") return 2;
  if (tag == "IMGM") return 3;
  if (tag == "IMGB") return IMG_COVER;
  return -1;
}

void clearIconImages() {
  for (int i = 0; i < IMG_SLOTS; i++) {
    imgHas[i] = false;
    imgAcc[i] = "";
    imgNextChunk[i] = -1;
  }
}

// 내비 그림(아이콘·카메라·미니맵)만 지운다 — 멜론 앨범 커버는 그대로 둔다
void clearNaviImages() {
  for (int i = 0; i < IMG_SLOTS; i++) {
    if (i == IMG_COVER) continue;
    imgHas[i] = false;
    imgAcc[i] = "";
    imgNextChunk[i] = -1;
  }
}

int base64ValueOf(char c) {
  if (c >= 'A' && c <= 'Z') return c - 'A';
  if (c >= 'a' && c <= 'z') return c - 'a' + 26;
  if (c >= '0' && c <= '9') return c - '0' + 52;
  if (c == '+') return 62;
  if (c == '/') return 63;
  return -1;
}

int base64DecodeTo(const String &in, uint8_t *out, int outMax) {
  uint32_t acc = 0;
  int bits = 0;
  int n = 0;
  for (unsigned int i = 0; i < in.length(); i++) {
    int v = base64ValueOf(in[i]);
    if (v < 0) continue;
    acc = (acc << 6) | (uint32_t)v;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      if (n < outMax) out[n] = (uint8_t)((acc >> bits) & 0xFF);
      n++;
    }
  }
  if (n > outMax) n = outMax;
  return n;
}

// IMG1|idx|total|base64  /  IMG2|... /  IMGC|... /  IMGM|...
void handleIconChunk(int slot, int idx, int total, const String &data) {
  if (slot < 0 || slot >= IMG_SLOTS) return;
  if (total <= 0 || idx < 0 || idx >= total) return;

  if (idx == 0) {
    imgAcc[slot] = "";
    // 청크 수를 알고 있으니 String 재할당 없이 한 번에 자리를 잡는다 (앨범 커버 24KB 대비)
    int want = (int)data.length() * total + 32;
    if (want > IMG_ACC_MAX[slot]) want = IMG_ACC_MAX[slot];
    imgAcc[slot].reserve(want);
    imgNextChunk[slot] = 0;
  }
  if (imgNextChunk[slot] != idx) return;

  if ((int)(imgAcc[slot].length() + data.length()) > IMG_ACC_MAX[slot]) {
    imgAcc[slot] = "";
    imgNextChunk[slot] = -1;
    return;
  }
  imgAcc[slot] += data;
  imgNextChunk[slot] = idx + 1;

  if (imgNextChunk[slot] < total) return;

  int need = IMG_LEN[slot];
  imgHas[slot] = false;
  int got = base64DecodeTo(imgAcc[slot], imgPtr[slot], need);
  imgAcc[slot] = "";
  imgNextChunk[slot] = -1;
  if (slot == IMG_COVER) {
    // 커버는 24KB 문자열이라 다 받으면 메모리를 돌려준다
    imgAcc[slot] = String();
  }
  if (got == need) {
    imgHas[slot] = true;
    portENTER_CRITICAL(&naviMux);
    if (slot == IMG_COVER) melon.dirty = true;   // 앨범 커버는 멜론 화면만 다시 그린다
    else                   navi.dirty  = true;
    portEXIT_CRITICAL(&naviMux);
  } else if (slot == IMG_COVER) {
    // 빈 커버(IMGB|0|1|)를 받으면 자리 표시(음표)로 돌아간다
    portENTER_CRITICAL(&naviMux);
    melon.dirty = true;
    portEXIT_CRITICAL(&naviMux);
  }
}

// ---------------- Packet Parser ----------------
// 온도 문자열("-3", "12")을 정수로 바꾼다. 빈 값·숫자가 아니면 false이고 기존 값을 건드리지 않는다.
bool parseTempC(const String &s, int &out) {
  int len = (int)s.length();
  if (len == 0 || len > 6) return false;
  int i = 0;
  bool neg = false;
  if (s[0] == '-') { neg = true; i = 1; }
  if (i >= len) return false;
  int v = 0;
  for (; i < len; i++) {
    char c = s[i];
    if (c < '0' || c > '9') return false;
    v = v * 10 + (c - '0');
  }
  if (neg) v = -v;
  if (v < -90 || v > 70) return false;
  out = v;
  return true;
}

void parseNaviPacket(const String &line) {
  // APP|DIR|DIST|ROAD|ETA|REM|CAM_SPD|CAM_DIST|TIME|SPEED|DIST2|TRIP|KM|ALT|TEMP  (최대 15칸)
  static String parts[16];
  int count = 0;
  int start = 0;
  while (count < 16) {
    int idx = line.indexOf('|', start);
    if (idx < 0) {
      parts[count++] = line.substring(start);
      break;
    }
    parts[count++] = line.substring(start, idx);
    start = idx + 1;
  }

  for (int i = 0; i < count; i++) parts[i].trim();

  if (parts[0] == "IMGRESET") {
    clearNaviImages();
    portENTER_CRITICAL(&naviMux);
    navi.dirty = true;
    portEXIT_CRITICAL(&naviMux);
    return;
  }

  int iconSlot = imgSlotForTag(parts[0]);
  if (iconSlot >= 0) {
    if (count >= 4) handleIconChunk(iconSlot, parts[1].toInt(), parts[2].toInt(), parts[3]);
    return;
  }

  // ---- 멜론 플레이어: 지금 재생 중인 곡 ----
  if (parts[0] == "MEDIA") {
    portENTER_CRITICAL(&naviMux);
    melon.title   = (count >= 2) ? parts[1] : "";
    melon.artist  = (count >= 3) ? parts[2] : "";
    melon.playing = (count >= 4) ? (parts[3] == "1") : false;
    melon.posSec  = (count >= 5) ? parts[4].toInt() : 0;
    melon.durSec  = (count >= 6) ? parts[5].toInt() : 0;
    melon.hasTrack = (melon.title.length() > 0);
    melon.dirty = true;
    portEXIT_CRITICAL(&naviMux);
    return;
  }

  // ---- 멜론 플레이어: 동기화 가사 3줄 (LYRIC|이전|현재|다음, 옛 형식 LYRIC|현재도 동작) ----
  if (parts[0] == "LYRIC") {
    portENTER_CRITICAL(&naviMux);
    if (count >= 4) {
      melon.lyricPrev = parts[1];
      melon.lyric     = parts[2];
      melon.lyricNext = parts[3];
    } else {
      melon.lyricPrev = "";
      melon.lyric     = (count >= 2) ? parts[1] : "";
      melon.lyricNext = "";
    }
    melon.dirty = true;
    portEXIT_CRITICAL(&naviMux);
    return;
  }

  // ---- 무선 업데이트(OTA) 명령: OTA|SETWIFI / OTA|CLEARWIFI / OTA|START ----
  if (parts[0] == "OTA") {
    otaHandleBleCommand(parts, count);
    return;
  }

  if (count < 3) return;

  if (parts[0] == "CMD" && parts[1] == "BRIGHTNESS") {
    int b = constrain(parts[2].toInt(), 10, 255);
    gfx->setBrightness(b);
    return;
  }

  if (parts[0] == "STAT") {
    portENTER_CRITICAL(&naviMux);
    if (parts[1].length() > 0 && parts[1] != navi.time) {
      navi.time = parts[1];
      navi.dirty = true;
    }
    if (parts[2].length() > 0 && parts[2] != navi.speed) {
      navi.speed = parts[2];
      navi.dirty = true;
    }
    if (count >= 6) {
      if (parts[3].length() > 0) {
        int tm = parts[3].toInt();
        if (tm != navi.tripMin) { navi.tripMin = tm; navi.dirty = true; }
      }
      if (parts[4].length() > 0) {
        int dm = parts[4].toInt();
        if (dm != navi.distM) { navi.distM = dm; navi.dirty = true; }
      }
      if (parts[5].length() > 0) {
        int am = parts[5].toInt();
        if (am != navi.altM) { navi.altM = am; navi.dirty = true; }
      }
    }
    // STAT|TIME|SPEED|TRIP_MIN|DIST_M|ALT_M|TEMP (TEMP는 맨 끝 선택 필드)
    if (count >= 7) {
      int tc;
      if (parseTempC(parts[6], tc) && tc != navi.tempC) {
        navi.tempC = tc;
        navi.dirty = true;
      }
    }
    portEXIT_CRITICAL(&naviMux);
    return;
  }

  if (count < 4) return;

  if (parts[0] == "WAIT") {
    clearNaviImages();
  }

  portENTER_CRITICAL(&naviMux);
  navi.app     = parts[0];
  navi.dir     = parts[1];
  navi.dist    = parts[2];
  navi.road    = parts[3];
  navi.eta     = (count >= 5) ? parts[4] : "";
  navi.rem     = (count >= 6) ? parts[5] : "";
  navi.camSpd  = (count >= 7) ? parts[6] : "";
  navi.camDist = (count >= 8) ? parts[7] : "";
  if (count >= 9 && parts[8].length() > 0) navi.time  = parts[8];
  if (count >= 10 && parts[9].length() > 0) navi.speed = parts[9];
  navi.dist2   = (count >= 11) ? parts[10] : "";
  if (count >= 12 && parts[11].length() > 0) navi.tripMin = parts[11].toInt();
  if (count >= 13 && parts[12].length() > 0) navi.distM   = parts[12].toInt();
  if (count >= 14 && parts[13].length() > 0) navi.altM    = parts[13].toInt();
  if (count >= 15) {
    int tc;
    if (parseTempC(parts[14], tc)) navi.tempC = tc;
  }
  navi.dirty = true;
  portEXIT_CRITICAL(&naviMux);
}

// ---------------- BLE Callbacks ----------------
class MyServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *pServer) override {
    bleConnected = true;
    portENTER_CRITICAL(&naviMux);
    if (navi.app == "WAIT") {
      navi.road = "블루투스 연결됨";
      navi.eta = "티맵 / 네이버지도 대기";
    }
    navi.dirty = true;
    portEXIT_CRITICAL(&naviMux);
  }

  void onDisconnect(BLEServer *pServer) override {
    bleConnected = false;
    clearIconImages();
    portENTER_CRITICAL(&naviMux);
    navi.app = "WAIT";
    navi.dir = "NONE";
    navi.dist = "";
    navi.rem = "";
    navi.camSpd = "";
    navi.camDist = "";
    navi.speed = "0";
    navi.dist2 = "";
    navi.tripMin = -1;
    navi.distM = -1;
    navi.altM = -9999;
    navi.tempC = -999;
    navi.road = "잠시 배달중 입니다";
    navi.eta = "자동 재연결 대기 중";
    melon.title = "";
    melon.artist = "";
    melon.lyric = "";
    melon.lyricPrev = "";
    melon.lyricNext = "";
    melon.playing = false;
    melon.posSec = 0;
    melon.durSec = 0;
    melon.hasTrack = false;
    melon.dirty = true;
    navi.dirty = true;
    portEXIT_CRITICAL(&naviMux);
    BLEDevice::startAdvertising();
  }
};

#define RX_QUEUE_MAX 24
String rxQueue[RX_QUEUE_MAX];
volatile int rxQueueHead = 0;
volatile int rxQueueTail = 0;

class MyRxCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *pCharacteristic) override {
    String chunk = pCharacteristic->getValue();
    if (chunk.length() == 0) return;

    for (size_t i = 0; i < chunk.length(); i++) {
      char c = chunk[i];
      if (c == '\n') {
        if (rxBuffer.length() > 0) {
          portENTER_CRITICAL(&naviMux);
          int next = (rxQueueHead + 1) % RX_QUEUE_MAX;
          if (next != rxQueueTail) {
            rxQueue[rxQueueHead] = rxBuffer;
            rxQueueHead = next;
          }
          portEXIT_CRITICAL(&naviMux);
          rxBuffer = "";
        }
      } else if (c != '\r') {
        rxBuffer += c;
        if (rxBuffer.length() > 12000) rxBuffer = "";   // 미니맵 청크(약 6400자) 수용
      }
    }
  }
};

