// ---------------- Vector Turn Arrow Drawing (TMAP Large Style) ----------------
void drawArrowStraight(int cx, int cy, uint16_t col) {
  canvas->fillRoundRect(cx - 11, cy - 22, 22, 70, 6, col);
  canvas->fillTriangle(cx, cy - 56, cx - 36, cy - 12, cx + 36, cy - 12, col);
}

void drawArrowLeft(int cx, int cy, uint16_t col, uint16_t bgCol) {
  canvas->fillRoundRect(cx + 6, cy - 20, 22, 66, 8, col);
  canvas->fillRoundRect(cx - 22, cy - 20, 50, 22, 8, col);
  canvas->fillTriangle(cx - 52, cy - 9, cx - 16, cy - 42, cx - 16, cy + 24, col);
}

void drawArrowRight(int cx, int cy, uint16_t col, uint16_t bgCol) {
  canvas->fillRoundRect(cx - 28, cy - 20, 22, 66, 8, col);
  canvas->fillRoundRect(cx - 28, cy - 20, 50, 22, 8, col);
  canvas->fillTriangle(cx + 52, cy - 9, cx + 16, cy - 42, cx + 16, cy + 24, col);
}

void drawArrowSlightLeft(int cx, int cy, uint16_t col) {
  canvas->fillRoundRect(cx + 6, cy + 4, 20, 42, 6, col);
  for (int i = -9; i <= 9; i++) {
    canvas->drawLine(cx + 16 + i, cy + 8, cx - 18 + i, cy - 28, col);
  }
  canvas->fillTriangle(cx - 38, cy - 48, cx - 36, cy - 6, cx - 2, cy - 38, col);
}

void drawArrowSlightRight(int cx, int cy, uint16_t col) {
  canvas->fillRoundRect(cx - 26, cy + 4, 20, 42, 6, col);
  for (int i = -9; i <= 9; i++) {
    canvas->drawLine(cx - 16 + i, cy + 8, cx + 18 + i, cy - 28, col);
  }
  canvas->fillTriangle(cx + 38, cy - 48, cx + 36, cy - 6, cx + 2, cy - 38, col);
}

void drawArrowUTurn(int cx, int cy, uint16_t col, uint16_t bgCol) {
  canvas->fillCircle(cx, cy - 12, 28, col);
  canvas->fillCircle(cx, cy - 12, 10, bgCol);
  canvas->fillRect(cx - 28, cy - 12, 56, 32, bgCol);
  canvas->fillRoundRect(cx + 10, cy - 14, 18, 56, 6, col);
  canvas->fillRect(cx - 28, cy - 12, 18, 20, col);
  canvas->fillTriangle(cx - 19, cy + 36, cx - 40, cy + 4, cx + 2, cy + 4, col);
}

void drawArrowRoundabout(int cx, int cy, uint16_t col, uint16_t bgCol) {
  canvas->fillCircle(cx, cy - 4, 28, col);
  canvas->fillCircle(cx, cy - 4, 14, bgCol);
  canvas->fillRect(cx - 7, cy + 18, 14, 22, col);
  canvas->fillTriangle(cx, cy - 46, cx - 16, cy - 26, cx + 16, cy - 26, col);
}

void drawArriveIcon(int cx, int cy, uint16_t col, uint16_t bgCol) {
  canvas->fillCircle(cx, cy - 8, 22, col);
  canvas->fillCircle(cx, cy - 8, 9, bgCol);
  canvas->fillTriangle(cx, cy + 36, cx - 20, cy - 2, cx + 20, cy - 2, col);
}

void drawMiniSubArrow(int cx, int cy, uint16_t col) {
  canvas->fillRoundRect(cx - 7, cy - 6, 5, 16, 2, col);
  canvas->fillRoundRect(cx - 7, cy - 6, 13, 5, 2, col);
  canvas->fillTriangle(cx + 12, cy - 4, cx + 4, cy - 11, cx + 4, cy + 3, col);
}

void drawWaitIcon(int cx, int cy, uint16_t col) {
  canvas->drawCircle(cx, cy, 26, col);
  canvas->drawCircle(cx, cy, 24, col);
  canvas->fillCircle(cx, cy, 6, col);
}

// 지하차도 옆길 전용 회전 화살표 — E안
//  : 왼쪽 지하차도 본선은 얇은 연회색 수직선, 가는 길은 S자로 한 칸 오른쪽 비켜 위로 직진하는 흰색 단일 굵은 화살표
//  (work/hud-underpass-preview/make_preview.py 의 drawArrowUnderpassSide_E 와 같은 도형·좌표·두께·색)
void drawArrowUnderpassSideE(int cx, int cy, uint16_t col, uint16_t bgCol, bool rightSide) {
  int s = rightSide ? 1 : -1;
  auto X  = [&](int dx) { return cx + s * dx; };
  auto WX = [&](int dx, int w) { return rightSide ? cx + dx : cx - dx - w + 1; };
  auto stroke = [&](float x0, float y0, float x1, float y1, int r) {
    float d = sqrtf((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0));
    int n = (int)(d / 0.5f);
    if (n < 1) n = 1;
    for (int i = 0; i <= n; i++) {
      float t = (float)i / (float)n;
      canvas->fillCircle(X((int)lroundf(x0 + (x1 - x0) * t)), cy + (int)lroundf(y0 + (y1 - y0) * t), r, col);
    }
  };

  // 왼쪽: 지하차도 — 얇은 연회색 수직선
  canvas->fillRoundRect(WX(-36, 6), cy - 34, 6, 74, 3, COL_DIM);

  // 흰색 단일 굵은 화살표: 세로 → S자 우측 이동 → 다시 세로(위)
  // p1 = [(-10, 37), (-10, 14)]
  stroke(-10.0f, 37.0f, -10.0f, 14.0f, 9);
  // 3차 베지어 (-10,14) (-10,-4) (22,0) (22,-18), 32분할
  float px = -10.0f, py = 14.0f;
  for (int i = 1; i <= 32; i++) {
    float t = (float)i / 32.0f;
    float u = 1.0f - t;
    float bx = u * u * u * (-10.0f) + 3.0f * u * u * t * (-10.0f) + 3.0f * u * t * t * 22.0f + t * t * t * 22.0f;
    float by = u * u * u * 14.0f + 3.0f * u * u * t * (-4.0f) + 3.0f * u * t * t * 0.0f + t * t * t * (-18.0f);
    stroke(px, py, bx, by, 9);
    px = bx;
    py = by;
  }
  // p3 = [(22, -18), (22, -24)]
  stroke(22.0f, -18.0f, 22.0f, -24.0f, 9);

  // 화살촉: (22,-24) 기준 위쪽(-90°) 방향, 길이 26, 반폭 17
  canvas->fillTriangle(X(22), cy - 50, X(39), cy - 24, X(5), cy - 24, col);
}

void drawTurnIconAt(int cx, int cy, const String &dir, uint16_t bgCol) {
  if (dir == "STRAIGHT")          drawArrowStraight(cx, cy, COL_ARROW);
  else if (dir == "LEFT")         drawArrowLeft(cx, cy, COL_ARROW, bgCol);
  else if (dir == "RIGHT")        drawArrowRight(cx, cy, COL_ARROW, bgCol);
  else if (dir == "SLIGHT_LEFT")  drawArrowSlightLeft(cx, cy, COL_ARROW);
  else if (dir == "SLIGHT_RIGHT") drawArrowSlightRight(cx, cy, COL_ARROW);
  else if (dir == "UTURN")        drawArrowUTurn(cx, cy, COL_ARROW, bgCol);
  else if (dir == "ROUNDABOUT")   drawArrowRoundabout(cx, cy, COL_ARROW, bgCol);
  else if (dir == "ARRIVE")       drawArriveIcon(cx, cy, COL_ACCENT, bgCol);
  else if (dir == "UNDERPASS_SIDE_RIGHT") drawArrowUnderpassSideE(cx, cy, COL_ARROW, bgCol, true);
  else if (dir == "UNDERPASS_SIDE_LEFT")  drawArrowUnderpassSideE(cx, cy, COL_ARROW, bgCol, false);
  else                            drawWaitIcon(cx, cy, COL_MUTED);
}

// ---------------- Screen-capture Image Drawing (RGB332 -> RGB565) ----------------
uint16_t rgb332To565(uint8_t p) {
  uint16_t r3 = (p >> 5) & 0x07;
  uint16_t g3 = (p >> 2) & 0x07;
  uint16_t b2 = p & 0x03;
  uint16_t r5 = (r3 * 31 + 3) / 7;
  uint16_t g6 = (g3 * 63 + 3) / 7;
  uint16_t b5 = (b2 * 31 + 1) / 3;
  return (uint16_t)((r5 << 11) | (g6 << 5) | b5);
}

// 0으로 온 픽셀을 투명으로 볼지(skipZero), 검정으로 그릴지 정한다.
//  - 아이콘(IMG1/IMG2): 배경이 0으로 와서 투명 처리
//  - 카메라(IMGC)/미니맵(IMGM): 0도 진짜 검정색이므로 그대로 그린다
void drawIconImage(int dx, int dy, int dw, int dh, int srcW, int srcH, const uint8_t *src, bool circleMask, bool skipZero) {
  int cx = dw / 2;
  int cy = dh / 2;
  int rx = (dw < dh ? dw : dh) / 2;
  int r2 = rx * rx;
  for (int j = 0; j < dh; j++) {
    int sy = (int)((long)j * srcH / dh);
    const uint8_t *row = src + (long)sy * srcW;
    int runX = 0;
    int runLen = 0;
    uint16_t runCol = 0;
    for (int i = 0; i < dw; i++) {
      bool outside = false;
      if (circleMask) {
        int ddx = i - cx;
        int ddy = j - cy;
        if (ddx * ddx + ddy * ddy > r2) outside = true;
      }
      int sx = (int)((long)i * srcW / dw);
      uint8_t p = outside ? 0 : row[sx];
      if (p == 0 && skipZero) {
        if (runLen > 0) {
          canvas->drawFastHLine(dx + runX, dy + j, runLen, runCol);
          runLen = 0;
        }
        continue;
      }
      uint16_t col = outside ? COL_BG : rgb332To565(p);
      if (runLen > 0 && col == runCol) {
        runLen++;
      } else {
        if (runLen > 0) canvas->drawFastHLine(dx + runX, dy + j, runLen, runCol);
        runX = i;
        runCol = col;
        runLen = 1;
      }
    }
    if (runLen > 0) canvas->drawFastHLine(dx + runX, dy + j, runLen, runCol);
  }
}

// ---------------- 주행 정보 표기 도우미 ----------------
String fmtTrip(int minutes) {
  if (minutes < 0) return String("--분");
  if (minutes < 60) return String(minutes) + "분";
  int h = minutes / 60;
  int m = minutes % 60;
  return String(h) + "시간" + String(m) + "분";
}

String fmtKm(int meters) {
  if (meters < 0) return String("--km");
  if (meters < 1000) return String(meters) + "m";
  int km = meters / 1000;
  int dec = (meters % 1000) / 100;
  return String(km) + "." + String(dec) + "km";
}

// ---------------- 둥근 게이지 · 진행 호 ----------------
void drawArcBand(int cx, int cy, int radius, float a0, float a1, uint16_t col, int thickness) {
  float span = a1 - a0;
  int steps = (int)(fabs(span) * 2.0f);
  if (steps < 2) steps = 2;
  if (steps > 720) steps = 720;
  int r = thickness / 2;
  for (int i = 0; i <= steps; i++) {
    float a = a0 + span * (float)i / (float)steps;
    float rad = a * 0.017453292f;
    int x = cx + (int)lroundf(cosf(rad) * (float)radius);
    int y = cy + (int)lroundf(sinf(rad) * (float)radius);
    canvas->fillCircle(x, y, r, col);
  }
}

// 왼쪽 원형 속도 게이지: 현재 속도를 110km/h 기준으로 채우고, 구간별 색상을 다르게 표시한다
static uint16_t speedZoneColor(float t) {
  // t: 0.0 (0 km/h) -> 1.0 (110 km/h)
  if (t < 0.364f) {
    // 0 ~ 40 km/h: 에메랄드 초록
    return COL_GAUGE;
  } else if (t < 0.545f) {
    // 40 ~ 60 km/h: 노랑
    return COL_ACCENT;
  } else if (t < 0.727f) {
    // 60 ~ 80 km/h: 주황
    return 0xFD20;
  } else {
    // 80 ~ 110 km/h: 빨강
    return COL_CAM_RED;
  }
}

void drawSpeedGauge(int kmh) {
  const int cx = LCD_WIDTH / 2;
  const int cy = LCD_HEIGHT / 2;
  const int r = 222;
  const float a0 = 135.0f;
  const float a1 = 405.0f;
  drawArcBand(cx, cy, r, a0, a1, COL_GAUGE_BG, 10);

  float ratio = (float)kmh / 110.0f;
  if (ratio < 0.0f) ratio = 0.0f;
  if (ratio > 1.0f) ratio = 1.0f;
  if (ratio > 0.02f) {
    int totalSteps = (int)lroundf((a1 - a0) * ratio);
    if (totalSteps < 2) totalSteps = 2;
    for (int i = 0; i <= totalSteps; i++) {
      float t = ratio * (float)i / (float)totalSteps;
      float a = a0 + (a1 - a0) * t;
      float rad = a * 0.017453292f;
      int x = cx + (int)lroundf(cosf(rad) * (float)r);
      int y = cy + (int)lroundf(sinf(rad) * (float)r);
      canvas->fillCircle(x, y, 5, speedZoneColor(t));
    }
  }
}

// (잠시 배달 중입니다 비트맵은 delivery_img.h로 분리됨)

void drawRle4Centered(const uint8_t *rle, uint16_t len, uint16_t w, uint16_t h, int cx, int cy, uint16_t fg, uint16_t bg) {
  int x0 = cx - (int)w / 2;
  int y0 = cy - (int)h / 2;
  uint32_t total = (uint32_t)w * h;
  uint32_t idx = 0;
  for (uint16_t i = 0; i < len && idx < total; i++) {
    uint8_t b = pgm_read_byte(&rle[i]);
    uint8_t run = (b >> 4) + 1;
    uint8_t a = b & 0x0F;
    if (a == 0) {
      idx += run;
      continue;
    }
    uint16_t col = (a == 15) ? fg : blend565(fg, bg, a);
    for (uint8_t k = 0; k < run && idx < total; k++, idx++) {
      int px = x0 + (int)(idx % w);
      int py = y0 + (int)(idx / w);
      canvas->drawPixel(px, py, col);
    }
  }
}

bool deliveryBlinkOn = true;

// ---------------- 현재 온도 (맨 위, 상태줄 바로 위 중앙 = B안) ----------------
// U8g2 폰트에는 '°' 글리프가 없으므로 숫자 + 작은 고리 + C 를 붙여 하나의 단위로 가운데 정렬한다.
void drawDegreeRing(int cx, int cy, uint16_t col) {
  canvas->fillCircle(cx, cy, 4, col);
  canvas->fillCircle(cx, cy, 2, COL_BG);
}

void drawTempAt(int tempC) {
  const int CX = LCD_WIDTH / 2;
  // fub20_tr 숫자(높이 20px)는 y=25..44 에 앉는다: 위 9px(게이지 호), 아래 9px(상태줄) 여백
  const int baseY = 45;
  const uint8_t *font = u8g2_font_fub20_tr;
  uint16_t col = (tempC <= 0) ? COL_ICE : RGB565_WHITE;

  canvas->setFont(font);
  canvas->setTextSize(1);
  canvas->setTextColor(col);

  String num = String(tempC);
  int16_t nx1, ny1, cx1, cy1;
  uint16_t nw, nh, cw, ch;
  canvas->getTextBounds(num, 0, baseY, &nx1, &ny1, &nw, &nh);
  canvas->getTextBounds("C", 0, baseY, &cx1, &cy1, &cw, &ch);

  const int ringD = 9;   // '°' 고리 바깥 지름 (r=4)
  const int gap = 2;
  int totalW = (int)nw + gap + ringD + gap + (int)cw;
  int left = CX - totalW / 2;

  // 숫자
  canvas->setCursor(left - nx1, baseY);
  canvas->print(num);

  // '°' 고리: 숫자 윗부분에 맞춘 위첨자 위치
  int ringCx = left + (int)nw + gap + ringD / 2;
  int ringCy = ny1 + 6;
  drawDegreeRing(ringCx, ringCy, col);

  // 단위 C
  canvas->setCursor(left + (int)nw + gap + ringD + gap - cx1, baseY);
  canvas->print("C");
}

// ---------------- Render Full Frame ----------------
void renderHud(const NaviState &s) {
  canvas->fillScreen(COL_BG);

  if (!bleConnected) {
    if (deliveryBlinkOn) {
      drawRle4Centered(DELIV_L1_RLE, sizeof(DELIV_L1_RLE), DELIV_L1_W, DELIV_L1_H, LCD_WIDTH / 2, 195, COL_NAVER, COL_BG);
      drawRle4Centered(DELIV_L2_RLE, sizeof(DELIV_L2_RLE), DELIV_L2_W, DELIV_L2_H, LCD_WIDTH / 2, 268, COL_NAVER, COL_BG);
    }
    canvas->flush();
    return;
  }

  bool isNav = (s.app == "TMAP" || s.app == "NAVER");

  if (!isNav) {
    // Waiting / Idle Screen
    canvas->drawCircle(LCD_WIDTH / 2, LCD_HEIGHT / 2, 226, COL_CARD);
    drawCenteredU8g2At("NAVI HUD", LCD_WIDTH / 2, 46, u8g2_font_fub14_tr, COL_MUTED);
    drawCenteredU8g2At(s.time, LCD_WIDTH / 2, 76, u8g2_font_fub20_tn, RGB565_WHITE);
    canvas->fillCircle(LCD_WIDTH / 2, 92, 4, bleConnected ? COL_NAVER : COL_MUTED);

    drawTurnIconAt(136, 148, s.dir, COL_BG);
    drawCenteredU8g2At(s.speed, 300, 160, u8g2_font_fub42_tn, COL_SPEED);
    drawCenteredU8g2At("km/h", 300, 186, u8g2_font_fub14_tr, COL_MUTED);

    canvas->drawFastHLine(52, 204, LCD_WIDTH - 104, COL_CARD);
    drawCenteredKorean(s.road, 300, RGB565_WHITE, COL_BG);
    if (s.eta.length() > 0) {
      drawCenteredKorean(s.eta, 348, COL_MUTED, COL_BG);
    }
    canvas->flush();
    return;
  }

  // ================= 주행 화면 (opt1 rich) =================
  const int CX = LCD_WIDTH / 2;

  canvas->drawCircle(CX, LCD_HEIGHT / 2, 231, COL_RIM);
  drawSpeedGauge((int)s.speed.toInt());

  // ---- 현재 온도: 맨 위 상태줄 바로 위 중앙 (B안) ----
  if (s.tempC > -999 && s.tempC < 100) {
    drawTempAt(s.tempC);
  }

  // ---- 상단 상태줄: 시각 · 주행시간 · 누적거리 ----
  String topLine = s.time;
  if (s.tripMin >= 0) { topLine += "·"; topLine += fmtTrip(s.tripMin); }
  if (s.distM >= 0)   { topLine += "·"; topLine += fmtKm(s.distM); }
  drawKoreanCenteredAt(topLine, CX, 70, 24, 442, COL_SUB_WHITE, COL_BG);

  // ---- 1차 안내 초록 표지판 ----
  const int boxX = 68;
  const int boxY = 80;
  const int boxW = 330;
  const int boxH = 122;
  const int boxR = 22;
  canvas->fillRoundRect(boxX, boxY, boxW, boxH, boxR, COL_SIGN_GREEN);
  canvas->drawRoundRect(boxX, boxY, boxW, boxH, boxR, COL_SIGN_LINE);

  if (imgHas[0]) {
    drawIconImage(80, 96, 88, 88, IMG1_W, IMG1_H, imgPtr[0], false, true);
  } else {
    drawTurnIconAt(124, 150, s.dir, COL_SIGN_GREEN);
  }
  bool hasRoad = (s.road.length() > 0 && s.road != "안내 중");
  int distY = hasRoad ? 166 : 172;
  if (s.dist.length() > 0) {
    drawCenteredU8g2At(s.dist, 292, distY, u8g2_font_fub42_tr, RGB565_WHITE);
  } else {
    drawCenteredU8g2At("--", 292, distY, u8g2_font_fub42_tr, COL_SUB_WHITE);
  }
  if (hasRoad) {
    drawKoreanCenteredAt(s.road, 292, 194, 182, 392, COL_SUB_WHITE, COL_SIGN_GREEN);
  }

  // ---- 2차 안내 꼬리표 ----
  if (s.dist2.length() > 0) {
    const int tabX = 78;
    const int tabY = 210;
    const int tabW = 168;
    const int tabH = 54;
    canvas->fillRoundRect(tabX, tabY, tabW, tabH, 14, COL_SIGN_TAB);
    canvas->drawRoundRect(tabX, tabY, tabW, tabH, 14, COL_SIGN_LINE);
    if (imgHas[1]) {
      drawIconImage(tabX + 10, tabY + 8, 38, 38, IMG2_W, IMG2_H, imgPtr[1], false, true);
    } else {
      drawMiniSubArrow(tabX + 28, tabY + 32, COL_SUB_WHITE);
    }
    drawCenteredU8g2At(s.dist2, tabX + 112, tabY + 40, u8g2_font_fub30_tr, RGB565_WHITE);
  }

  // ---- 하단 오른쪽: 과속카메라 + 중앙 현재 속도 ----
  if (s.camSpd.length() > 0) {
    if (imgHas[2]) {
      drawIconImage(341, 201, 62, 62, IMGC_W, IMGC_H, imgPtr[2], true, false);
    } else {
      drawSpeedCameraSign(372, 232, s.camSpd);
    }
    if (s.camDist.length() > 0) {
      canvas->fillRoundRect(306, 266, 132, 40, 12, COL_CAM_RED);
      drawCenteredU8g2At(s.camDist, 372, 296, u8g2_font_fub20_tr, RGB565_WHITE);
    }
  }

  drawCenteredU8g2At(s.speed, CX, 372, u8g2_font_fub49_tn, RGB565_WHITE);
  drawCenteredU8g2At("km/h", CX, 394, u8g2_font_fub14_tr, COL_MUTED);

  // ---- 맨 아래: 남은 거리 · 도착 예정 ----
  String etaClean = s.eta;
  etaClean.trim();
  if (etaClean.endsWith("도착")) {
    etaClean = etaClean.substring(0, etaClean.length() - 6);
    etaClean.trim();
  }

  String remPart = "";
  if (s.rem.length() > 0) {
    remPart = "남은 ";
    remPart += s.rem;
  }
  String etaPart = "";
  if (etaClean.length() > 0) {
    if (etaClean.endsWith("분")) {
      etaPart = etaClean;
    } else {
      etaPart = "도착 ";
      etaPart += etaClean;
    }
  }

  String bottom = "";
  if (remPart.length() > 0 && etaPart.length() > 0) {
    String full = remPart + " · " + etaPart;
    if (krWidth(full) <= 280) {
      bottom = full;
    } else {
      String shortForm = s.rem + " · " + etaPart;
      bottom = (krWidth(shortForm) <= 280) ? shortForm : remPart;
    }
  } else if (remPart.length() > 0) {
    bottom = remPart;
  } else if (etaPart.length() > 0) {
    bottom = etaPart;
  }
  if (bottom.length() > 0) {
    drawKoreanCenteredAt(bottom, CX, 416, 26, 440, COL_SUB_WHITE, COL_BG);
  }

  canvas->flush();
}

