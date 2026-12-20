// ---------------- 멜론 앨범 커버 (RGB565 little-endian) ----------------
// 폰에서 96x96 RGB565로 받은 커버를 둥근 모서리로 그린다.
void drawAlbumCover(int dx, int dy, int dw, int dh) {
  const int r = 16;
  const int r2 = r * r;
  const uint8_t *src = imgPtr[IMG_COVER];
  for (int j = 0; j < dh; j++) {
    int sy = (int)((long)j * IMGB_H / dh);
    const uint8_t *row = src + (long)sy * IMGB_W * 2;
    for (int i = 0; i < dw; i++) {
      // 둥근 모서리 밖은 건너뛰기
      int ccx = (i < r) ? r : ((i >= dw - r) ? dw - 1 - r : i);
      int ccy = (j < r) ? r : ((j >= dh - r) ? dh - 1 - r : j);
      int ddx = i - ccx;
      int ddy = j - ccy;
      if (ddx * ddx + ddy * ddy > r2) continue;

      int sx = (int)((long)i * IMGB_W / dw);
      int o = sx * 2;
      uint16_t col = (uint16_t)row[o] | ((uint16_t)row[o + 1] << 8);
      canvas->drawPixel(dx + i, dy + j, col);
    }
  }
}

// 커버가 아직 없을 때: 짙은 초록 카드에 음표
void drawCoverPlaceholder(int dx, int dy, int dw, int dh) {
  canvas->fillRoundRect(dx, dy, dw, dh, 16, COL_COVER_BG);
  canvas->drawRoundRect(dx, dy, dw, dh, 16, 0x0FE0);
  int cx = dx + dw / 2;
  int cy = dy + dh / 2;
  // 두 개의 음표 머리
  canvas->fillCircle(cx - 17, cy + 20, 11, COL_MELON);
  canvas->fillCircle(cx + 17, cy + 9, 11, COL_MELON);
  // 기둥 두 개
  canvas->fillRect(cx - 6, cy - 26, 7, 52, COL_MELON);
  canvas->fillRect(cx + 28, cy - 37, 7, 52, COL_MELON);
  // 위를 잇는 보
  canvas->fillRect(cx - 6, cy - 26, 41, 11, COL_MELON);
}

// ================= 멜론 플레이어 화면 =================
String fmtSec(int s) {
  if (s < 0) s = 0;
  int m = s / 60;
  int ss = s % 60;
  char buf[12];
  snprintf(buf, sizeof(buf), "%d:%02d", m, ss);
  return String(buf);
}

// 폭이 넘치면 뒤를 잘라 ".."를 붙인다
String fitKrText(const String &txt, int maxW) {
  if (krWidth(txt) <= maxW) return txt;
  String out = "";
  int idx = 0;
  uint16_t cp = 0;
  int w = 0;
  const uint8_t *bm = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bm);
    int advVal = g ? pgm_read_byte(&g->adv) : 14;
    if (w + advVal > maxW - 16) break;
    if (cp < 0x80) {
      out += (char)cp;
    } else if (cp < 0x800) {
      out += (char)(0xC0 | (cp >> 6));
      out += (char)(0x80 | (cp & 0x3F));
    } else {
      out += (char)(0xE0 | (cp >> 12));
      out += (char)(0x80 | ((cp >> 6) & 0x3F));
      out += (char)(0x80 | (cp & 0x3F));
    }
    w += advVal;
  }
  out += "..";
  return out;
}

void drawMelonButtons(bool playing) {
  const int by = 320;
  const uint16_t btnFill = 0x18E3;   // #181C20
  const uint16_t btnEdge = 0x39E7;   // #383C38
  const uint16_t playFill = 0x0982;  // #083010

  // 이전 곡 (|<)
  canvas->fillCircle(122, by, 28, btnFill);
  canvas->drawCircle(122, by, 28, btnEdge);
  canvas->fillRoundRect(110, by - 10, 4, 20, 2, RGB565_WHITE);
  canvas->fillTriangle(132, by - 10, 132, by + 10, 116, by, RGB565_WHITE);

  // 다음 곡 (>|)
  canvas->fillCircle(344, by, 28, btnFill);
  canvas->drawCircle(344, by, 28, btnEdge);
  canvas->fillTriangle(334, by - 10, 334, by + 10, 350, by, RGB565_WHITE);
  canvas->fillRoundRect(352, by - 10, 4, 20, 2, RGB565_WHITE);

  // 재생 / 일시정지 (초록 링 + 흰색 아이콘)
  canvas->fillCircle(233, by, 34, playFill);
  // 360° drawArcBand는 fillCircle 720번을 돌아 BLE 스택을 굶길 수 있으므로 동심원 3개로 그린다
  for (int rr = 32; rr <= 34; rr++) canvas->drawCircle(233, by, rr, COL_MELON);
  if (playing) {
    canvas->fillRoundRect(223, by - 12, 6, 24, 2, RGB565_WHITE);
    canvas->fillRoundRect(237, by - 12, 6, 24, 2, RGB565_WHITE);
  } else {
    canvas->fillTriangle(225, by - 13, 225, by + 13, 248, by, RGB565_WHITE);
  }
}

void renderMelon(const MelonState &m) {
  canvas->fillScreen(COL_BG);
  const int CX = LCD_WIDTH / 2;
  const int CY = LCD_HEIGHT / 2;

  canvas->drawCircle(CX, CY, 231, COL_RIM);

  // 재생 진행 링 (베젤에서 안쪽으로 당겨 깔끔하게 표시)
  // 바탕 링은 360° drawArcBand(fillCircle 720번) 대신 동심원 7개로 빠르게 그린다 (BLE 스택 CPU 기아 방지)
  for (int rr = 219; rr <= 225; rr++) canvas->drawCircle(CX, CY, rr, COL_GAUGE_BG);
  float ratio = 0.0f;
  if (m.durSec > 0) {
    ratio = (float)m.posSec / (float)m.durSec;
    if (ratio < 0.0f) ratio = 0.0f;
    if (ratio > 1.0f) ratio = 1.0f;
  }
  if (ratio > 0.002f) {
    drawArcBand(CX, CY, 222, -90.0f, -90.0f + 360.0f * ratio, COL_MELON, 6);
  }

  // MELON 배지 + 재생 시간
  canvas->fillRoundRect(142, 22, 104, 28, 14, COL_MELON);
  drawCenteredU8g2At("MELON", 194, 43, u8g2_font_fub14_tr, RGB565_BLACK);
  drawCenteredU8g2At(fmtSec(m.posSec), 300, 45, u8g2_font_fub20_tn, RGB565_WHITE);

  // 곡 제목 · 아티스트 (한글·영어·일본어 구분 없이 korean_font.h/japanese_font.h 글리프를 78% 크기로 그린다)
  String titleSrc = m.hasTrack ? m.title : String("재생 중인 곡 없음");
  String title = fitKrTextPct(titleSrc, 380, 78);
  drawKoreanCenteredAtPct(title, CX, 62, 78, RGB565_WHITE, COL_BG);
  String artist = fitKrTextPct(m.artist, 380, 78);
  if (artist.length() > 0) {
    drawKoreanCenteredAtPct(artist, CX, 92, 78, COL_MUTED, COL_BG);
  }

  // 얇은 구분선
  canvas->drawFastHLine(108, 120, 250, COL_GAUGE_BG);

  // 동기화 가사 3줄: 전 줄(70%, 또운 색) · 지금 줄(100%) · 다음 줄(70%, 또운 색), 최대 폭 380px
  const int maxLyricW = 380;
  if (m.lyricPrev.length() > 0) {
    String prev = fitKrTextPct(m.lyricPrev, maxLyricW, 70);
    drawKoreanCenteredAtPct(prev, CX, 140, 70, COL_LYRIC_DIM, COL_BG);
  }
  bool lyricTwoLines = false;
  if (m.lyric.length() > 0) {
    if (krWidth(m.lyric) <= maxLyricW) {
      drawKoreanCenteredAtPct(m.lyric, CX, 174, 100, COL_LYRIC, COL_BG);
    } else {
      lyricTwoLines = true;
      // 공백 기준으로 앞줄을 채워 2줄로 나눈다 (아래줄은 y 212까지)
      int len = (int)m.lyric.length();
      int splitPos = -1;
      for (int i = 0; i < len; i++) {
        if (m.lyric[i] == ' ') {
          if (krWidth(m.lyric.substring(0, i)) <= maxLyricW) splitPos = i;
          else break;
        }
      }
      // 잘못된 위치(0·끝·범위 밖)면 중간으로 대체하고 UTF-8 글자 경계로 맞춘다
      if (splitPos <= 0 || splitPos >= len) {
        splitPos = len / 2;
        while (splitPos > 0 && ((uint8_t)m.lyric[splitPos] & 0xC0) == 0x80) splitPos--;
      }
      if (splitPos < 0) splitPos = 0;
      if (splitPos > len) splitPos = len;
      String l1 = m.lyric.substring(0, splitPos);
      String l2 = (splitPos < len) ? m.lyric.substring(splitPos) : String("");
      l1.trim();
      l2.trim();
      if (l1.length() > 0) {
        l1 = fitKrText(l1, maxLyricW);
        drawKoreanCenteredAtPct(l1, CX, 174, 100, COL_LYRIC, COL_BG);
      }
      if (l2.length() > 0) {
        l2 = fitKrText(l2, maxLyricW);
        drawKoreanCenteredAtPct(l2, CX, 212, 100, COL_LYRIC, COL_BG);
      }
    }
  }
  if (m.lyricNext.length() > 0) {
    String next = fitKrTextPct(m.lyricNext, maxLyricW, 70);
    // 지금 줄이 2줄이면 아래줄(y 212, 잉크 바닥 ~235)과 겹치지 않게 다음 줄을 244로 내린다
    drawKoreanCenteredAtPct(next, CX, lyricTwoLines ? 244 : 228, 70, COL_LYRIC_DIM, COL_BG);
  }

  drawMelonButtons(m.playing);

  drawKoreanCenteredAt("BOOT 버튼: 내비 화면 전환", CX, 388, 80, 386, COL_MUTED, COL_BG);

  canvas->flush();
}

