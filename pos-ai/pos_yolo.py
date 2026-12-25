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

사용법:
  python ~/bakery-pos-ai/pos_yolo.py              # 평소 실행 (감시 + 30분마다 업데이트 확인)
  python ~/bakery-pos-ai/pos_yolo.py --check-only # 업데이트 상태만 확인 (파일 변경 없음)
  python ~/bakery-pos-ai/pos_yolo.py --update-now # 지금 업데이트 적용 (카메라 루프 없이 종료)
  python ~/bakery-pos-ai/pos_yolo.py --version
"""

import ast
import collections
import datetime
import hashlib
import json
import os
import sys
import threading
import time
import warnings
from urllib.parse import quote

# Termux(android)의 무해한 UserWarning 억제
warnings.filterwarnings("ignore", category=UserWarning)

try:
    import requests
except ImportError:  # 설치 전 --help 등은 동작하도록
    requests = None

VERSION = "1.0.7"

# ── 경로 / 설정 ────────────────────────────────────────────────
BASE_DIR = os.path.expanduser("~/bakery-pos-ai")
HOME_MODEL = os.path.expanduser("~/best.onnx")  # 기존 설치 호환용
SCRIPT_PATH = os.path.abspath(__file__)
WATCH = "/sdcard/Pictures/BakeryPOS"
KEEP_MAX = 50
# 함께 감시하지만 절대 삭제·정리하지 않는 폴더 (읽기 전용)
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
RESET_DELAY_SEC = 0.2   # /reset 뒤 MacroDroid가 초기화를 마칠 시간
ITEM_DELAY_SEC = 0.16   # 빵 클릭 1건당 간격 (원래 동작하던 스크립트와 동일)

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

USAGE = """사용법:
  python ~/bakery-pos-ai/pos_yolo.py                 평소 실행 (사진 감시 + 자동 업데이트)
  python ~/bakery-pos-ai/pos_yolo.py --check-only    업데이트 상태만 확인 (파일 변경 없음)
  python ~/bakery-pos-ai/pos_yolo.py --update-now    업데이트를 지금 적용하고 종료
  python ~/bakery-pos-ai/pos_yolo.py --version       버전 출력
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


def check_and_update(version=None, script_path=None, model_path=None):
    """원격 version.json과 비교해 필요한 파일을 업데이트.

    Returns: (script_updated, model_updated)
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


def detect(path, sess, inp_name, names):
    """사진 1장 → ({빵이름: 개수}, 소요ms)."""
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
    if not m.any():
        return {}, (time.time() - t0) * 1000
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
    for cid in np.unique(cls_ids):
        idx = np.where(cls_ids == cid)[0]
        kept = nms(boxes[idx], confs[idx])
        name = names.get(int(cid), str(int(cid)))
        counts[name] = len(kept)
    return counts, (time.time() - t0) * 1000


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


def send_macro(counts, macro=None, sleep_sec=ITEM_DELAY_SEC, reset_sleep_sec=RESET_DELAY_SEC):
    """GET {MACRO}/reset → reset_sleep_sec 대기 → 감지된 빵마다 GET {MACRO}/{name} → sleep_sec 대기.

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
            if send and counts:
                send_fn(counts)
    return done


def main(argv=None):
    args = list(sys.argv[1:] if argv is None else argv)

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
        if not (script_upd or model_upd):
            print("✅ 지금 적용할 업데이트가 없어요.")
        return 0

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
        "👀 감시 시작 (BakeryPOS 50장 유지, 나머지 삭제 안 함): "
        + ", ".join(active)
    )
    if missing:
        print("   ↳ 없는 폴더라 건너뜀: " + ", ".join(missing))
    print(f"   기존 사진 {existing}장은 건너뜀 — 새로 들어온 사진만 인식")
    log_event("startup", watch_dirs=watch_dir_status(WATCH, EXTRA_WATCH_DIRS))

    last_check = time.time()
    while True:
        try:
            if time.time() - last_check >= UPDATE_CHECK_SEC:
                last_check = time.time()
                s_upd, m_upd = check_and_update()
                if s_upd or m_upd:
                    restart_self()

            poll_once(sess, inp_name, names, seen, WATCH, EXTRA_WATCH_DIRS)
            # 오래된 사진 정리는 BakeryPOS(WATCH) 폴더에서만 — EXTRA_WATCH_DIRS는 절대 삭제 안 함
            trim_old(WATCH, KEEP_MAX, seen)
        except Exception as e:
            print(f"⚠️ 오류: {e}")
            log_event("error", error=str(e))
        time.sleep(0.1)


if __name__ == "__main__":
    sys.exit(main())
