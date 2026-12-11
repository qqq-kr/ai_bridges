# Gemini Bridge 설계 요약

작성일: 2026-12-09 · 상태: 합의됨 (대화에서 확정)

## 목표
스마트 안경의 버튼을 누르면 **폰에 설치된 Gemini 앱**의 Live 가 켜지고,
사진 버튼을 누르면 안경 사진이 Gemini 로 넘어가는 개인용 안드로이드 앱.

## 확정된 결정
1. **Gemini API 를 쓰지 않는다.** 폰의 Gemini 앱을 실행하고 접근성 서비스로 Live 버튼을 누른다.
2. 원본 저장소 공개된 대체 앱·SDK 저장소(v2.6.0)에서
   **벤더 SDK AAR 과 BLE·버튼·사진 수신 코드만** 참고해 새로 작게 만든다. 원본을 통째로 포크하지 않는다.
3. 오디오는 안드로이드가 처리한다. 안경이 블루투스 헤드셋(HFP/SCO)으로 붙고 Gemini Live 가 그것을 쓴다.
4. 개인용 사이드로딩 전제. Play 스토어 배포 안 함(벤더 AAR 재배포 불가, 접근성 정책).

## 구조
```
[안경] ─BLE(벤더 SDK)─▶ BridgeService(포그라운드, connectedDevice)
                          ├ NotifyParser: loadData → GlassesEvent
                          ├ ButtonMapping: GlassesEvent → BridgeAction
                          ├ StartLive/ToggleLive → WakeActivity(화면 켜기·잠금 넘기기)
                          │                         → Gemini 실행 → LiveClickerService(접근성) 클릭
                          └ SharePhoto → 썸네일 수신 → FileProvider → ACTION_SEND(Gemini)
[안경] ─블루투스 오디오(HFP)─▶ Gemini Live 마이크/스피커
```

## 원본에서 확인한 사실 (근거: 원본 MainActivity.kt:1700-1780 등)
- SDK 초기화: `LargeDataHandler.getInstance()`, `BleOperateManager.getInstance(app)`, `.setApplication(app)`, `.init()`,
  `BleAction.getIntentFilter()` 로 `QCBluetoothCallbackCloneReceiver` 하위 클래스를 `LocalBroadcastManager` 에 등록,
  `BleBaseControl.getInstance(ctx).setmContext(app)`.
- 연결 준비 완료 신호: 리시버의 `onServiceDiscovered()` 에서 `LargeDataHandler.getInstance().initEnable()` 호출 후
  `BleOperateManager.getInstance().isReady = true`. 끊김: `connectStatue(device, false)`.
- 스캔: `BleScannerHelper.getInstance().scanDevice(ctx, null, callback)` / `stopScan(ctx)`. 연결: `BleOperateManager.getInstance().connectDirectly(mac)`.
- 안경 알림: `LargeDataHandler.getInstance().addOutDeviceListener(id, GlassesDeviceNotifyListener)`,
  `parseData(cmdType, rsp)` 의 `rsp.loadData[6]` 이 이벤트 종류.
  - `0x03` + `loadData[7]==1` → **AI 버튼 누름**
  - `0x02` → **사진 촬영 완료(사진 버튼 또는 촬영 명령)**
  - `0x05`/`0x0b` → 배터리·온도
- 촬영 명령: `glassesControl(byteArrayOf(2,1,1))`, 화질 설정: `glassesControl(byteArrayOf(2,1,6,q,q))`.
- 썸네일 수신: 원본 `glasses/ThumbnailReceiver.kt` (`PictureThumbnailsResponse`).
- 벤더 AAR 이 쓰는 의존성: `org.greenrobot:eventbus:3.2.0`, `androidx.localbroadcastmanager:localbroadcastmanager:1.1.0`.
  난독화 규칙 `-keep class com.oudmon.** { *; }`.

## 범위 밖 (이번 계획에서 하지 않음)
- 실시간 영상(Wi-Fi Direct RTSP + 화면 공유) — 별도 계획으로.
- 다른 안경 기종, 로컬 LLM, 서버, 미디어 동기화, OTA.
