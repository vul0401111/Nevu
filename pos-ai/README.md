# 🍞 베이커리 더블유 빵 인식 AI — 자동 업데이트 배포

매장 태블릿(Termux)에서 도는 쟁반 빵 인식 AI(`pos_yolo.py` + `best.onnx`)를
손으로 파일을 복사하지 않고 **GitHub에서 자동으로 최신 버전을 받아 업데이트**하도록 만든 배포 저장소입니다.

- 호스팅: `vul0401111/Nevu` 저장소의 **`gh-pages` 브랜치 `pos-ai/` 폴더**
  (GitHub App 권한상 새 저장소 생성이 막혀 있어서 기존 `gh-pages` 안의 별도 폴더로 격리했습니다. 알바 근태관리 파일은 건드리지 않습니다.)
- 공개 주소: `https://vul0401111.github.io/Nevu/pos-ai/`

## 구성 파일

| 파일 | 설명 |
|---|---|
| `pos_yolo.py` | 쟁반 사진 감시 → 온디바이스 YOLO 추론 → MacroDroid 전송 + **자동 업데이트** |
| `version.json` | 최신 버전 정보 (`script_version`, `script_url`, `script_sha256`, `model_version`, `model_url`, `model_sha256`, `coords_version`, `coords_url`, `coords_sha256`) |
| `coords.json` | MacroDroid 범용 `/tap` 매크로용 POS 클릭 좌표 시퀀스 33개(`reset` + 빵 32종). 각 스텝 `{x, y, wait_ms}` |
| `install.sh` | 새 태블릿용 Termux 원샷 설치 스크립트 |
| `README.md` | 이 문서 |

## 동작 방식

1. `/sdcard/Pictures/BakeryPOS` 폴더에 **새로 들어온** `.jpg/.jpeg/.png`만 인식합니다. (시작 시 이미 있던 사진은 건너뜀 → 재시작해도 같은 사진을 다시 포스에 넣지 않음)
2. `best.onnx`(ONNX Runtime, CPU)로 빵 종류·개수를 셉니다. 클래스 이름은 모델 메타데이터(`names`)에서 자동으로 읽습니다.
3. MacroDroid·포스로 전송합니다 (v1.0.12부터 `/tap` 우선, 실패 시 레거시 자동 폴백):
   - **`/tap` 모드**(기본 `--webhook-mode auto`): `~/bakery-pos-ai/coords.json` 의 좌표 시퀀스를 `GET /tap?tap_x=X&tap_y=Y` 로 한 클릭씩 보냅니다. 응답 본문이 `TAPOK:X,Y`면 성공. MacroDroid의 범용 `tap` 매크로(HTTP Server 트리거 `tap`, UI 상호작용 Click X=`{lv=tap_x}` Y=`{lv=tap_y}`)가 처리합니다.
   - **레거시 모드**: `http://127.0.0.1:8080/reset` → 빵마다 `/{빵이름}`을 0.2초/0.16초 간격으로 호출.
   - `/tap` 매크로가 아직 없거나(404) 응답이 다르거나 중간에 실패하면 이 주문 전체를 레거시로 다시 보내 안전하게 동작합니다. `--webhook-mode legacy` 로 강제 레거시 고정.
4. 폴더 안 사진은 **최신 50장만 유지**하고 오래된 것부터 자동 삭제합니다.
5. **자동 업데이트**: 시작할 때 + 30분마다 `version.json`을 확인합니다.
   - `script_sha256`이 지금 `pos_yolo.py`와 다르면 → 새 파일을 `pos_yolo.py.tmp`로 받아 SHA-256이 정확히 같을 때만 `os.replace`로 교체
   - `model_url`·`model_sha256`이 채워져 있고 지금 모델과 다르면 → `~/bakery-pos-ai/best.onnx.tmp`로 받아 검증 후 교체
   - `coords_sha256`·`coords_url`이 있고 지금 `coords.json`과 다르면 → `coords.json.tmp`로 받아 SHA-256 검증 후 교체하고 **재시작 없이 바로 리로드**
   - 검증 실패 시 `.tmp`만 지우고 기존 파일 유지. 인터넷이 없어도 기존 파일로 그대로 실행됩니다.
   - 스크립트·모델 업데이트가 적용되면 `os.execv`로 스스로 재시작합니다.

### 경로

- 프로그램·모델·좌표: `~/bakery-pos-ai/pos_yolo.py`, `~/bakery-pos-ai/best.onnx`, `~/bakery-pos-ai/coords.json`
- 모델 호환: `~/bakery-pos-ai/best.onnx`가 없으면 기존 `~/best.onnx`를 그대로 사용
- 감시 폴더: `/sdcard/Pictures/BakeryPOS`

## 새 태블릿 설치 (Termux)

```bash
bash -c "$(curl -fsSL https://vul0401111.github.io/Nevu/pos-ai/install.sh)"
```

설치 스크립트가 하는 일: `pkg update/upgrade`(libc++ 오류 예방) → `python python-numpy python-pillow python-onnxruntime curl` + `requests` 설치 → `termux-setup-storage` → `~/bakery-pos-ai`·감시 폴더 생성 → `pos_yolo.py`·`version.json` 다운로드 및 SHA-256 검증 → (`~/best.onnx`가 있으면 복사, 또는 `model_url`이 있으면 모델 다운로드) → 모듈 import 확인 → 안내 출력.

설치 후 실행:

```bash
python ~/bakery-pos-ai/pos_yolo.py
```

그 밖의 명령:

```bash
python ~/bakery-pos-ai/pos_yolo.py --check-only   # 업데이트 상태만 확인 (파일 변경 없음)
python ~/bakery-pos-ai/pos_yolo.py --update-now   # 지금 업데이트 적용 후 종료
python ~/bakery-pos-ai/pos_yolo.py --webhook-mode legacy  # /tap 없이 기존 /reset·/{빵이름} 만 사용
python ~/bakery-pos-ai/pos_yolo.py --version
```

## 업데이트 배포 방법 (앞으로 새 모델·새 코드 올릴 때)

`vul0401111/Nevu`의 `gh-pages` 브랜치 `pos-ai/` 폴더를 수정해 push하면 끝입니다. 태블릿은 최대 30분 안에(또는 다음 시작 시) 자동으로 받습니다.

### 1) 스크립트(pos_yolo.py) 업데이트

1. `pos_yolo.py` 수정 + 맨 위 `VERSION = "x.y.z"` 올리기
2. sha256 계산: `sha256sum pos_yolo.py`
3. `version.json`에서 `script_version`, `script_sha256`, `updated_at` 갱신
4. `gh-pages` 브랜치에 commit·push

### 2) 모델(best.onnx) 업데이트

1. 새 `best.onnx`를 `pos-ai/best.onnx`로 커밋 (수 MB 파일이라 git 저장소가 커짐 — 꼭 필요할 때만)
2. `version.json`에 `model_version`(예: `"2026-12-24-14class"`), `model_url`(`https://vul0401111.github.io/Nevu/pos-ai/best.onnx`), `model_sha256`(`sha256sum best.onnx`) 입력
3. push → 태블릿이 자동 다운로드·검증 후 교체·재시작

### 현재 상태 (v1.0.12, 2026-12-26)

- `script_version`: `1.0.12` / `model_version`: `8.0.0-32class-v8` / `coords_version`: `1.0.0`(매크로 33개 · 스텝 63개)
- `coords.json` 은 원본 `MacroDroid_26_12_25_BakeryW_34.mdr`(빵촬영 1 + 웹훅 33)의 클릭 좌표를 그대로 옮긴 것 — `anbutter_baguette` 은 아직 MacroDroid 매크로·좌표가 없어 `coords.json` 에 없다(그 주문은 레거시로 가고 그 빵은 기존처럼 실패 처리).
- 호스팅 URL: `https://vul0401111.github.io/Nevu/pos-ai/version.json`, `.../pos_yolo.py`, `.../coords.json`, `.../install.sh`
