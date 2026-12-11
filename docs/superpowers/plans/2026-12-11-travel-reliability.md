# 여행용 안정화·상태 표시 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 사진 버튼 → 눈앞 글자 읽기 흐름이 멈추지 않고 끝까지 가게 하고, 번역 반복을 막고, 안경 상태(연결·배터리)를 음성·알림·첫 화면으로 보여 준다.

**Architecture:** 기존 구조(BridgeService 가 안경 이벤트를 받아 LiveClickerService 접근성 단계 큐로 Gemini·번역 앱을 조작)를 유지한다. 판단 로직은 테스트 가능한 순수 클래스(`PhotoFlowGuard`, `StatusAnnouncer`, `TranslateRepeatDetector`, `BatteryReading`, `StepTimings`)로 빼고, 서비스는 연결만 한다. 화면은 Compose 한 액티비티 안에서 상태 변수로 홈/로그/설정 세 화면을 전환한다.

**Tech Stack:** Kotlin, Android (minSdk 29, targetSdk 35), Jetpack Compose, AccessibilityService, glasses vendor SDK (`glasses_sdk_20250723_v01.aar`, `LargeDataHandler`), Android `TextToSpeech`, JUnit4.

**Spec:** `docs/superpowers/specs/2026-12-11-travel-reliability-design.md`

## Global Constraints

- 사람에게 보이는 모든 글(로그·알림·화면·음성)은 한국어.
- 폰 스피커로 소리를 내지 않는다. 안경으로 보낼 수 없으면 음성 대신 **소리·진동 없는** 알림.
- 끊김 알림: 폰 알림만, 소리·진동 없음.
- 끊긴 뒤 **5초** 안에 다시 연결되면 끊김·연결 안내 둘 다 생략.
- 배터리 음성 안내 기준 **20%, 10%**, 각 한 번. 충전 시작하면 초기화. 20% 는 Live·번역 중이면 끝난 뒤, **10% 는 즉시**.
- 끊김 직전 배터리 **≤5%** 면 문구 "배터리가 다 되어 연결이 끊겼습니다".
- 기본 사진 질문(정확한 문구): `사진에 글자가 있으면 한국어로 번역해서 읽어 줘. 메뉴면 음식이 어떤 요리인지 짧게 설명해 줘. 글자가 없으면 무엇이 보이는지 설명해 줘.`
- 업로드 완료(ProgressBar) 대기는 줄이지 않는다.
- Live 중 사진은 현행 `pauseLiveSnapSendResume` 흐름 유지(새 흐름 금지).
- 빌드·테스트 명령: `export JAVA_HOME=/opt/homebrew/opt/openjdk@17; ./gradlew :app:testDebugUnitTest :app:assembleDebug --offline -q`
- 커밋은 사용자가 이 계획을 승인하며 허락한 범위에서만. `docs/superpowers/plans/2026-12-09-gemini-bridge.md` 와 `docs/wip-backup/` 은 커밋하지 않는다. 커밋 메시지 끝:
  ```
  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JaV9JtMh1iNYsF8DfaQKe1
  ```
- adb: `/opt/homebrew/share/android-commandlinetools/platform-tools/adb`, Seeker, 갤럭시 (adb -s 로 기기 지정).

## Review Focus

- 흐름이 실패로 끝난 직후 사진 버튼 → 무시되지 않고 새 흐름이 시작돼야 한다 (Task 3 `abortReleasesImmediately`).
- 칩 삭제를 눌렀는데 칩이 안 사라짐 → 무한 클릭 없이 한 번만 누르고 평소 타임아웃으로 간다 (Task 4 `stuckDeleteClickedOncePerStep` 은 서비스 코드라 기기 검증 Step 에 포함).
- 안경이 연결 직후 배터리를 끝내 안 알려 줌 → 3초 뒤 배터리 없이 "안경이 연결되었습니다" (Task 7 `connectFlushesWithoutBatteryAfterTimeout`).
- 번역 화면에 같은 문장이 정상적으로 2~3번 나옴(상대가 "감사합니다"를 반복) → 재시작하지 않음 (Task 9 `threeRepeatsDoNotTrigger`).
- 배터리 값이 경계에서 오르내림(21→20→21→20) → 20% 안내는 한 번만 (Task 7 `batteryWarnsOncePerThreshold`).

---

### Task 1: 기준선 정리 (기존 재시도 코드·설계 커밋)

**Files:**
- Modify: `.gitignore` (`.superpowers/` 추가)
- 커밋 대상: `app/src/main/java/app/geminibridge/a11y/LiveClickerService.kt`, `a11y/RetryPlan.kt`, `service/BridgeService.kt`, `app/src/test/java/app/geminibridge/a11y/RetryPlanTest.kt`, `docs/superpowers/specs/2026-12-11-travel-reliability-design.md`, 이 계획 파일

- [ ] **Step 1:** `.gitignore` 에 `.superpowers/` 한 줄 추가.
- [ ] **Step 2:** 빌드·테스트 명령 실행. Expected: 출력 없이 종료 코드 0.
- [ ] **Step 3: Commit** (위 파일만 `git add`, 제외 대상은 건드리지 않음)
  `git commit -m "feat: 사진 흐름 실패 감지·재시도(RetryPlan) + 여행용 설계·계획"`

---

### Task 2: 사진 버튼은 언제나 Live + 첨부, 여행용 질문

**Files:**
- Modify: `app/src/main/java/app/geminibridge/service/BridgeService.kt` (MediaCount 분기 475–497행, `checkHangupWithoutReconnect` 590–593행, 상수 884행)
- Modify: `app/src/main/java/app/geminibridge/mapping/MappingStore.kt`
- Test: `app/src/test/java/app/geminibridge/mapping/MappingStoreTest.kt` (새로)

**Interfaces:**
- Produces: `MappingStore.DEFAULT_PHOTO_PROMPT` (새 문구), `MappingStore.Companion.migratePrompt(stored: String?): String`

- [ ] **Step 1: 실패 테스트**
```kotlin
class MappingStoreTest {
    @Test fun nullBecomesTravelDefault() =
        assertEquals(MappingStore.DEFAULT_PHOTO_PROMPT, MappingStore.migratePrompt(null))
    @Test fun oldDefaultBecomesTravelDefault() =
        assertEquals(MappingStore.DEFAULT_PHOTO_PROMPT, MappingStore.migratePrompt("이 사진을 설명해 줘"))
    @Test fun userPromptKept() =
        assertEquals("가격만 읽어 줘", MappingStore.migratePrompt("가격만 읽어 줘"))
    @Test fun defaultIsTravelPrompt() = assertEquals(
        "사진에 글자가 있으면 한국어로 번역해서 읽어 줘. 메뉴면 음식이 어떤 요리인지 짧게 설명해 줘. 글자가 없으면 무엇이 보이는지 설명해 줘.",
        MappingStore.DEFAULT_PHOTO_PROMPT)
}
```
- [ ] **Step 2:** 테스트 실행 → `migratePrompt` 없음으로 FAIL.
- [ ] **Step 3:** `DEFAULT_PHOTO_PROMPT` 를 새 문구로, `migratePrompt` 추가(옛 기본값 `"이 사진을 설명해 줘"` 와 null/blank 는 새 기본값으로), `loadPhotoPrompt()` 가 `migratePrompt(prefs.getString(...))` 를 돌려주게.
- [ ] **Step 4:** BridgeService: `sinceLiveEnd < LIVE_RESUME_WINDOW_MS` 조건과 `liveEndedAtMs` 필드·상수 삭제. "Live 밖 사진 버튼" 분기(현재 아무것도 안 하고 return)를 없애고, `action == SHARE_PHOTO && LiveClickerService.isEnabled(...)` 이면 로그 `"Live 밖 사진 버튼 -> Live 켜고 첨부·질문"` 후 `forceLivePauseFlow = true; livePhotoFromOwnShot = true; perform(action, true)`. `checkHangupWithoutReconnect` 의 Live 꺼짐 분기는 로그 `"통화 끊김 — Live 화면이 없음(Live 가 꺼짐)"` 만 남김.
- [ ] **Step 5:** 빌드·테스트 → PASS.
- [ ] **Step 6: Commit** `feat: 사진 버튼은 언제나 Live 켜고 첨부 + 여행용 기본 질문`

---

### Task 3: 겹친 사진 누름 무시 (PhotoFlowGuard)

**Files:**
- Create: `app/src/main/java/app/geminibridge/photo/PhotoFlowGuard.kt`
- Modify: `service/BridgeService.kt` (`captureAndSharePhoto`, `pauseLiveSnapSendResume` 의 완료·실패 지점)
- Modify: `a11y/LiveClickerService.kt` (companion 에 실패 콜백)
- Test: `app/src/test/java/app/geminibridge/photo/PhotoFlowGuardTest.kt`

**Interfaces:**
- Produces:
```kotlin
class PhotoFlowGuard(quietMs: Long = 8_000L, maxHoldMs: Long = 60_000L) {
    fun tryBegin(nowMs: Long): Boolean   // 진행 중·조용한 구간이면 false
    fun finish(nowMs: Long)              // 성공 — nowMs+quietMs 까지 계속 막음
    fun abort()                          // 실패 — 즉시 풀림
}
// LiveClickerService.Companion
@Volatile var onSequenceFailed: (() -> Unit)?
```

- [ ] **Step 1: 실패 테스트** — `beginThenSecondBeginRejected`(tryBegin(0) true, tryBegin(100) false), `quietWindowAfterFinish`(finish(1000) 후 tryBegin(8_999) false, tryBegin(9_000) true), `abortReleasesImmediately`(begin 후 abort, tryBegin(1) true), `maxHoldReleasesStuckFlow`(tryBegin(0), tryBegin(60_000) true).
- [ ] **Step 2:** 실행 → FAIL(클래스 없음).
- [ ] **Step 3:** `PhotoFlowGuard` 구현(시각 두 개: `busyUntil`, `startedAt`).
- [ ] **Step 4:** LiveClickerService: `handleTimeout` 에서 `tryRecover` 가 false 일 때, 그리고 `requireLive` 포기 분기에서 `onSequenceFailed?.invoke()` 호출(메인 스레드 그대로).
- [ ] **Step 5:** BridgeService: 필드 `private val photoGuard = PhotoFlowGuard()`. `perform` 의 `SHARE_PHOTO` 진입에서 `if (!photoGuard.tryBegin(now)) { EventLog.add("mapping", "겹친 사진 누름 무시"); return }`. `requestLiveAttachAndAsk` 완료 콜백 두 곳에서 `photoGuard.finish(now)`, 사진 수신·저장 실패 return 지점과 `onSequenceFailed` 에서 `photoGuard.abort()`. `onCreate` 에서 `LiveClickerService.onSequenceFailed = { photoGuard.abort() }`, `onDestroy` 에서 null.
- [ ] **Step 6:** 빌드·테스트 → PASS.
- [ ] **Step 7: Commit** `feat: 사진 흐름 중·직후 겹친 사진 누름 무시`

---

### Task 4: 멈춘 상태(입력창 사진 칩) 복구

**Files:**
- Modify: `a11y/LiveButtonFinder.kt` (Target 에 `ATTACHMENT_CHIP_DELETE`, 함수 추가)
- Modify: `a11y/LiveClickerService.kt` (`tryAdvanceStep` START_LIVE 처리, `handleTimeout` 정리·`when` 분기)
- Test: `app/src/test/java/app/geminibridge/a11y/LiveButtonFinderTest.kt` (테스트 추가)

**Interfaces:**
- Produces: `Target.ATTACHMENT_CHIP_DELETE`; `LiveButtonFinder.isStuckWithAttachment(root: UiNode): Boolean` (START_LIVE 없음 && ATTACHMENT_CHIP_DELETE 있음)

- [ ] **Step 1: 실패 테스트** (기존 `FakeNode` 사용, 2026-12-11 11:26 Seeker 덤프 구조)
```kotlin
@Test fun detectsStuckChipWithSendInsteadOfLive() {
    val del = FakeNode(desc = "이미지 첨부파일 삭제")
    val root = FakeNode(children = listOf(
        FakeNode(clickable = true, children = listOf(del)),
        FakeNode(clickable = true, children = listOf(FakeNode(desc = "보내기"))),
        FakeNode(clickable = true, children = listOf(FakeNode(desc = "첨부파일 추가")))))
    assertTrue(LiveButtonFinder.isStuckWithAttachment(root))
    assertEquals(del.parent, LiveButtonFinder.find(root, Target.ATTACHMENT_CHIP_DELETE))
}
@Test fun notStuckWhenLiveButtonPresent() { /* 위 트리 + FakeNode(desc="Gemini Live 열기", clickable=true) → false */ }
@Test fun notStuckWithoutChip() { /* 보내기만 있는 트리 → false */ }
```
- [ ] **Step 2:** 실행 → FAIL.
- [ ] **Step 3:** `ATTACHMENT_CHIP_DELETE` 문구 `listOf("이미지 첨부파일 삭제", "첨부파일 삭제", "Remove attachment")` 로 `findByRules`. `isStuckWithAttachment` 구현. 새 Target 을 `find` 와 `handleTimeout` 의 `when` 에 추가(메시지는 Live 버튼 메시지와 같은 줄).
- [ ] **Step 4:** `tryAdvanceStep`: START_LIVE 단계에서 START 가 없고 `isStuckWithAttachment(root)` 이며 이 단계에서 아직 안 눌렀으면(필드 `chipCleared`, `activateNextStep` 에서 false 로) → 삭제 노드 클릭, 로그 `"멈춘 상태 감지: 입력창에 사진 칩 — 지우고 Live 켜기"`, `activeDeadlineMs += CLICK_TIMEOUT_MS`, return true. 사진 흐름은 큐에 남은 첨부 단계가 그대로 이어지므로 별도 처리 없음.
- [ ] **Step 5:** `handleTimeout` 최종 실패(복구 안 함) 시: 선택기 열려 있으면 BACK, 루트에 칩 삭제 노드 있으면 클릭, 로그 `"실패 정리: 선택기 닫기/칩 지우기"`.
- [ ] **Step 6:** 빌드·테스트 → PASS.
- [ ] **Step 7: 기기 확인(Seeker)** — 채팅 입력창에 사진을 수동 첨부해 둔 채 녹음 1회. Expected 로그: `멈춘 상태 감지` 한 번 → `START_LIVE` 클릭 → Live 화면. 칩 삭제가 한 번만 눌렸는지 확인.
- [ ] **Step 8: Commit** `feat: 입력창에 남은 사진 칩을 지우고 Live 켜기`

---

### Task 5: 사진 흐름 단계별 시간 기록과 지연 줄이기

**Files:**
- Create: `app/src/main/java/app/geminibridge/a11y/StepTimings.kt`
- Modify: `a11y/LiveClickerService.kt` (`activateNextStep`, 완료 지점, `requestLiveAttachAndAsk` 의 minDelay)
- Test: `app/src/test/java/app/geminibridge/a11y/StepTimingsTest.kt`

**Interfaces:**
- Produces: `object StepTimings { fun format(label: String, steps: List<Pair<Target, Long>>): String }` — 예: `format("사진 흐름", listOf(START_LIVE to 1200, LIVE_ATTACH_PLUS to 600))` == `"사진 흐름 1.8s: START_LIVE 1.2 / LIVE_ATTACH_PLUS 0.6"` (초, 소수 1자리, 합계 앞).

- [ ] **Step 1:** 위 예와 빈 리스트(`"사진 흐름 0.0s:"`) 테스트 작성 → FAIL.
- [ ] **Step 2:** 구현 → PASS.
- [ ] **Step 3:** LiveClickerService: 단계 시작 시각을 기록해 단계가 끝날 때 `(target, 걸린ms)` 를 리스트에 쌓고, 시퀀스 완료 시 `EventLog.add("a11y", StepTimings.format("사진 흐름", list))`. `clearPending` 에서 리스트 비움.
- [ ] **Step 4: 기기 측정(Seeker)** — Live 밖 사진 5회, 로그의 시간 줄 수집.
- [ ] **Step 5:** `requestLiveAttachAndAsk` 의 `LIVE_ATTACH_PLUS` minDelay 900→400ms (requireLive 확인이 Live 화면을 보장하므로). 다른 단계는 Step 4 측정에서 minDelay 가 단계 시간의 절반 이상을 차지하는 것만 절반으로. `waitUpload` 와 `PICKER_FRESH_WAIT_MS` 는 그대로.
- [ ] **Step 6:** 다시 5회 측정, 줄어든 값과 실패 0회 확인. 빌드·테스트 PASS.
- [ ] **Step 7: Commit** `perf: 사진 흐름 단계별 시간 기록 + 고정 지연 줄이기`

---

### Task 6: 배터리 읽기와 안경 상태 저장소

**Files:**
- Create: `app/src/main/java/app/geminibridge/glasses/BatteryReading.kt`
- Create: `app/src/main/java/app/geminibridge/glasses/GlassesStatus.kt`
- Modify: `glasses/GlassesLink.kt` (`requestBattery()` 추가)
- Modify: `service/BridgeService.kt` (Battery 이벤트, READY/DISCONNECTED 처리, 상시 알림 문구)
- Test: `app/src/test/java/app/geminibridge/glasses/BatteryReadingTest.kt`, `GlassesStatusTest.kt`

**Interfaces:**
- Produces:
```kotlin
data class BatteryReading(val percent: Int, val charging: Boolean) {
    companion object { fun fromNotify(raw: ByteArray): BatteryReading? }  // raw[7]=%, raw[8]!=0 → 충전; 길이<9 거나 %>100 이면 null
}
data class GlassesStatus(
    val link: LinkState = LinkState.DISCONNECTED,
    val name: String? = null,
    val battery: BatteryReading? = null,
    val worn: Boolean? = null,
    val lastConnectedAtMs: Long? = null,
    val liveOn: Boolean = false,
    val translating: Boolean = false,
)
object GlassesStatusStore {
    val status: StateFlow<GlassesStatus>
    fun update(f: (GlassesStatus) -> GlassesStatus)
}
fun GlassesStatus.notificationText(): String
// VendorGlassesLink
fun requestBattery(onResult: (BatteryReading) -> Unit)  // syncBattery + addBatteryCallBack, 리플렉션 필드 "battery"(Int), "charging"(Boolean)
```
- [ ] **Step 1: 실패 테스트**
```kotlin
@Test fun parsesSeekerFrame() = assertEquals(BatteryReading(27, false),
    BatteryReading.fromNotify(bytes(188,115,3,0,107,49,5,27,0)))
@Test fun chargingByte() = assertEquals(BatteryReading(80, true),
    BatteryReading.fromNotify(bytes(188,115,3,0,0,0,5,80,1)))
@Test fun shortFrameIsNull() = assertNull(BatteryReading.fromNotify(bytes(0,0,0,0,0,0,5,80)))
// GlassesStatusTest
@Test fun connectedWithBattery() = assertEquals("안경 연결됨 · 배터리 21%",
    GlassesStatus(link = LinkState.READY, battery = BatteryReading(21, false)).notificationText())
@Test fun chargingSuffix() = assertEquals("안경 연결됨 · 배터리 80% 충전 중", /* READY, (80,true) */)
@Test fun connectedNoBattery() = assertEquals("안경 연결됨", /* READY, null */)
@Test fun reconnecting() = assertEquals("안경 재연결 중…", /* CONNECTING */)
@Test fun disconnected() = assertEquals("안경 연결 끊김", /* DISCONNECTED */)
```
- [ ] **Step 2:** 실행 → FAIL.
- [ ] **Step 3:** 구현 → PASS.
- [ ] **Step 4:** BridgeService: `is GlassesEvent.Battery` 를 NONE 묶음에서 빼서 `BatteryReading.fromNotify(event.raw)` → 상태 갱신. READY 에서 `lastConnectedAtMs`, `name = deviceStore.lastName`, `requestBattery { 상태 갱신 }`. 모든 `Notifier.updateServiceNotification(..., "…")` 호출을 `GlassesStatusStore.status` 를 구독해 `notificationText()` 로 갱신하는 한 곳으로 모은다. `liveOn` 은 `scoAudioOn`/`LiveClickerService.liveActive`, `translating` 은 `translateActive` 변화 지점에서 갱신.
- [ ] **Step 5:** 착용 감지: `logDeviceInfo` 와 같은 자리에서 SDK 에 착용 상태 조회/알림이 있는지 `LargeDataHandler` 메서드 목록(`javap -classpath` 로 aar 의 classes.jar)으로 확인. 있으면 `worn` 갱신, 없으면 `worn = null` 로 두고 화면에서 숨김. 결과를 로그와 커밋 메시지에 적는다.
- [ ] **Step 6:** 빌드·테스트 PASS. 기기에서 상시 알림이 "안경 연결됨 · 배터리 NN%" 로 바뀌는지 확인.
- [ ] **Step 7: Commit** `feat: 안경 배터리·연결 상태 저장소와 상시 알림 표시`

---

### Task 7: 안내 판단 로직 (StatusAnnouncer)

**Files:**
- Create: `app/src/main/java/app/geminibridge/service/StatusAnnouncer.kt`
- Test: `app/src/test/java/app/geminibridge/service/StatusAnnouncerTest.kt`

**Interfaces:**
- Produces:
```kotlin
sealed interface Announcement {
    data class Speak(val text: String) : Announcement        // 안경 스피커
    data class SilentNotice(val text: String) : Announcement // 소리·진동 없는 알림
}
class StatusAnnouncer(graceMs: Long = 5_000L, connectBatteryWaitMs: Long = 3_000L) {
    fun onConnected(nowMs: Long): List<Announcement>
    fun onDisconnected(nowMs: Long, lastBattery: Int?): List<Announcement>
    fun onBattery(nowMs: Long, reading: BatteryReading, busy: Boolean): List<Announcement>
    fun onBusyEnded(nowMs: Long): List<Announcement>
    fun tick(nowMs: Long): List<Announcement>   // 서비스가 1초마다 호출: 끊김 5초 경과, 연결 후 배터리 3초 대기 만료 처리
}
```
문구(정확히): `"안경이 연결되었습니다. 배터리 N퍼센트"`, `"안경이 연결되었습니다"`, `"안경 연결이 끊겼습니다"`, `"배터리가 다 되어 연결이 끊겼습니다"`, `"안경 배터리 N퍼센트"`.

- [ ] **Step 1: 실패 테스트**
  - `connectSpeaksWithFirstBattery`: onConnected(0) → [] ; onBattery(500,(64,false),busy=false) → [Speak("안경이 연결되었습니다. 배터리 64퍼센트")].
  - `connectFlushesWithoutBatteryAfterTimeout`: onConnected(0); tick(3_000) → [Speak("안경이 연결되었습니다")].
  - `shortDropIsSilent`: onConnected(0)+onBattery 처리 후 onDisconnected(10_000, 50) → []; onConnected(13_000); tick(20_000) → [] (연결 안내도 없음).
  - `longDropNotifiesSilently`: onDisconnected(10_000, 50); tick(15_000) → [SilentNotice("안경 연결이 끊겼습니다")].
  - `deadBatteryDropMessage`: onDisconnected(0, 5); tick(5_000) → [SilentNotice("배터리가 다 되어 연결이 끊겼습니다")].
  - `batteryWarnsOncePerThreshold`: 20→Speak("안경 배터리 20퍼센트"), 21→[], 20→[], 10→Speak("안경 배터리 10퍼센트").
  - `twentyDeferredWhileBusy`: onBattery(…,20,busy=true) → []; onBusyEnded → [Speak("안경 배터리 20퍼센트")].
  - `tenSpeaksEvenWhileBusy`: onBattery(…,10,busy=true) → [Speak("안경 배터리 10퍼센트")].
  - `connectDeferredWhileBusy`: 연결 안내도 busy 중이면 onBusyEnded 로 미룸.
  - `chargingResetsThresholds`: 20 안내 후 (25,true) → [], 이후 (20,false) → 다시 Speak.
- [ ] **Step 2:** 실행 → FAIL.
- [ ] **Step 3:** 구현 → PASS.
- [ ] **Step 4: Commit** `feat: 연결·끊김·배터리 안내 판단 로직`

---

### Task 8: 안경 스피커 음성과 조용한 알림 연결

**Files:**
- Create: `app/src/main/java/app/geminibridge/service/GlassesSpeaker.kt`
- Modify: `util/Notifier.kt` (조용한 채널 + `notifySilent`)
- Modify: `service/BridgeService.kt` (announcer 연결, 1초 tick)

**Interfaces:**
- Consumes: Task 6 `GlassesStatusStore`, Task 7 `StatusAnnouncer`, `Announcement`
- Produces:
```kotlin
class GlassesSpeaker(ctx: Context) {
    fun speak(text: String, inCall: Boolean): Boolean  // 안경 출력 장치 없으면 말하지 않고 false
    fun shutdown()
}
// Notifier
const val CHANNEL_STATUS = "glasses_status"      // IMPORTANCE_LOW, setSound(null,null), enableVibration(false)
fun notifySilent(ctx: Context, message: String)
```
- [ ] **Step 1:** `Notifier.notifySilent` + 채널(이름 "안경 연결 상태"). 알림 ID 는 `3001`.
- [ ] **Step 2:** `GlassesSpeaker`: `TextToSpeech(Locale.KOREAN)`. `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` 에 `TYPE_BLUETOOTH_A2DP` 또는 (inCall 일 때) `TYPE_BLUETOOTH_SCO` 가 없으면 false. 속성: 평소 `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, inCall 이면 `USAGE_VOICE_COMMUNICATION`.
- [ ] **Step 3:** BridgeService: `StatusAnnouncer` 인스턴스, 링크 상태 변화·배터리·busy(`scoAudioOn || translateActive`) 종료를 연결하고 1초 주기 `tick`. 결과 처리: `Speak` → `speaker.speak(text, inCall = scoAudioOn)`, false 면 `notifySilent(text)`; `SilentNotice` → `notifySilent`. 모든 안내를 `EventLog.add("status", …)` 로 남김.
- [ ] **Step 4:** 빌드·테스트 PASS.
- [ ] **Step 5: 기기 확인(Seeker)** — (a) 안경 끄기 → 6초 뒤 소리 없는 알림, 폰에서 소리 없음. (b) 안경 켜기 → 안경에서 "안경이 연결되었습니다. 배터리 NN퍼센트", 폰 스피커 무음. (c) Live 중 `adb shell am broadcast -a app.geminibridge.DEBUG_BUTTON` 류 디버그로 10% 가짜 배터리를 주입할 수 있게 디버그 경로가 없다면, 로그로 `Speak` 가 inCall=true 로 나갔는지와 귀로 들리는지를 확인. 안경으로 안 나오면 inCall 경로를 `notifySilent` 로 대체하고 그 사실을 커밋 메시지에 적는다.
- [ ] **Step 6: Commit** `feat: 안경 연결·배터리 음성 안내와 소리 없는 끊김 알림`

---

### Task 9: 번역 반복 막기

**Files:**
- Create: `app/src/main/java/app/geminibridge/a11y/TranslateRepeatDetector.kt`
- Modify: `a11y/LiveClickerService.kt` (번역 앱 이벤트 처리, `requestTranslateRestart()`)
- Modify: `service/BridgeService.kt` (`perform(OPEN_TRANSLATE)` 켜기 때 음량 재적용)
- Test: `app/src/test/java/app/geminibridge/a11y/TranslateRepeatDetectorTest.kt`

**Interfaces:**
- Produces:
```kotlin
class TranslateRepeatDetector(windowLines: Int = 12, minRepeats: Int = 4, cooldownMs: Long = 30_000L) {
    /** 번역 화면 대화 글 목록(위→아래). 마지막 줄이 최근 windowLines 줄 안에 minRepeats 번 이상이면 true(쿨다운 중엔 false). */
    fun onTranscript(lines: List<String>, nowMs: Long): Boolean
}
// LiveClickerService.Companion
fun requestTranslateRestart()   // TRANSLATE_MIC_TOGGLE(일시정지) → TRANSLATE_ENTRY(재개)
```
- [ ] **Step 1: 실패 테스트**
  - `fourRepeatsTrigger`: ["A","감사합니다","A","감사합니다","A","감사합니다","A"] (원문·번역 번갈아) → true.
  - `threeRepeatsDoNotTrigger`: "A" 3번 → false.
  - `cooldownSuppresses`: 트리거 후 10초 뒤 같은 목록 → false; 31초 뒤 → true.
  - `blankIgnored`: 빈 줄만 → false.
- [ ] **Step 2:** 실행 → FAIL. **Step 3:** 구현 → PASS.
- [ ] **Step 4:** LiveClickerService `onAccessibilityEvent`: 번역 패키지의 `TYPE_WINDOW_CONTENT_CHANGED` 를 지금은 버리는데, 단계가 진행 중이 아닐 때 1초에 한 번만 번역 창 글을 모아(기존 `translatePaused` 의 순회 방식, 2글자 이상, 화면 UI 문구 `PAUSED_HINTS`·언어 이름 제외 불필요 — 반복 기준이 4회라 1회 문구는 무시됨) detector 에 넣고, true 면 로그 `"번역 반복 감지 → 재시작"` 후 `requestTranslateRestart()`.
- [ ] **Step 5:** BridgeService `OPEN_TRANSLATE` 켜기 분기에서 `WakeActivity.launchTranslate` 전에 `VendorGlassesLink.applySystemSoundLevel(deviceStore)`.
- [ ] **Step 6:** 빌드·테스트 PASS.
- [ ] **Step 7: 기기 확인(Seeker)** — 안경 껐다 켠 직후(음량 10) 녹음 길게 → 로그에 `안경 시스템 음량 10 → …` 이 번역 시작 때 찍힘, 20초 무음에 반복 없음. 일부러 반복을 만들 수 있으면(음량 설정을 10으로) `번역 반복 감지 → 재시작` 확인.
- [ ] **Step 8: Commit** `fix: 번역 시작 때 안경 음량 재설정 + 반복 감지 시 번역 재시작`

---

### Task 10: 첫 화면 대시보드(시안 B)·로그·설정 화면

**Files:**
- Create: `app/src/main/java/app/geminibridge/ui/HomeScreen.kt`, `ui/LogScreen.kt`, `ui/SettingsScreen.kt`, `ui/GlassesCard.kt`
- Modify: `app/src/main/java/app/geminibridge/MainActivity.kt` (BridgeScreen 내용을 세 화면으로 옮기고 화면 전환만 남김)
- Modify: `glasses/DeviceStore.kt` (`forget()` — lastMac·lastName·p2pAddress 지움)

**Interfaces:**
- Consumes: `GlassesStatusStore.status`, 기존 `EventLog`, `MappingStore`, 기존 체크리스트 함수들
- Produces: `enum class Screen { HOME, LOG, SETTINGS, SCAN }` (MainActivity 안 `rememberSaveable` 상태, 뒤로가기는 `BackHandler` 로 HOME)

- [ ] **Step 1:** 기존 `BridgeScreen` 섹션을 그대로 옮긴다: "설정 체크리스트"·셔터 지연·사진 질문·안경 음량 → SettingsScreen; 로그 카드 → LogScreen(전체 높이, 지우기 + 공유 버튼: `Intent.ACTION_SEND` text/plain 으로 `EventLog` 전체); 스캔 UI → SCAN 화면.
- [ ] **Step 2:** HomeScreen(위→아래): 상단 바 "Gemini Bridge" + 📜(LOG) ⚙︎(SETTINGS) 아이콘 → 체크리스트에 문제 있으면 경고 줄(누르면 SETTINGS) → `GlassesCard` → 버튼 매핑 요약(녹음 1회/길게/2회, 사진 1회/2회 "비어 있음") → 도움말 한 줄 `"Gemini 가 말하는 중에는 사진 버튼이 안 먹습니다. 말을 끊고(아무 말이나) 누르세요."`.
- [ ] **Step 3:** `GlassesCard`: 👓 이름, 상태 점(READY 초록/CONNECTING 주황/DISCONNECTED 회색)+글, 배터리 막대와 %·충전 표시(값 없으면 숨김), 착용(null 이면 숨김), Live/번역 칩, 아이콘 버튼 4개: 다시 연결(`VendorGlassesLink.connect(lastMac)`), 연결 끊기(`disconnect()`), 페어링 삭제(확인 대화상자 → `disconnect()` + `deviceStore.forget()` + "시스템 블루투스 페어링도 해제하려면 설정을 엽니다" 버튼으로 `Settings.ACTION_BLUETOOTH_SETTINGS`), 새 안경(SCAN). 저장된 안경 없으면 카드 대신 "안경 추가" 큰 버튼.
- [ ] **Step 4:** 빌드·테스트 PASS.
- [ ] **Step 5: 기기 확인(Seeker)** — 설치 후 `adb exec-out screencap -p` 로 홈·로그·설정 화면을 찍어 확인: 배터리 %가 상시 알림과 같음, 끊기/다시 연결 버튼 동작, 로그 공유 시트 열림, 폰 너비에서 가로 스크롤 없음.
- [ ] **Step 6: Commit** `feat: 첫 화면 안경 대시보드 + 로그·설정 별도 화면`

---

### Task 11: 사진 2회 신호 측정과 전체 기기 검증

**Files:**
- Modify: 메모리 작업자 메모리 `glasses-button-behavior.md` (사진 2회 결과 한 줄)

- [ ] **Step 1:** Seeker 로그 수집(`logcat | grep -E "GeminiBridge/|HeadsetStateMachine"`) 상태에서 사용자가 Live 밖·Live 중 각각 사진 2회 → 오는 신호를 기록(현재 코드상 Live 밖은 0x0B 온도 + workType=2 동영상 시작으로 보임). 메모리에 한 줄 추가. 매핑은 바꾸지 않는다(설계: 측정 후 별도 결정).
- [ ] **Step 2:** 두 기기에 `./gradlew :app:installDebug --offline` 후 설계 6장 검증 목록을 순서대로 실행하고 각 결과(성공/실패 횟수)를 표로 사용자에게 보고. 갤럭시는 "사진 촬영 후 첨부까지" 동작이 유지되는지 포함.
- [ ] **Step 3:** 실패 항목이 있으면 superpowers:systematic-debugging 으로 원인부터 찾는다(이 계획 안에서 추측 수정 금지).
