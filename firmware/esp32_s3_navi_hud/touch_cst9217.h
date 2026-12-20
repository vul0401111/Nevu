// ---------------- CST9217 터치 (직접 I2C, 라이브러리 없이) ----------------
// Waveshare 1.75 보드는 X·Y가 모두 반전되어 있어 466-값 으로 뒤집는다.
bool tpReady = false;

bool tpWriteRead(const uint8_t *w, int wlen, uint8_t *r, int rlen) {
  Wire.beginTransmission(TP_ADDR);
  for (int i = 0; i < wlen; i++) Wire.write(w[i]);
  if (Wire.endTransmission(false) != 0) return false;   // repeated start
  int got = Wire.requestFrom((int)TP_ADDR, rlen);
  if (got != rlen) return false;
  for (int i = 0; i < rlen; i++) r[i] = (uint8_t)Wire.read();
  return true;
}

bool tpWrite(const uint8_t *w, int wlen) {
  Wire.beginTransmission(TP_ADDR);
  for (int i = 0; i < wlen; i++) Wire.write(w[i]);
  return Wire.endTransmission() == 0;
}

bool tpInit() {
  pinMode(TP_RST, OUTPUT);
  digitalWrite(TP_RST, LOW);
  delay(12);
  digitalWrite(TP_RST, HIGH);
  delay(60);

  // 명령 모드 진입 (0xD1 0x01) 후 해상도 레지스터(0xD1F8) 읽기 = 칩이 응답하는지 확인
  uint8_t cmd[2] = { 0xD1, 0x01 };
  if (!tpWrite(cmd, 2)) return false;
  delay(10);
  uint8_t q[2] = { 0xD1, 0xF8 };
  uint8_t r[4] = { 0 };
  if (!tpWriteRead(q, 2, r, 4)) return false;
  uint16_t resX = (uint16_t)((r[1] << 8) | r[0]);
  uint16_t resY = (uint16_t)((r[3] << 8) | r[2]);
  // 명령 모드 종료 -> 일반 터치 리포트 모드 복귀
  uint8_t norm[2] = { 0xD1, 0x09 };
  tpWrite(norm, 2);
  delay(5);
  Serial.printf("CST9217 touch ready (%ux%u)\n", resX, resY);
  return (resX > 0 && resY > 0);
}

// 터치 좌표를 화면 좌표로 바꿔 최대 2점까지 돌려준다 (I2C 실패 시 -1)
int tpReadPoints(int16_t *xs, int16_t *ys) {
  uint8_t q[2] = { 0xD0, 0x00 };
  uint8_t buf[15] = { 0 };
  if (!tpWriteRead(q, 2, buf, sizeof(buf))) return -1;

  if (buf[6] != 0xAB) return 0;            // 터치 없음 (불필요한 ACK 쓰기 생략)
  uint8_t ack[3] = { 0xD0, 0x00, 0xAB };   // 유효 프레임 읽기 확인
  tpWrite(ack, 3);
  uint8_t n = buf[5] & 0x7F;
  if (n == 0 || n > 2) return 0;

  int found = 0;
  for (uint8_t i = 0; i < n; i++) {
    const uint8_t *p = buf + (i * 5) + (i == 0 ? 0 : 2);
    uint8_t event = p[0] & 0x0F;
    uint16_t rx = (uint16_t)((p[1] << 4) | (p[3] >> 4));
    uint16_t ry = (uint16_t)((p[2] << 4) | (p[3] & 0x0F));
    if (event != 0x06) continue;           // 0x06 = 접촉 중
    int x = LCD_WIDTH - (int)rx;
    int y = LCD_HEIGHT - (int)ry;
    if (x < 0) x = 0;
    if (x >= LCD_WIDTH) x = LCD_WIDTH - 1;
    if (y < 0) y = 0;
    if (y >= LCD_HEIGHT) y = LCD_HEIGHT - 1;
    xs[found] = (int16_t)x;
    ys[found] = (int16_t)y;
    found++;
  }
  return found;
}

bool melonHit(int x, int y, int cx, int cy, int r) {
  int dx = x - cx;
  int dy = y - cy;
  return (dx * dx + dy * dy) <= (r * r);
}

void sendBoardCmd(const char *cmd) {
  if (!bleConnected || pTxChar == nullptr) return;
  pTxChar->setValue((uint8_t *)cmd, strlen(cmd));
  pTxChar->notify();
  Serial.printf("CMD -> %s\n", cmd);
}

void handleMelonTap(int x, int y) {
  if (melonHit(x, y, 122, 320, 44)) {
    sendBoardCmd("CMD|MEDIA_PREV\n");
  } else if (melonHit(x, y, 233, 320, 50)) {
    portENTER_CRITICAL(&naviMux);
    melon.playing = !melon.playing;   // 아이콘을 바로 바꿔 준다 (폰이 곧 정확한 값으로 덮어쓴다)
    melon.dirty = true;
    portEXIT_CRITICAL(&naviMux);
    sendBoardCmd("CMD|MEDIA_TOGGLE\n");
  } else if (melonHit(x, y, 344, 320, 44)) {
    sendBoardCmd("CMD|MEDIA_NEXT\n");
  }
}

