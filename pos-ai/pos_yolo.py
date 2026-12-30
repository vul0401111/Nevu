#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""베이커리 더블유 쟁반 빵 인식 AI (Termux용) — 자동 업데이트 포함.

· /sdcard/Pictures/BakeryPOS 에 새로 들어온 사진만 온디바이스 YOLO(ONNX)로 판독
· 결과를 MacroDroid 웹훅(http://127.0.0.1:8080/reset → /{빵이름})으로 전송
· version.json을 확인해 pos_yolo.py / best.onnx를 SHA-256 검증 후 원자적 교체·자동 재시작
· 오래된 사진은 WATCH 폴더 안에서만 최근 KEEP_MAX(50)장으로 자동 정리
· v1.0.1: 예전 스크립트가 보던 DCIM/Camera·Pictures·Pictures/MacroDroid·Download 폴더의
  직속 이미지도 함께 감시하지만 **읽기 전용** — 이 폴더들의 파일은 절대 삭제하지 않음
· v1.0.2: MacroDroid 클릭 타이밍 복원 — Session(keep-alive), /reset 뒤 0.2초 대기,
  빵마다 0.16초 간격, 전송 결과 한 줄 로그
· v1.0.3: 21종 2차 모델(2.0.0-21class-v2) 대응 — MacroDroid 웹훅 별칭(MACRO_ALIASES:
  egg_salt_bread → egg_salt) 적용, 감지 로그에는 원래 클래스 이름 유지
· v1.0.4: IGNORE_CLASSES(campagne) 임시 제외 — 전송 대상에서 빼고 남는 빵이 없으면
  /reset도 보내지 않음. 개별 빵 전송 실패·타임아웃 시 중단하지 않고 다음 빵으로 계속 진행.
  콘솔 로그에는 한글 빵 이름(DISPLAY_NAMES) 표시(웹훅 URL은 영문 클래스 이름 그대로)
· v1.0.5: 29종 3차 모델(3.0.0-29class-v3) 대응 — 새 클래스 8종의 한글 표시 이름 추가
  (치즈퐁듀·초코칩스콘·초코바게트·초코휘낭시에·누텔라브라우니쿠키·플레인스콘·대파빵·고구마빵)
· v1.0.6: 실행 로그 자동 업로드(선택) — ~/bakery-pos-ai/log_url.txt 에 주소를 한 줄 넣으면
  시작·감지·MacroDroid 전송 결과·오류·하트비트와 최근 콘솔 로그 20줄을 백그라운드 스레드로
  PUT 업로드(타임아웃 3초, 실패해도 본업은 계속). log_url.txt 가 없으면 아무 것도 하지 않음.
  (공개 저장소에 DB 주소·방 코드를 넣지 않기 위한 분리 설정)
· v1.0.7: 31종 4차 모델(4.0.0-31class-v4) 대응 — 새 클래스 2종의 한글 표시 이름 추가
  (생크림소금빵·명란소금빵)
· v1.0.8: 빵 사진 자동 업로드(선택) — log_url.txt 의 형제 경로(.../posPhotos)를 자동 파생해
  추론 직후 사진(긴 변 960px·품질 75 JPEG)과 인식 결과(counts·confs·min_conf·model_version·ts)를
  백그라운드 스레드로 PUT 업로드(타임아웃 5초). 시작 때 쌓인 사진은 최신 50장까지 1.5초 간격으로
  백필하고, uploaded_photos.json 으로 중복 업로드를 막는다. log_url.txt·photo_url.txt 가 없으면
  아무 것도 올리지 않고 조용히 꺼짐(공개 저장소에 DB 주소·방 코드를 넣지 않기 위한 분리 설정).
· v1.0.10: 업로드 성공 확인 후 원본 자동 삭제(DELETE_AFTER_UPLOAD, 기본 켬)
  — Firebase PUT 이 HTTP 200/204 로 확정 성공하고 uploaded_photos.json 기록까지 끝난 뒤에만
  원본 1장을 지운다. 실시간(live) 사진은 감시 폴더 어디서든, 기동 백필(backfill) 사진은
  /DCIM/Camera 바로 아래에 있던 빵 사진만 지운다(Download·Pictures·MacroDroid 의 다른 파일 보호).
  업로드 실패·네트워크 오류·log_url.txt/photo_url.txt 없음 → 절대 지우지 않음.
  끄려면 실행 인자 --no-delete-after-upload 또는 DELETE_AFTER_UPLOAD = False.
· v1.0.11: 32종 8차 모델(8.0.0-32class-v8) 대응 — 새 클래스 1종의 한글 표시 이름 추가
  (앙버터 바게트 · anbutter_baguette)
· v1.0.12: 범용 /tap 매크로 + coords.json 자동 업데이트 — MacroDroid 의 33개(리셋+빵 32종)
  좌표 시퀀스를 ~/bakery-pos-ai/coords.json 으로 받아 두고(version.json 의 coords_version·
  coords_sha256, SHA-256 검증 후 원자적 교체·리로드), GET {MACRO}/tap?tap_x=X&tap_y=Y 로
  한 클릭씩 보낸다(응답 본문 TAPOK:X,Y 로 좌표 전달 확인). /tap 이 없거나(404) 응답이 다르면
  기존 /reset + /{빵이름} 레거시 웹훅으로 그 주문을 통째로 재전송해 안전하게 동작한다.
  --webhook-mode legacy 로 강제 레거시 고정. coords.json 이 없어도 기존 방식 그대로.
· v1.0.13: 34종 9차 모델(9.0.0-34class-v9) 대응 — 새 클래스 2종의 한글 표시 이름 추가
  (플레인 휘낭시에 · plain_financier, 몽블랑 · mont_blanc)
· v1.0.14: 35종 11차 모델(11.0.0-35class-v11) 대응 — 새 클래스 1종의 한글 표시 이름 추가
  (메이플 크림치즈빵 · maple_cream_cheese)
· v1.0.15: 인식이 끝나면 콘솔에 "빵 촬영 준비 중" 문구를 출력
· v1.0.16: 36종 12차 모델(12.0.0-36class-v12) 대응 — 새 클래스 1종의 한글 표시 이름 추가
  (페스츄리 맘모스빵 · pastry_mammoth)
· v1.0.17: /reset 직후 대기 시간만 살짝 늘림 — /tap 리셋 시퀀스가 끝난 뒤 0.4초 여유를 더 기다리고
  (coords.json 마지막 리셋 스텝 0.2초 + 0.4초 = 0.6초), 레거시 /reset 뒤 대기도 0.2 → 0.6초.
  /reset 직후 첫 빵 클릭이 간헐적으로 씹히던 문제 보완. 그 외 로직 변경 없음.
· v1.0.18: /reset 직후 대기 시간 조정 — 0.6초 → 0.3초 (/tap 리셋 시퀀스 마지막 스텝 0.2초 +
  추가 대기 0.1초, 레거시 /reset 뒤 대기도 0.3초). 그 외 로직 변경 없음.
· v1.0.19: 38종 13차 모델(13.0.0-38class-v13) 대응 — 새 클래스 2종의 한글 표시 이름 추가
  (초코 크로아상 · choco_croissant, 우유탕종식빵 · milk_tangzhong_bread)

사용법:
  python ~/bakery-pos-ai/pos_yolo.py                    # 평소 실행 (감시 + 30분마다 업데이트 확인)
  python ~/bakery-pos-ai/pos_yolo.py --check-only       # 업데이트 상태만 확인 (파일 변경 없음)
  python ~/bakery-pos-ai/pos_yolo.py --update-now       # 지금 업데이트 적용 (카메라 루프 없이 종료)
  python ~/bakery-pos-ai/pos_yolo.py --upload-photos-now  # 쌓인 빵 사진을 지금 올리고 종료
  python ~/bakery-pos-ai/pos_yolo.py --webhook-mode legacy  # /tap 없이 기존 웹훅만 사용
  python ~/bakery-pos-ai/pos_yolo.py --version
"""

import ast
import base64
import collections
import datetime
import hashlib
import io
import json
import os
import sys
import threading
import time
import warnings
from urllib.parse import quote, urlsplit, urlunsplit

# Termux(android)의 무해한 UserWarning 억제
warnings.filterwarnings("ignore", category=UserWarning)

try:
    import requests
except ImportError:  # 설치 전 --help 등은 동작하도록
    requests = None

VERSION = "1.0.19"
SCRIPT_VERSION = VERSION

# ── 경로 / 설정 ────────────────────────────────────────────────
BASE_DIR = os.path.expanduser("~/bakery-pos-ai")
HOME_MODEL = os.path.expanduser("~/best.onnx")  # 기존 설치 호환용
SCRIPT_PATH = os.path.abspath(__file__)
WATCH = "/sdcard/Pictures/BakeryPOS"
KEEP_MAX = 50
# 함께 감시하는 폴더 — WATCH 처럼 50장 정리(trim_old)는 하지 않고, 업로드 성공이 확인된
# 사진만 정리한다(v1.0.10: 백필 삭제는 /DCIM/Camera 바로 아래 파일로 한정)
EXTRA_WATCH_DIRS = (
    "/sdcard/DCIM/Camera",
    "/sdcard/Pictures",
    "/sdcard/Pictures/MacroDroid",
    "/sdcard/Download",
)
IMG_EXTS = (".jpg", ".jpeg", ".png", ".webp")

IMGSZ = 480
CONF = 0.45
IOU = 0.45
MACRO = "http://127.0.0.1:8080"
SEND_MACRO = True
RESET_DELAY_SEC = 0.3   # /reset 뒤 MacroDroid가 초기화를 마칠 시간 (v1.0.18: 0.6 → 0.3)
RESET_EXTRA_TAP_WAIT_SEC = 0.1  # v1.0.18: /tap 리셋 시퀀스 마지막 클릭(별도 0.2초) 뒤에 더 기다리는 시간 (0.2 + 0.1 = 0.3초)
ITEM_DELAY_SEC = 0.16   # 빵 클릭 1건당 간격 (원래 동작하던 스크립트와 동일)

# ── 범용 /tap + coords.json (v1.0.12) ────────────────────────────
# MacroDroid HTTP 웹훅 /tap?tap_x=X&tap_y=Y 가 좌표 1곳을 클릭한다.
# 웹훅 모드: "auto"/"tap" = /tap 우선(미지원·실패 시 그 주문은 레거시로 통째 폴백), "legacy" = 기존 방식 고정
WEBHOOK_MODE = "auto"
COORDS_URL = "https://vul0401111.github.io/Nevu/pos-ai/coords.json"
COORDS_PATH = os.path.join(BASE_DIR, "coords.json")
TAP_PATH = "tap"            # 매크로 tap 의 HttpServerTrigger identifier
TAP_X_PARAM = "tap_x"       # 매크로 로컬 변수 이름 = 쿼리 파라미터 이름
TAP_Y_PARAM = "tap_y"
TAP_RESPONSE_PREFIX = "TAPOK"   # /tap 응답 본문 접두사 (뒤에 x,y 에코: TAPOK:367,201)
TAP_TIMEOUT = 2             # /tap 요청 타임아웃(초)
TAP_RETRY_SEC = 600         # /tap 미지원 확인 뒤 다시 시도하기까지(초)

# 모델 클래스 이름 → 기존 MacroDroid 웹훅 이름표 매핑 (다를 때만 적는다)
MACRO_ALIASES = {
    "egg_salt_bread": "egg_salt",  # match existing MacroDroid webhook name
}

# 전송 대상에서 임시로 제외할 클래스 (MacroDroid 쪽 응답 지연·타임아웃이 확인된 항목)
IGNORE_CLASSES = {"campagne"}

# 콘솔 로그 표시용 한글 빵 이름 (MacroDroid 웹훅 URL은 영문 클래스 이름/별칭 그대로 사용)
DISPLAY_NAMES = {
    "egg_tart": "에그타르트",
    "salt_bread": "소금빵",
    "croissant": "크루아상",
    "baguette": "바게트",
    "red_bean": "단팥빵",
    "soboro": "소보로",
    "campagne": "깜빠뉴",
    "potato_ciabatta": "감자치아바타",
    "squid_baguette": "먹물바게트",
    "sausage_bread": "통통소세지빵",
    "basque_tart": "바스크타르트",
    "pretzel": "프레첼",
    "egg_salt_bread": "에그소금빵",
    "cucumber_baguette": "오이바게트",
    "cheese_france": "치즈프랑스",
    "chestnut_bread": "공주밤식빵",
    "pain_au_suisse": "뺑오스위스",
    "pain_au_chocolat": "뺑오쇼콜라",
    "laugen_scone": "라우겐스콘",
    "vanilla_kouign_amann": "바닐라퀸아망",
    "morning_roll": "모닝빵",
    "cheese_fondue": "치즈퐁듀",
    "choco_scone": "초코칩스콘",
    "choco_baguette": "초코바게트",
    "choco_financier": "초코휘낭시에",
    "nutella_brownie_cookie": "누텔라브라우니쿠키",
    "plain_scone": "플레인스콘",
    "green_onion_bread": "대파빵",
    "sweet_potato_bread": "고구마빵",
    "cream_salt_bread": "생크림소금빵",
    "mentai_salt_bread": "명란소금빵",
    "anbutter_baguette": "앙버터 바게트",
    "plain_financier": "플레인 휘낭시에",
    "mont_blanc": "몽블랑",
    "maple_cream_cheese": "메이플 크림치즈빵",
    "pastry_mammoth": "페스츄리 맘모스빵",
    "choco_croissant": "초코 크로아상",
    "milk_tangzhong_bread": "우유탕종식빵",
}

UPDATE_URL = "https://vul0401111.github.io/Nevu/pos-ai/version.json"
UPDATE_CHECK_SEC = 1800  # 시작 시 1회 + 30분마다
HTTP_TIMEOUT = 8
DOWNLOAD_TIMEOUT = 120

# ── 실행 로그 자동 업로드 (v1.0.6, 선택) ─────────────────────────
# ~/bakery-pos-ai/log_url.txt 에 https://… 주소를 한 줄 넣으면 켜진다. 없으면 조용히 꺼짐.
LOG_URL_FILE = os.path.join(BASE_DIR, "log_url.txt")
LOG_TIMEOUT = 3           # 업로드 요청 타임아웃(초) — 본업을 막지 않도록 짧게
LOG_HEARTBEAT_SEC = 300   # 변화가 없어도 5분마다 현재 상태를 올림
LOG_DEBOUNCE_SEC = 0.25   # 연속 이벤트는 잠깐 묶어서 한 번에 올림
LOG_TAIL_MAX = 20         # tail_lines 에 담는 최근 콘솔 로그 줄 수
LOG_EVENTS_MAX = 20       # events 에 담는 최근 이벤트 수
LOG_ERROR_DEDUPE_SEC = 15  # 같은 오류가 반복될 때 업로드 폭주 방지

# ── 빵 사진 자동 업로드 (v1.0.8, 선택) ───────────────────────────
# ~/bakery-pos-ai/log_url.txt 의 형제 경로(.../posPhotos)를 자동 파생해 쓴다.
# ~/bakery-pos-ai/photo_url.txt 가 있으면 그 주소를 우선한다. 둘 다 없으면 조용히 꺼짐.
PHOTO_URL_FILE = os.path.join(BASE_DIR, "photo_url.txt")
PHOTO_STATE_FILE = os.path.join(BASE_DIR, "uploaded_photos.json")
PHOTO_PREFIX = "posPhotos"      # 사진 컬렉션 경로 이름(비공개 설정 파일에서 파생되는 형제 경로)
PHOTO_MAX_EDGE = 960            # 올릴 JPEG 의 긴 변 최대 길이(px)
PHOTO_JPEG_QUALITY = 75         # JPEG 품질
PHOTO_ORIGINAL_MAX_BYTES = 200 * 1024  # 리사이즈 실패 시 원본 그대로 올려도 되는 최대 크기
PHOTO_UPLOAD_TIMEOUT = 5        # 사진 PUT 타임아웃(초)
PHOTO_BACKFILL_MAX = 50         # 기동 시 백필하는 기존 사진 최대 장수
PHOTO_BACKFILL_INTERVAL_SEC = 1.5  # 백필 사진 사이 간격(초) — 1~2초 사이
PHOTO_RETRY_DELAY_SEC = 5.0     # 실시간 업로드 실패 시 재시도 전 대기(초) × 시도 횟수
PHOTO_MAX_ATTEMPTS = 3          # 업로드 최대 시도 횟수
# ── 업로드 성공 후 원본 자동 삭제 (v1.0.10) ──────────────────────
DELETE_AFTER_UPLOAD = True       # False 면 업로드해도 원본을 절대 지우지 않음 (--no-delete-after-upload)
DELETE_OK_STATUSES = ("200", "204")  # 이 응답 코드로 확정 성공했을 때만 삭제
# 기동 백필(backfill) 사진은 이 경로(마지막 두 폴더 이름) 바로 아래일 때만 삭제한다
DELETE_BACKFILL_DIR_TAILS = (("DCIM", "Camera"),)

USAGE = """사용법:
  python ~/bakery-pos-ai/pos_yolo.py                    평소 실행 (사진 감시 + 자동 업데이트)
  python ~/bakery-pos-ai/pos_yolo.py --check-only       업데이트 상태만 확인 (파일 변경 없음)
  python ~/bakery-pos-ai/pos_yolo.py --update-now       업데이트를 지금 적용하고 종료
  python ~/bakery-pos-ai/pos_yolo.py --upload-photos-now  쌓인 빵 사진을 지금 올리고 종료
  python ~/bakery-pos-ai/pos_yolo.py --no-delete-after-upload  업로드해도 원본을 지우지 않음
  python ~/bakery-pos-ai/pos_yolo.py --webhook-mode legacy   /tap 없이 기존 /reset·/{빵이름} 만 사용
  python ~/bakery-pos-ai/pos_yolo.py --version          버전 출력
"""

# ── 실행 로그 자동 업로드 (v1.0.6) ───────────────────────────────
# 콘솔로 찍히는 print 줄을 최근 몇 줄까지 모아 tail_lines 로 올린다.
_BUILTIN_PRINT = print
_LOG_TAIL = collections.deque(maxlen=60)
_LOG_LOCK = threading.Condition(threading.RLock())
_LOG_EVENTS = collections.deque(maxlen=LOG_EVENTS_MAX)
_LOG_STATE = {
    "dirty": False,
    "uploading": False,
    "updated_at": "",
    "event": "",
    "watch_dirs": [],
    "last_image": "",
    "last_result": {},
    "last_result_en": {},
    "webhook": None,
    "error": "",
    "error_t": 0.0,
    "next_heartbeat": None,
    "last_upload_at": "",
    "last_upload_status": "",
}
_LOG_THREAD = None
_LOG_STOP = False
_LAST_REMOTE_VERSION = {}


def print(*args, **kwargs):  # noqa: A001 — 콘솔 출력은 그대로, tail_lines 에도 남김
    try:
        line = " ".join(str(a) for a in args)
        for part in (line.splitlines() or [""]):
            _LOG_TAIL.append(part[:300])
    except Exception:
        pass
    _BUILTIN_PRINT(*args, **kwargs)


def _now_kst():
    kst = datetime.timezone(datetime.timedelta(hours=9))
    return datetime.datetime.now(kst).isoformat(timespec="seconds")


def read_log_url(path=None):
    """log_url.txt 에서 업로드 주소를 읽는다. 없거나 http(s) 주소가 아니면 ''."""
    path = path or LOG_URL_FILE
    try:
        with open(path, "r", encoding="utf-8") as f:
            for line in f:
                s = line.strip()
                if not s or s.startswith("#"):
                    continue
                if s.startswith("https://") or s.startswith("http://"):
                    return s
                return ""
    except OSError:
        return ""
    return ""


def model_version():
    """version.json(원격 확인값 우선, 없으면 설치 폴더 파일)의 model_version."""
    mv = str((_LAST_REMOTE_VERSION or {}).get("model_version") or "").strip()
    if mv:
        return mv
    try:
        with open(os.path.join(BASE_DIR, "version.json"), "r", encoding="utf-8") as f:
            mv = str((json.load(f) or {}).get("model_version") or "").strip()
        if mv:
            return mv
    except Exception:
        pass
    return "unknown"


def watch_dir_status(watch=None, extra=None):
    """감시 폴더 목록과 지금 존재 여부 [{path, exists, readonly}]"""
    watch = WATCH if watch is None else watch
    extra = EXTRA_WATCH_DIRS if extra is None else extra
    out = []
    for d in watch_dirs(watch, extra):
        out.append({"path": d, "exists": os.path.isdir(d), "readonly": d != watch})
    return out


def _compact_webhook(wh):
    if not isinstance(wh, dict):
        return {}
    keys = ("ok", "skipped", "path", "status", "error", "sent", "total")
    return {k: wh[k] for k in keys if wh.get(k) not in (None, "")}


def _ensure_log_thread():
    global _LOG_THREAD
    if _LOG_STOP:
        return
    t = _LOG_THREAD
    if t is not None and t.is_alive():
        return
    t = threading.Thread(target=_log_worker, name="pos-log-uploader", daemon=True)
    _LOG_THREAD = t
    t.start()


def log_event(event, **fields):
    """실행 이벤트를 기록하고 백그라운드 업로드를 예약한다. 예외를 밖으로 던지지 않는다.

    log_url.txt 가 없으면 아무 것도 하지 않고 False.
    """
    try:
        if not read_log_url():
            return False
        now = _now_kst()
        with _LOG_LOCK:
            st = _LOG_STATE
            if event == "error":
                msg = str(fields.get("error") or "")
                now_m = time.monotonic()
                if msg == st.get("error") and now_m - st.get("error_t", 0.0) < LOG_ERROR_DEDUPE_SEC:
                    return False
                st["error_t"] = now_m
            st["dirty"] = True
            st["event"] = event
            st["updated_at"] = now
            detail = {}
            if "watch_dirs" in fields:
                st["watch_dirs"] = list(fields["watch_dirs"] or [])
                detail["watch_dirs"] = [
                    {"path": x.get("path"), "exists": bool(x.get("exists"))}
                    for x in st["watch_dirs"] if isinstance(x, dict)
                ]
            if "last_image" in fields:
                st["last_image"] = str(fields["last_image"] or "")
                detail["image"] = st["last_image"]
            if "last_result" in fields:
                st["last_result"] = dict(fields["last_result"] or {})
                detail["result"] = st["last_result"]
            if "last_result_en" in fields:
                st["last_result_en"] = dict(fields["last_result_en"] or {})
                detail["result_en"] = st["last_result_en"]
            if "webhook" in fields:
                st["webhook"] = fields["webhook"]
                detail["webhook"] = _compact_webhook(fields["webhook"])
            if "error" in fields:
                st["error"] = str(fields["error"] or "")
                detail["error"] = st["error"]
            rec = {"t": now, "event": event}
            rec.update(detail)
            _LOG_EVENTS.append(rec)
            st["next_heartbeat"] = time.monotonic() + LOG_HEARTBEAT_SEC
            _ensure_log_thread()
            _LOG_LOCK.notify_all()
        return True
    except Exception:
        return False


def _build_log_payload_locked():
    """_LOG_LOCK 을 잡은 채 호출한다."""
    st = _LOG_STATE
    watch = []
    for x in st.get("watch_dirs") or []:
        p = x.get("path") if isinstance(x, dict) else str(x)
        item = {"path": p, "exists": bool(p) and os.path.isdir(p)}
        if isinstance(x, dict) and "readonly" in x:
            item["readonly"] = bool(x["readonly"])
        watch.append(item)
    return {
        "script_version": VERSION,
        "model_version": model_version(),
        "updated_at": st.get("updated_at") or _now_kst(),
        "event": st.get("event") or "heartbeat",
        "watch_dirs": watch,
        "last_image": st.get("last_image") or "",
        "last_result": dict(st.get("last_result") or {}),
        "last_result_en": dict(st.get("last_result_en") or {}),
        "webhook": st.get("webhook"),
        "error": st.get("error") or "",
        "tail_lines": list(_LOG_TAIL)[-LOG_TAIL_MAX:],
        "events": list(_LOG_EVENTS)[-LOG_EVENTS_MAX:],
    }


def _upload_log(payload):
    url = read_log_url()
    if not url or requests is None:
        return False
    put = getattr(requests, "put", None)
    if put is None:
        return False
    try:
        r = put(url, json=payload, timeout=LOG_TIMEOUT)
        code = getattr(r, "status_code", None)
        ok = isinstance(code, int) and code < 400
        status = "ok" if ok else f"HTTP {code}"
    except Exception as e:
        ok = False
        status = f"fail: {type(e).__name__}: {e}"
    with _LOG_LOCK:
        _LOG_STATE["last_upload_at"] = _now_kst()
        _LOG_STATE["last_upload_status"] = status[:200]
    return ok


def _log_worker():
    while True:
        try:
            with _LOG_LOCK:
                if _LOG_STOP:
                    return
                st = _LOG_STATE
                now_m = time.monotonic()
                if not st["dirty"]:
                    nh = st.get("next_heartbeat")
                    if nh is None:
                        nh = now_m + LOG_HEARTBEAT_SEC
                        st["next_heartbeat"] = nh
                    wait_s = nh - now_m
                    if wait_s > 0:
                        _LOG_LOCK.wait(timeout=wait_s)
                        continue
                    ts = _now_kst()
                    st["event"] = "heartbeat"
                    st["updated_at"] = ts
                    _LOG_EVENTS.append({"t": ts, "event": "heartbeat"})
                    st["next_heartbeat"] = time.monotonic() + LOG_HEARTBEAT_SEC
                    st["dirty"] = True
                # 감지 직후의 webhook 결과 등 연속 이벤트를 잠깐 묶어 한 번에
                _LOG_LOCK.wait(timeout=LOG_DEBOUNCE_SEC)
                if not st["dirty"] or _LOG_STOP:
                    continue
                payload = _build_log_payload_locked()
                st["dirty"] = False
                st["uploading"] = True
            try:
                _upload_log(payload)
            finally:
                with _LOG_LOCK:
                    _LOG_STATE["uploading"] = False
                    _LOG_LOCK.notify_all()
        except Exception:
            time.sleep(0.5)


def log_flush(timeout=3.0):
    """대기 중인 로그 업로드가 끝날 때까지 최대 timeout초 기다린다(확인·테스트용)."""
    end = time.time() + max(0.0, timeout)
    while time.time() < end:
        with _LOG_LOCK:
            if _LOG_THREAD is None or (not _LOG_STATE["dirty"] and not _LOG_STATE["uploading"]):
                return True
            _LOG_LOCK.wait(timeout=0.05)
    return False


def log_stop():
    """백그라운드 로그 스레드를 멈춘다(주로 테스트 정리용)."""
    global _LOG_STOP
    with _LOG_LOCK:
        _LOG_STOP = True
        _LOG_LOCK.notify_all()


# ── 빵 사진 자동 업로드 (v1.0.8) ─────────────────────────────────
# 공개 저장소에는 DB 주소·방 코드를 넣지 않고, 태블릿의 ~/bakery-pos-ai/log_url.txt(또는
# photo_url.txt)에서만 주소를 읽어 형제 경로 .../posPhotos/<key>.json 으로 올린다.
_PHOTO_LOCK = threading.Condition(threading.RLock())
_PHOTO_STATE = {
    "loaded": False,
    "path": "",
    "photos": {},      # sha1 앞 12자 → {filename, size, mtime, mtime_ns, sha1, key, ts, source}
    "file_keys": set(),  # "파일명|크기|mtime_ns" — 이미 올렸거나 같은 내용이 이미 올라간 파일
}
_PHOTO_LIVE = collections.deque()      # 추론 직후 생긴 사진(바로 올림)
_PHOTO_BACKFILL = collections.deque()  # 기동 시 쌓인 사진(1.5초 간격으로 천천히)
_PHOTO_RETRY = []                       # [(not_before_monotonic, task)]
_PHOTO_QUEUED = set()                   # 대기열에 있는 file_key
_PHOTO_THREAD = None
_PHOTO_STOP = False
_PHOTO_LAST_BACKFILL_AT = 0.0
_PHOTO_STATS = {
    "active": 0,
    "uploaded": 0,
    "failed": 0,
    "skipped": 0,
    "last_key": "",
    "last_error": "",
    "last_upload_at": "",
    "last_status": "",
    "deleted": 0,
}


def _read_url_file(path):
    """한 줄짜리 주소 파일에서 http(s) 주소를 읽는다. 없거나 형식이 아니면 ''."""
    try:
        with open(path, "r", encoding="utf-8") as f:
            for line in f:
                s = line.strip()
                if not s or s.startswith("#"):
                    continue
                if s.startswith("https://") or s.startswith("http://"):
                    return s
                return ""
    except OSError:
        return ""
    return ""


def derive_photo_base(log_url):
    """log_url(…/xx.json?print=silent) → 형제 사진 컬렉션 주소(…/posPhotos?print=silent)."""
    if not log_url:
        return ""
    try:
        parts = urlsplit(str(log_url).strip())
    except Exception:
        return ""
    if parts.scheme not in ("http", "https") or not parts.netloc:
        return ""
    path = parts.path or ""
    low = path.lower()
    if low.endswith("/" + PHOTO_PREFIX.lower()):
        new_path = path
    elif low.endswith(".json"):
        new_path = path.rsplit("/", 1)[0] + "/" + PHOTO_PREFIX
    else:
        new_path = path.rstrip("/") + "/" + PHOTO_PREFIX
    return urlunsplit((parts.scheme, parts.netloc, new_path, parts.query, ""))


def _normalize_photo_base(url):
    """photo_url.txt 값 → posPhotos 컬렉션 기준 주소(…/posPhotos, …/posPhotos.json, …/posPhotos/ 허용)."""
    try:
        parts = urlsplit(str(url).strip())
    except Exception:
        return ""
    if parts.scheme not in ("http", "https") or not parts.netloc:
        return ""
    path = (parts.path or "").rstrip("/")
    seg = path.rsplit("/", 1)[-1]
    if seg.lower() == (PHOTO_PREFIX + ".json").lower():
        path = path[: -len(seg)] + PHOTO_PREFIX
    return urlunsplit((parts.scheme, parts.netloc, path, parts.query, ""))


def _photo_url_allowed(base):
    """사진은 …/posPhotos 컬렉션에만 올린다 — 근태 data·알림 meta 같은 다른 경로는 절대 건드리지 않는다."""
    if not base:
        return False
    try:
        parts = urlsplit(base)
    except Exception:
        return False
    if parts.scheme not in ("http", "https") or not parts.netloc:
        return False
    seg = (parts.path or "").rstrip("/").rsplit("/", 1)[-1]
    return seg == PHOTO_PREFIX


def photo_base_url():
    """사진 업로드 기준 주소. photo_url.txt 우선, 없으면 log_url.txt 의 형제 posPhotos. 없으면 ''."""
    try:
        override = _read_url_file(PHOTO_URL_FILE)
    except Exception:
        override = ""
    if override:
        base = _normalize_photo_base(override)
        return base if _photo_url_allowed(base) else ""
    return derive_photo_base(read_log_url())


def photo_doc_url(key, base=None):
    """…/posPhotos/<key>.json?print=silent (쿼리·print=silent 유지)."""
    base = photo_base_url() if base is None else base
    if not base or not key:
        return ""
    parts = urlsplit(base)
    path = parts.path.rstrip("/") + "/" + quote(str(key), safe="") + ".json"
    return urlunsplit((parts.scheme, parts.netloc, path, parts.query, ""))


def _photo_file_key(name, size, mtime_ns):
    try:
        return f"{name}|{int(size)}|{int(mtime_ns)}"
    except (TypeError, ValueError):
        return ""


def _file_sha1_12(path):
    """파일 내용 sha1 앞 12자 — 같은 사진(이름만 다른 중복)을 걸러내는 식별자."""
    h = hashlib.sha1()
    try:
        with open(path, "rb") as f:
            for chunk in iter(lambda: f.read(256 * 1024), b""):
                h.update(chunk)
    except OSError:
        return ""
    return h.hexdigest()[:12]


def _load_photo_state(force=False):
    """uploaded_photos.json 로드(같은 경로면 한 번만). _PHOTO_LOCK 안에서 불러도 된다(RLock)."""
    path = PHOTO_STATE_FILE
    with _PHOTO_LOCK:
        if _PHOTO_STATE["loaded"] and _PHOTO_STATE["path"] == path and not force:
            return _PHOTO_STATE
        photos = {}
        try:
            with open(path, "r", encoding="utf-8") as f:
                data = json.load(f) or {}
            raw = data.get("photos") if isinstance(data, dict) else None
            if isinstance(raw, dict):
                for k, v in raw.items():
                    if k and isinstance(v, dict):
                        photos[str(k)] = dict(v)
        except (OSError, ValueError, AttributeError):
            photos = {}
        file_keys = set()
        for entry in photos.values():
            fk = _photo_file_key(entry.get("filename"), entry.get("size"), entry.get("mtime_ns"))
            if fk:
                file_keys.add(fk)
        _PHOTO_STATE["loaded"] = True
        _PHOTO_STATE["path"] = path
        _PHOTO_STATE["photos"] = photos
        _PHOTO_STATE["file_keys"] = file_keys
        return _PHOTO_STATE


def _save_photo_state():
    """uploaded_photos.json 원자적 저장(tmp → os.replace)."""
    with _PHOTO_LOCK:
        photos = {k: dict(v) for k, v in _PHOTO_STATE["photos"].items()}
        path = _PHOTO_STATE["path"] or PHOTO_STATE_FILE
    payload = {
        "version": 1,
        "updated_at": _now_kst(),
        "count": len(photos),
        "photos": photos,
    }
    tmp = path + ".tmp"
    try:
        parent = os.path.dirname(path)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False, indent=1)
        os.replace(tmp, path)
        return True
    except OSError as e:
        print(f"⚠️ uploaded_photos.json 저장 실패: {e}")
        _remove_quiet(tmp)
        return False


def prepare_photo_jpeg(path, max_edge=PHOTO_MAX_EDGE, quality=PHOTO_JPEG_QUALITY):
    """사진 1장 → (jpeg_bytes, meta) 또는 None.

    긴 변 max_edge 로 줄이고 품질 quality 로 JPEG 저장. PIL/변환 실패 시 원본이
    PHOTO_ORIGINAL_MAX_BYTES 이하면 원본 그대로 돌려준다.
    """
    try:
        _ensure_vision_deps()
        with Image.open(path) as im:
            im.load()
            w, h = im.size
            scale = min(1.0, float(max_edge) / float(max(w, h) or 1))
            nw, nh = max(1, int(round(w * scale))), max(1, int(round(h * scale)))
            rgb = im.convert("RGB")
            if (nw, nh) != (w, h):
                try:
                    resample = Image.Resampling.LANCZOS
                except AttributeError:
                    resample = Image.LANCZOS
                rgb = rgb.resize((nw, nh), resample)
            buf = io.BytesIO()
            rgb.save(buf, format="JPEG", quality=int(quality), optimize=True)
            data = buf.getvalue()
            meta = {
                "width": nw,
                "height": nh,
                "resized": (nw, nh) != (w, h),
                "orig_width": w,
                "orig_height": h,
                "mime": "image/jpeg",
            }
            return data, meta
    except Exception:
        pass
    # PIL/리사이즈 실패 → 원본이 작으면 그대로 올린다
    try:
        if os.path.getsize(path) <= PHOTO_ORIGINAL_MAX_BYTES:
            with open(path, "rb") as f:
                raw = f.read()
            ext = os.path.splitext(path)[1].lower()
            mime = {".png": "image/png", ".webp": "image/webp"}.get(ext, "image/jpeg")
            return raw, {"width": 0, "height": 0, "resized": False, "mime": mime, "original": True}
    except OSError:
        pass
    return None


def photo_key_for(mtime, sha1_12):
    """사진 파일 mtime(KST) + 내용 해시 앞 12자 → 문서 키(예: 20261226-070102_a1b2c3d4e5f6)."""
    try:
        kst = datetime.timezone(datetime.timedelta(hours=9))
        dt = datetime.datetime.fromtimestamp(float(mtime or 0), kst)
        stamp = dt.strftime("%Y%m%d-%H%M%S")
    except Exception:
        stamp = time.strftime("%Y%m%d-%H%M%S")
    return f"{stamp}_{sha1_12}"


def _build_photo_payload(task, key, jpeg, meta, sha1_12):
    """업로드 문서: 이미지(data_url) + 인식 결과 + 모델/버전/시각."""
    counts = task.get("counts") or {}
    mime = meta.get("mime") or "image/jpeg"
    data_url = "data:" + mime + ";base64," + base64.b64encode(jpeg).decode("ascii")
    return {
        "filename": task.get("filename") or "",
        "ts": _now_kst(),
        "ts_ms": int(time.time() * 1000),
        "photo_mtime": task.get("mtime"),
        "source": task.get("source") or "live",
        "counts": dict(counts),
        "counts_ko": {display_name(k): v for k, v in counts.items()},
        "confs": list(task.get("confs") or []),
        "min_conf": task.get("min_conf", CONF),
        "min_det_conf": task.get("min_det_conf"),
        "model_version": task.get("model_version") or "unknown",
        "script_version": VERSION,
        "width": meta.get("width"),
        "height": meta.get("height"),
        "image_bytes": len(jpeg),
        "sha1": sha1_12,
        "key": key,
        "data_url": data_url,
    }


def _make_photo_task(path, filename, size, mtime, mtime_ns, file_key, counts=None, details=None, source="live"):
    details = details or {}
    return {
        "path": path,
        "filename": filename,
        "size": int(size or 0),
        "mtime": mtime,
        "mtime_ns": mtime_ns,
        "file_key": file_key,
        "counts": dict(counts or {}),
        "confs": list(details.get("confs") or []),
        "min_conf": details.get("min_conf", CONF),
        "min_det_conf": details.get("min_det_conf"),
        "model_version": details.get("model_version") or model_version(),
        "source": source,
        "attempts": 0,
    }


def _put_photo_doc(url, doc):
    """사진 JSON 문서 PUT(타임아웃 5초). 반환: (성공?, 상태 문자열)."""
    if requests is None or not url:
        return False, "요청 준비 실패"
    put = getattr(requests, "put", None)
    if put is None:
        return False, "requests.put 없음"
    try:
        r = put(url, json=doc, timeout=PHOTO_UPLOAD_TIMEOUT)
        code = getattr(r, "status_code", None)
        if isinstance(code, int) and code < 400:
            return True, str(code)
        return False, f"HTTP {code}"
    except Exception as e:
        return False, f"{type(e).__name__}: {e}"


def _photo_retry_or_give_up(task, file_key, reason):
    """실패한 사진: 조용히 재시도 예약(PHOTO_MAX_ATTEMPTS 까지), 다 실패하면 기록 없이 넘어간다(다음 기동 때 재시도)."""
    attempts = int(task.get("attempts") or 0) + 1
    with _PHOTO_LOCK:
        _PHOTO_STATS["last_error"] = str(reason)[:200]
        if attempts < PHOTO_MAX_ATTEMPTS and photo_base_url():
            retry_task = dict(task)
            retry_task["attempts"] = attempts
            _PHOTO_RETRY.append((time.monotonic() + PHOTO_RETRY_DELAY_SEC * attempts, retry_task))
            _PHOTO_LOCK.notify_all()
            print(f"📷 사진 업로드 실패({attempts}/{PHOTO_MAX_ATTEMPTS}) — 잠시 뒤 재시도: {task.get('filename')} ({reason})")
            return False
        _PHOTO_QUEUED.discard(file_key)
        _PHOTO_STATS["failed"] = _PHOTO_STATS.get("failed", 0) + 1
        _PHOTO_LOCK.notify_all()
    print(f"⚠️ 사진 업로드 포기: {task.get('filename')} ({reason})")
    return False


def _photo_backfill_deletable(path):
    """기동 백필(backfill) 사진을 지워도 되는 경로인지 — /DCIM/Camera 바로 아래 직계 사진만."""
    try:
        p = os.path.normpath(str(path or ""))
    except Exception:
        return False
    if not p:
        return False
    parent = os.path.dirname(p)
    parts = [seg for seg in parent.replace("\\", "/").split("/") if seg]
    tail = tuple(parts[-2:])
    return tail in DELETE_BACKFILL_DIR_TAILS


def _photo_delete_allowed(task, path, status):
    """원본 삭제 조건: DELETE_AFTER_UPLOAD 켬 + PUT 200/204 + (live 이거나 backfill 이고 DCIM/Camera)."""
    if not DELETE_AFTER_UPLOAD or not path:
        return False
    if str(status) not in DELETE_OK_STATUSES:
        return False
    src = (task.get("source") or "live")
    if src == "live":
        return True
    if src == "backfill":
        return _photo_backfill_deletable(path)
    return False


def _delete_uploaded_original(task, path, status):
    """업로드가 확정된 사진 1장의 원본을 지운다. 이미 없으면 조용히, 실패해도 예외를 밖으로 던지지 않음."""
    if not _photo_delete_allowed(task, path, status):
        return False
    fn = os.path.basename(str(path)) or str(task.get("filename") or "")
    try:
        os.remove(path)
    except FileNotFoundError:
        return False
    except OSError as e:
        print(f"⚠️ 원본 삭제 실패(무시): {fn} ({e})")
        return False
    with _PHOTO_LOCK:
        _PHOTO_STATS["deleted"] = _PHOTO_STATS.get("deleted", 0) + 1
    print(f"🗑️ 원본 정리 완료(업로드 확인): {fn}")
    return True


def _process_photo_task(task):
    """사진 1장: 리사이즈 → JSON 문서 → PUT → uploaded_photos.json 기록 → (확정 성공 시) 원본 삭제."""
    file_key = task.get("file_key") or ""
    base = photo_base_url()
    path = task.get("path") or ""
    if not base:
        with _PHOTO_LOCK:
            _PHOTO_QUEUED.discard(file_key)
        return False
    try:
        st = os.stat(path)
    except OSError:
        st = None
    if st is None:
        return _photo_retry_or_give_up(task, file_key, "파일 없음")
    sha1_12 = _file_sha1_12(path)
    if not sha1_12:
        return _photo_retry_or_give_up(task, file_key, "파일 읽기 실패")
    # 큐에 들어간 뒤 파일이 바뀌었을 수도 있어 크기·mtime 을 최신으로 맞춘다
    file_key = _photo_file_key(task.get("filename") or os.path.basename(path), st.st_size, st.st_mtime_ns) or file_key
    task = dict(task)
    task.update({"file_key": file_key, "size": st.st_size, "mtime": st.st_mtime, "mtime_ns": st.st_mtime_ns})
    with _PHOTO_LOCK:
        _load_photo_state()
        if sha1_12 in _PHOTO_STATE["photos"]:
            # 같은 내용이 이미 올라가 있음 → 다시 보내지 않고 기록만 남김
            _PHOTO_STATE["file_keys"].add(file_key)
            _PHOTO_QUEUED.discard(file_key)
            _PHOTO_STATS["skipped"] = _PHOTO_STATS.get("skipped", 0) + 1
            _save_photo_state()
            return True
    prep = prepare_photo_jpeg(path)
    if prep is None:
        return _photo_retry_or_give_up(task, file_key, "이미지 변환 실패")
    jpeg, meta = prep
    key = photo_key_for(task.get("mtime"), sha1_12)
    doc = _build_photo_payload(task, key, jpeg, meta, sha1_12)
    url = photo_doc_url(key, base)
    ok, status = _put_photo_doc(url, doc)
    if ok:
        entry = {
            "filename": task.get("filename") or "",
            "size": int(task.get("size") or 0),
            "mtime": task.get("mtime"),
            "mtime_ns": task.get("mtime_ns"),
            "sha1": sha1_12,
            "key": key,
            "ts": doc["ts"],
            "source": task.get("source") or "live",
        }
        saved = False
        with _PHOTO_LOCK:
            _load_photo_state()
            _PHOTO_STATE["photos"][sha1_12] = entry
            _PHOTO_STATE["file_keys"].add(file_key)
            _PHOTO_QUEUED.discard(file_key)
            _PHOTO_STATS["uploaded"] = _PHOTO_STATS.get("uploaded", 0) + 1
            _PHOTO_STATS["last_key"] = key
            _PHOTO_STATS["last_error"] = ""
            _PHOTO_STATS["last_upload_at"] = doc["ts"]
            _PHOTO_STATS["last_status"] = str(status)
            saved = _save_photo_state()
        label = "기존" if (task.get("source") or "live") == "backfill" else "실시간"
        print(f"📷 사진 업로드 완료({label}): {task.get('filename')} → {len(jpeg) // 1024}KB")
        # v1.0.10: PUT 200/204 확정 성공 + 기록 저장까지 끝난 뒤에만 원본 1장 삭제
        if saved:
            try:
                _delete_uploaded_original(task, path, status)
            except Exception as e:
                print(f"⚠️ 원본 삭제 처리 오류(무시): {e}")
        return True
    return _photo_retry_or_give_up(task, file_key, f"{status}")


def queue_photo_upload(path, counts=None, details=None, source="live"):
    """추론 직후/신규 사진을 백그라운드 업로드 대기열에 넣는다(비차단). 설정 없으면 조용히 False."""
    try:
        if not photo_base_url():
            return False
        fn = os.path.basename(path)
        st = os.stat(path)
        fk = _photo_file_key(fn, st.st_size, st.st_mtime_ns)
        if not fk:
            return False
        _load_photo_state()
        details = dict(details or {})
        if not details.get("model_version"):
            details["model_version"] = model_version()
        with _PHOTO_LOCK:
            if fk in _PHOTO_STATE["file_keys"] or fk in _PHOTO_QUEUED:
                return False
            _PHOTO_QUEUED.add(fk)
            task = _make_photo_task(path, fn, st.st_size, st.st_mtime, st.st_mtime_ns, fk,
                                    counts=counts, details=details, source=source)
            if source == "backfill":
                _PHOTO_BACKFILL.append(task)
            else:
                _PHOTO_LIVE.append(task)
            _ensure_photo_thread_locked()
            _PHOTO_LOCK.notify_all()
        return True
    except Exception:
        return False


def scan_photo_candidates(watch=None, extra=None, limit=PHOTO_BACKFILL_MAX):
    """감시 폴더 전체에서 아직 업로드 안 된 사진을 최신순으로 최대 limit 장 돌려준다.

    반환 항목: (mtime_ns, mtime, size, path, filename, file_key)
    """
    watch = WATCH if watch is None else watch
    extra = EXTRA_WATCH_DIRS if extra is None else extra
    _load_photo_state()
    items = []
    for d in watch_dirs(watch, extra):
        for fn in image_files(d):
            fp = os.path.join(d, fn)
            try:
                st = os.stat(fp)
            except OSError:
                continue
            fk = _photo_file_key(fn, st.st_size, st.st_mtime_ns)
            if not fk:
                continue
            with _PHOTO_LOCK:
                if fk in _PHOTO_STATE["file_keys"] or fk in _PHOTO_QUEUED:
                    continue
            items.append((st.st_mtime_ns, st.st_mtime, st.st_size, fp, fn, fk))
    items.sort(key=lambda t: (t[0], t[1], t[3]), reverse=True)
    n = int(limit) if limit else 0
    return items[:n] if n > 0 else items


def _ensure_photo_thread_locked():
    global _PHOTO_THREAD
    if _PHOTO_STOP:
        return
    t = _PHOTO_THREAD
    if t is not None and t.is_alive():
        return
    t = threading.Thread(target=_photo_worker, name="pos-photo-uploader", daemon=True)
    _PHOTO_THREAD = t
    t.start()


def _take_photo_task_locked():
    """다음에 처리할 사진(실시간 → 재시도 → 백필 간격 지키며)을 꺼낸다. 없으면 조건 변수로 기다린다."""
    global _PHOTO_LAST_BACKFILL_AT
    while not _PHOTO_STOP:
        now = time.monotonic()
        if _PHOTO_LIVE:
            return _PHOTO_LIVE.popleft()
        due_idx = None
        for i, (nb, _t) in enumerate(_PHOTO_RETRY):
            if nb <= now:
                due_idx = i
                break
        if due_idx is not None:
            return _PHOTO_RETRY.pop(due_idx)[1]
        wait = None
        if _PHOTO_BACKFILL:
            gap = PHOTO_BACKFILL_INTERVAL_SEC - (now - _PHOTO_LAST_BACKFILL_AT)
            if gap <= 0:
                _PHOTO_LAST_BACKFILL_AT = now
                return _PHOTO_BACKFILL.popleft()
            wait = gap
        if _PHOTO_RETRY:
            rw = min(nb for nb, _t in _PHOTO_RETRY) - now
            wait = rw if wait is None else min(wait, rw)
        _PHOTO_LOCK.wait(timeout=max(0.01, wait) if wait is not None else 30.0)
    return None


def _photo_worker():
    while True:
        try:
            task = None
            with _PHOTO_LOCK:
                if _PHOTO_STOP:
                    return
                task = _take_photo_task_locked()
                if task is not None:
                    _PHOTO_STATS["active"] = _PHOTO_STATS.get("active", 0) + 1
            if task is None:
                continue
            try:
                _process_photo_task(task)
            finally:
                with _PHOTO_LOCK:
                    _PHOTO_STATS["active"] = max(0, _PHOTO_STATS.get("active", 0) - 1)
                    _PHOTO_LOCK.notify_all()
        except Exception:
            time.sleep(0.2)


def start_photo_uploader(backfill=True, watch=None, extra=None, limit=PHOTO_BACKFILL_MAX):
    """사진 업로드 백그라운드 스레드 시작 + 기존 사진 백필 예약.

    반환: 백필로 예약한 장수, 업로드 설정(주소)이 없으면 -1.
    """
    if not photo_base_url():
        return -1
    _load_photo_state()
    n = 0
    if backfill:
        for _mns, _mt, _sz, fp, _fn, _fk in scan_photo_candidates(watch, extra, limit):
            if queue_photo_upload(fp, counts=None, details=None, source="backfill"):
                n += 1
    with _PHOTO_LOCK:
        _ensure_photo_thread_locked()
        _PHOTO_LOCK.notify_all()
    return n


def photo_flush(timeout=5.0):
    """예약된 사진 업로드(대기·재시도·처리중)가 모두 끝날 때까지 최대 timeout 초 기다린다."""
    end = time.time() + max(0.0, timeout)
    while time.time() < end:
        with _PHOTO_LOCK:
            if (not _PHOTO_LIVE and not _PHOTO_BACKFILL and not _PHOTO_RETRY
                    and not _PHOTO_STATS.get("active")):
                return True
            _PHOTO_LOCK.wait(timeout=0.05)
    return False


def photo_stop(timeout=2.0):
    """사진 업로드 백그라운드 스레드를 멈춘다(주로 테스트 정리용)."""
    global _PHOTO_STOP, _PHOTO_THREAD
    with _PHOTO_LOCK:
        _PHOTO_STOP = True
        _PHOTO_LOCK.notify_all()
    t = _PHOTO_THREAD
    if t is not None and t.is_alive():
        t.join(timeout=timeout)


def upload_photos_now(watch=None, extra=None, limit=PHOTO_BACKFILL_MAX):
    """--upload-photos-now: 감시 폴더의 미업로드 사진을 최신순 최대 limit 장 올리고 끝낸다(모델 불필요).

    반환: 모두 성공(또는 올릴 것 없음/설정 없음)이면 True.
    """
    base = photo_base_url()
    if not base:
        print("ℹ️ 사진 업로드 주소가 없어요 (log_url.txt 또는 photo_url.txt) — 건너뜀")
        return True
    _load_photo_state()
    cands = scan_photo_candidates(watch, extra, limit)
    if not cands:
        print("✓ 업로드할 새 사진이 없어요")
        return True
    ok_all = True
    done = 0
    for idx, (mtime_ns, mtime, size, fp, fn, fk) in enumerate(cands):
        if idx:
            time.sleep(PHOTO_BACKFILL_INTERVAL_SEC)
        with _PHOTO_LOCK:
            if fk in _PHOTO_STATE["file_keys"] or fk in _PHOTO_QUEUED:
                continue
            _PHOTO_QUEUED.add(fk)
            task = _make_photo_task(fp, fn, size, mtime, mtime_ns, fk, counts=None, details=None, source="backfill")
        if _process_photo_task(task):
            done += 1
        else:
            ok_all = False
    print(f"📷 사진 업로드 {done}/{len(cands)}장 완료")
    return ok_all


np = None
Image = None


def _ensure_vision_deps():
    global np, Image
    if np is not None and Image is not None:
        return
    try:
        import numpy as _np
        from PIL import Image as _Image
    except Exception as e:  # pragma: no cover
        raise RuntimeError(
            "numpy/Pillow가 필요해요. Termux에서: pkg install -y python-numpy python-pillow"
        ) from e
    np, Image = _np, _Image


# ── 유틸 ───────────────────────────────────────────────────────
def sha256_file(path):
    """파일의 SHA-256 hex digest. 파일이 없거나 읽을 수 없으면 '' 반환."""
    if not path or not os.path.isfile(path):
        return ""
    h = hashlib.sha256()
    try:
        with open(path, "rb") as f:
            for chunk in iter(lambda: f.read(1024 * 1024), b""):
                h.update(chunk)
    except OSError as e:
        print(f"⚠️ 파일 읽기 실패: {path} ({e})")
        return ""
    return h.hexdigest()


def _remove_quiet(path):
    try:
        if os.path.exists(path):
            os.remove(path)
    except OSError:
        pass


def parse_names(raw):
    """ONNX 메타데이터의 names(dict 문자열 또는 list 문자열)를 {id: 이름}으로 변환."""
    if raw is None or raw == "":
        return {}
    val = raw
    if isinstance(raw, (str, bytes)):
        try:
            val = ast.literal_eval(raw if isinstance(raw, str) else raw.decode("utf-8", "replace"))
        except (ValueError, SyntaxError):
            try:
                val = json.loads(raw)
            except Exception:
                return {}
    names = {}
    if isinstance(val, dict):
        for k, v in val.items():
            try:
                names[int(k)] = str(v)
            except (TypeError, ValueError):
                continue
    elif isinstance(val, (list, tuple)):
        for i, v in enumerate(val):
            names[i] = str(v)
    return names


def resolve_model_path():
    """~/bakery-pos-ai/best.onnx 우선, 없으면 기존 ~/best.onnx 사용."""
    target = os.path.join(BASE_DIR, "best.onnx")
    if os.path.isfile(target):
        return target
    if os.path.isfile(HOME_MODEL):
        return HOME_MODEL
    return target


# ── 감시 폴더 스캔 ──────────────────────────────────────────────
_READ_WARNED = set()


def watch_dirs(watch=WATCH, extra=EXTRA_WATCH_DIRS):
    """감시 대상 폴더 목록: WATCH 먼저, 그다음 EXTRA (중복 제거)."""
    dirs = [watch]
    for d in extra or ():
        if d and d not in dirs:
            dirs.append(d)
    return dirs


def image_files(directory):
    """directory의 직속 이미지 파일명 목록(정렬). 없으면 조용히 빈 목록.

    하위 폴더는 재귀 스캔하지 않는다.
    """
    try:
        names = []
        with os.scandir(directory) as it:
            for e in it:
                if not e.name.lower().endswith(IMG_EXTS):
                    continue
                try:
                    if not e.is_file():
                        continue
                except OSError:
                    continue
                names.append(e.name)
        names.sort()
        _READ_WARNED.discard(directory)
        return names
    except (FileNotFoundError, NotADirectoryError):
        _READ_WARNED.discard(directory)
        return []
    except OSError as e:
        if directory not in _READ_WARNED:
            _READ_WARNED.add(directory)
            print(f"⚠️ 감시 폴더 읽기 실패: {directory} ({e})")
        return []


def _mtime_ns(path):
    try:
        return os.stat(path).st_mtime_ns
    except OSError:
        return None


def register_existing(seen, watch=WATCH, extra=EXTRA_WATCH_DIRS):
    """시작 시점에 모든 감시 폴더에 이미 있던 사진을 seen(path→mtime_ns)에 등록.

    Returns: 등록한 파일 수
    """
    count = 0
    for d in watch_dirs(watch, extra):
        for fn in image_files(d):
            fp = os.path.join(d, fn)
            key = _mtime_ns(fp)
            if key is None:
                continue
            seen[fp] = key
            count += 1
    return count


# ── 오래된 사진 정리 (WATCH 폴더 안에서만) ────────────────────────
def _unsee(seen, path):
    if seen is None:
        return
    if isinstance(seen, dict):
        for k in [k for k in seen if k == path]:
            seen.pop(k, None)
        return
    try:
        seen.discard(path)
    except AttributeError:
        pass


def trim_old(watch=WATCH, keep_max=KEEP_MAX, seen=None):
    """watch 폴더의 이미지 중 최신 keep_max장만 남기고 오래된 것 삭제.

    Returns: 삭제된 파일 경로 목록
    """
    removed = []
    try:
        entries = []
        with os.scandir(watch) as it:
            for e in it:
                if not e.name.lower().endswith(IMG_EXTS):
                    continue
                try:
                    if not e.is_file():
                        continue
                    st = e.stat()
                except OSError:
                    continue
                entries.append((st.st_mtime, e.name, e.path))
    except FileNotFoundError:
        return removed
    except OSError as e:
        print(f"⚠️ 오래된 사진 정리 실패(폴더 읽기): {e}")
        return removed

    if len(entries) <= keep_max:
        return removed

    entries.sort(key=lambda t: (t[0], t[1]))  # 오래된 순
    for _, _, path in entries[: len(entries) - keep_max]:
        try:
            os.remove(path)
            removed.append(path)
            _unsee(seen, path)
        except OSError as e:
            print(f"⚠️ 오래된 사진 삭제 실패: {path} ({e})")
    if removed:
        print(f"🧹 오래된 사진 {len(removed)}장 정리 (최근 {keep_max}장 유지)")
    return removed


# ── coords.json (v1.0.12) ─────────────────────────────────────
# 자동 업데이트 상태공유용. /tap·좌표가 바뀌면 _TAP_STATE 를 다시 확인하게 된다.
_LAST_COORDS_UPDATED = False
_COORDS_LOCK = threading.RLock()
_COORDS_CACHE = {"path": None, "mtime_ns": None, "data": None}
_TAP_STATE = {"supported": None, "checked_at": 0.0, "reason": ""}   # None=미확인, True=확인됨, False=미지원/실패


def _valid_coord_step(step):
    if not isinstance(step, dict):
        return False
    try:
        x = int(step.get("x"))
        y = int(step.get("y"))
        wait = int(step.get("wait_ms", 0))
    except (TypeError, ValueError):
        return False
    return x >= 0 and y >= 0 and wait >= 0


def parse_coords(data):
    """coords.json dict → {이름: [(x, y, wait_ms), ...]}. 형식이 틀리면 None."""
    if not isinstance(data, dict):
        return None
    macros = data.get("macros")
    if not isinstance(macros, dict) or not macros:
        return None
    out = {}
    for name, steps in macros.items():
        if not isinstance(name, str) or not name or not isinstance(steps, list) or not steps:
            return None
        clean = []
        for st in steps:
            if not _valid_coord_step(st):
                return None
            clean.append((int(st["x"]), int(st["y"]), int(st.get("wait_ms", 0))))
        out[name] = clean
    return out


def load_coords(path=None, force=False):
    """coords.json 을 읽어 검증 후 캐시. 없거나 깨졌으면 None (레거시로 동작)."""
    path = path or COORDS_PATH
    try:
        st = os.stat(path)
    except OSError:
        with _COORDS_LOCK:
            if _COORDS_CACHE.get("path") == path:
                _COORDS_CACHE.update({"mtime_ns": None, "data": None})
        return None
    with _COORDS_LOCK:
        if (
            not force
            and _COORDS_CACHE.get("path") == path
            and _COORDS_CACHE.get("mtime_ns") == st.st_mtime_ns
            and _COORDS_CACHE.get("data") is not None
        ):
            return _COORDS_CACHE["data"]
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
    except Exception as e:
        print(f"⚠️ coords.json 읽기 실패: {e}")
        return None
    macros = parse_coords(data)
    if macros is None:
        print("⚠️ coords.json 형식이 올바르지 않아 레거시 웹훅으로 동작합니다")
        return None
    data = dict(data)
    data["_macros"] = macros
    with _COORDS_LOCK:
        _COORDS_CACHE.update({"path": path, "mtime_ns": st.st_mtime_ns, "data": data})
    return data


def coords_macros(path=None):
    """현재 coords.json 의 {이름: [(x, y, wait_ms), ...]}. 없으면 {}."""
    data = load_coords(path) or {}
    return data.get("_macros") or {}


def check_coords_update(version, coords_path=None):
    """version.json 의 coords_version·coords_url·coords_sha256 으로 coords.json 자동 업데이트.

    SHA-256 이 정확히 맞을 때만 원자적 교체하고 즉시 리로드한다. 바뀌었으면 True.
    """
    global _LAST_COORDS_UPDATED
    _LAST_COORDS_UPDATED = False
    coords_path = coords_path or COORDS_PATH
    c_url = str(version.get("coords_url") or COORDS_URL).strip()
    c_sha = str(version.get("coords_sha256") or "").strip()
    c_ver = str(version.get("coords_version") or "").strip()
    if not c_sha:
        print("ℹ️ 좌표(coords.json) 자동 업데이트 정보 없음 — 건너뜀")
        return False
    local_sha = sha256_file(coords_path)
    if local_sha and local_sha.lower() == c_sha.lower():
        print(f"✓ 좌표 최신 (coords v{c_ver or '?'})")
        return False
    print(f"🔄 새 좌표 발견: coords v{c_ver or '?'} → coords.json")
    ok = _download_to(c_url, coords_path, c_sha, "coords.json")
    if ok:
        _LAST_COORDS_UPDATED = True
        load_coords(coords_path, force=True)   # 새 좌표 즉시 리로드
        _TAP_STATE.update({"supported": None, "checked_at": 0.0, "reason": ""})
    return ok


# ── 자동 업데이트 ───────────────────────────────────────────────
def fetch_version(url=None):
    """version.json을 읽어 dict로 반환. 실패 시 None (절대 예외를 밖으로 던지지 않음)."""
    if requests is None:
        print("⚠️ requests가 설치되어 있지 않아요: pip install requests")
        return None
    url = url or UPDATE_URL
    try:
        r = requests.get(url, timeout=HTTP_TIMEOUT, headers={"Cache-Control": "no-cache"})
        r.raise_for_status()
        data = r.json()
    except Exception as e:
        print(f"🌐 업데이트 확인 실패(인터넷 없음?) — 기존 파일로 계속 실행: {e}")
        return None
    if not isinstance(data, dict):
        print("⚠️ version.json 형식이 올바르지 않아요 — 기존 파일로 계속 실행")
        return None
    global _LAST_REMOTE_VERSION
    _LAST_REMOTE_VERSION = data
    return data


def _download_to(url, target, expected_sha, label):
    """url → <target>.tmp 다운로드, SHA-256 일치할 때만 os.replace로 원자적 교체."""
    if requests is None:
        print(f"⚠️ {label} 업데이트 실패: requests 모듈이 없어요 (pip install requests)")
        return False
    tmp = target + ".tmp"
    try:
        r = requests.get(url, timeout=DOWNLOAD_TIMEOUT, stream=True)
        r.raise_for_status()
        h = hashlib.sha256()
        parent = os.path.dirname(target)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(tmp, "wb") as f:
            for chunk in r.iter_content(1024 * 64):
                if chunk:
                    f.write(chunk)
                    h.update(chunk)
    except Exception as e:
        print(f"⚠️ {label} 다운로드 실패: {e}")
        _remove_quiet(tmp)
        return False

    got = h.hexdigest()
    if got.lower() != str(expected_sha).strip().lower():
        print(
            f"⚠️ {label} SHA-256 불일치 — 기존 파일 유지 "
            f"(받은 {got[:12]}… / 기대 {str(expected_sha)[:12]}…)"
        )
        _remove_quiet(tmp)
        return False

    try:
        os.replace(tmp, target)
    except OSError as e:
        print(f"⚠️ {label} 파일 교체 실패: {e}")
        _remove_quiet(tmp)
        return False

    print(f"✅ {label} 업데이트 완료 → {target}")
    return True


def check_and_update(version=None, script_path=None, model_path=None, coords_path=None):
    """원격 version.json과 비교해 필요한 파일을 업데이트.

    pos_yolo.py · best.onnx · coords.json 순서로 확인한다. coords.json 은 재시작 없이 바로 리로드.
    Returns: (script_updated, model_updated)   (좌표 갱신 여부는 _LAST_COORDS_UPDATED)
    """
    script_path = script_path or SCRIPT_PATH
    if version is None:
        version = fetch_version()
        if version is None:
            return False, False

    script_updated = False
    model_updated = False

    # ── 스크립트 (pos_yolo.py) ──
    s_url = str(version.get("script_url") or "").strip()
    s_sha = str(version.get("script_sha256") or "").strip()
    s_ver = str(version.get("script_version") or "").strip()
    if s_url and s_sha:
        local_sha = sha256_file(script_path)
        if local_sha and local_sha.lower() == s_sha.lower():
            print(f"✓ 스크립트 최신 (v{VERSION})")
        else:
            print(f"🔄 새 스크립트 발견: v{s_ver or '?'} (현재 v{VERSION})")
            script_updated = _download_to(s_url, script_path, s_sha, "pos_yolo.py")
    elif s_ver and s_ver != VERSION:
        print(
            f"⚠️ 원격 스크립트 v{s_ver}(현재 v{VERSION})가 있지만 "
            "script_sha256이 비어 있어 안전하게 건너뜁니다"
        )

    # ── 모델 (best.onnx) ──
    m_url = str(version.get("model_url") or "").strip()
    m_sha = str(version.get("model_sha256") or "").strip()
    m_ver = str(version.get("model_version") or "").strip()
    if m_url and m_sha:
        target_model = os.path.join(BASE_DIR, "best.onnx")
        current_model = model_path or resolve_model_path()
        local_msha = sha256_file(current_model)
        if local_msha and local_msha.lower() == m_sha.lower():
            print("✓ 모델 최신")
        else:
            print(f"🔄 새 모델 발견: v{m_ver or '?'}")
            model_updated = _download_to(m_url, target_model, m_sha, "best.onnx")
    else:
        print("ℹ️ 모델 자동 업데이트 정보 없음 (version.json의 model_url 비어 있음)")

    # ── 좌표 (coords.json) — v1.0.12 ──
    check_coords_update(version, coords_path=coords_path)

    return script_updated, model_updated


def check_report(version=None):
    """--check-only용 읽기 전용 상태 보고. 원격 확인 성공 시 True."""
    print(f"📦 로컬 스크립트: v{VERSION} ({SCRIPT_PATH})")
    vers = version if version is not None else fetch_version()
    if vers is None:
        print("❌ version.json을 불러오지 못했어요. 인터넷 연결을 확인해 주세요.")
        return False
    print(
        f"🌐 원격 version.json: script_version={vers.get('script_version') or '-'}"
        f" / updated_at={vers.get('updated_at') or '-'}"
    )

    s_sha = str(vers.get("script_sha256") or "").strip()
    local_sha = sha256_file(SCRIPT_PATH)
    if s_sha:
        if local_sha and local_sha.lower() == s_sha.lower():
            print("✅ 스크립트: 최신")
        else:
            print(
                f"🔄 스크립트: 업데이트 가능 "
                f"(로컬 {local_sha[:12] or '?'}… → 원격 {s_sha[:12]}…, "
                f"v{vers.get('script_version') or '?'})"
            )
    else:
        print("ℹ️ 스크립트: 원격 script_sha256 없음 — 비교 건너뜀")

    m_url = str(vers.get("model_url") or "").strip()
    m_sha = str(vers.get("model_sha256") or "").strip()
    m_ver = str(vers.get("model_version") or "").strip()
    model_path = resolve_model_path()
    local_msha = sha256_file(model_path)
    if local_msha:
        print(f"🧠 로컬 모델: {model_path} ({local_msha[:12]}…)")
    else:
        print(f"🧠 로컬 모델: {model_path} (파일 없음)")
    if m_url and m_sha:
        if local_msha and local_msha.lower() == m_sha.lower():
            print("✅ 모델: 최신")
        else:
            print(f"🔄 모델: 업데이트 가능 (원격 v{m_ver or '?'})")
    else:
        print("ℹ️ 모델: 원격 모델 정보 없음 (model_url 비어 있음) — 건너뜀")

    # v1.0.12: coords.json 상태 (읽기 전용)
    c_sha = str(vers.get("coords_sha256") or "").strip()
    c_ver = str(vers.get("coords_version") or "").strip()
    local_csha = sha256_file(COORDS_PATH)
    cmacros = coords_macros()
    if local_csha:
        print(f"🗺️ 로컬 좌표: {COORDS_PATH} ({local_csha[:12]}…, 매크로 {len(cmacros)}개)")
    else:
        print(f"🗺️ 로컬 좌표: {COORDS_PATH} (파일 없음)")
    if c_sha:
        if local_csha and local_csha.lower() == c_sha.lower():
            print("✅ 좌표: 최신")
        else:
            print(f"🔄 좌표: 업데이트 가능 (원격 coords v{c_ver or '?'})")
    else:
        print("ℹ️ 좌표: 원격 coords_sha256 없음 — 건너뜀")
    return True


def restart_self():
    print("♻️ 업데이트 적용을 위해 재시작합니다...")
    try:
        os.execv(sys.executable, [sys.executable] + sys.argv)
    except OSError as e:
        print(f"⚠️ 자동 재시작 실패 — Termux에서 직접 다시 실행해 주세요: {e}")
        sys.exit(1)


# ── 추론 ───────────────────────────────────────────────────────
def nms(boxes, scores, iou_thr=IOU):
    order = scores.argsort()[::-1]
    keep = []
    while order.size > 0:
        i = order[0]
        keep.append(i)
        xx1 = np.maximum(boxes[i, 0], boxes[order[1:], 0])
        yy1 = np.maximum(boxes[i, 1], boxes[order[1:], 1])
        xx2 = np.minimum(boxes[i, 2], boxes[order[1:], 2])
        yy2 = np.minimum(boxes[i, 3], boxes[order[1:], 3])
        inter = np.maximum(0, xx2 - xx1) * np.maximum(0, yy2 - yy1)
        ai = (boxes[i, 2] - boxes[i, 0]) * (boxes[i, 3] - boxes[i, 1])
        ao = (boxes[order[1:], 2] - boxes[order[1:], 0]) * (
            boxes[order[1:], 3] - boxes[order[1:], 1]
        )
        iou = inter / np.maximum(ai + ao - inter, 1e-6)
        order = order[1:][iou <= iou_thr]
    return keep


_LAST_DETECT_DETAILS = {}
_LAST_DETECT_LOCK = threading.Lock()


def detect_details(path, sess, inp_name, names):
    """사진 1장 → ({빵이름: 개수}, 소요ms, details).

    details = {"confs": [{"class": 이름, "conf": 0.912}, ...], "min_conf": CONF,
               "min_det_conf": 가장 낮은 검출 신뢰도(없으면 None), "image_width", "image_height"}
    """
    _ensure_vision_deps()
    t0 = time.time()
    im = Image.open(path).convert("RGB")
    w0, h0 = im.size
    r = min(IMGSZ / w0, IMGSZ / h0)
    nw, nh = int(w0 * r), int(h0 * r)
    canvas = Image.new("RGB", (IMGSZ, IMGSZ), (114, 114, 114))
    canvas.paste(im.resize((nw, nh)), (0, 0))
    x = np.asarray(canvas, dtype=np.float32).transpose(2, 0, 1)[None] / 255.0
    out = sess.run(None, {inp_name: x})[0][0].T  # (N, 4+C)
    cls_scores = out[:, 4:]
    cls_ids = cls_scores.argmax(axis=1)
    confs = cls_scores.max(axis=1)
    m = confs >= CONF
    details = {"confs": [], "min_conf": CONF, "min_det_conf": None,
               "image_width": int(w0), "image_height": int(h0)}
    if not m.any():
        return {}, (time.time() - t0) * 1000, details
    xywh, confs, cls_ids = out[m, :4], confs[m], cls_ids[m]
    boxes = np.stack(
        [
            xywh[:, 0] - xywh[:, 2] / 2,
            xywh[:, 1] - xywh[:, 3] / 2,
            xywh[:, 0] + xywh[:, 2] / 2,
            xywh[:, 1] + xywh[:, 3] / 2,
        ],
        axis=1,
    )
    counts = {}
    det_confs = []
    for cid in np.unique(cls_ids):
        idx = np.where(cls_ids == cid)[0]
        kept = nms(boxes[idx], confs[idx])
        name = names.get(int(cid), str(int(cid)))
        counts[name] = len(kept)
        for j in kept:
            det_confs.append({"class": name, "conf": round(float(confs[idx][j]), 3)})
    det_confs.sort(key=lambda d: (-d["conf"], d["class"]))
    details["confs"] = det_confs
    details["min_det_conf"] = min((d["conf"] for d in det_confs), default=None)
    return counts, (time.time() - t0) * 1000, details


def detect(path, sess, inp_name, names):
    """사진 1장 → ({빵이름: 개수}, 소요ms). 마지막 상세(신뢰도)는 사진 업로드용으로 보관."""
    counts, ms, details = detect_details(path, sess, inp_name, names)
    with _LAST_DETECT_LOCK:
        _LAST_DETECT_DETAILS[path] = details
        if len(_LAST_DETECT_DETAILS) > 32:
            for k in list(_LAST_DETECT_DETAILS)[:-32]:
                _LAST_DETECT_DETAILS.pop(k, None)
    return counts, ms


def load_model(model_path):
    """onnxruntime으로 best.onnx 로드 → (sess, input명, {id: 클래스이름})."""
    try:
        import onnxruntime as ort
    except Exception as e:  # pragma: no cover
        raise RuntimeError(
            f"onnxruntime을 불러오지 못했어요 ({e}). "
            "Termux에서: pkg upgrade -y && pkg install -y python-onnxruntime"
        ) from e
    sess = ort.InferenceSession(model_path, providers=["CPUExecutionProvider"])
    inp_name = sess.get_inputs()[0].name
    try:
        meta = sess.get_modelmeta().custom_metadata_map or {}
    except Exception:
        meta = {}
    names = parse_names(meta.get("names"))
    return sess, inp_name, names


# ── MacroDroid 전송 ────────────────────────────────────────────
def display_name(name):
    """콘솔 로그용 한글 빵 이름. DISPLAY_NAMES에 없으면 원래 이름 그대로."""
    return DISPLAY_NAMES.get(name, name)


def format_counts(counts):
    """{이름: 개수}를 한글 표시 이름의 dict 문자열로 바꿔 로그에 보여 준다."""
    if not counts:
        return "{}"
    return "{" + ", ".join(f"{display_name(k)!r}: {v}" for k, v in counts.items()) + "}"


def filter_ignored(counts):
    """감지 결과에서 IGNORE_CLASSES 항목을 전송 대상에서 제외.

    Returns: (전송할 counts, 제외된 {이름: 개수})
    """
    kept = {}
    ignored = {}
    for name, cnt in (counts or {}).items():
        n = max(0, int(cnt))
        if name in IGNORE_CLASSES:
            if n > 0:
                ignored[name] = n
            continue
        kept[name] = n
    return kept, ignored


def webhook_mode():
    """현재 웹훅 모드: "auto" | "tap" | "legacy"."""
    m = str(WEBHOOK_MODE or "auto").strip().lower()
    return m if m in ("auto", "tap", "legacy") else "auto"


def tap_reset_state():
    """_TAP_STATE 초기화(테스트·좌표 갱신 시)."""
    _TAP_STATE.update({"supported": None, "checked_at": 0.0, "reason": ""})


def _tap_should_try(now=None):
    """이번 주문을 /tap 으로 보낼지. 미지원/실패 확인 뒤에는 TAP_RETRY_SEC 동안 레거시만 쓴다."""
    if webhook_mode() == "legacy":
        return False
    if requests is None:
        return False
    if not coords_macros():
        return False
    now = time.monotonic() if now is None else now
    st = _TAP_STATE
    if st["supported"] is True:
        return True
    if st["supported"] is False and (now - st["checked_at"]) < TAP_RETRY_SEC:
        return False
    return True


def _tap_mark(supported, reason=""):
    _TAP_STATE.update({"supported": bool(supported), "checked_at": time.monotonic(), "reason": reason})


def _tap_response_ok(text, x, y):
    """MacroDroid /tap 응답이 이 매크로의 것인지 + 쿼리 좌표가 변수로 전달됐는지 확인.

    tap 매크로의 responseText 는 "TAPOK:{lv=tap_x},{lv=tap_y}" → 성공하면 "TAPOK:367,201".
    변수 전달이 안 되면 에코가 없거나 리터럴 그대로라 불일치 → 레거시로 폴백한다.
    """
    t = str(text or "")
    return TAP_RESPONSE_PREFIX in t and f"{x},{y}" in t


def _send_tap_sequence(counts, macro, sleep_sec=ITEM_DELAY_SEC, reset_sleep_sec=RESET_DELAY_SEC):
    """coords.json 좌표 시퀀스를 GET {macro}/tap?tap_x=X&tap_y=Y 로 하나씩 전송.

    · reset 좌표 시퀀스 → 빵마다 좌표 시퀀스(count 만큼 반복) 순서로 한 클릭씩 보낸다.
    · 각 클릭 뒤 coords.json 스텝의 wait_ms 만큼 기다린다.
    · 첫 클릭이든 중간이든 실패(HTTP 오류·타임아웃·TAPOK:x,y 불일치)하면 즉시 멈추고 None 을 돌려준다.
      호출자(send_macro)가 레거시 /reset + /{빵이름} 로 이 주문을 통째로 다시 보낸다
      (레거시 /reset 이 트레이를 비우고 다시 채우므로 부분 클릭도 되돌린다).
    Returns: True=전부 성공, None=불가/실패(레거시 폴백 필요).
    """
    macro = (macro or MACRO).rstrip("/")
    if requests is None:
        return None
    macros = coords_macros()
    if not macros:
        return None
    reset_steps = macros.get("reset")
    if not reset_steps:
        print("⚠️ coords.json 에 reset 좌표가 없어 레거시 웹훅으로 동작합니다")
        return None

    groups = []
    for name, cnt in counts.items():
        cnt = max(0, int(cnt))
        if cnt <= 0:
            continue
        target = MACRO_ALIASES.get(name, name)
        steps = macros.get(target)
        if not steps:
            print(f"⚠️ coords.json 에 '{target}' 좌표가 없어 레거시 웹훅으로 동작합니다")
            return None
        if target != name:
            print(f"🔁 MacroDroid 별칭 적용: {name} → /{target}")
        groups.append((target, display_name(name), steps, cnt))

    sess = None
    if hasattr(requests, "Session"):
        try:
            sess = requests.Session()
        except Exception:
            sess = None
    get = sess.get if sess is not None else requests.get

    total_items = sum(cnt for _, _, _, cnt in groups)
    total_taps = len(reset_steps) + sum(len(steps) * cnt for _, _, steps, cnt in groups)
    taps_done = 0
    sent_items = 0
    sent_detail = {}
    sent_paths = []
    last_req = {"path": f"/{TAP_PATH}", "status": None, "error": ""}
    try:
        seq = [("reset", "reset", reset_steps, 1)] + groups
        for target, kname, steps, cnt in seq:
            for _ in range(cnt):
                for (x, y, wait_ms) in steps:
                    wpath = f"/{TAP_PATH}?{TAP_X_PARAM}={x}&{TAP_Y_PARAM}={y}"
                    sent_paths.append(wpath)
                    try:
                        r = get(f"{macro}{wpath}", timeout=TAP_TIMEOUT)
                        status = getattr(r, "status_code", None)
                        text = getattr(r, "text", "") or ""
                    except Exception as e:
                        print(f"⚠️ /tap 전송 실패 ({taps_done}/{total_taps}회 뒤) {wpath}: {e}")
                        _tap_mark(False, f"request_error: {e}")
                        return None
                    last_req = {"path": f"/{TAP_PATH}", "status": status, "error": ""}
                    if status != 200 or not _tap_response_ok(text, x, y):
                        snippet = " ".join(str(text).split())[:60]
                        print(
                            f"⚠️ /tap 확인 실패 ({taps_done}/{total_taps}회 뒤) {wpath} → "
                            f"HTTP {status} 응답 {snippet!r}"
                        )
                        _tap_mark(False, f"bad_response: HTTP {status}")
                        return None
                    if _TAP_STATE.get("supported") is not True:
                        _tap_mark(True)
                    taps_done += 1
                    if wait_ms > 0:
                        time.sleep(wait_ms / 1000.0)
                if target == "reset":
                    # v1.0.17: /reset 직후 첫 빵 클릭이 씹히지 않도록 여유 대기 (마지막 리셋 스텝 wait_ms 위에 추가)
                    if RESET_EXTRA_TAP_WAIT_SEC > 0:
                        time.sleep(RESET_EXTRA_TAP_WAIT_SEC)
                    continue
                if target != "reset":
                    sent_items += 1
                    sent_detail[kname] = sent_detail.get(kname, 0) + 1

        summary = ", ".join(f"{k} {v}" for k, v in sent_detail.items())
        suffix = f" ({summary})" if summary else ""
        print(f"📨 MacroDroid 전송 완료(/tap): reset + {sent_items}건{suffix}")
        log_event("webhook_ok", webhook={
            "ok": True, "path": f"/{TAP_PATH}", "status": last_req["status"], "error": "",
            "sent": sent_items, "total": total_items, "paths": sent_paths, "failures": [],
        })
        return True
    finally:
        if sess is not None:
            try:
                sess.close()
            except Exception:
                pass


def send_macro(counts, macro=None, sleep_sec=ITEM_DELAY_SEC, reset_sleep_sec=RESET_DELAY_SEC):
    """감지 결과를 MacroDroid 로 전송 (v1.0.12: /tap 우선 + 레거시 자동 폴백).

    · 웹훅 모드 auto/tap + coords.json 있음 → 범용 /tap 으로 한 클릭씩 보내고 응답(TAPOK:x,y)으로 확인.
    · /tap 매크로가 아직 없거나(404 등) 응답이 다르거나 중간에 실패하면 이 주문 전체를
      기존 레거시 웹훅(/reset → /{빵이름})으로 다시 보낸다.
    · IGNORE_CLASSES에 든 빵은 전송 대상에서 빼고, 남는 빵이 없으면 /reset도 보내지 않는다.
    · 웹훅 모드 legacy 또는 coords.json 없음 → 예전과 똑같이 레거시 웹훅만 사용.
    Returns: 전송한 요청이 모두 성공했으면 True.
    """
    macro = (macro or MACRO).rstrip("/")
    if requests is None:
        return _send_macro_legacy(counts, macro, sleep_sec, reset_sleep_sec)

    counts, ignored = filter_ignored(counts)
    if ignored:
        detail = ", ".join(f"{display_name(k)} ×{v}" for k, v in ignored.items())
        print(f"⏭️ 임시 제외(오인식): {detail}")
    if not counts or sum(v for v in counts.values()) <= 0:
        print("⏭️ 전송할 빵이 없어 /reset 을 보내지 않습니다")
        log_event("webhook_ok", webhook={
            "ok": True, "skipped": True, "path": "", "status": None, "error": "",
            "sent": 0, "total": 0, "paths": [], "failures": [],
        })
        return True

    if _tap_should_try():
        res = _send_tap_sequence(counts, macro, sleep_sec, reset_sleep_sec)
        if res is not None:
            return res
        print("↩️ 레거시 웹훅으로 폴백: /reset + /{빵이름}")
    return _send_macro_legacy(counts, macro, sleep_sec, reset_sleep_sec)


def _send_macro_legacy(counts, macro=None, sleep_sec=ITEM_DELAY_SEC, reset_sleep_sec=RESET_DELAY_SEC):
    """기존 방식: GET {MACRO}/reset → reset_sleep_sec 대기 → 감지된 빵마다 GET {MACRO}/{name} → sleep_sec 대기.

    IGNORE_CLASSES에 든 빵은 전송 대상에서 빼고, 남는 빵이 없으면 /reset도 보내지 않는다.
    개별 빵 요청의 실패·타임아웃은 기록만 하고 다음 빵으로 계속 진행한다(/reset 실패만 중단).
    HTTP keep-alive를 위해 requests.Session을 쓴다(최소한의 가짜 requests 모듈은 requests.get으로 대체).
    Returns: 전송한 요청이 모두 성공(HTTP < 400)했으면 True.
    """
    macro = (macro or MACRO).rstrip("/")
    if requests is None:
        print("⚠️ MacroDroid 전송 실패: requests 모듈이 없어요 (pip install requests)")
        log_event("webhook_fail", webhook={
            "ok": False, "path": "/reset", "status": None,
            "error": "requests 모듈 없음", "sent": 0, "total": 0,
            "paths": [], "failures": [],
        })
        return False

    counts, ignored = filter_ignored(counts)
    if ignored:
        detail = ", ".join(f"{display_name(k)} ×{v}" for k, v in ignored.items())
        print(f"⏭️ 임시 제외(오인식): {detail}")
    if not counts or sum(v for v in counts.values()) <= 0:
        print("⏭️ 전송할 빵이 없어 /reset 을 보내지 않습니다")
        log_event("webhook_ok", webhook={
            "ok": True, "skipped": True, "path": "", "status": None, "error": "",
            "sent": 0, "total": 0, "paths": [], "failures": [],
        })
        return True

    sess = None
    if hasattr(requests, "Session"):
        try:
            sess = requests.Session()
        except Exception:
            sess = None
    get = sess.get if sess is not None else requests.get

    ok = True
    total_items = sum(max(0, int(cnt)) for cnt in counts.values())
    sent_items = 0
    sent_detail = {}
    sent_paths = []
    failures = []
    last_req = {"path": "", "status": None, "error": ""}
    try:
        try:
            sent_paths.append("/reset")
            r = get(f"{macro}/reset", timeout=2)
            last_req = {"path": "/reset", "status": r.status_code, "error": ""}
            if r.status_code >= 400:
                print(f"⚠️ MacroDroid /reset 응답 HTTP {r.status_code}")
                ok = False
                failures.append({"path": "/reset", "status": r.status_code, "error": ""})
        except Exception as e:
            print(f"⚠️ MacroDroid 전송 실패 (/reset): {e}")
            log_event("webhook_fail", webhook={
                "ok": False, "path": "/reset", "status": None, "error": str(e),
                "sent": 0, "total": total_items, "paths": sent_paths,
                "failures": [{"path": "/reset", "status": None, "error": str(e)}],
            })
            return False
        time.sleep(reset_sleep_sec)

        for name, cnt in counts.items():
            target = MACRO_ALIASES.get(name, name)
            if target != name:
                print(f"🔁 MacroDroid 별칭 적용: {name} → /{target}")
            kname = display_name(name)
            wpath = f"/{target}"
            for _ in range(max(0, int(cnt))):
                sent_paths.append(wpath)
                try:
                    r = get(f"{macro}/{quote(str(target), safe='')}", timeout=2)
                except Exception as e:
                    print(f"⚠️ MacroDroid 전송 실패: {kname} (/{target}): {e} — 다음 빵으로 계속")
                    ok = False
                    last_req = {"path": wpath, "status": None, "error": str(e)}
                    failures.append({"path": wpath, "bread": kname, "status": None, "error": str(e)})
                    time.sleep(sleep_sec)
                    continue
                last_req = {"path": wpath, "status": r.status_code, "error": ""}
                if r.status_code >= 400:
                    print(
                        f"⚠️ MacroDroid 전송 실패: {kname} (/{target}) → "
                        f"HTTP {r.status_code} — 다음 빵으로 계속"
                    )
                    ok = False
                    failures.append({"path": wpath, "bread": kname, "status": r.status_code, "error": ""})
                else:
                    sent_items += 1
                    sent_detail[kname] = sent_detail.get(kname, 0) + 1
                time.sleep(sleep_sec)

        summary = ", ".join(f"{k} {v}" for k, v in sent_detail.items())
        suffix = f" ({summary})" if summary else ""
        if ok:
            print(f"📨 MacroDroid 전송 완료: /reset + {sent_items}건{suffix}")
        else:
            print(f"⚠️ MacroDroid 전송 일부 실패: /reset + {sent_items}/{total_items}건 성공{suffix}")
        log_event("webhook_ok" if ok else "webhook_fail", webhook={
            "ok": ok, "path": last_req["path"], "status": last_req["status"],
            "error": last_req["error"], "sent": sent_items, "total": total_items,
            "paths": sent_paths, "failures": failures,
        })
        return ok
    finally:
        if sess is not None:
            try:
                sess.close()
            except Exception:
                pass


# ── 메인 ───────────────────────────────────────────────────────
def poll_once(
    sess,
    inp_name,
    names,
    seen,
    watch=WATCH,
    extra=EXTRA_WATCH_DIRS,
    send=None,
    detect_fn=None,
    send_fn=None,
):
    """한 바퀴: 감시 폴더 전체에서 새(또는 갱신된) 사진만 인식해 MacroDroid로 전송.

    seen은 path → mtime_ns dict. 이미 처리한 파일은 다시 보내지 않는다.
    Returns: 이번에 처리한 파일 경로 목록
    """
    if send is None:
        send = SEND_MACRO
    detect_fn = detect_fn or detect
    send_fn = send_fn or send_macro
    done = []
    for d in watch_dirs(watch, extra):
        for fn in image_files(d):
            fp = os.path.join(d, fn)
            key = _mtime_ns(fp)
            if key is None or seen.get(fp) == key:
                continue
            time.sleep(0.05)
            try:
                counts, ms = detect_fn(fp, sess, inp_name, names)
            except Exception as e:
                print(f"⚠️ 인식 실패 {fn}: {e}")
                log_event("error", error=f"인식 실패 {fn}: {e}")
                seen[fp] = key
                continue
            seen[fp] = key
            done.append(fp)
            print(f"🍞 {fn} | {ms:.0f}ms | {format_counts(counts) if counts else '빵 없음'}")
            log_event(
                "detected",
                last_image=fn,
                last_result={display_name(k): v for k, v in (counts or {}).items()},
                last_result_en=dict(counts or {}),
            )
            # v1.0.8: 추론 직후 사진 + 인식 결과를 백그라운드로 자동 업로드(주소 설정 때만)
            try:
                with _LAST_DETECT_LOCK:
                    details = _LAST_DETECT_DETAILS.get(fp)
                queue_photo_upload(fp, counts=counts, details=details, source="live")
            except Exception:
                pass
            if send and counts:
                send_fn(counts)
            print("빵 촬영 준비 중")
    return done


def main(argv=None):
    global DELETE_AFTER_UPLOAD, WEBHOOK_MODE
    args = list(sys.argv[1:] if argv is None else argv)

    if "--no-delete-after-upload" in args:
        # v1.0.10: 업로드 성공 후 원본 삭제를 끈다(기본은 켬)
        DELETE_AFTER_UPLOAD = False

    # v1.0.12: --webhook-mode legacy|tap|auto
    for i, a in enumerate(args):
        if a == "--webhook-mode" and i + 1 < len(args):
            WEBHOOK_MODE = args[i + 1].strip().lower()
        elif a.startswith("--webhook-mode="):
            WEBHOOK_MODE = a.split("=", 1)[1].strip().lower()

    if "--help" in args or "-h" in args:
        print(USAGE)
        return 0
    if "--version" in args:
        print(f"pos_yolo.py v{VERSION}")
        return 0
    if "--check-only" in args:
        return 0 if check_report() else 1
    if "--update-now" in args:
        vers = fetch_version()
        if vers is None:
            return 1
        script_upd, model_upd = check_and_update(version=vers)
        if not (script_upd or model_upd or _LAST_COORDS_UPDATED):
            print("✅ 지금 적용할 업데이트가 없어요.")
        return 0
    if "--upload-photos-now" in args:
        # v1.0.8: 모델 없이 쌓인 사진만 지금 올리고 종료 (주소 없으면 조용히 건너뜀)
        if model_version() == "unknown":
            try:
                fetch_version()  # model_version 표시용(실패해도 무시)
            except Exception:
                pass
        return 0 if upload_photos_now() else 1

    # 평소 실행: 감시 폴더 준비
    try:
        os.makedirs(WATCH, exist_ok=True)
    except OSError as e:
        print(
            f"⚠️ 감시 폴더를 만들지 못했어요: {WATCH} ({e})\n"
            "   Termux에서 termux-setup-storage 를 먼저 실행해 주세요."
        )
        log_event("error", error=f"감시 폴더 생성 실패: {WATCH} ({e})",
                  watch_dirs=watch_dir_status(WATCH, EXTRA_WATCH_DIRS))
        return 1

    # 시작 시 업데이트 확인 (실패해도 기존 파일로 계속)
    print(f"🔄 업데이트 확인 중... (v{VERSION})")
    script_upd, model_upd = check_and_update()
    if script_upd or model_upd:
        restart_self()

    model_path = resolve_model_path()
    if not os.path.isfile(model_path):
        print(
            "⚠️ best.onnx 모델 파일이 아직 없어요.\n"
            "   아래 둘 중 한 곳에 best.onnx를 넣어 주세요:\n"
            f"     · {os.path.join(BASE_DIR, 'best.onnx')}\n"
            f"     · {HOME_MODEL}\n"
            "   (version.json의 model_url이 채워지면 자동으로 내려받아요.)"
        )
        log_event("error", error="best.onnx 모델 파일 없음",
                  watch_dirs=watch_dir_status(WATCH, EXTRA_WATCH_DIRS))
        return 1

    try:
        sess, inp_name, names = load_model(model_path)
    except Exception as e:
        print(f"⚠️ 모델을 불러오지 못했어요: {model_path}\n   {e}")
        log_event("error", error=f"모델 로드 실패: {e}",
                  watch_dirs=watch_dir_status(WATCH, EXTRA_WATCH_DIRS))
        return 1
    if names:
        print(f"✅ 모델 로드 완료 ({len(names)}종): {names}")
    else:
        print(f"✅ 모델 로드 완료 (클래스 이름 메타데이터 없음): {model_path}")

    seen = {}
    existing = register_existing(seen, WATCH, EXTRA_WATCH_DIRS)
    dirs = watch_dirs(WATCH, EXTRA_WATCH_DIRS)
    active = [d for d in dirs if os.path.isdir(d)]
    missing = [d for d in dirs if d not in active]
    print(
        "👀 감시 시작 (업로드 성공 확인된 사진만 원본 정리, BakeryPOS 50장 유지): "
        + ", ".join(active)
    )
    if missing:
        print("   ↳ 없는 폴더라 건너뜀: " + ", ".join(missing))
    print(f"   기존 사진 {existing}장은 건너뜀 — 새로 들어온 사진만 인식")
    print(
        "   원본 자동 삭제: "
        + ("켬 (실시간 사진 전체 + DCIM/Camera 백필, PUT 200/204 + 기록 저장 후)"
           if DELETE_AFTER_UPLOAD else "끔 (--no-delete-after-upload)")
    )
    _cm = coords_macros()
    print(
        f"   웹훅 모드: {webhook_mode()} · "
        + (f"coords.json {len(_cm)}개 매크로 (/tap 우선, 실패 시 레거시 폴백)"
           if _cm else "coords.json 없음 → 레거시 /reset·/빵이름") 
    )
    log_event("startup", watch_dirs=watch_dir_status(WATCH, EXTRA_WATCH_DIRS))

    # v1.0.8: 쌓인 사진 백필(최신 50장, 1.5초 간격) + 신규 촬영 사진 실시간 업로드 시작
    # (log_url.txt·photo_url.txt 가 없으면 아무 것도 올리지 않고 조용히 꺼짐)
    try:
        queued = start_photo_uploader(backfill=True, watch=WATCH, extra=EXTRA_WATCH_DIRS)
        if queued >= 0:
            print(
                f"📷 사진 자동 업로드 켜짐 — 기존 사진 {queued}장 백필 예약 "
                f"(최신 {PHOTO_BACKFILL_MAX}장까지, {PHOTO_BACKFILL_INTERVAL_SEC}초 간격)"
            )
        else:
            print("📷 사진 자동 업로드 꺼짐 (log_url.txt/photo_url.txt 없음)")
    except Exception as e:
        print(f"⚠️ 사진 자동 업로드 시작 실패(무시): {e}")

    last_check = time.time()
    while True:
        try:
            if time.time() - last_check >= UPDATE_CHECK_SEC:
                last_check = time.time()
                s_upd, m_upd = check_and_update()
                if s_upd or m_upd:
                    restart_self()

            poll_once(sess, inp_name, names, seen, WATCH, EXTRA_WATCH_DIRS)
            # 오래된 사진 정리는 BakeryPOS(WATCH) 폴더에서만 — EXTRA_WATCH_DIRS 는 업로드 성공 사진만 정리
            trim_old(WATCH, KEEP_MAX, seen)
        except Exception as e:
            print(f"⚠️ 오류: {e}")
            log_event("error", error=str(e))
        time.sleep(0.1)


if __name__ == "__main__":
    sys.exit(main())
