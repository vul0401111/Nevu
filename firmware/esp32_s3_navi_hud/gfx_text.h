// ---------------- Centered Text Helpers ----------------
void drawCenteredU8g2At(const String &txt, int cx, int y, const uint8_t *font, uint16_t color) {
  canvas->setFont(font);
  canvas->setTextSize(1);
  canvas->setTextColor(color);
  int16_t x1, y1;
  uint16_t w, h;
  canvas->getTextBounds(txt, 0, y, &x1, &y1, &w, &h);
  int x = cx - (int)w / 2;
  if (x < 20) x = 20;
  canvas->setCursor(x, y);
  canvas->print(txt);
}

const KrGlyph* findKrGlyph(uint16_t cp) {
  int lo = 0;
  int hi = (int)KR_GLYPH_COUNT - 1;
  while (lo <= hi) {
    int mid = (lo + hi) >> 1;
    uint16_t mcp = pgm_read_word(&KR_GLYPHS[mid].cp);
    if (mcp == cp) return &KR_GLYPHS[mid];
    if (mcp < cp) lo = mid + 1;
    else hi = mid - 1;
  }
  return nullptr;
}

// japanese_font.h(IPAGothic 26px 히라가나·가타카나·문장부호·상용 한자)에서 글리프를 찾는다.
const KrGlyph* findJpGlyph(uint16_t cp) {
  int lo = 0;
  int hi = (int)JP_GLYPH_COUNT - 1;
  while (lo <= hi) {
    int mid = (lo + hi) >> 1;
    uint16_t mcp = pgm_read_word(&JP_GLYPHS[mid].cp);
    if (mcp == cp) return &JP_GLYPHS[mid];
    if (mcp < cp) lo = mid + 1;
    else hi = mid - 1;
  }
  return nullptr;
}

// 아래에서 정의(한글·ASCII → 일본어 → 라틴 확장 대체 문자 순 조회)
uint16_t fallbackKrCodepoint(uint16_t cp);
const KrGlyph* findAnyGlyph(uint16_t cp, const uint8_t **outBitmaps);

uint16_t blend565(uint16_t fg, uint16_t bg, uint8_t alpha15) {
  if (alpha15 >= 15) return fg;
  if (alpha15 == 0) return bg;
  uint16_t r = (((fg >> 11) & 0x1F) * alpha15 + ((bg >> 11) & 0x1F) * (15 - alpha15)) / 15;
  uint16_t g = (((fg >> 5)  & 0x3F) * alpha15 + ((bg >> 5)  & 0x3F) * (15 - alpha15)) / 15;
  uint16_t b = (( fg        & 0x1F) * alpha15 + ( bg        & 0x1F) * (15 - alpha15)) / 15;
  return (r << 11) | (g << 5) | b;
}

int nextUtf8Codepoint(const String &s, int &i, uint16_t &outCp) {
  if (i >= (int)s.length()) return 0;
  uint8_t c0 = (uint8_t)s[i];
  if ((c0 & 0x80) == 0) {
    outCp = c0;
    i += 1;
  } else if ((c0 & 0xE0) == 0xC0 && i + 1 < (int)s.length()) {
    outCp = ((c0 & 0x1F) << 6) | ((uint8_t)s[i + 1] & 0x3F);
    i += 2;
  } else if ((c0 & 0xF0) == 0xE0 && i + 2 < (int)s.length()) {
    outCp = ((c0 & 0x0F) << 12) | (((uint8_t)s[i + 1] & 0x3F) << 6) | ((uint8_t)s[i + 2] & 0x3F);
    i += 3;
  } else {
    outCp = '?';
    i += 1;
  }
  return 1;
}

// 한글/숫자/기호/일본어가 섞인 문자열의 폭(px)
int krWidth(const String &txt) {
  int totalW = 0;
  int idx = 0;
  uint16_t cp = 0;
  const uint8_t *bm = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bm);
    totalW += g ? pgm_read_byte(&g->adv) : 14;
  }
  return totalW;
}

void drawKoreanCenteredAt(const String &txt, int cx, int y, int minX, int maxX, uint16_t color, uint16_t bgCol) {
  int totalW = krWidth(txt);

  int cursorX = cx - totalW / 2;
  if (cursorX < minX) cursorX = minX;

  int idx = 0;
  uint16_t cp = 0;
  const uint8_t *bitmaps = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bitmaps);
    int advVal = g ? pgm_read_byte(&g->adv) : 14;
    if (cursorX + advVal > maxX) break;
    if (!g) {
      cursorX += 14;
      continue;
    }
    uint32_t offset = pgm_read_dword(&g->offset);
    uint8_t w = pgm_read_byte(&g->w);
    uint8_t h = pgm_read_byte(&g->h);
    int8_t xOff = (int8_t)pgm_read_byte(&g->xOff);
    int8_t yOff = (int8_t)pgm_read_byte(&g->yOff);
    if (w == 0 || h == 0) {   // 공백 등 빈 글리프: 비트맵 없음(그리지 않고 전진만)
      cursorX += advVal;
      continue;
    }

    int gx = cursorX + xOff;
    int gy = y + yOff;
    for (int row = 0; row < h; row++) {
      for (int col = 0; col < w; col++) {
        uint32_t pIdx = (uint32_t)row * w + col;
        uint8_t byteVal = pgm_read_byte(&bitmaps[offset + (pIdx >> 1)]);
        uint8_t a = (pIdx & 1) ? (byteVal & 0x0F) : (byteVal >> 4);
        if (a > 0) {
          canvas->drawPixel(gx + col, gy + row, blend565(color, bgCol, a));
        }
      }
    }
    cursorX += advVal;
  }
}

void drawKoreanScaledCenteredAt(const String &txt, int cx, int y, int scale, uint16_t color, uint16_t bgCol, bool bold) {
  int totalW = 0;
  int idx = 0;
  uint16_t cp = 0;
  const uint8_t *bm = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bm);
    totalW += (g ? pgm_read_byte(&g->adv) : 14) * scale;
  }

  int cursorX = cx - totalW / 2;
  if (cursorX < 20) cursorX = 20;

  int pw = bold ? (scale + 2) : scale;
  int ph = bold ? (scale + 1) : scale;

  idx = 0;
  const uint8_t *bitmaps = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bitmaps);
    int advVal = (g ? pgm_read_byte(&g->adv) : 14) * scale;
    if (cursorX + advVal > LCD_WIDTH - 20) break;
    if (!g) {
      cursorX += advVal;
      continue;
    }
    uint32_t offset = pgm_read_dword(&g->offset);
    uint8_t w = pgm_read_byte(&g->w);
    uint8_t h = pgm_read_byte(&g->h);
    int8_t xOff = (int8_t)pgm_read_byte(&g->xOff);
    int8_t yOff = (int8_t)pgm_read_byte(&g->yOff);
    if (w == 0 || h == 0) {   // 공백 등 빈 글리프
      cursorX += advVal;
      continue;
    }

    int gx = cursorX + xOff * scale;
    int gy = y + yOff * scale;
    for (int row = 0; row < h; row++) {
      for (int col = 0; col < w; col++) {
        uint32_t pIdx = (uint32_t)row * w + col;
        uint8_t byteVal = pgm_read_byte(&bitmaps[offset + (pIdx >> 1)]);
        uint8_t a = (pIdx & 1) ? (byteVal & 0x0F) : (byteVal >> 4);
        if (a > 0) {
          uint16_t c = blend565(color, bgCol, a);
          canvas->fillRect(gx + col * scale, gy + row * scale, pw, ph, c);
        }
      }
    }
    cursorX += advVal;
  }
}

// korean_font.h에는 ASCII 0x20~0x7E 95자 전부, '·'(0xB7), 한글 2,350자가,
// japanese_font.h에는 히라가나·가타카나·일본 문장부호·상용 한자 1,550자가 들어 있다.
// 빠진 글자는 라틴 확장 문자·인쇄용 문장부호를 ASCII 기본 글자로 바꿔 대신 그리고,
// 그 밖의 라틴·기호는 '?'로 그린다. 한글 중 미등록 음절은 기존처럼 건너뛴다(0 반환).
uint16_t fallbackKrCodepoint(uint16_t cp) {
  if (cp >= 0xC0 && cp <= 0xFF) {
    switch (cp) {
      case 0xC0: case 0xC1: case 0xC2: case 0xC3: case 0xC4: case 0xC5: case 0xC6: return 'A';
      case 0xC7: return 'C';
      case 0xC8: case 0xC9: case 0xCA: case 0xCB: return 'E';
      case 0xCC: case 0xCD: case 0xCE: case 0xCF: return 'I';
      case 0xD0: return 'D';
      case 0xD1: return 'N';
      case 0xD2: case 0xD3: case 0xD4: case 0xD5: case 0xD6: case 0xD8: return 'O';
      case 0xD7: return 'x';
      case 0xD9: case 0xDA: case 0xDB: case 0xDC: return 'U';
      case 0xDD: return 'Y';
      case 0xDE: return 'T';
      case 0xDF: return 's';
      case 0xE0: case 0xE1: case 0xE2: case 0xE3: case 0xE4: case 0xE5: case 0xE6: return 'a';
      case 0xE7: return 'c';
      case 0xE8: case 0xE9: case 0xEA: case 0xEB: return 'e';
      case 0xEC: case 0xED: case 0xEE: case 0xEF: return 'i';
      case 0xF0: return 'd';
      case 0xF1: return 'n';
      case 0xF2: case 0xF3: case 0xF4: case 0xF5: case 0xF6: case 0xF8: return 'o';
      case 0xF9: case 0xFA: case 0xFB: case 0xFC: return 'u';
      case 0xFD: case 0xFF: return 'y';
      case 0xFE: return 't';
      default: return '?';
    }
  }
  if (cp == 0x2018 || cp == 0x2019) return '\'';
  if (cp == 0x201C || cp == 0x201D) return '"';
  if (cp >= 0x2010 && cp <= 0x2015) return '-';
  if (cp == 0x2026) return '.';
  if (cp >= 0xAC00 && cp <= 0xD7A3) return 0;   // 한글 음절: 글리프에 없으면 건너뜀
  if (cp >= 0x80) return '?';
  return 0;
}

// 한글·ASCII(korean_font.h) → 일본어 가나·한자(japanese_font.h) → 라틴 확장 대체 문자 순으로 글리프를 찾고,
// 그 글리프의 비트맵 배열(KR_BITMAPS 또는 JP_BITMAPS)을 outBitmaps에 돌려준다.
// 글리프 구조체(KrGlyph)는 두 폰트가 같으므로 추가 RAM 없이 그대로 그릴 수 있다.
const KrGlyph* findAnyGlyph(uint16_t cp, const uint8_t **outBitmaps) {
  const KrGlyph *g = findKrGlyph(cp);
  if (g) {
    *outBitmaps = KR_BITMAPS;
    return g;
  }
  g = findJpGlyph(cp);
  if (g) {
    *outBitmaps = JP_BITMAPS;
    return g;
  }
  uint16_t alt = fallbackKrCodepoint(cp);
  if (alt != 0) {
    g = findKrGlyph(alt);
    if (g) {
      *outBitmaps = KR_BITMAPS;
      return g;
    }
  }
  return nullptr;
}

const KrGlyph* findKrGlyphAny(uint16_t cp) {
  const uint8_t *bm = nullptr;
  return findAnyGlyph(cp, &bm);
}

// pct% 크기일 때의 문자열 폭(px)
int krWidthPct(const String &txt, int pct) {
  int totalW = 0;
  int idx = 0;
  uint16_t cp = 0;
  const uint8_t *bm = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bm);
    totalW += (g ? pgm_read_byte(&g->adv) : 14) * pct / 100;
  }
  return totalW;
}

// pct% 크기에서 폭이 넘치면 뒤를 잘라 ".."를 붙인다 (UTF-8 경계 유지)
String fitKrTextPct(const String &txt, int maxW, int pct) {
  if (krWidthPct(txt, pct) <= maxW) return txt;
  String out = "";
  int idx = 0;
  uint16_t cp = 0;
  int w = 0;
  int dotW = krWidthPct(String(".."), pct);
  const uint8_t *bm = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bm);
    int advVal = (g ? pgm_read_byte(&g->adv) : 14) * pct / 100;
    if (w + advVal > maxW - dotW) break;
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

// 한글·영어·숫자·기호를 pct%(1~100) 크기로 중앙에 그린다.
// korean_font.h의 26px 비트맵은 그대로 두고, pct<100일 때는 목적 픽셀 하나가
// 덮는 원본 영역 [fx0,fx1)×[fy0,fy1) (100분의 1픽셀 고정소수점)의 넓이 가중 평균
// (box filter)으로 줄여서 가는 횡·종획(L 밑줄, e·g·s 곡선, i)이 끊기지 않고
// 부드럽게 이어진다. pct==100이면 원본 픽셀을 1:1로 그대로 복사한다.
// y는 글자 잉크의 윗선이다(기존 drawKoreanCenteredAt은 y가 기준선에서 18px 위).
void drawKoreanCenteredAtPct(const String &txt, int cx, int y, int pct, uint16_t color, uint16_t bgCol) {
  if (pct < 1) pct = 1;
  if (pct > 100) pct = 100;

  int totalW = krWidthPct(txt, pct);
  int cursorX = cx - totalW / 2;
  if (cursorX < 20) cursorX = 20;

  int idx = 0;
  uint16_t cp = 0;
  const uint8_t *bitmaps = nullptr;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findAnyGlyph(cp, &bitmaps);
    int advVal = (g ? pgm_read_byte(&g->adv) : 14) * pct / 100;
    if (g && cursorX + advVal > LCD_WIDTH - 20) break;
    if (!g) {
      cursorX += advVal;
      continue;
    }
    uint32_t offset = pgm_read_dword(&g->offset);
    uint8_t w = pgm_read_byte(&g->w);
    uint8_t h = pgm_read_byte(&g->h);
    if (w == 0 || h == 0) {   // 공백 등 빈 글리프: 비트맵 없음(그리지 않고 전진만)
      cursorX += advVal;
      continue;
    }
    int8_t xOff = (int8_t)pgm_read_byte(&g->xOff);
    int8_t yOff = (int8_t)pgm_read_byte(&g->yOff);

    int gx = cursorX + xOff * pct / 100;
    int gy = y + (int)(yOff + 18) * pct / 100;   // +18: 글리프 윗선을 y에 맞춘다

    if (pct == 100) {
      // 100%: 원본 픽셀을 1:1로 그대로 복사 (변화 없음)
      for (int row = 0; row < h; row++) {
        for (int col = 0; col < w; col++) {
          uint32_t pIdx = (uint32_t)row * w + col;
          uint8_t byteVal = pgm_read_byte(&bitmaps[offset + (pIdx >> 1)]);
          uint8_t a = (pIdx & 1) ? (byteVal & 0x0F) : (byteVal >> 4);
          if (a > 0) {
            canvas->drawPixel(gx + col, gy + row, blend565(color, bgCol, a));
          }
        }
      }
      cursorX += advVal;
      continue;
    }

    // 축소: 원본 폭·높이를 모두 덮도록 올림 크기로 잡는다(오른쪽/아래 가장자리 획 보존)
    int gw = ((int)w * pct + 99) / 100;
    int gh = ((int)h * pct + 99) / 100;
    if (gw < 1) gw = 1;
    if (gh < 1) gh = 1;
    int maxFx = (int)w * 100;   // 원본 폭·높이 (100분의 1픽셀 단위)
    int maxFy = (int)h * 100;
    for (int row = 0; row < gh; row++) {
      int fy0 = row * 10000 / pct;          // 목적 픽셀 row가 덮는 원본 세로 구간
      int fy1 = (row + 1) * 10000 / pct;
      if (fy1 > maxFy) fy1 = maxFy;
      if (fy0 >= fy1) continue;
      int sy0 = fy0 / 100;
      int sy1 = (fy1 - 1) / 100;
      if (sy1 >= (int)h) sy1 = (int)h - 1;
      for (int col = 0; col < gw; col++) {
        int fx0 = col * 10000 / pct;          // 목적 픽셀 col이 덮는 원본 가로 구간
        int fx1 = (col + 1) * 10000 / pct;
        if (fx1 > maxFx) fx1 = maxFx;
        if (fx0 >= fx1) continue;
        int sx0 = fx0 / 100;
        int sx1 = (fx1 - 1) / 100;
        if (sx1 >= (int)w) sx1 = (int)w - 1;
        uint32_t sumA = 0;
        uint32_t sumW = 0;
        for (int sy = sy0; sy <= sy1; sy++) {
          int syTop = sy * 100;
          int syBot = syTop + 100;
          int wy = (fy1 < syBot ? fy1 : syBot) - (fy0 > syTop ? fy0 : syTop);
          for (int sx = sx0; sx <= sx1; sx++) {
            int sxLeft = sx * 100;
            int sxRight = sxLeft + 100;
            int wx = (fx1 < sxRight ? fx1 : sxRight) - (fx0 > sxLeft ? fx0 : sxLeft);
            uint32_t pIdx = (uint32_t)sy * w + sx;
            uint8_t byteVal = pgm_read_byte(&bitmaps[offset + (pIdx >> 1)]);
            uint8_t a = (pIdx & 1) ? (byteVal & 0x0F) : (byteVal >> 4);
            uint32_t wt = (uint32_t)wx * wy;
            sumA += (uint32_t)a * wt;
            sumW += wt;
          }
        }
        if (sumW == 0) continue;
        int aOut = (int)((sumA + sumW / 2) / sumW);   // 넓이 가중 평균 알파 (0~15)
        if (aOut > 0) {
          // 줄인 가는 획(어두운 회색 가사 줄의 L 밑줄, e·g·s 곡선)이 배경에 묻히지 않게
          // 아주 약한 리프트(약 +15%, 최대 15 유지)
          int lift = (aOut * 115 + 50) / 100;
          if (lift > 15) lift = 15;
          if (lift < 1) lift = 1;
          canvas->drawPixel(gx + col, gy + row, blend565(color, bgCol, (uint8_t)lift));
        }
      }
    }
    cursorX += advVal;
  }
}

void drawCenteredKorean(const String &txt, int y, uint16_t color, uint16_t bgCol) {
  drawKoreanCenteredAt(txt, LCD_WIDTH / 2, y, 24, LCD_WIDTH - 24, color, bgCol);
}

// Speed Camera Sign: Red outer ring, white fill, 3-dot traffic light, black limit
void drawSpeedCameraSign(int cx, int cy, const String &limit) {
  canvas->fillCircle(cx, cy, 30, COL_CAM_RED);
  canvas->fillCircle(cx, cy, 24, RGB565_WHITE);
  canvas->fillRoundRect(cx - 12, cy - 20, 24, 8, 3, RGB565_BLACK);
  canvas->fillCircle(cx - 6, cy - 16, 2, COL_CAM_RED);
  canvas->fillCircle(cx,     cy - 16, 2, COL_ACCENT);
  canvas->fillCircle(cx + 6, cy - 16, 2, COL_NAVER);
  drawCenteredU8g2At(limit, cx, cy + 16, u8g2_font_fub20_tr, RGB565_BLACK);
}

int utf8ByteIndex(const String &s, int targetChars) {
  int chars = 0;
  int i = 0;
  while (i < (int)s.length() && chars < targetChars) {
    uint8_t c = (uint8_t)s[i];
    if ((c & 0x80) == 0) i += 1;
    else if ((c & 0xE0) == 0xC0) i += 2;
    else if ((c & 0xF0) == 0xE0) i += 3;
    else i += 4;
    chars++;
  }
  return i;
}

