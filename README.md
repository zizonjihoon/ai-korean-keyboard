# ⌨️ AI 한글 키보드 (AI Korean Keyboard)

갤럭시(Android)용 **실시간 2단계 한글 오타 교정 키보드**입니다.
PC 없이 **핸드폰 브라우저만으로** GitHub Actions에서 디버그 APK를 내려받아 바로 설치할 수 있습니다.

- **1단계 (오프라인, 즉시)** — 스페이스·문장부호·엔터를 누를 때 단어/구문 오타·맞춤법·띄어쓰기를 규칙 기반으로 즉시 교정
- **2단계 (Gemini, 600ms 멈추면)** — 커서 앞 문장을 `gemini-2.0-flash`로 보내 문맥에 맞게 한 번 더 교정
- 자모 분리 합치기(`ㅂㅏㅂ` → `밥`), 한영 전환 실수 변환(`dkssud` → `안녕`), 두벌식/영문 QWERTY/숫자·기호 자판, 되돌리기, 내 단어장

- 저장소: <https://github.com/zizonjihoon/ai-korean-keyboard>
- Actions: <https://github.com/zizonjihoon/ai-korean-keyboard/actions>

---

## 📱 1. 핸드폰에서 APK 설치하기 (PC 불필요)

1. 핸드폰 브라우저에서 GitHub에 로그인하고 **Actions 탭**을 엽니다.
   <https://github.com/zizonjihoon/ai-korean-keyboard/actions>
2. 왼쪽에서 **Build Debug APK** → 맨 위의 **초록색 체크(✓)가 붙은 최신 실행**을 누릅니다.
3. 페이지 아래 **Artifacts** 칸에서 **`ai-korean-keyboard-debug-apk`**를 눌러 `.zip`을 다운로드합니다.
4. 다운로드 폴더에서 압축을 풀면 **`app-debug.apk`**가 나옵니다. 눌러서 설치합니다.
   - 처음이라면 "출처를 알 수 없는 앱 설치"를 허용해 주세요(브라우저 또는 내 파일 앱).
   - 서명은 **디버그 서명**이라 플레이 스토어 배포용이 아닙니다. 본인 폰 테스트용입니다.

> Actions 실행이 필요할 때는 저장소의 **Actions → Build Debug APK → Run workflow**를 누르면 새로 빌드됩니다. `main` 브랜치에 push할 때도 자동으로 빌드됩니다.

## ⌨️ 2. 키보드 켜기 · 선택

1. 설치한 **AI 한글 키보드** 앱을 엽니다(설정 화면이 바로 열림).
2. **1. 키보드 켜기 · 선택**에서 **[키보드 켜기]** → 목록에서 **AI 한글 키보드**를 켭니다.
3. 다시 앱으로 돌아와 **[키보드 선택]** → **AI 한글 키보드**를 고릅니다.
4. 카카오톡·문자 등 아무 입력창을 눌러 키보드가 올라오면 성공입니다.

## 🔑 3. Gemini API 키 넣기 (2단계 AI 교정, 선택)

1. 앱 설정의 **2. Gemini API 키** 칸에 키를 붙여넣고 **[API 키 저장]**.
2. 키가 비어 있어도 **1단계 오프라인 교정은 그대로 동작**하고, 크래시 없이 오프라인 규칙으로 대체됩니다.
3. 키는 이 기기의 앱 내부 저장소(SharedPreferences)에만 저장되며, 2단계 문장 교정 때 Google Gemini API로만 전송됩니다.

## 💡 4. 사용법

- 키보드 상단 **상태 바**: `1단계: 단어 교정 완료` / `2단계: 문맥 분석 중...` / `2단계: AI 교정 완료` 등 현재 상태 표시
- **[되돌리기]**: 직전 AI(또는 단어) 수정 전 원래 문장으로 복구
- **[문장 교정]**: 자동을 기다리지 않고 지금 바로 커서 앞 문장을 교정
- **한/영**: 한글 두벌식 ↔ 영문 QWERTY (영문에서 `dkssud` 처럼 치고 스페이스를 누르면 `안녕`으로 변환)
- **⇧ Shift**: ㄲ/ㄸ/ㅃ/ㅆ/ㅉ/ㅒ/ㅖ
- **123**: 숫자/기호 자판, **ABC**로 글자 자판 복귀
- **⌫ 백스페이스**: 한글 조합 중이면 자모 단위로 삭제, 길게 누르면 연속 삭제
- **↵ 엔터**: 입력창의 editor action(검색/전송 등) 처리, 없으면 줄바꿈
- 🔒 **비밀번호/PIN/숫자 입력란**에서는 자동 교정과 AI 전송이 자동으로 멈춥니다.

## 📚 5. 기본 오타 사전 (15개)

| 오타 | 수정 |
|---|---|
| 내다 | 내가 |
| 헨즈천 | 핸드폰 |
| ㅎ내드촌 | 핸드폰 |
| 뭉장 | 문장 |
| 처지먄 | 쳐지면 |
| 계솓 | 계속 |
| 수정햐 | 수정해 |
| 주는더야 | 주는 거야 |
| 집아낼 | 잡아낼 |
| 스다 없어 | 수가 없어 |
| 타자칠때 | 타자 칠 때 |
| 중 수 | 줄 수 |
| 되요 | 돼요 |
| 됬어 | 됐어 |
| 할께 | 할게 |

공백이 포함된 구문(`스다 없어`, `타자칠때`, `중 수`)은 커서 앞 문맥/어절 경계를 확인해 매칭합니다.

## ✏️ 6. 내 단어장

앱 설정의 **4. 내 단어장**에서 `오타 → 수정어`를 직접 추가·삭제할 수 있습니다.
등록한 단어는 기기 안에 JSON(`my_words_json`)으로 저장되고, 기본 사전과 같은 오타가 있으면 **내 단어장이 우선**합니다.

## 🔒 개인정보 · 보안

- 1단계 교정은 전부 기기 안에서 오프라인으로 처리됩니다.
- 2단계만 사용자가 저장한 Gemini API 키로 Google `generativelanguage.googleapis.com` (`gemini-2.0-flash`)에 커서 앞 문장만 전송합니다.
- 비밀번호/PIN/숫자/전화번호 입력란에서는 2단계 전송과 교정을 하지 않습니다.
- API 키는 앱 내부 SharedPreferences에 저장되며, APK를 남에게 공유할 때는 키가 들어 있는지 확인하세요.

## 🛠️ 7. 개발 · 빌드

```
app/src/main/java/com/jihoon/aikoreanboard/
  HangulComposer.kt          두벌식 오토마타, 자모 합치기, 영한 변환
  OfflineSpellChecker.kt     1단계 오프라인 교정 (기본 15개 + 구문 + 내 단어장)
  GeminiCorrectionClient.kt  2단계 Gemini REST 호출 (실패 시 null → 오프라인 폴백)
  KeyboardPrefs.kt           API 키 / 내 단어장(JSON) / 자동 교정 ON-OFF
  AiKoreanImeService.kt      InputMethodService 핵심 (상태 바, debounce, 되돌리기, 키 입력)
  SettingsActivity.kt        설정 화면
.github/workflows/build-apk.yml   GitHub Actions 디버그 APK 빌드
```

- `minSdk 26` / `targetSdk 34` / Kotlin DSL Gradle / Android Gradle Plugin 8.5.2 / Kotlin 2.0.20
- 로컬 빌드 (JDK 17 + Gradle 8.7): `gradle testDebugUnitTest assembleDebug`
- 로컬에 Java/Gradle이 없어도 **Actions가 Gradle 8.7을 직접 설치**해서 빌드하므로 wrapper jar가 필요 없습니다.

### 테스트

- `HangulComposerTest` — 두벌식 조합(`dkssud`→`안녕`), 겹받침 분리, 자모 단위 백스페이스, 자모 합치기(`ㅂㅏㅂ`→`밥`), 영타 변환
- `OfflineSpellCheckerTest` — 기본 15개 규칙, 구문 매칭, 어절 경계, 내 단어장 우선, 영타→한글, 문장 교정

## ⚠️ 알려진 제한

- 디버그 서명 APK입니다(정식 배포 전에는 release 키 필요).
- Gemini 무료 키는 분당 요청 수 제한이 있어, 아주 빠르게 여러 문장을 보내면 `2단계 실패 → 1단계 오프라인 교정 유지`로 표시될 수 있습니다.
- `gemini-2.0-flash` 모델이 Google API에서 종료/변경되면 `GeminiCorrectionClient.ENDPOINT`만 고치면 됩니다.
