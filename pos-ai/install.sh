#!/usr/bin/env bash
# 베이커리 더블유 쟁반 빵 인식 AI (pos_yolo.py) — Termux 원샷 설치 스크립트
# 실행: bash -c "$(curl -fsSL https://vul0401111.github.io/Nevu/pos-ai/install.sh)"
set -u

BASE_URL="${POS_AI_BASE_URL:-https://vul0401111.github.io/Nevu/pos-ai}"
APP_DIR="$HOME/bakery-pos-ai"
WATCH_DIR="${POS_AI_WATCH_DIR:-/sdcard/Pictures/BakeryPOS}"
OLD_MODEL="$HOME/best.onnx"
MODEL_PATH="$APP_DIR/best.onnx"

say() { printf '%s\n' "$*"; }
die() { printf '❌ %s\n' "$*" >&2; exit 1; }
sha256_of() { python -c 'import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$1"; }
json_get() { python -c 'import json,sys;d=json.load(open(sys.argv[1]));print(d.get(sys.argv[2],"") or "")' "$1" "$2"; }
short() { printf '%s' "$1" | cut -c1-12; }

say "🍞 베이커리 더블유 빵 인식 AI 설치를 시작합니다"

command -v pkg >/dev/null 2>&1 || die "이 스크립트는 Android Termux 앱에서 실행해 주세요."

# ── 1. 패키지 업데이트 (구형 libc++ 오류 예방 포함) ──
say ""
say "📦 1/6 패키지 목록·업데이트 (시간이 조금 걸려요)"
pkg update -y </dev/null || die "pkg update 실패 — 인터넷 연결을 확인해 주세요."
DEBIAN_FRONTEND=noninteractive pkg upgrade -y -o Dpkg::Options::="--force-confold" </dev/null \
  || say "⚠️ 일부 패키지 업그레이드에 실패했지만 계속 진행합니다."

# ── 2. 파이썬 · AI 패키지 ──
say ""
say "📦 2/6 파이썬·AI 패키지 설치"
pkg install -y python python-numpy python-pillow python-onnxruntime curl </dev/null \
  || die "패키지 설치 실패 — 인터넷 연결을 확인한 뒤 다시 실행해 주세요."
python -m pip install --quiet --upgrade requests \
  || die "requests 설치 실패 (python -m pip install requests)"

# ── 3. 저장공간 권한 · 폴더 ──
say ""
say "📷 3/6 사진 폴더 접근 권한"
if [ ! -d "$HOME/storage/shared" ]; then
  say "   안드로이드 권한 창이 뜨면 '허용'을 눌러 주세요."
  termux-setup-storage || true
  i=0
  while [ ! -d "$HOME/storage/shared" ] && [ "$i" -lt 20 ]; do
    sleep 1
    i=$((i + 1))
  done
fi
mkdir -p "$APP_DIR" || die "폴더 생성 실패: $APP_DIR"
if ! mkdir -p "$WATCH_DIR" 2>/dev/null; then
  say "⚠️ $WATCH_DIR 폴더를 만들지 못했어요."
  say "   termux-setup-storage 로 권한을 허용한 뒤 다시 실행해 주세요."
fi

# ── 4. pos_yolo.py · version.json 내려받기 (SHA-256 검증) ──
say ""
say "⬇️ 4/6 pos_yolo.py · version.json 내려받기"
curl -fsSL "$BASE_URL/version.json" -o "$APP_DIR/version.json.tmp" \
  || die "version.json 다운로드 실패 — 인터넷 연결을 확인해 주세요."
mv "$APP_DIR/version.json.tmp" "$APP_DIR/version.json"

EXPECT_SHA="$(json_get "$APP_DIR/version.json" script_sha256)"
[ -n "$EXPECT_SHA" ] || die "version.json에 script_sha256이 없어요."

download_script() {
  curl -fsSL "$BASE_URL/pos_yolo.py" -o "$APP_DIR/pos_yolo.py.tmp" || return 1
  got="$(sha256_of "$APP_DIR/pos_yolo.py.tmp")" || return 1
  if [ "$got" != "$EXPECT_SHA" ]; then
    say "⚠️ pos_yolo.py SHA-256 불일치 (받은 $(short "$got")… / 기대 $(short "$EXPECT_SHA")…)"
    rm -f "$APP_DIR/pos_yolo.py.tmp"
    return 1
  fi
  mv "$APP_DIR/pos_yolo.py.tmp" "$APP_DIR/pos_yolo.py"
  return 0
}

if ! download_script; then
  say "   잠시 뒤 다시 시도합니다..."
  sleep 3
  download_script || die "pos_yolo.py 검증 실패 — 잠시 후 설치 명령을 다시 실행해 주세요."
fi
chmod +x "$APP_DIR/pos_yolo.py"
say "   ✅ pos_yolo.py 설치 완료"

# ── 5. 모델(best.onnx) 확인 ──
say ""
say "🧠 5/6 모델(best.onnx) 확인"
if [ ! -f "$MODEL_PATH" ] && [ -f "$OLD_MODEL" ]; then
  if cp "$OLD_MODEL" "$MODEL_PATH"; then
    say "   기존 ~/best.onnx를 ~/bakery-pos-ai/best.onnx로 복사했어요."
  fi
fi

MODEL_URL="$(json_get "$APP_DIR/version.json" model_url)"
MODEL_SHA="$(json_get "$APP_DIR/version.json" model_sha256)"
if [ -n "$MODEL_URL" ] && [ -n "$MODEL_SHA" ]; then
  CUR_SHA=""
  [ -f "$MODEL_PATH" ] && CUR_SHA="$(sha256_of "$MODEL_PATH")"
  if [ "$CUR_SHA" = "$MODEL_SHA" ]; then
    say "   ✅ 모델 최신"
  else
    say "   새 모델을 내려받는 중..."
    if curl -fsSL "$MODEL_URL" -o "$MODEL_PATH.tmp"; then
      GOT="$(sha256_of "$MODEL_PATH.tmp")"
      if [ "$GOT" = "$MODEL_SHA" ]; then
        mv "$MODEL_PATH.tmp" "$MODEL_PATH"
        say "   ✅ 모델 설치 완료"
      else
        rm -f "$MODEL_PATH.tmp"
        say "⚠️ 모델 SHA-256 불일치 — 기존 모델 유지"
      fi
    else
      rm -f "$MODEL_PATH.tmp"
      say "⚠️ 모델 다운로드 실패 — 기존 모델 유지"
    fi
  fi
elif [ ! -f "$MODEL_PATH" ] && [ ! -f "$OLD_MODEL" ]; then
  say "   ℹ️ 아직 best.onnx가 없어요."
  say "      모델이 공개되면 자동으로 내려받거나, 아래 위치에 직접 넣어 주세요:"
  say "      $MODEL_PATH"
fi

# ── 6. 파이썬 모듈 확인 ──
say ""
say "🔍 6/6 동작 확인"
if python -c "import onnxruntime, numpy, PIL, requests" 2>/dev/null; then
  say "   ✅ 파이썬 모듈 정상 (onnxruntime · numpy · PIL · requests)"
else
  die "파이썬 모듈 확인 실패 — 'pkg upgrade -y && pkg install -y python-onnxruntime' 후 다시 실행해 주세요."
fi
python "$APP_DIR/pos_yolo.py" --version || true

say ""
say "🎉 설치 완료!"
say ""
say "다음 두 줄이면 끝나요:"
say "  1) termux-setup-storage        # 이미 허용했으면 생략"
say "  2) python ~/bakery-pos-ai/pos_yolo.py"
say ""
say "· 감시 폴더: $WATCH_DIR (새 사진만 인식, 최근 50장 유지)"
say "· 업데이트 상태 확인: python ~/bakery-pos-ai/pos_yolo.py --check-only"
say "· 예전 ~/pos_yolo.py 는 이제 안 써도 돼요."
