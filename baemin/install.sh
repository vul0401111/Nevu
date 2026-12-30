#!/usr/bin/env bash
# 배민사장님 앱 자동 품절 — 공폰(Termux) 원샷 설치 스크립트
#   · 배포 후 한 줄:  bash -c "$(curl -fsSL https://vul0401111.github.io/Nevu/baemin/install.sh)"
#   · 메일로 받은 파일이 이미 폰에 있을 때:  bash ~/storage/downloads/baemin_auto/install.sh  (또는 파일 있는 폴더에서 bash install.sh)
set -u

BASE_URL="${BAEMIN_BASE_URL:-https://vul0401111.github.io/Nevu/baemin}"
APP_DIR="$HOME/baemin_auto"
SCRIPT="baemin_soldout_watch.py"
TARGET="$APP_DIR/$SCRIPT"
START_LINE="pgrep -f \"$SCRIPT\" >/dev/null || python $TARGET"

say() { printf '%s\n' "$*"; }
die() { printf '❌ %s\n' "$*" >&2; exit 1; }
sha256_of() { python -c 'import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$1" 2>/dev/null || sha256sum "$1" | cut -d" " -f1; }

say "🥖 배민 품절 자동화 설치를 시작합니다"
command -v pkg >/dev/null 2>&1 || die "이 스크립트는 Android Termux 앱에서 실행해 주세요."

# ── 1. 파이썬 확인 ──
if ! command -v python >/dev/null 2>&1; then
  say "📦 파이썬 설치 중..."
  pkg install -y python </dev/null || die "python 설치 실패 — pkg install python 후 다시 실행해 주세요."
fi
say "✅ python: $(python --version 2>&1)"

mkdir -p "$APP_DIR" "$HOME/.baemin_auto" || die "폴더 생성 실패: $APP_DIR"

# ── 2. 감시 스크립트 받기 (같은 폴더에 있으면 복사, 없으면 배포 주소에서 다운로드) ──
HERE="$(cd "$(dirname "$0")" 2>/dev/null && pwd || true)"
SRC=""
for cand in "$HERE/$SCRIPT" "$HOME/storage/downloads/$SCRIPT" "$HOME/storage/downloads/baemin_auto/$SCRIPT" "/sdcard/Download/$SCRIPT" "/sdcard/Download/baemin_auto/$SCRIPT"; do
  if [ -n "$cand" ] && [ -f "$cand" ]; then SRC="$cand"; break; fi
done

TMP="$TARGET.tmp"
if [ -n "$SRC" ]; then
  say "📄 같은 폰에 있는 파일 사용: $SRC"
  cp "$SRC" "$TMP" || die "복사 실패: $SRC"
else
  say "⬇️ 배포 주소에서 내려받는 중: $BASE_URL/$SCRIPT"
  curl -fsSL "$BASE_URL/$SCRIPT" -o "$TMP" || { rm -f "$TMP"; die "다운로드 실패 — 인터넷 연결 확인 또는 메일에 첨부된 파일을 폰 다운로드 폴더에 저장한 뒤 다시 실행해 주세요."; }
fi

python -c 'import sys,py_compile;py_compile.compile(sys.argv[1],doraise=True)' "$TMP" || { rm -f "$TMP"; die "스크립트 구문 검사 실패"; }
mv "$TMP" "$TARGET"
chmod +x "$TARGET"
say "✅ 설치 완료: $TARGET ($(sha256_of "$TARGET" | cut -c1-12)…)"

# ── 3. Termux 켤 때 자동 실행 등록 (~/.bashrc) ──
touch "$HOME/.bashrc"
if grep -q "baemin_soldout_watch.py" "$HOME/.bashrc" 2>/dev/null; then
  say "✅ 자동 실행 등록 이미 있음 (~/.bashrc)"
else
  printf '\n# 배민 품절 자동화 (매장 채팅과 무관한 전용 큐 감시)\n%s\n' "$START_LINE" >> "$HOME/.bashrc"
  say "✅ 자동 실행 등록: Termux를 열면 감시 스크립트가 저절로 켜져요"
fi

# ── 4. 동작 확인 ──
say ""
python "$TARGET" --version || true
say "다음 단계:"
say "  1) MacroDroid에 baemin_auto_soldout.mdr 불러오기 (매크로 2개 추가)"
say "  2) MacroDroid → 접근성(UI 상호작용) 켜기 · HTTP 서버(8080) 켜기 → '서버 시작'"
say "  3) 배민사장님 앱을 [메뉴관리] 화면에 띄워 두기"
say "  4) Termux에서 지금 바로 켜기:  python $TARGET"
say ""
say "연결 확인:  python $TARGET --check"
say "웹훅 시험:  python $TARGET --test-webhook 소금빵 --action soldout"
