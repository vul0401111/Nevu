#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""배민사장님 앱 자동 품절 — 공폰(Termux) 큐 감시 스크립트 (v1.0.4)

전용 Firebase 경로(매장 채팅과 무관):
  queue  : .../stores/34e94f86e2a335cb/baeminSoldout/queue.json
  status : .../stores/34e94f86e2a335cb/baeminSoldout/status.json

3초마다 queue.json을 읽어 status == "pending" 인 새 명령을 처리한다.
  명령 형식(큐의 각 항목, id를 키로 하는 맵):
    { "id": "q_...", "action": "soldout" | "unsoldout", "query": "메뉴명",
      "status": "pending", "ts": 1798... }

처리 흐름:
  1) 처리 직전 status를 "processing"으로 바꿔 중복 실행을 막는다.
  2) MacroDroid 로컬 웹훅(127.0.0.1:8080) 호출 — pos_yolo.py와 같은 방식
       GET /baemin_soldout?bm_menu=<메뉴명>    (품절)
       GET /baemin_unsoldout?bm_menu=<메뉴명>  (품절해제)
     MacroDroid가 "BAEMINOK:<메뉴명>"을 돌려주면 정상 접수.
  3) MacroDroid 화면 동작(약 14~16초)이 끝날 때까지 기다린 뒤(그 동안 status=processing)
     결과를 queue/<id>.status = "done" | "error" | "skipped" 로 갱신하고
     status.json에 heartbeat(시각·마지막 명령)를 기록한다. 다음 명령은 앞 명령이 끝난 뒤 순서대로 처리.

자동 업데이트 (v1.0.2):
  기동 시 1회 + 실행 중에는 매일 아침(KST 08:00) 이후 하루에 딱 1회만
  https://vul0401111.github.io/Nevu/baemin/version.json 을 확인해
  (마지막으로 확인한 날짜는 ~/.baemin_auto/state.json 의 lastUpdateCheckDate 에 기록)
  현재 실행 파일의 SHA-256 과 다르면 새 baemin_soldout_watch.py 를 임시 파일에 받아
  SHA-256 일치 + py_compile 문법 검증을 통과할 때만 원본을 덮어쓰고 os.execv 로 자기 재시작한다.
  검증 실패·네트워크 오류면 기존 파일 그대로 계속 실행한다(절대 죽지 않음).

안전장치:
  · 기동 시 이미 끝난 항목(done/error/skipped)은 처리하지 않는다.
  · 기동 시 5분 이상 지난 pending 항목은 "skipped"로 건너뛴다.
  · 실행 중(processing)이던 채로 서버가 재시작된 항목은 "error"로 정리한다(재실행 안 함).
  · 같은 id는 로컬 상태 파일(~/.baemin_auto/state.json)에 기록해 두 번 실행하지 않는다.
  · (v1.0.4) 메뉴명이 비어 있으면(공백만 포함) MacroDroid를 호출하지 않고 error로 기록한다.
  · (v1.0.4) 직전 MacroDroid HTTP 호출(성공·에러 모두)이 끝난 뒤 최소 COOLDOWN_SEC(5초)가
    지나기 전에는 다음 호출을 하지 않고 기다린다. 에코 불일치(특히 'BAEMINOK:' 빈 값) 뒤에도
    짧은 쿨다운(ECHO_ERROR_COOLDOWN_SEC 5초)을 유지해 연속 요청이 겹치지 않게 한다.
  · 표준 라이브러리만 사용. 외부 패키지 없음.

사용법 (Termux):
    python ~/baemin_auto/baemin_soldout_watch.py
    python ~/baemin_auto/baemin_soldout_watch.py --check         # 연결·큐 상태만 확인
    python ~/baemin_auto/baemin_soldout_watch.py --once          # 한 번만 처리하고 종료
    python ~/baemin_auto/baemin_soldout_watch.py --dry-run --once
    python ~/baemin_auto/baemin_soldout_watch.py --test-webhook 소금빵 --action soldout
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import py_compile
import signal
import socket
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone

VERSION = "1.0.4"

FIREBASE_ROOT = ("https://albatima-default-rtdb.firebaseio.com"
                 "/stores/34e94f86e2a335cb/baeminSoldout")
WEBHOOK_BASE = "http://127.0.0.1:8080"
DEFAULT_STATE = os.path.expanduser("~/.baemin_auto/state.json")

# 스크립트 자동 업데이트 (gh-pages baemin/ 폴더 · pos_yolo.py 와 같은 방식)
UPDATE_URL = "https://vul0401111.github.io/Nevu/baemin/version.json"
UPDATE_CHECK_HOUR_KST = 8    # 기동 시 1회 + 실행 중에는 매일 이 시각(KST) 이후 하루 1회만 확인
UPDATE_TIMEOUT = 10.0
MAX_SCRIPT_BYTES = 512 * 1024
DEFAULT_SCRIPT_NAME = "baemin_soldout_watch.py"

POLL_SECONDS = 3.0
STALE_PENDING_MS = 5 * 60 * 1000        # 5분 넘은 pending은 건너뜀
PROCESSING_TIMEOUT_MS = 2 * 60 * 1000   # 기동 시 남아 있던 processing 정리 기준
KEEP_QUEUE = 40                          # 큐에 남겨둘 최근 항목 수(끝난 항목만 정리)
STATE_KEEP_MS = 7 * 24 * 3600 * 1000     # 로컬 처리 기록 보관 기간
MAX_QUERY_LEN = 40
HTTP_TIMEOUT = 8.0
MACRO_WAIT_SECONDS = 16.0   # 웹훅 접수 후 MacroDroid 화면 동작(약 14.4초, v4 매크로)이 끝날 때까지 기다려 다음 명령과 겹치지 않게
COOLDOWN_SEC = 5.0          # v1.0.4: 직전 MacroDroid HTTP 호출(성공·에러 모두) 종료 뒤 최소 이 초만큼 지나야 다음 호출
ECHO_ERROR_COOLDOWN_SEC = 5.0   # v1.0.4: 에코 불일치(특히 'BAEMINOK:' 빈 값) 뒤 추가로 유지하는 짧은 쿨다운

ACTION_SOLDOUT = "soldout"
ACTION_UNSOLDOUT = "unsoldout"
ACTIONS = (ACTION_SOLDOUT, ACTION_UNSOLDOUT)
ACTION_ENDPOINTS = {ACTION_SOLDOUT: "baemin_soldout", ACTION_UNSOLDOUT: "baemin_unsoldout"}
ACTION_LABELS = {ACTION_SOLDOUT: "품절", ACTION_UNSOLDOUT: "품절해제"}
ACTION_ALIASES = {
    "soldout": ACTION_SOLDOUT, "sold_out": ACTION_SOLDOUT, "품절": ACTION_SOLDOUT,
    "unsoldout": ACTION_UNSOLDOUT, "unsold_out": ACTION_UNSOLDOUT,
    "품절해제": ACTION_UNSOLDOUT, "해제": ACTION_UNSOLDOUT,
}

STATUS_PENDING = "pending"
STATUS_PROCESSING = "processing"
STATUS_DONE = "done"
STATUS_ERROR = "error"
STATUS_SKIPPED = "skipped"
TERMINAL = (STATUS_DONE, STATUS_ERROR, STATUS_SKIPPED)

RESPONSE_PREFIX = "BAEMINOK:"
KST = timezone(timedelta(hours=9))


class FirebaseError(RuntimeError):
    pass


# ── 유틸 ────────────────────────────────────────────────────────────────────
def now_ms():
    return int(time.time() * 1000)


def iso_kst(ms):
    return datetime.fromtimestamp(ms / 1000.0, KST).isoformat(timespec="seconds")


def log(msg):
    print("[%s] %s" % (datetime.now(KST).strftime("%m-%d %H:%M:%S"), msg), flush=True)


def kst_date_str(ts=None):
    """ts(초) 를 KST 날짜 문자열 'YYYY-MM-DD' 로. ts 가 없으면 지금."""
    return datetime.fromtimestamp(time.time() if ts is None else ts, KST).strftime("%Y-%m-%d")


def should_daily_update(now_ts, last_date, hour=UPDATE_CHECK_HOUR_KST):
    """실행 중 매일 1회 자동 업데이트 확인 조건.

    KST 시각이 hour(기본 08:00) 이상이고, 마지막 확인 날짜(last_date)가 오늘(KST)이 아닐 때만 True.
    """
    dt = datetime.fromtimestamp(now_ts, KST)
    if dt.hour < hour:
        return False
    return dt.strftime("%Y-%m-%d") != (last_date or "")


def normalize_action(value):
    """'soldout'/'품절' → 'soldout', 'unsoldout'/'품절해제'/'해제' → 'unsoldout'."""
    if not isinstance(value, str):
        return None
    v = value.strip()
    return ACTION_ALIASES.get(v.lower()) or ACTION_ALIASES.get(v)


def normalize_query(value):
    """앞뒤 공백 제거 + 내부 연속 공백을 한 칸으로."""
    if not isinstance(value, str):
        return ""
    return " ".join(value.split())


def validate_command(entry):
    """큐 항목 → ((action, query), None) 또는 (None, 오류메시지)."""
    if not isinstance(entry, dict):
        return None, "명령 형식이 잘못되었습니다(객체가 아님)"
    action = normalize_action(entry.get("action"))
    if action not in ACTIONS:
        return None, "알 수 없는 action: %r (soldout|unsoldout)" % (entry.get("action"),)
    raw_q = entry.get("query")
    # v1.0.4 빈 값 가드: 메뉴명이 없거나 공백뿐이면 MacroDroid를 호출하지 않고 즉시 거부한다.
    # (빈 검색어로 체크박스를 누르면 '빵' 전체가 선택되는 사고 — 2027-01-01 14:29:44 — 를 막는다)
    if raw_q is None or (isinstance(raw_q, str) and not raw_q.strip()):
        return None, "메뉴명(query)이 비어 있습니다 — MacroDroid 호출 안 함"
    q = normalize_query(raw_q)
    if not q:
        return None, "메뉴명(query)이 비어 있습니다 — MacroDroid 호출 안 함"
    if len(q) > MAX_QUERY_LEN:
        return None, "메뉴명이 너무 깁니다(%d자, 최대 %d자)" % (len(q), MAX_QUERY_LEN)
    if any(ord(c) < 32 for c in q):
        return None, "메뉴명에 제어문자가 있습니다"
    return (action, q), None


def build_webhook_url(base, action, query):
    endpoint = ACTION_ENDPOINTS[action]
    qs = urllib.parse.urlencode({"bm_menu": query})
    return "%s/%s?%s" % (base.rstrip("/"), endpoint, qs)


def check_macro_response(text, query):
    """MacroDroid 응답 'BAEMINOK:<보낸 메뉴명>' 검증 → (ok, 메시지)."""
    body = (text or "").strip().lstrip("\ufeff")
    q = normalize_query(query)
    if not q:
        return False, "보낸 메뉴명이 비어 있어 MacroDroid 응답 에코를 확인할 수 없습니다"
    if body == RESPONSE_PREFIX + q:
        return True, ""
    if body == RESPONSE_PREFIX:
        return False, "MacroDroid 응답 에코 불일치: 'BAEMINOK:' 빈 값 (보낸 메뉴: %r)" % q
    if body.startswith(RESPONSE_PREFIX):
        return False, "MacroDroid 응답 에코 불일치: %r (보낸 메뉴: %r)" % (body[:80], q)
    return False, "MacroDroid 응답 형식이 다름: %r — 매크로·HTTP 트리거(baemin_soldout/baemin_unsoldout) 확인" % body[:120]


def http_request(method, url, payload=None, timeout=HTTP_TIMEOUT):
    """표준 라이브러리 HTTP 요청 → (status_code, body_text). 네트워크 오류는 예외로."""
    data = None
    headers = {"Accept": "application/json", "Connection": "close",
               "User-Agent": "baemin-soldout-watch/%s" % VERSION}
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        body = ""
        try:
            body = e.read().decode("utf-8", "replace")
        except Exception:
            pass
        return e.code, body


# ── 자동 업데이트 ────────────────────────────────────────────────────────────
def sha256_file(path):
    """파일 SHA-256(소문자 hex). 읽지 못하면 ""."""
    h = hashlib.sha256()
    try:
        with open(path, "rb") as f:
            for chunk in iter(lambda: f.read(65536), b""):
                h.update(chunk)
    except OSError:
        return ""
    return h.hexdigest()


def http_get_bytes(url, timeout=UPDATE_TIMEOUT, max_bytes=MAX_SCRIPT_BYTES):
    """원본 바이트로 GET → (status_code, bytes). 네트워크 오류는 예외로."""
    req = urllib.request.Request(url, headers={
        "Accept": "application/json, application/octet-stream, */*",
        "Cache-Control": "no-cache",
        "Connection": "close",
        "User-Agent": "baemin-soldout-watch/%s" % VERSION,
    })
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read(max_bytes + 1)
    except urllib.error.HTTPError as e:
        return e.code, b""


def _cache_bust(url):
    return url + ("&" if "?" in url else "?") + "t=%d" % now_ms()


def fetch_version(url=None, timeout=UPDATE_TIMEOUT):
    """원격 version.json → dict. 실패하면 None (절대 예외를 밖으로 던지지 않음)."""
    url = url or UPDATE_URL
    try:
        code, raw = http_request("GET", _cache_bust(url), timeout=timeout)
        if code != 200:
            log("🌐 업데이트 확인 실패 HTTP %d — 기존 파일로 계속 실행" % code)
            return None
        data = json.loads(raw)
    except Exception as e:
        log("🌐 업데이트 확인 실패(인터넷 없음?) — 기존 파일로 계속 실행: %s" % e)
        return None
    if not isinstance(data, dict):
        log("⚠️ version.json 형식이 올바르지 않아요 — 기존 파일로 계속 실행")
        return None
    return data


def update_script_url(version, update_url=None):
    """version.json 의 script_url 이 있으면 그것, 없으면 version.json 과 같은 폴더의 script 파일."""
    base = update_url or UPDATE_URL
    s_url = str(version.get("script_url") or "").strip()
    if s_url:
        return s_url
    folder = base.rsplit("/", 1)[0] if "/" in base else base
    name = str(version.get("script") or DEFAULT_SCRIPT_NAME).strip().lstrip("/")
    if not name or "/" in name or ".." in name:
        name = DEFAULT_SCRIPT_NAME
    return folder + "/" + name


def download_and_replace(url, target, expected_sha, timeout=UPDATE_TIMEOUT):
    """새 스크립트를 임시 파일로 받아 SHA-256 + py_compile 문법 검증을 통과할 때만 원본을 원자적 교체."""
    tmp = target + ".tmp"
    try:
        code, data = http_get_bytes(_cache_bust(url), timeout=timeout)
        if code != 200:
            log("⚠️ 스크립트 다운로드 실패 HTTP %d — 기존 파일 유지" % code)
            return False
        if not data or len(data) > MAX_SCRIPT_BYTES:
            log("⚠️ 받은 스크립트 크기가 이상해요(%d bytes) — 기존 파일 유지" % len(data))
            return False
        got = hashlib.sha256(data).hexdigest()
        if got.lower() != str(expected_sha).strip().lower():
            log("⚠️ 스크립트 SHA-256 불일치 — 기존 파일 유지 (받은 %s… / 기대 %s…)" % (
                got[:12], str(expected_sha)[:12]))
            return False
        with open(tmp, "wb") as f:
            f.write(data)
            f.flush()
            try:
                os.fsync(f.fileno())
            except OSError:
                pass
        pyc = tmp + ".pyc"
        try:
            py_compile.compile(tmp, cfile=pyc, doraise=True)
        except py_compile.PyCompileError as e:
            log("⚠️ 새 스크립트 문법 검증 실패 — 기존 파일 유지: %s" % str(e)[:200])
            return False
        finally:
            try:
                os.remove(pyc)
            except OSError:
                pass
        os.replace(tmp, target)
        return True
    except Exception as e:
        log("⚠️ 스크립트 업데이트 실패 — 기존 파일 유지: %s" % e)
        return False
    finally:
        try:
            if os.path.exists(tmp):
                os.remove(tmp)
        except OSError:
            pass


def check_and_update(version=None, script_path=None, update_url=None, timeout=UPDATE_TIMEOUT):
    """원격 version.json 과 비교해 이 스크립트를 자동 업데이트.

    Returns True if the script file was replaced (caller should restart_self()).
    네트워크 오류·검증 실패는 모두 False (기존 파일 그대로 계속 실행).
    """
    script_path = script_path or os.path.abspath(__file__)
    if version is None:
        version = fetch_version(update_url, timeout=timeout)
        if version is None:
            return False
    s_sha = str(version.get("sha256") or version.get("script_sha256") or "").strip().lower()
    s_ver = str(version.get("version") or version.get("script_version") or "").strip()
    if not s_sha:
        if s_ver and s_ver != VERSION:
            log("⚠️ 원격 스크립트 v%s(현재 v%s)가 있지만 sha256이 비어 있어 안전하게 건너뜁니다" % (s_ver, VERSION))
        return False
    local_sha = sha256_file(script_path)
    if local_sha and local_sha.lower() == s_sha:
        log("✓ 스크립트 최신 (v%s)" % VERSION)
        return False
    url = update_script_url(version, update_url)
    log("🔄 새 스크립트 발견: v%s (현재 v%s) → %s" % (s_ver or "?", VERSION, url))
    ok = download_and_replace(url, script_path, s_sha, timeout=timeout)
    if ok:
        log("✅ 스크립트 업데이트 완료 → v%s" % (s_ver or "?"))
    return ok


def restart_self():
    """새 스크립트로 자기 자신을 깔끔하게 재시작 (os.execv)."""
    log("♻️ 업데이트 적용을 위해 재시작합니다...")
    try:
        sys.stdout.flush()
        sys.stderr.flush()
    except Exception:
        pass
    try:
        os.execv(sys.executable, [sys.executable] + sys.argv)
    except Exception as e:
        log("⚠️ 자동 재시작 실패 — Termux에서 직접 다시 실행해 주세요: %s" % e)


def parse_queue(raw):
    """queue.json 응답 → {key: entry} (null/배열도 안전하게 처리)."""
    if raw is None or not str(raw).strip() or str(raw).strip() == "null":
        return {}
    data = json.loads(raw)
    if data is None:
        return {}
    if isinstance(data, list):
        out = {}
        for i, e in enumerate(data):
            if isinstance(e, dict):
                out[str(e.get("id") or i)] = e
        return out
    if isinstance(data, dict):
        return data
    return {}


def entry_ts(entry):
    try:
        return int(entry.get("ts") or 0)
    except (TypeError, ValueError):
        return 0


# ── 감시기 ─────────────────────────────────────────────────────────────────
class Watcher:
    def __init__(self, base, webhook, state_path, poll=POLL_SECONDS, dry_run=False,
                 macro_wait=MACRO_WAIT_SECONDS, update_url=UPDATE_URL,
                 update_hour_kst=UPDATE_CHECK_HOUR_KST, script_path=None,
                 cooldown=COOLDOWN_SEC, echo_error_cooldown=ECHO_ERROR_COOLDOWN_SEC):
        self.base = base.rstrip("/")
        self.webhook = webhook.rstrip("/")
        self.state_path = state_path
        self.poll = max(0.5, float(poll))
        self.dry_run = dry_run
        self.macro_wait = max(0.0, float(macro_wait))
        self.cooldown = max(0.0, float(cooldown))
        self.echo_error_cooldown = max(0.0, float(echo_error_cooldown))
        self._cooldown_until = 0.0    # time.monotonic() 기준 — 이 시각 전에는 MacroDroid를 다시 호출하지 않는다
        self._last_macro_call_end = None
        self.update_url = (update_url or "").strip()
        self.update_hour_kst = int(update_hour_kst)
        self.script_path = script_path or os.path.abspath(__file__)
        self.device = socket.gethostname() or "termux"
        self.processed = {}
        self.last_update_check_date = None   # 'YYYY-MM-DD' (KST) — 마지막으로 자동 업데이트를 확인한 날
        self.last_command = None
        self.last_error = None
        self.last_prune = 0
        self._lock_fp = None
        self._stop = False

    # ── 로컬 상태 파일 ──
    def load_state(self):
        try:
            with open(self.state_path, "r", encoding="utf-8") as f:
                d = json.load(f)
            p = d.get("processed") if isinstance(d, dict) else None
            self.processed = p if isinstance(p, dict) else {}
            ld = d.get("lastUpdateCheckDate") if isinstance(d, dict) else None
            self.last_update_check_date = ld if isinstance(ld, str) and ld.strip() else None
        except FileNotFoundError:
            self.processed = {}
            self.last_update_check_date = None
        except Exception as e:
            log("⚠️ 상태 파일 읽기 실패(새로 시작): %s" % e)
            self.processed = {}
            self.last_update_check_date = None

    def save_state(self):
        try:
            os.makedirs(os.path.dirname(os.path.abspath(self.state_path)), exist_ok=True)
            cutoff = now_ms() - STATE_KEEP_MS
            items = [(k, v) for k, v in self.processed.items()
                     if isinstance(v, dict) and int(v.get("at") or 0) >= cutoff]
            items.sort(key=lambda kv: int(kv[1].get("at") or 0))
            if len(items) > 500:
                items = items[-500:]
            self.processed = dict(items)
            tmp = self.state_path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump({"updatedAt": now_ms(), "processed": self.processed,
                           "lastUpdateCheckDate": self.last_update_check_date}, f, ensure_ascii=False)
            os.replace(tmp, self.state_path)
        except Exception as e:
            log("⚠️ 상태 파일 저장 실패: %s" % e)

    def mark_processed(self, key, status, note=""):
        self.processed[key] = {"status": status, "at": now_ms(), "note": (note or "")[:120]}
        self.save_state()

    def mark_update_checked(self, now_ts=None):
        """오늘(KST) 날짜를 마지막 업데이트 확인 날짜로 기록해 하루 1회 이상 확인하지 않게 한다."""
        self.last_update_check_date = kst_date_str(now_ts)
        self.save_state()

    def acquire_lock(self):
        """같은 스크립트가 두 번 실행되지 않게 파일 잠금."""
        try:
            os.makedirs(os.path.dirname(os.path.abspath(self.state_path)), exist_ok=True)
            self._lock_fp = open(self.state_path + ".lock", "w")
            try:
                import fcntl
                fcntl.flock(self._lock_fp.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            except ImportError:
                pass
            return True
        except (BlockingIOError, OSError):
            return False

    # ── Firebase REST ──
    def fb(self, method, path, payload=None, timeout=HTTP_TIMEOUT):
        url = "%s/%s.json" % (self.base, path)
        return http_request(method, url, payload, timeout)

    def fetch_queue(self):
        code, raw = self.fb("GET", "queue")
        if code != 200:
            hint = " (Firebase 권한 오류 — 규칙 확인 필요)" if code in (401, 403) else ""
            raise FirebaseError("queue GET HTTP %d%s: %s" % (code, hint, raw[:120]))
        return parse_queue(raw)

    def patch_queue(self, key, patch):
        code, raw = self.fb("PATCH", "queue/%s" % key, patch)
        if code != 200:
            raise FirebaseError("queue/%s PATCH HTTP %d: %s" % (key, code, raw[:120]))
        return code, raw

    def delete_queue(self, key):
        code, raw = self.fb("DELETE", "queue/%s" % key)
        if code != 200:
            raise FirebaseError("queue/%s DELETE HTTP %d: %s" % (key, code, raw[:120]))
        return True

    def write_status(self, queue=None, extra=None):
        t = now_ms()
        st = {
            "heartbeat": t,
            "at": iso_kst(t),
            "device": self.device,
            "pid": os.getpid(),
            "version": VERSION,
            "script_version": VERSION,
            "dryRun": bool(self.dry_run),
            "lastCommand": self.last_command,
            "lastError": self.last_error,
            "lastUpdateCheckDate": self.last_update_check_date,
            "cooldownSec": self.cooldown,
            "echoErrorCooldownSec": self.echo_error_cooldown,
        }
        if queue is not None:
            st["queueCount"] = len(queue)
            st["pendingCount"] = sum(1 for e in queue.values()
                                     if isinstance(e, dict) and e.get("status") == STATUS_PENDING)
        if extra:
            st.update(extra)
        try:
            code, raw = self.fb("PATCH", "status", st)
            if code != 200:
                log("⚠️ status 기록 실패 HTTP %d: %s" % (code, raw[:120]))
                return False
            return True
        except Exception as e:
            log("⚠️ status 기록 실패: %s" % e)
            return False

    # ── 명령 처리 ──
    def finalize(self, key, entry, status, note, action=None, query=None):
        t = now_ms()
        patch = {"status": status, "finishedAt": t, "note": note or ""}
        if action:
            patch["resultAction"] = action
        if query:
            patch["resultQuery"] = query
        self.last_command = {
            "id": key,
            "action": action or (entry.get("action") if isinstance(entry, dict) else None),
            "query": query or (entry.get("query") if isinstance(entry, dict) else None),
            "status": status,
            "note": note or "",
            "ts": entry_ts(entry) if isinstance(entry, dict) else 0,
            "finishedAt": t,
        }
        if status == STATUS_ERROR:
            self.last_error = {"id": key, "at": t, "message": (note or "")[:200]}
            log("❌ [%s] error: %s" % (key, note))
        elif status == STATUS_SKIPPED:
            log("⏭ [%s] skipped: %s" % (key, note))
        else:
            log("✅ [%s] done: %s" % (key, note))
        self.mark_processed(key, status, note)
        try:
            self.patch_queue(key, patch)
        except Exception as e:
            log("⚠️ queue 상태 기록 실패 [%s]: %s" % (key, e))

    def process(self, key, entry):
        cmd, err = validate_command(entry)
        try:
            self.patch_queue(key, {"status": STATUS_PROCESSING, "startedAt": now_ms(), "worker": self.device})
        except Exception as e:
            log("⚠️ processing 표시 실패 [%s]: %s — 다음 주기에 다시 시도" % (key, e))
            return

        if err:
            self.finalize(key, entry, STATUS_ERROR, err)
            return

        action, query = cmd
        if self.dry_run:
            self.finalize(key, entry, STATUS_DONE, "(dry-run) MacroDroid 호출 생략", action=action, query=query)
            return

        # v1.0.4 쿨다운: 직전 MacroDroid HTTP 호출(성공·에러 모두)이 끝난 뒤 최소 cooldown 초를 기다린다.
        self.wait_cooldown()
        url = build_webhook_url(self.webhook, action, query)
        log("▶ %s '%s' → %s" % (ACTION_LABELS[action], query, url))
        try:
            code, body = http_request("GET", url, timeout=HTTP_TIMEOUT)
        except Exception as e:
            self.note_macro_call_end()
            self.finalize(key, entry, STATUS_ERROR,
                          "MacroDroid 연결 실패: %s — MacroDroid 앱 실행·접근성·HTTP 서버(8080) 확인" % e,
                          action=action, query=query)
            return
        self.note_macro_call_end()

        if code != 200:
            self.finalize(key, entry, STATUS_ERROR,
                          "MacroDroid HTTP %d 응답: %r" % (code, body[:120]), action=action, query=query)
            return

        ok, msg = check_macro_response(body, query)
        if not ok:
            # 에코 불일치(특히 'BAEMINOK:' 빈 값) 뒤에는 짧은 쿨다운을 한 번 더 보장한다.
            self.note_echo_mismatch()
            self.finalize(key, entry, STATUS_ERROR, msg, action=action, query=query)
            return

        # MacroDroid가 "BAEMINOK:<메뉴명>"으로 접수 확인 → 화면 조작이 끝날 시간(약 7초)을 기다린 뒤 완료 처리.
        # 이 동안 status는 processing(패널: 실행 중)이고, 다음 명령은 끝난 뒤에 순서대로 처리된다.
        waited = self._sleep(self.macro_wait)
        self.finalize(key, entry, STATUS_DONE,
                      "MacroDroid 실행 완료 (%s, %.1f초 동작)" % (ACTION_LABELS[action], waited),
                      action=action, query=query)

    def note_macro_call_end(self):
        """MacroDroid HTTP 호출(성공·에러 모두) 종료 시각 기록 + 기본 쿨다운 설정."""
        now = time.monotonic()
        self._last_macro_call_end = now
        self._cooldown_until = max(self._cooldown_until, now + self.cooldown)

    def note_echo_mismatch(self):
        """에코 불일치(빈 'BAEMINOK:' 포함) 뒤 추가 짧은 쿨다운을 보장한다."""
        now = time.monotonic()
        self._cooldown_until = max(self._cooldown_until, now + self.echo_error_cooldown)

    def wait_cooldown(self):
        """다음 MacroDroid 호출 전 쿨다운이 남아 있으면 기다린다. 실제로 기다린 초를 돌려준다."""
        remaining = self._cooldown_until - time.monotonic()
        if remaining <= 0:
            return 0.0
        waited = self._sleep(remaining)
        if waited > 0:
            log("⏳ 연속 요청 충돌 방지 쿨다운 %.1f초 대기" % waited)
        return waited

    def _sleep(self, seconds):
        """0.25초 단위로 나눠 자며(_stop 확인 가능) 실제로 잔 시간을 돌려준다."""
        t0 = time.time()
        end = t0 + seconds
        while not self._stop and time.time() < end:
            time.sleep(min(0.25, max(0.0, end - time.time())))
        return time.time() - t0

    # ── 시작 정리 / 주기 처리 ──
    def startup_filter(self):
        """기동 시: 오래된 pending은 skipped, 중단된 processing은 error로 정리."""
        queue = self.fetch_queue()
        t = now_ms()
        n_skip = 0
        for key, e in list(queue.items()):
            if not isinstance(e, dict):
                continue
            st = e.get("status")
            ts = entry_ts(e)
            if st == STATUS_PENDING:
                if ts <= 0 or t - ts > STALE_PENDING_MS:
                    self.finalize(key, e, STATUS_SKIPPED,
                                  "서버 시작 시 5분 이상 지난 대기 명령이라 건너뜀")
                    n_skip += 1
            elif st == STATUS_PROCESSING:
                started = int(e.get("startedAt") or ts or 0)
                if started <= 0 or t - started > PROCESSING_TIMEOUT_MS:
                    self.finalize(key, e, STATUS_ERROR,
                                  "실행 도중 서버가 재시작되어 결과를 확인하지 못했습니다")
                    n_skip += 1
            elif st in TERMINAL:
                if key not in self.processed:
                    self.mark_processed(key, st)
        return n_skip

    def prune_queue(self, queue, force=False):
        """끝난 항목이 많으면 오래된 것부터 정리해 큐 크기를 KEEP_QUEUE 근처로 유지."""
        t = now_ms()
        if not force and t - self.last_prune < 60 * 1000:
            return
        self.last_prune = t
        finished = [(entry_ts(e), k) for k, e in queue.items()
                    if isinstance(e, dict) and e.get("status") in TERMINAL]
        if len(queue) <= KEEP_QUEUE or not finished:
            return
        finished.sort()
        excess = len(queue) - KEEP_QUEUE
        for _, k in finished[:excess]:
            try:
                self.delete_queue(k)
                log("🧹 오래된 완료 항목 정리: %s" % k)
            except Exception as e:
                log("⚠️ 큐 정리 실패 [%s]: %s" % (k, e))

    def repair_recorded(self, key, t):
        """이미 처리한 id 인데 queue 상태 기록만 실패해 pending/processing 으로 남은 경우 → 재실행 없이 기록만 복구."""
        prev = self.processed.get(key)
        if not isinstance(prev, dict):
            return
        try:
            self.patch_queue(key, {"status": prev.get("status", STATUS_DONE),
                                   "finishedAt": int(prev.get("at") or t),
                                   "note": prev.get("note", "")})
            log("↩ [%s] 이전 처리 결과를 큐에 다시 기록(%s)" % (key, prev.get("status", STATUS_DONE)))
        except Exception as ex:
            log("⚠️ [%s] 결과 재기록 실패: %s" % (key, ex))

    def tick(self):
        queue = self.fetch_queue()
        t = now_ms()
        pending = []
        ran = False
        for key, e in queue.items():
            if not isinstance(e, dict):
                continue
            st = e.get("status")
            if key in self.processed and st in (STATUS_PENDING, STATUS_PROCESSING):
                self.repair_recorded(key, t)
                ran = True
            if st != STATUS_PENDING:
                continue
            if key in self.processed:
                continue
            pending.append((entry_ts(e), key, e))
        pending.sort()

        for ts, key, e in pending:
            if key in self.processed:
                continue
            if ts <= 0 or t - ts > STALE_PENDING_MS:
                self.finalize(key, e, STATUS_SKIPPED, "5분 이상 지난 대기 명령이라 건너뜀")
                continue
            self.process(key, e)
            ran = True

        if ran:
            try:
                queue = self.fetch_queue()
            except Exception:
                pass
        self.write_status(queue)
        self.prune_queue(queue)

    def stop(self, *_a):
        self._stop = True

    def should_check_update(self, now_ts=None):
        """실행 중 매일 아침 1회 확인 조건(오늘 날짜로 아직 확인 안 했고 KST 시각이 update_hour_kst 이상)."""
        return should_daily_update(time.time() if now_ts is None else now_ts,
                                   self.last_update_check_date, self.update_hour_kst)

    def maybe_self_update(self):
        """원격 version.json 확인 → 새 스크립트면 교체. True 면 호출자가 restart_self(). 절대 예외를 밖으로 던지지 않음."""
        if not self.update_url:
            return False
        try:
            return bool(check_and_update(script_path=self.script_path, update_url=self.update_url))
        except Exception as e:
            log("⚠️ 업데이트 확인 오류(무시하고 계속 실행): %s" % e)
            return False

    def run(self, once=False):
        self.load_state()
        if not self.acquire_lock():
            log("이미 다른 baemin_soldout_watch.py 가 실행 중입니다. (중복 실행 방지로 종료)")
            return 2
        log("🍞 배민 품절 감시 시작 v%s · %s" % (VERSION, self.base))
        log("   웹훅 %s · %d초 간격%s" % (self.webhook, int(self.poll), " · dry-run" if self.dry_run else ""))
        # 기동 시 업데이트 확인 1회 (오늘 날짜로 기록 · 새 스크립트로 교체되면 자기 재시작)
        if self.update_url:
            self.mark_update_checked()
            if self.maybe_self_update():
                restart_self()
        try:
            n = self.startup_filter()
            log("기동 정리: 기존 항목 스킵/정리 %d건 (끝난 항목은 다시 실행하지 않음)" % n)
        except Exception as e:
            log("⚠️ 기동 정리 실패(계속 진행): %s" % e)

        while not self._stop:
            try:
                # 실행 중에는 매일 아침(KST 08:00) 이후 하루에 딱 1회만 확인
                if self.update_url and self.should_check_update():
                    self.mark_update_checked()
                    if self.maybe_self_update():
                        restart_self()
                self.tick()
            except Exception as e:
                log("⚠️ 폴링 실패: %s" % e)
                try:
                    self.write_status()
                except Exception:
                    pass
            if once:
                break
            slept = 0.0
            while slept < self.poll and not self._stop:
                time.sleep(min(0.25, self.poll - slept))
                slept += 0.25
        log("👋 종료")
        self.release_lock()
        return 0

    def release_lock(self):
        try:
            if self._lock_fp:
                self._lock_fp.close()
                self._lock_fp = None
        except Exception:
            pass


# ── 진단용 명령 ─────────────────────────────────────────────────────────────
def cmd_check(base, update_url=None):
    log("스크립트 v%s (%s)" % (VERSION, os.path.abspath(__file__)))
    if update_url:
        vers = fetch_version(update_url, timeout=5.0)
        if vers:
            r_ver = str(vers.get("version") or vers.get("script_version") or "?")
            r_sha = str(vers.get("sha256") or vers.get("script_sha256") or "").strip().lower()
            local_sha = sha256_file(os.path.abspath(__file__))
            same = bool(r_sha) and r_sha == local_sha.lower()
            log("  원격 version.json → v%s %s" % (r_ver, "(최신)" if same else "(업데이트 있음 — 다음 기동 또는 매일 아침 08:00 확인 때 자동 적용)"))
    log("Firebase 확인: %s" % base)
    try:
        code, raw = http_request("GET", base + "/queue.json")
        log("  queue GET → HTTP %d, 항목 %d개" % (code, len(parse_queue(raw))))
    except Exception as e:
        log("  ❌ queue GET 실패: %s" % e)
        return 1
    try:
        code, raw = http_request("GET", base + "/status.json")
        st = json.loads(raw) if raw.strip() and raw.strip() != "null" else None
        if st:
            age = (now_ms() - int(st.get("heartbeat") or 0)) / 1000.0
            log("  status GET → HTTP %d, heartbeat %.1f초 전 (%s), version %s" % (
                code, age, st.get("at"), st.get("version")))
        else:
            log("  status GET → HTTP %d, 아직 heartbeat 없음 (공폰에서 감시 스크립트를 아직 안 켰음)" % code)
    except Exception as e:
        log("  ❌ status GET 실패: %s" % e)
        return 1
    return 0


def cmd_test_webhook(webhook, action, menu):
    url = build_webhook_url(webhook, action, normalize_query(menu))
    log("MacroDroid 시험 호출: %s" % url)
    try:
        code, body = http_request("GET", url)
    except Exception as e:
        log("❌ 연결 실패: %s" % e)
        return 1
    log("  HTTP %d · 응답 %r" % (code, body[:200]))
    if code != 200:
        return 1
    ok, msg = check_macro_response(body, normalize_query(menu))
    if ok:
        log("✅ MacroDroid가 메뉴명을 정상 수신 (BAEMINOK 에코 일치)")
        return 0
    log("❌ %s" % msg)
    return 1


def main(argv=None):
    ap = argparse.ArgumentParser(description="배민사장님 앱 자동 품절 — 공폰(Termux) 감시 스크립트")
    ap.add_argument("--base-url", default=os.environ.get("BAEMIN_FB_BASE", FIREBASE_ROOT),
                    help="baeminSoldout 베이스 URL")
    ap.add_argument("--update-url", default=os.environ.get("BAEMIN_UPDATE_URL", UPDATE_URL),
                    help="스크립트 자동 업데이트 version.json 주소")
    ap.add_argument("--webhook", default=os.environ.get("BAEMIN_WEBHOOK", WEBHOOK_BASE),
                    help="MacroDroid HTTP 서버 주소 (기본 http://127.0.0.1:8080)")
    ap.add_argument("--state", default=os.environ.get("BAEMIN_STATE", DEFAULT_STATE),
                    help="로컬 처리 기록 파일")
    ap.add_argument("--poll", type=float, default=POLL_SECONDS, help="폴링 간격(초), 기본 3")
    ap.add_argument("--once", action="store_true", help="한 번만 확인·처리하고 종료")
    ap.add_argument("--dry-run", action="store_true", help="MacroDroid를 호출하지 않고 흐름만 시험")
    ap.add_argument("--macro-wait", type=float, default=MACRO_WAIT_SECONDS,
                    help="MacroDroid 접수 후 화면 동작이 끝날 때까지 기다릴 초 (기본 %.1f)" % MACRO_WAIT_SECONDS)
    ap.add_argument("--check", action="store_true", help="Firebase 연결과 큐/상태만 확인")
    ap.add_argument("--test-webhook", metavar="메뉴명", help="MacroDroid를 직접 한 번 호출해 에코 확인")
    ap.add_argument("--action", default=ACTION_SOLDOUT, choices=list(ACTIONS), help="--test-webhook 용 action")
    ap.add_argument("--version", action="store_true", help="버전 출력")
    ap.add_argument("--update-now", action="store_true",
                    help="스크립트 자동 업데이트를 지금 확인·적용하고 종료 (실행 중이면 다음 기동 또는 매일 아침 08:00 확인 때 자동 적용)")
    ap.add_argument("--no-update", action="store_true", help="자동 업데이트 확인을 끄고 실행")
    args = ap.parse_args(argv)

    if args.version:
        print("baemin_soldout_watch v%s" % VERSION)
        return 0
    if args.update_now:
        if check_and_update(update_url=args.update_url):
            print("✅ 새 스크립트로 교체됐어요. 다시 실행하면 새 버전으로 동작합니다.")
        else:
            print("✅ 지금 적용할 업데이트가 없어요. (현재 v%s)" % VERSION)
        return 0
    if args.check:
        return cmd_check(args.base_url, update_url=None if args.no_update else args.update_url)
    if args.test_webhook:
        return cmd_test_webhook(args.webhook, args.action, args.test_webhook)

    w = Watcher(args.base_url, args.webhook, args.state, poll=args.poll, dry_run=args.dry_run,
                macro_wait=args.macro_wait, update_url=("" if args.no_update else args.update_url))
    try:
        signal.signal(signal.SIGTERM, w.stop)
        signal.signal(signal.SIGINT, w.stop)
    except Exception:
        pass
    return w.run(once=args.once)


if __name__ == "__main__":
    sys.exit(main())
