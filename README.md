# Gemini Bridge

스마트 안경의 버튼으로 **폰에 설치된 Gemini 앱**을 움직이는 개인용 안드로이드 앱입니다.
여행 중에 폰을 꺼내지 않고 **실시간 통번역**과 **눈앞의 메뉴·간판 읽기**를 하는 것이 목표입니다.

<p>
  <img src="docs/screenshots/home.png" width="260" alt="첫 화면: 안경 상태·배터리, 폰에서 바로 시작, 버튼 매핑">
  <img src="docs/screenshots/settings.png" width="260" alt="설정: 권한 체크리스트, 안내음 크기, 버튼 동작">
  <img src="docs/screenshots/log.png" width="260" alt="로그: 안경과 주고받은 이벤트 기록">
</p>

*첫 화면 · 설정 · 로그*

## 무엇을 하나요

| 안경 버튼 | 동작 |
|---|---|
| 🎙 녹음 1회 | Gemini **Live** 켜기 / 끄기 |
| 🎙 녹음 길게 | 구글 번역 **실시간 번역** 켜기 / 끄기 (안경을 쓴 사람만 듣는 한 방향) |
| 📷 사진 1회 · 🎙 녹음 2회 | 안경으로 찍은 사진을 Live 에 붙이고 "사진을 설명해 줘" 라고 묻기 |

- **안경 없이도:** 알림창 빠른 설정 타일, 앱 아이콘 길게 누르기, 첫 화면 버튼으로
  *폰으로 찍어 묻기 · 번역 · Live* 를 바로 시작합니다.
- **상태 안내:** 안경 연결/끊김과 배터리를 안경 스피커로 짧게 알려 줍니다(배터리 10% 는 Live 중에도 즉시).
  연결이 끊기면 소리 없는 알림만 띄웁니다.
- **막힘 복구:** Gemini 입력창에 사진이 남아 Live 가 안 켜지면 사진을 지우고 다시 시도합니다.
  번역 앱이 같은 문장을 되풀이하면 마이크를 껐다 켭니다.
- **잠금 화면:** 폰이 잠겨 있으면 "휴대폰 잠금을 풀어 주세요" 라고 안내하고, 풀릴 때까지(최대 30초) 기다렸다 이어 갑니다.

## 어떻게 동작하나요

- Gemini API·서버를 쓰지 않습니다. 폰의 Gemini 앱을 열고 **접근성 서비스**(`LiveClickerService`)가 화면의 버튼을 대신 누릅니다.
- 소리는 안경의 블루투스 헤드셋(HFP)으로 안드로이드가 알아서 보냅니다.
- 안경 사진은 블루투스(BLE)로 받습니다. 인터넷 권한은 안경과의 로컬 Wi-Fi 사진·영상 전송에만 씁니다.

## 설치

1. [최신 릴리스](https://github.com/qqq-kr/ai_bridges/releases/latest) 에서 `GeminiBridge-v*.apk` 를 폰으로 받아 설치합니다.
2. **[설치와 첫 설정 안내](docs/INSTALL.md)** 를 따라 권한·접근성·안경 연결을 마칩니다.
3. 버튼을 누를 때마다 폰 잠금을 풀지 않으려면 안내의 **6. Smart Lock** 을 꼭 해 두세요.

## 소스에서 빌드

1. 안경 벤더 SDK AAR (`glasses_sdk_20250723_v01.aar`) 을 `app/libs/` 에 넣습니다.
   (`.gitignore` 에 `*.aar` 가 있어 저장소에는 들어 있지 않습니다.)
2. 테스트와 APK 빌드:
   ```bash
   ./gradlew :app:testDebugUnitTest :app:assembleRelease
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

## Gemini 업데이트로 Live 버튼 클릭이 깨졌을 때

Gemini 앱 UI 가 변경되어 "Live 버튼을 찾지 못했습니다" 알림이 뜨면, 먼저 앱 내 **이벤트 로그**에 기록된 노드 트리를 확인하거나 `adb` 로 UI 덤프를 떠서 문자열/ID 를 갱신합니다.

```bash
# Gemini 첫 화면에서 Live 버튼 확인
adb shell uiautomator dump /sdcard/g.xml && adb pull /sdcard/g.xml

# Live 실행 중 화면에서 종료 버튼 확인
adb shell uiautomator dump /sdcard/g_live.xml && adb pull /sdcard/g_live.xml
```

덤프에서 버튼의 `text`, `content-desc`, `resource-id` 값을 찾아 `app/src/main/java/app/geminibridge/a11y/LiveButtonFinder.kt` 의 `START_TEXTS` / `START_IDS` / `END_TEXTS` / `END_IDS` 에 반영한 뒤 다시 빌드합니다.
패키지명 변경 시에는 `GeminiTargets.kt`, `AndroidManifest.xml` (`<queries>`), `res/xml/live_clicker_config.xml` 을 함께 갱신합니다.
