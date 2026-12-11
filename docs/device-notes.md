# 기기 검증 기록 (`device-notes.md`)

실기기(안드로이드 폰 + 스마트 안경)에서 수동으로 확인한 결과를 기록하는 문서입니다.

## Task 0: 사전 확인

| 항목 | 확인 명령 / 방법 | 결과 |
|---|---|---|
| 1. 오디오 경로 | 안경 블루투스 페어링 → Gemini Live 수동 시작 → 말하기/듣기 | [ ] 미확인 |
| 2. Gemini 패키지명 | `adb shell pm list packages \| grep -iE "bard\|gemini\|googlequicksearch"` | 후보: `com.google.android.apps.bard`, `com.google.android.googlequicksearchbox` |
| 2-1. Live 포그라운드 창 | `adb shell dumpsys window \| grep -E "mCurrentFocus\|mFocusedApp"` | [ ] 미확인 |
| 3. Live 시작 버튼 노드 | `adb shell uiautomator dump /sdcard/g.xml && adb pull /sdcard/g.xml` | 초기값: `START_TEXTS = ["Live", "라이브"]` |
| 3-1. Live 종료 버튼 노드 | Live 중 `uiautomator dump` | 초기값: `END_TEXTS = ["종료", "End", "끝내기"]` |
| 4. Live 바로가기 / 딥링크 | `adb shell dumpsys package <패키지> \| grep -iE "live\|intent-filter" -A3` | [ ] 미확인 |
| 5. 사진 공유 | 갤러리 → Gemini 공유 (일반 / Live 중) | [ ] 미확인 |
| 6. Smart Lock | 신뢰할 수 있는 기기에 안경 등록 → 화면 켜기 시 잠금 해제 | [ ] 미확인 |

## Task 3: 안경 버튼 raw 로그

- 연결 후 상태 `READY`: [ ]
- AI 버튼 짧게 누름 raw: `[ ]`
- AI 버튼 길게 / 두 번 누름 raw: `[ ]`
- 사진 버튼 누름 raw: `[ ]`
- 안경 전원 끄기 → `DISCONNECTED`: [ ]

## Task 7: Live 토글 10회 반복 테스트

- 성공 횟수: `__/10`
- 비고:

## Task 9: 최종 수동 시나리오 체크표

| # | 시나리오 | 기대 결과 | 결과 |
|---|---|---|---|
| 1 | 화면 꺼짐·잠금 상태에서 AI 버튼 → 다시 AI 버튼 | Live 시작 / 종료 | [ ] |
| 2 | 1초 안에 AI 버튼 두 번 연타 | 한 번만 동작 | [ ] |
| 3 | 접근성 끈 상태에서 AI 버튼 | Gemini 만 열리고 안내 알림 | [ ] |
| 4 | 안경 전원 끄고 켜기 | 30초 내 자동 재연결 | [ ] |
| 5 | 폰 재부팅 | 서비스 자동 시작, 버튼 동작 | [ ] |
| 6 | 밤새(8시간) 대기 후 버튼 | 정상 동작 | [ ] |
| 7 | 사진 버튼 | 8초 내 Gemini 에 사진 공유 | [ ] |
