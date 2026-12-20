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

// 한글/숫자/기호가 섞인 문자열의 폭(px)
int krWidth(const String &txt) {
  int totalW = 0;
  int idx = 0;
  uint16_t cp = 0;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyph(cp);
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
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyph(cp);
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

    int gx = cursorX + xOff;
    int gy = y + yOff;
    for (int row = 0; row < h; row++) {
      for (int col = 0; col < w; col++) {
        uint32_t pIdx = (uint32_t)row * w + col;
        uint8_t byteVal = pgm_read_byte(&KR_BITMAPS[offset + (pIdx >> 1)]);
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
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyph(cp);
    totalW += (g ? pgm_read_byte(&g->adv) : 14) * scale;
  }

  int cursorX = cx - totalW / 2;
  if (cursorX < 20) cursorX = 20;

  int pw = bold ? (scale + 2) : scale;
  int ph = bold ? (scale + 1) : scale;

  idx = 0;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyph(cp);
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

    int gx = cursorX + xOff * scale;
    int gy = y + yOff * scale;
    for (int row = 0; row < h; row++) {
      for (int col = 0; col < w; col++) {
        uint32_t pIdx = (uint32_t)row * w + col;
        uint8_t byteVal = pgm_read_byte(&KR_BITMAPS[offset + (pIdx >> 1)]);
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

// korean_font.h에는 ASCII 0x20~0x7E 95자 전부, '·'(0xB7), 한글 2,350자가 들어 있다.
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

const KrGlyph* findKrGlyphAny(uint16_t cp) {
  const KrGlyph *g = findKrGlyph(cp);
  if (g) return g;
  uint16_t alt = fallbackKrCodepoint(cp);
  if (alt != 0) return findKrGlyph(alt);
  return nullptr;
}

// pct% 크기일 때의 문자열 폭(px)
int krWidthPct(const String &txt, int pct) {
  int totalW = 0;
  int idx = 0;
  uint16_t cp = 0;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyphAny(cp);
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
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyphAny(cp);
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
// korean_font.h의 26px 비트맵은 그대로 두고, 글리프 안 픽셀을
// srcX = col * 100 / pct, srcY = row * 100 / pct 로 최근접 샘플링해 줄인다.
// y는 글자 잉크의 윗선이다(기존 drawKoreanCenteredAt은 y가 기준선에서 18px 위).
void drawKoreanCenteredAtPct(const String &txt, int cx, int y, int pct, uint16_t color, uint16_t bgCol) {
  if (pct < 1) pct = 1;
  if (pct > 100) pct = 100;

  int totalW = krWidthPct(txt, pct);
  int cursorX = cx - totalW / 2;
  if (cursorX < 20) cursorX = 20;

  int idx = 0;
  uint16_t cp = 0;
  while (nextUtf8Codepoint(txt, idx, cp)) {
    const KrGlyph *g = findKrGlyphAny(cp);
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

    int gw = (int)w * pct / 100;
    int gh = (int)h * pct / 100;
    if (gw < 1) gw = 1;
    if (gh < 1) gh = 1;
    int gx = cursorX + xOff * pct / 100;
    int gy = y + (int)(yOff + 18) * pct / 100;   // +18: 글리프 윗선을 y에 맞춘다

    for (int row = 0; row < gh; row++) {
      int srcY = row * 100 / pct;
      if (srcY >= h) srcY = h - 1;
      if (srcY < 0) srcY = 0;
      for (int col = 0; col < gw; col++) {
        int srcX = col * 100 / pct;
        if (srcX >= w) srcX = w - 1;
        if (srcX < 0) srcX = 0;
        uint32_t pIdx = (uint32_t)srcY * w + srcX;
        uint8_t byteVal = pgm_read_byte(&KR_BITMAPS[offset + (pIdx >> 1)]);
        uint8_t a = (pIdx & 1) ? (byteVal & 0x0F) : (byteVal >> 4);
        if (a > 0) {
          canvas->drawPixel(gx + col, gy + row, blend565(color, bgCol, a));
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

