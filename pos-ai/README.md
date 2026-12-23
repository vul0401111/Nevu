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
| `version.json` | 최신 버전 정보 (`script_version`, `script_url`, `script_sha256`, `model_version`, `model_url`, `model_sha256`) |
| `install.sh` | 새 태블릿용 Termux 원샷 설치 스크립트 |
| `README.md` | 이 문서 |

## 동작 방식

1. `/sdcard/Pictures/BakeryPOS` 폴더에 **새로 들어온** `.jpg/.jpeg/.png`만 인식합니다. (시작 시 이미 있던 사진은 건너뜀 → 재시작해도 같은 사진을 다시 포스에 넣지 않음)
2. `best.onnx`(ONNX Runtime, CPU)로 빵 종류·개수를 셉니다. 클래스 이름은 모델 메타데이터(`names`)에서 자동으로 읽습니다.
3. `http://127.0.0.1:8080/reset` → 빵마다 `/{빵이름}`을 0.08초 간격으로 호출해 MacroDroid·포스로 넘깁니다. 실패하면 경고를 찍고 계속 동작합니다.
4. 폴더 안 사진은 **최신 50장만 유지**하고 오래된 것부터 자동 삭제합니다.
5. **자동 업데이트**: 시작할 때 + 30분마다 `version.json`을 확인합니다.
   - `script_sha256`이 지금 `pos_yolo.py`와 다르면 → 새 파일을 `pos_yolo.py.tmp`로 받아 SHA-256이 정확히 같을 때만 `os.replace`로 교체
   - `model_url`·`model_sha256`이 채워져 있고 지금 모델과 다르면 → `~/bakery-pos-ai/best.onnx.tmp`로 받아 검증 후 교체
   - 검증 실패 시 `.tmp`만 지우고 기존 파일 유지. 인터넷이 없어도 기존 파일로 그대로 실행됩니다.
   - 업데이트가 적용되면 `os.execv`로 스스로 재시작합니다.

### 경로

- 프로그램·모델: `~/bakery-pos-ai/pos_yolo.py`, `~/bakery-pos-ai/best.onnx`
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

### 현재 상태

- `script_version`: `1.0.0`
- `model_version` / `model_url` / `model_sha256`: **비어 있음** — 아직 `best.onnx`를 공개 저장소에 올리지 않았기 때문입니다. 태블릿의 기존 `~/best.onnx`를 그대로 사용하고, 모델 필드가 채워지는 순간부터 모델 자동 업데이트도 동작합니다.
- 호스팅 URL: `https://vul0401111.github.io/Nevu/pos-ai/version.json`, `.../pos_yolo.py`, `.../install.sh`
