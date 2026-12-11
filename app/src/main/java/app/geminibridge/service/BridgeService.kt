package app.geminibridge.service

import android.Manifest
import android.app.KeyguardManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.geminibridge.a11y.LiveClickerService
import app.geminibridge.gemini.WakeActivity
import app.geminibridge.glasses.DeviceStore
import app.geminibridge.glasses.GlassesEvent
import app.geminibridge.glasses.LinkState
import app.geminibridge.glasses.MediaPhotoDetector
import app.geminibridge.glasses.ReconnectPolicy
import app.geminibridge.glasses.ScoButtonPulseDetector
import app.geminibridge.glasses.VendorGlassesLink
import app.geminibridge.log.EventLog
import app.geminibridge.mapping.BridgeAction
import app.geminibridge.mapping.ButtonKey
import app.geminibridge.photo.PhotoFlowGuard
import app.geminibridge.glasses.BatteryReading
import app.geminibridge.glasses.GlassesStatusStore
import app.geminibridge.glasses.notificationText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.geminibridge.mapping.Debouncer
import app.geminibridge.mapping.MappingStore
import android.content.pm.ApplicationInfo
import app.geminibridge.photo.GeminiShare
import app.geminibridge.photo.ThumbnailFetcher
import app.geminibridge.util.Notifier
import app.geminibridge.video.GlassesCameraActivity
import app.geminibridge.video.GlassesLiveVideoController
import com.oudmon.ble.base.bluetooth.BleOperateManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class BridgeService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val debouncer = Debouncer(windowMs = 1_000L)
    private var debugReceiverRegistered = false

    @Volatile
    private var observeOnly = false
    private var lastVolume: com.oudmon.ble.base.communication.bigData.resp.VolumeControlResponse? = null
    private var lastTemperatureAtMs = 0L
    private var scoOnSinceMs = 0L

    /** Live 화면인데 통화 음성이 쉬는 중(갤럭시)에 사진 버튼 — 일시정지 흐름으로 보낸다. */
    @Volatile
    private var forceLivePauseFlow = false

    /** 사진 흐름 중·직후의 겹친 사진 누름을 막는다 */
    private val photoGuard = PhotoFlowGuard()

    /** 안경이 원본을 직접 찍은 뒤의 Live 사진(일반 촬영 신호) — AI 촬영 전에 0.35초 쉰다. */
    @Volatile
    private var livePhotoFromOwnShot = false

    /** 앱이 켠 실시간 번역이 돌고 있는지(번역은 통화 음성 SCO 를 켜서 Live 처럼 녹음 버튼이 막힐 수 있다). */
    @Volatile
    private var translateActive = false
        set(value) {
            field = value
            GlassesStatusStore.update { it.copy(translating = value) }
        }

    /** 개발용: adb shell am broadcast -a app.geminibridge.DEBUG_BUTTON -p app.geminibridge --es key ai|photo */
    private val debugButtonReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (val key = intent?.getStringExtra("key")) {
                "ai" -> { EventLog.add("debug", "가짜 AI 버튼 누름 주입"); onAiButtonPress() }
                "ai2" -> { EventLog.add("debug", "가짜 '안경 AI 사진(녹음 2회)' 주입"); onGlassesAiPhoto() }
                "observe_on" -> { observeOnly = true; EventLog.add("debug", "관찰 모드 켜짐 — 버튼 신호는 기록만 하고 동작 안 함") }
                "query" -> serviceScope.launch {
                    val r = app.geminibridge.glasses.GlassesCommands.queue.send(byteArrayOf(0x02, 0x04))
                    EventLog.add("debug", "상태 조회(02 04): ${r?.summary() ?: "응답 없음"}")
                }
                "probe" -> serviceScope.launch {
                    val r = app.geminibridge.glasses.GlassesCommands.queue.send(byteArrayOf(0x02, 0x01, 0x06, 0x02, 0x02))
                    EventLog.add("debug", "바쁨 확인(02 01 06): ${r?.summary() ?: "응답 없음"}")
                }
                "vol_get" -> com.oudmon.ble.base.communication.LargeDataHandler.getInstance().getVolumeControl { _, r ->
                    EventLog.add("debug", "안경 음량: 음악 ${r.minVolumeMusic}~${r.maxVolumeMusic} 현재 ${r.currVolumeMusic} / " +
                        "통화 ${r.minVolumeCall}~${r.maxVolumeCall} 현재 ${r.currVolumeCall} / " +
                        "시스템 ${r.minVolumeSystem}~${r.maxVolumeSystem} 현재 ${r.currVolumeSystem} / 종류 ${r.currVolumeType}")
                    lastVolume = r
                }
                "vol_sys" -> {
                    val v = intent.getIntExtra("v", 0)
                    val r = lastVolume
                    if (r == null) {
                        EventLog.add("debug", "먼저 vol_get")
                    } else {
                        com.oudmon.ble.base.communication.LargeDataHandler.getInstance().setVolumeControl(
                            r.minVolumeMusic, r.maxVolumeMusic, r.currVolumeMusic,
                            r.minVolumeCall, r.maxVolumeCall, r.currVolumeCall,
                            r.minVolumeSystem, r.maxVolumeSystem, v, r.currVolumeType,
                        )
                        EventLog.add("debug", "안경 시스템 음량 → $v 설정 요청")
                    }
                }
                "sound_off" -> { com.oudmon.ble.base.communication.LargeDataHandler.getInstance().speakSoundSwitch(false); EventLog.add("debug", "speakSoundSwitch(false)") }
                "sound_on" -> { com.oudmon.ble.base.communication.LargeDataHandler.getInstance().speakSoundSwitch(true); EventLog.add("debug", "speakSoundSwitch(true)") }
                "tr_start" -> { EventLog.add("debug", "번역 켜기 주입"); WakeActivity.launchTranslate(this@BridgeService, stop = false) }
                "tr_stop" -> { EventLog.add("debug", "번역 끄기 주입"); WakeActivity.launchTranslate(this@BridgeService, stop = true) }
                "observe_off" -> { observeOnly = false; EventLog.add("debug", "관찰 모드 꺼짐") }
                "photo" -> {
                    EventLog.add("debug", "가짜 사진 버튼 주입")
                    perform(mappingStore.load().photo, needAiThumbnailTrigger = true)
                }
                else -> EventLog.add("debug", "알 수 없는 key=$key")
            }
        }
    }
    private val mediaPhotoDetector = MediaPhotoDetector()
    private val scoButtonDetector = ScoButtonPulseDetector()
    private val photoCaptureActive = AtomicBoolean(false)
    private val btEnabled = MutableStateFlow(true)

    @Volatile
    private var pendingPhotoReady: CompletableDeferred<Unit>? = null

    /** 안경 통화 음성(SCO)이 켜져 있는지 — Gemini Live 중이면 켜진다. 켜져 있으면 BLE 전송이 조각당 ~1.2초로 느려진다. */
    @Volatile
    private var scoAudioOn = false

    @Volatile
    private var scoOffWaiter: CompletableDeferred<Unit>? = null

    private lateinit var deviceStore: DeviceStore
    private lateinit var mappingStore: MappingStore

    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var btReceiverRegistered = false
    private var btEventThread: android.os.HandlerThread? = null

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    when (state) {
                        BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                            btEnabled.value = false
                            scoButtonDetector.reset()
                            EventLog.add("service", "블루투스 꺼짐 — 재연결 일시 중지")
                            if (hasBluetoothConnect()) {
                                runCatching {
                                    BleOperateManager.getInstance().setBluetoothTurnOff(false)
                                    VendorGlassesLink.disconnect()
                                }
                            }
                            GlassesStatusStore.update { it.copy(link = LinkState.DISCONNECTED) }
                        }
                        BluetoothAdapter.STATE_ON -> {
                            btEnabled.value = true
                            reconnectAttempt = 0
                            EventLog.add("service", "블루투스 켜짐 — 재연결 재개")
                            if (hasBluetoothConnect()) {
                                runCatching { BleOperateManager.getInstance().setBluetoothTurnOff(true) }
                            }
                            tryConnectSavedDevice()
                        }
                    }
                }

                BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED -> {
                    val prev = intent.getIntExtra(BluetoothHeadset.EXTRA_PREVIOUS_STATE, -1)
                    val curr = intent.getIntExtra(BluetoothHeadset.EXTRA_STATE, -1)
                    @Suppress("DEPRECATION")
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val savedMac = deviceStore.lastMac
                    if (savedMac != null && device?.address != null && !device.address.equals(savedMac, ignoreCase = true)) {
                        return
                    }
                    val liveActive = LiveClickerService.liveActive.value
                    val ready = VendorGlassesLink.state.value == LinkState.READY
                    EventLog.add("bt", "HFP SCO 상태 변경: $prev -> $curr (live=$liveActive, ready=$ready)")
                    val nowMs = System.currentTimeMillis()
                    val scoUpForMs = if (scoAudioOn) nowMs - scoOnSinceMs else 0L
                    if (curr == ScoButtonPulseDetector.STATE_AUDIO_CONNECTED && !scoAudioOn) scoOnSinceMs = nowMs
                    scoAudioOn = curr == ScoButtonPulseDetector.STATE_AUDIO_CONNECTED
                    if (curr == ScoButtonPulseDetector.STATE_AUDIO_DISCONNECTED) scoOffWaiter?.complete(Unit)
                    if (!ready) return
                    if (prev == ScoButtonPulseDetector.STATE_AUDIO_CONNECTED && curr == ScoButtonPulseDetector.STATE_AUDIO_DISCONNECTED) {
                        checkHangupWithoutReconnect(scoUpForMs = nowMs - scoOnSinceMs)
                    }
                    val triggered = scoButtonDetector.onAudioStateChanged(
                        prevState = prev,
                        newState = curr,
                        liveActive = liveActive || translateActive || LiveClickerService.foregroundPackage() == WakeActivity.TRANSLATE_PKG,
                        nowMs = System.currentTimeMillis(),
                        scoUpForMs = scoUpForMs,
                    )
                    if (triggered) {
                        if (GlassesLiveVideoController.isActive) {
                            EventLog.add("video", "실시간 카메라 중 안경 버튼(SCO 펄스) — 즉시 프레임 갱신")
                            GlassesLiveVideoController.requestImmediateFrame()
                            return
                        }
                        if (!debouncer.allow(ButtonKey.PHOTO)) {
                            EventLog.add("mapping", "연타 무시: PHOTO(SCO)")
                            return
                        }
                        if (isTranslating()) {
                            EventLog.add("mapping", "번역 중 사진 버튼 -> 번역 끄기")
                            stopTranslate()
                            return
                        }
                        val action = mappingStore.load().actionFor(GlassesEvent.PhotoReady)
                        EventLog.add("mapping", "Live 중 안경 버튼(SCO 펄스) 감지 -> action=$action")
                        perform(action, needAiThumbnailTrigger = true)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        deviceStore = DeviceStore(this)
        mappingStore = MappingStore(this)
        LiveClickerService.onSequenceFailed = { photoGuard.abort() }
        btEnabled.value = isBluetoothEnabled()

        val initialText = statusTextFor(VendorGlassesLink.state.value)
        ServiceCompat.startForeground(
            this,
            Notifier.SERVICE_NOTIFICATION_ID,
            Notifier.buildServiceNotification(this, initialText),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        _running.value = true
        EventLog.add("service", "BridgeService 시작됨")

        registerBluetoothReceiver()
        syncScoStateFromHeadset()
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            ContextCompat.registerReceiver(
                this,
                debugButtonReceiver,
                IntentFilter(ACTION_DEBUG_BUTTON),
                ContextCompat.RECEIVER_EXPORTED,
            )
            debugReceiverRegistered = true
        }
        observeLinkAndReconnect()
        observeStatusForNotification()
        observeStatusForAnnouncements()
        observeGlassesEvents()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (VendorGlassesLink.state.value == LinkState.DISCONNECTED && btEnabled.value) {
            tryConnectSavedDevice()
        }
        if (intent?.action == ACTION_QUICK) handleQuick(intent)
        return START_STICKY
    }

    override fun onDestroy() {
        LiveClickerService.onSequenceFailed = null
        speaker?.shutdown()
        speaker = null
        reconnectJob?.cancel()
        if (debugReceiverRegistered) {
            runCatching { unregisterReceiver(debugButtonReceiver) }
            debugReceiverRegistered = false
        }
        if (btReceiverRegistered) {
            runCatching { unregisterReceiver(bluetoothStateReceiver) }
            btReceiverRegistered = false
            btEventThread?.quitSafely()
            btEventThread = null
        }
        serviceScope.cancel()
        _running.value = false
        EventLog.add("service", "BridgeService 중지됨")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 서비스가 Live 도중에 (재)시작되면 SCO 방송을 놓쳐 scoAudioOn 이 false 로 남는다 — 헤드셋에 직접 물어 맞춘다. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun syncScoStateFromHeadset() {
        if (!hasBluetoothConnect()) return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        runCatching {
            adapter.getProfileProxy(this, object : android.bluetooth.BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                    val headset = proxy as BluetoothHeadset
                    val on = runCatching { headset.connectedDevices.any { headset.isAudioConnected(it) } }.getOrDefault(false)
                    scoAudioOn = on
                    EventLog.add("bt", "시작 시 통화 음성(SCO) 상태: ${if (on) "켜짐" else "꺼짐"}")
                    adapter.closeProfileProxy(android.bluetooth.BluetoothProfile.HEADSET, proxy)
                }

                override fun onServiceDisconnected(profile: Int) = Unit
            }, android.bluetooth.BluetoothProfile.HEADSET)
        }
    }

    private fun registerBluetoothReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
        }
        // 메인 스레드가 아닌 별도 스레드에서 받는다: 접근성 화면 읽기가 Gemini 응답을 기다리며 메인 스레드를 붙잡으면
        // Live 중 사진 버튼(통화 펄스)이 12초 늦게 한꺼번에 처리됐다(2026-12-11 13:15:59, 시스템은 0.3초 만에 전달)
        val thread = android.os.HandlerThread("bt-events").also { it.start() }
        btEventThread = thread
        ContextCompat.registerReceiver(
            this,
            bluetoothStateReceiver,
            filter,
            null,
            android.os.Handler(thread.looper),
            ContextCompat.RECEIVER_EXPORTED,
        )
        btReceiverRegistered = true
    }

    /** 상시 알림 글을 안경 상태 하나에서 만든다: "안경 연결됨 · 배터리 21%" */
    private fun observeStatusForNotification() {
        serviceScope.launch {
            GlassesStatusStore.status.map { it.notificationText() }.distinctUntilChanged().collect { text ->
                Notifier.updateServiceNotification(this@BridgeService, text)
            }
        }
        serviceScope.launch {
            LiveClickerService.liveActive.collect { on -> GlassesStatusStore.update { it.copy(liveOn = on) } }
        }
    }

    private val announcer = StatusAnnouncer()
    private var speaker: GlassesSpeaker? = null

    /** Live·번역 중이면 안내(연결·배터리 20%)를 미룬다 */
    private fun isBusyForAnnounce(): Boolean = scoAudioOn || translateActive

    /** 연결·끊김·배터리 변화 → StatusAnnouncer → 안경 음성 또는 소리 없는 알림 (설계 5.6) */
    private fun observeStatusForAnnouncements() {
        speaker = GlassesSpeaker(this) { deviceStore.lastName }
        serviceScope.launch {
            var wasReady = false
            GlassesStatusStore.status.map { it.link }.distinctUntilChanged().collect { link ->
                val now = System.currentTimeMillis()
                if (link == LinkState.READY) {
                    wasReady = true
                    deliver(announcer.onConnected(now))
                } else if (wasReady) {
                    // 이번 실행에서 한 번이라도 연결됐던 뒤의 끊김만 안내한다(앱 시작 때 '끊김' 오보 방지)
                    wasReady = false
                    deliver(announcer.onDisconnected(now, GlassesStatusStore.status.value.battery?.percent))
                    // 다시 붙었을 때 같은 배터리 값도 '새 값'으로 받아 연결 안내에 넣도록 비운다
                    GlassesStatusStore.update { it.copy(battery = null) }
                }
            }
        }
        serviceScope.launch {
            GlassesStatusStore.status.map { it.battery }.distinctUntilChanged().collect { b ->
                if (b != null) deliver(announcer.onBattery(System.currentTimeMillis(), b, isBusyForAnnounce()))
            }
        }
        serviceScope.launch {
            var wasBusy = false
            while (true) {
                delay(1_000L)
                val now = System.currentTimeMillis()
                val busy = isBusyForAnnounce()
                if (wasBusy && !busy) deliver(announcer.onBusyEnded(now))
                wasBusy = busy
                deliver(announcer.tick(now, busy))
            }
        }
    }

    private var batteryJob: kotlinx.coroutines.Job? = null

    /**
     * 연결 직후 배터리를 묻고, 응답이 없으면 다시 묻는다(12:19 실측: 연결이 3초 사이로 흔들려 첫 조회가 사라짐).
     * 연결돼 있는 동안 5분마다 갱신한다(0x05 알림은 Live·번역 중에만 온다).
     */
    private fun startBatteryRefresh() {
        batteryJob?.cancel()
        GlassesStatusStore.update { it.copy(battery = null) }
        batteryJob = serviceScope.launch {
            var quickRetries = 5
            while (VendorGlassesLink.state.value == LinkState.READY) {
                VendorGlassesLink.requestBattery { b -> GlassesStatusStore.update { it.copy(battery = b) } }
                val waitingFirst = GlassesStatusStore.status.value.battery == null && quickRetries-- > 0
                delay(if (waitingFirst) 4_000L else BATTERY_REFRESH_MS)
                if (GlassesStatusStore.status.value.battery != null) quickRetries = 0
            }
        }
    }

    /** 저장된 이름이 없으면(주소로만 연결한 경우) 블루투스에 등록된 기기 이름을 쓴다. */
    private fun fillGlassesNameIfMissing() {
        if (!deviceStore.lastName.isNullOrBlank()) return
        val mac = deviceStore.lastMac ?: return
        if (!hasBluetoothConnect()) return
        val name = runCatching {
            getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(mac)?.name
        }.getOrNull()
        if (!name.isNullOrBlank()) {
            deviceStore.lastName = name
            GlassesStatusStore.update { it.copy(name = name) }
            EventLog.add("ble", "안경 이름 저장: $name")
        }
    }

    private fun isKeyguardLocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** 폰이 잠겨 있으면 안경으로 "휴대폰 잠금을 풀어 주세요" — 안경만 쓰고 있으면 잠금 화면이 뜬 줄 모른다 */
    private fun hintUnlockIfLocked() {
        val km = getSystemService(KeyguardManager::class.java) ?: return
        if (!app.geminibridge.gemini.UnlockHint.shouldSpeak(km.isKeyguardLocked, km.isDeviceLocked)) return
        EventLog.add("wake", "폰 잠김 — 잠금 해제 안내")
        deliver(listOf(Announcement.Speak("휴대폰 잠금을 풀어 주세요")))
    }

    /**
     * 사진 흐름의 클릭 단계는 잠금이 풀린 뒤에 시작한다. 잠긴 채 시작하면 'Live 켜기'가 시간 초과로 실패했다(2026-12-11 검토).
     * 풀리지 않으면 흐름을 멈추고 알린다.
     */
    private suspend fun awaitUnlocked(timeoutMs: Long = UNLOCK_WAIT_MS): Boolean {
        if (!isKeyguardLocked()) return true
        EventLog.add("wake", "사진 흐름: 잠금 해제 기다림(최대 ${timeoutMs / 1000}초)")
        val ok = withTimeoutOrNull(timeoutMs) {
            while (isKeyguardLocked()) delay(300L)
            true
        } == true
        if (ok) {
            EventLog.add("wake", "잠금 해제 확인 — 사진 흐름 계속")
            delay(600L) // 해제 직후 Gemini 가 앞으로 올 시간
        } else {
            photoGuard.abort()
            Notifier.notifyAlert(this, "폰 잠금이 풀리지 않아 사진 설명을 멈췄습니다")
        }
        return ok
    }

    private fun deliver(list: List<Announcement>) {
        for (a in list) {
            when (a) {
                is Announcement.Speak -> {
                    val spoken = speaker?.speak(a.text, inCall = scoAudioOn) == true
                    if (!spoken) Notifier.notifySilent(this, a.text)
                }
                is Announcement.SilentNotice -> Notifier.notifySilent(this, a.text)
            }
        }
    }

    private fun observeLinkAndReconnect() {
        serviceScope.launch {
            combine(VendorGlassesLink.state, btEnabled) { linkState, btOn ->
                linkState to btOn
            }.collect { (linkState, btOn) ->
                when (linkState) {
                    LinkState.READY -> {
                        reconnectJob?.cancel()
                        reconnectJob = null
                        reconnectAttempt = 0
                        GlassesStatusStore.update {
                            it.copy(link = LinkState.READY, name = deviceStore.lastName, lastConnectedAtMs = System.currentTimeMillis())
                        }
                        fillGlassesNameIfMissing()
                        startBatteryRefresh()
                        VendorGlassesLink.syncClock()
                        VendorGlassesLink.logDeviceInfo()
                        VendorGlassesLink.applySystemSoundLevel(deviceStore)
                        VendorGlassesLink.queryMediaCount { photos, videos, audio ->
                            mediaPhotoDetector.seed(photos, videos, audio)
                        }
                    }
                    LinkState.CONNECTING -> {
                        GlassesStatusStore.update { it.copy(link = LinkState.CONNECTING) }
                        scheduleConnectTimeoutWatchdog()
                    }
                    LinkState.DISCONNECTED -> {
                        mediaPhotoDetector.reset()
                        if (!btOn) {
                            reconnectJob?.cancel()
                            reconnectJob = null
                            GlassesStatusStore.update { it.copy(link = LinkState.DISCONNECTED) }
                        } else {
                            val mac = deviceStore.lastMac
                            if (mac.isNullOrBlank()) {
                                GlassesStatusStore.update { it.copy(link = LinkState.DISCONNECTED) }
                            } else {
                                GlassesStatusStore.update { it.copy(link = LinkState.CONNECTING) }
                                scheduleReconnect(mac)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun scheduleReconnect(mac: String) {
        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            val waitMs = ReconnectPolicy.delayMs(reconnectAttempt)
            reconnectAttempt++
            EventLog.add("service", "재연결 예약: ${waitMs}ms 후 (시도 #$reconnectAttempt, $mac)")
            delay(waitMs)
            if (btEnabled.value && VendorGlassesLink.state.value == LinkState.DISCONNECTED) {
                if (hasBluetoothConnect()) {
                    VendorGlassesLink.connect(mac)
                } else {
                    EventLog.add("service", "블루투스 권한 없음 — 재연결 대기")
                }
            }
        }
    }

    private fun scheduleConnectTimeoutWatchdog() {
        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            delay(CONNECT_WATCHDOG_MS)
            if (VendorGlassesLink.state.value == LinkState.CONNECTING) {
                EventLog.add("service", "연결 응답 지연 — 재시도 전환")
                val mac = deviceStore.lastMac
                if (btEnabled.value && !mac.isNullOrBlank() && hasBluetoothConnect()) {
                    VendorGlassesLink.disconnect()
                }
            }
        }
    }

    private fun observeGlassesEvents() {
        serviceScope.launch {
            VendorGlassesLink.events.collect { event ->
                when (event) {
                    GlassesEvent.AiButton -> onAiButtonPress()
                    GlassesEvent.GlassesAiPhoto -> {
                        if (GlassesLiveVideoController.onPhotoReadyEvent()) return@collect
                        pendingPhotoReady?.let {
                            EventLog.add("photo", "앱 요청 대기 중 안경 AI 사진 신호 — 요청 사진으로 처리")
                            it.complete(Unit)
                            return@collect
                        }
                        onGlassesAiPhoto()
                    }

                    GlassesEvent.PhotoReady -> {
                        if (GlassesLiveVideoController.onPhotoReadyEvent()) {
                            return@collect
                        }
                        val waiter = pendingPhotoReady
                        if (waiter != null) {
                            EventLog.add("photo", "요청한 AI 썸네일 준비 완료(0x02) 수신")
                            waiter.complete(Unit)
                            return@collect
                        }
                        if (System.currentTimeMillis() - VendorGlassesLink.lastAppShutterAtMs < APP_SHUTTER_ECHO_MS) {
                            EventLog.add("photo", "앱이 찍은 사진의 늦은 준비 신호(0x02) — 무시")
                            return@collect
                        }
                        if (!debouncer.allow(ButtonKey.PHOTO)) {
                            EventLog.add("mapping", "연타 무시: PHOTO(0x02)")
                            return@collect
                        }
                        val action = mappingStore.load().actionFor(event)
                        EventLog.add("mapping", "event=$event -> action=$action")
                        perform(action, needAiThumbnailTrigger = false)
                    }

                    is GlassesEvent.MediaCount -> {
                        val isNewPhoto = mediaPhotoDetector.onMediaCount(event)
                        val nowMs = System.currentTimeMillis()
                        val byAppShutter = nowMs - VendorGlassesLink.lastAppShutterAtMs < APP_SHUTTER_ECHO_MS
                        if (GlassesLiveVideoController.isActive) {
                            // 카메라 화면 중 안경 버튼 = 방금 찍힌 그 사진으로 화면 갱신 (2026-12-10: 예전엔 무시돼 버튼이 안 먹었다)
                            if (isNewPhoto && !byAppShutter && debouncer.allow(ButtonKey.PHOTO)) {
                                EventLog.add("mapping", "카메라 화면 중 안경 버튼 사진(photos=${event.photos}) → 그 사진으로 갱신")
                                GlassesLiveVideoController.onPhysicalPhotoTaken(nowMs)
                            }
                            return@collect
                        }
                        if (photoCaptureActive.get() || byAppShutter) {
                            return@collect
                        }
                        if (!isNewPhoto) {
                            return@collect
                        }
                        if (!debouncer.allow(ButtonKey.PHOTO)) {
                            EventLog.add("mapping", "연타 무시: PHOTO(0x01)")
                            return@collect
                        }
                        val action = mappingStore.load().actionFor(GlassesEvent.PhotoReady)
                        EventLog.add("mapping", "카메라 버튼 사진 감지(photos=${event.photos}) -> action=$action")
                        if (isTranslating()) {
                            // 번역이 듣기만 할 땐 통화 음성(SCO)이 꺼져 있어 사진 버튼이 일반 촬영으로 온다(12:28 사용자 보고)
                            EventLog.add("mapping", "번역 중 사진 버튼(일반 촬영 신호) -> 번역 끄기")
                            stopTranslate()
                            return@collect
                        }
                        if (action == BridgeAction.SHARE_PHOTO && liveScreenOrScreenOff()) {
                            // 갤럭시: Live 중이어도 조용하면 통화 음성(SCO)이 꺼져 사진 버튼이 '일반 촬영'으로 온다(12:53 실측).
                            // 화면에 Live 가 떠 있으면 Live 사진으로 처리한다(SCO 꺼짐이라 일시정지 없이 바로 촬영·첨부).
                            EventLog.add("mapping", "Live 화면 중 사진 버튼(통화 음성 꺼짐) -> 일시정지·촬영·재개·첨부")
                            forceLivePauseFlow = true
                            livePhotoFromOwnShot = true
                            perform(action, needAiThumbnailTrigger = true)
                            return@collect
                        }
                        if (action == BridgeAction.SHARE_PHOTO && LiveClickerService.isEnabled(this@BridgeService)) {
                            // 2026-12-11 사용자 결정: Live 밖 사진 버튼은 언제나 Live 를 켜고 사진을 첨부·질문한다
                            // (안경 원본 + 앱 AI 사진으로 촬영음 2번은 받아들인다). 예전 '꺼진 뒤 180초 안' 조건은 없앴다.
                            EventLog.add("mapping", "Live 밖 사진 버튼 -> Live 켜고 첨부·질문")
                            forceLivePauseFlow = true
                            livePhotoFromOwnShot = true
                            perform(action, needAiThumbnailTrigger = true)
                            return@collect
                        }
                        if (action == BridgeAction.SHARE_PHOTO) {
                            // Live 밖 사진 버튼 = 안경이 직접 원본 촬영(안경 기본 동작). 여기에 앱이 AI 사진을 또 찍으면
                            // 촬영음이 두 번 난다(11:19 실측). 분석은 녹음 2회(안경 AI 사진)로 한다.
                            EventLog.add("photo", "Live 밖 사진 버튼 — 안경 원본만 저장, 앱 추가 촬영 안 함")
                            return@collect
                        }
                        if (action == BridgeAction.LIVE_CAMERA_SHARE) {
                            // 버튼이 이미 원본을 찍었으니 첫 프레임은 앱 셔터 없이 그 사진을 쓴다
                            GlassesLiveVideoController.onPhysicalPhotoTaken(nowMs)
                        }
                        perform(action, needAiThumbnailTrigger = true)
                    }

                    is GlassesEvent.WifiIp,
                    is GlassesEvent.WifiError,
                    is GlassesEvent.Temperature -> onTemperatureTick()
                    is GlassesEvent.Battery -> BatteryReading.fromNotify(event.raw)?.let { b ->
                        GlassesStatusStore.update { it.copy(battery = b) }
                    }
                    is GlassesEvent.Unknown,
                    -> Unit
                }
            }
        }
    }

    /**
     * 녹음(AI) 버튼 1회 → Live 켜기/끄기(매핑). 2026-12-10 실측: 2회는 이 신호가 오지 않고 안경이 직접
     * AI 사진을 찍어 [GlassesEvent.GlassesAiPhoto] 로 알린다. Live 중엔 1회·2회 모두 펌웨어가 막아 아무 신호도 없다.
     */
    private fun onAiButtonPress() {
        if (!debouncer.allow(ButtonKey.AI)) {
            EventLog.add("mapping", "연타 무시: AI")
            return
        }
        val action = mappingStore.load().ai
        if (action == BridgeAction.TOGGLE_LIVE && photoGuard.isBusy(System.currentTimeMillis())) {
            // 사진을 받는 중에 Live 를 켜면 통화 음성이 블루투스를 차지해 사진 전송이 끊긴다(12:47:54 실측, 4번 실패).
            // 사진 흐름이 끝나면 Live 를 스스로 켜니 여기선 무시한다.
            EventLog.add("mapping", "사진 처리 중 녹음 1회 무시 — Live 는 사진 흐름이 켭니다")
            return
        }
        // 앱 재시작 등으로 Live 상태 기억이 틀릴 수 있어 화면으로 맞춘다(13:00:49 실측: Live 중인데 '켜기'로 처리)
        LiveClickerService.syncLiveFromScreen()
        EventLog.add("mapping", "녹음(AI) 버튼 1회 -> $action (live=${LiveClickerService.liveActive.value})")
        perform(action, needAiThumbnailTrigger = false)
    }

    /**
     * 0x0B(온도)는 녹음·녹화 중에만 3초마다 온다. 끊겼다가 새로 오면 '안경이 막 녹음/녹화를 시작'한 것.
     * 녹음(음성 버튼 길게)과 동영상(사진 2회)은 신호가 같아서, AI 촬영 명령으로 안경에 물어 구별한다:
     * 바쁘면 촬영을 거절하며 ing=8(녹음)/2(동영상)를 알려 준다(12:03:44 실측, 사진은 안 찍힘).
     */
    private fun onTemperatureTick() {
        val now = System.currentTimeMillis()
        val gap = now - lastTemperatureAtMs
        lastTemperatureAtMs = now
        if (gap < RECORDING_SESSION_GAP_MS) return
        if (scoAudioOn && !translateActive) {
            EventLog.add("mapping", "녹음/녹화 시작 감지 — Live 중이라 무시")
            return
        }
        serviceScope.launch {
            val reply = app.geminibridge.glasses.GlassesCommands.queue.send(byteArrayOf(0x02, 0x01, 0x06, 0x02, 0x02))
            when {
                reply != null && reply.errorCode == 0 && reply.workTypeIng == WORK_RECORDING -> {
                    val action = mappingStore.load().aiLong
                    EventLog.add("mapping", "녹음 버튼 길게(안경 녹음 시작) -> $action")
                    perform(action, needAiThumbnailTrigger = false)
                }
                reply != null && reply.errorCode == 0 && reply.workTypeIng == WORK_VIDEO ->
                    EventLog.add("mapping", "사진 2회(안경 동영상 시작) — 앱 동작 없음")
                else -> EventLog.add("mapping", "녹음/녹화 종류 확인 실패: ${reply?.summary() ?: "응답 없음"}")
            }
        }
    }

    /** 번역이 돌고 있다고 볼지: 앱이 켠 번역이고 통화 음성이 켜져 있거나, 번역 앱이 화면 앞에 있으면(재설치 후 기억이 없어도). */
    private fun isTranslating(): Boolean {
        if (observeOnly) return false
        val front = LiveClickerService.foregroundPackage() == WakeActivity.TRANSLATE_PKG
        return front || (translateActive && scoAudioOn)
    }

    private fun stopTranslate() {
        translateActive = false
        EventLog.add("translate", "번역 끄기 요청")
        WakeActivity.launchTranslate(this, stop = true)
    }

    /**
     * 갤럭시: Live 중 사진 버튼 → 안경이 '전화 끊기'(AT+CHUP)를 보내면 삼성 폰은 가상 통화를 끊고 다시 잇지 않는다
     * (HFSI-processHangupCall 12:47·12:51·12:55 실측). Seeker 처럼 '끊겼다 이어짐'이 없어서 첫 버튼이 씹혔다.
     * 그래서 '통화 음성이 끊기고 1.5초 안에 다시 안 이어짐 + Live 화면은 그대로'를 사진 버튼으로 본다.
     * 거르는 것: 앱이 방금 X 를 누른 경우, Live 를 켠 직후 삼성이 스스로 끊는 경우(켜진 지 2.5초 이내),
     * 사용자가 X 로 Live 를 끝낸 경우(Live 화면이 사라짐).
     */
    private fun checkHangupWithoutReconnect(scoUpForMs: Long) {
        // 'Live 직후 자동 끊김'으로 보고 3.5초 이내를 무시했더니, Live 켜자마자 누른 진짜 버튼이 씹혔다(13:51:40 — 삼성
        // HFSI-processHangupCall 기록 있음). 앱이 직접 켜고 끈 뒤엔 저절로 끊긴 적이 없다(13:22:26·13:49:03). 그래서 시간으로 거르지 않는다.
        val sinceStart = System.currentTimeMillis() - LiveClickerService.lastStartLiveClickAtMs
        EventLog.add("mapping", "통화 끊김 감지 (통화 ${scoUpForMs}ms, Live 켠 지 ${sinceStart}ms) — ${HANGUP_RECONNECT_WAIT_MS}ms 재연결 대기")
        if (System.currentTimeMillis() - LiveClickerService.lastEndLiveClickAtMs < HANGUP_OWN_CLICK_IGNORE_MS) return
        serviceScope.launch {
            delay(HANGUP_RECONNECT_WAIT_MS)
            if (scoAudioOn) return@launch // 다시 이어짐 → Seeker 식 펄스 감지가 처리
            if (photoCaptureActive.get() || observeOnly) return@launch
            if (System.currentTimeMillis() - LiveClickerService.lastEndLiveClickAtMs < HANGUP_OWN_CLICK_IGNORE_MS) return@launch
            // 번역 앱은 말할 때만 통화 음성을 잠깐 쓰고 스스로 놓는다 — 그 끊김을 버튼으로 오해해 번역을 껐다(13:26:48 실측,
            // 삼성 '전화 끊기' 기록 없음). 그래서 이 판정은 Gemini Live 화면에서만 쓴다. 번역 끄기는 일반 촬영 신호·재연결 펄스로.
            if (!liveScreenOrScreenOff()) {
                EventLog.add("mapping", "통화 끊김 — Live 화면이 없음(Live 가 꺼짐)")
                return@launch
            }
            if (!debouncer.allow(ButtonKey.PHOTO)) return@launch
            val action = mappingStore.load().actionFor(GlassesEvent.PhotoReady)
            EventLog.add("mapping", "Live 중 안경 버튼(통화 끊김, 재연결 없음 — 갤럭시) -> $action")
            if (action == BridgeAction.SHARE_PHOTO) forceLivePauseFlow = true
            perform(action, needAiThumbnailTrigger = true)
        }
    }

    /**
     * 흐름이 도는 동안 화면을 켜 둔다. 화면 꺼짐 상태에서 시작하면 WakeActivity 가 화면을 한 번 켜지만 곧 다시 꺼져,
     * 사진을 받은 뒤 Live 다시 켜기에서 Gemini 화면을 못 찾았다(13:49:36 실측).
     */
    @Suppress("DEPRECATION")
    private fun keepScreenOn(ms: Long) {
        runCatching {
            getSystemService(PowerManager::class.java)
                ?.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "GeminiBridge:flow",
                )?.apply { setReferenceCounted(false) }
                ?.acquire(ms)
        }.onFailure { EventLog.add("service", "화면 켜두기 실패: ${it.message}") }
    }

    private fun isScreenInteractive(): Boolean =
        getSystemService(PowerManager::class.java)?.isInteractive == true

    /**
     * Live 중인지: 화면에 Live 가 보이면 true. 화면이 꺼져 있으면 화면을 읽을 수 없으니 기억(liveActive)으로 판단한다
     * (화면 꺼짐 상태에서 사진 첨부가 안 됐다 — 13:30 사용자 보고).
     */
    private fun liveScreenOrScreenOff(): Boolean =
        LiveClickerService.isLiveScreenVisible() ||
            (!isScreenInteractive() && LiveClickerService.liveActive.value)

    /** 녹음 버튼 2회: 안경이 이미 찍은 AI 사진을 받아 쓴다(새로 찍지 않음). */
    private fun onGlassesAiPhoto() {
        val action = mappingStore.load().aiDouble
        EventLog.add("mapping", "녹음 버튼 2회(안경 AI 사진) -> $action (live=${LiveClickerService.liveActive.value})")
        perform(action, needAiThumbnailTrigger = false)
    }

    private fun perform(action: BridgeAction, needAiThumbnailTrigger: Boolean) {
        if (observeOnly) {
            EventLog.add("debug", "관찰 모드 — 동작 생략: $action")
            return
        }
        when (action) {
            BridgeAction.NONE -> Unit
            BridgeAction.OPEN_TRANSLATE -> {
                // 켜기/끄기 토글: 번역 중이면 끈다
                if (isTranslating()) {
                    stopTranslate()
                } else {
                    translateActive = true
                    EventLog.add("translate", "번역 켜기 요청")
                    hintUnlockIfLocked()
                    // 안경을 껐다 켜면 음량이 10(최대)으로 돌아와 번역 음성이 마이크로 다시 들어간다(메아리 가설, 2026-12-11)
                    VendorGlassesLink.applySystemSoundLevel(deviceStore)
                    WakeActivity.launchTranslate(this, stop = false)
                }
            }
            BridgeAction.TOGGLE_LIVE, BridgeAction.OPEN_GEMINI -> {
                hintUnlockIfLocked()
                keepScreenOn(8_000L)
                WakeActivity.launch(this, action)
            }
            BridgeAction.SHARE_PHOTO -> {
                if (!photoGuard.tryBegin(System.currentTimeMillis())) {
                    // 흐름 중·직후의 두 번째 누름이 Live 를 X 로 끄고 사진 칩을 입력창에 남겼다(2026-12-11 실측)
                    EventLog.add("mapping", "겹친 사진 누름 무시")
                    forceLivePauseFlow = false
                    livePhotoFromOwnShot = false
                    return
                }
                // 버튼이 받아들여졌다는 짧은 "띵"(안경으로만) — 15초 넘게 조용해 다시 누르던 문제(2026-12-11 사용자 결정)
                speaker?.beep(inCall = scoAudioOn)
                hintUnlockIfLocked()
                captureAndSharePhoto(needAiThumbnailTrigger)
            }
            BridgeAction.LIVE_CAMERA_SHARE -> {
                if (GlassesLiveVideoController.isActive) {
                    GlassesLiveVideoController.stop()
                } else {
                    GlassesCameraActivity.launch(this, autoShareLive = true)
                }
            }
        }
    }

    /** 폰에서 바로 시작(빠른 설정 타일·앱 바로가기·홈 버튼) — 안경 없이도 된다 */
    private fun handleQuick(intent: Intent) {
        val quick = app.geminibridge.shortcut.QuickAction.fromId(intent.getStringExtra(EXTRA_QUICK)) ?: return
        EventLog.add("quick", "폰 빠른 실행: ${quick.labelKo}")
        val action = quick.bridgeAction
        if (action != null) {
            perform(action, needAiThumbnailTrigger = false)
            return
        }
        val path = intent.getStringExtra(EXTRA_PHOTO_PATH) ?: return
        sharePhonePhoto(java.io.File(path))
    }

    /**
     * 폰 카메라 사진: 안경 사진과 같은 '갤러리 저장 → Live 켜기 → + → 사진 → 첨부 → 질문' 경로를 탄다.
     * 카메라 앱을 다녀오는 동안 Live 가 켜진 채면 X 로 먼저 끈다(안경 Live 사진의 일시정지 흐름과 같은 이유 — 첨부는 채팅 화면에서만 된다).
     */
    private fun sharePhonePhoto(file: java.io.File) {
        if (!photoGuard.tryBegin(System.currentTimeMillis())) {
            EventLog.add("quick", "사진 처리 중 — 폰 사진 무시")
            file.delete()
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            val bytes = runCatching { file.readBytes() }.getOrNull()
            file.delete()
            if (bytes == null) {
                photoGuard.abort()
                Notifier.notifyAlert(this@BridgeService, "사진을 읽지 못했습니다")
                return@launch
            }
            if (!LiveClickerService.isEnabled(this@BridgeService)) {
                // 접근성이 꺼져 있으면 자동 클릭을 못 한다 — 공유로 Gemini 에 넘기기만 한다
                val uri = runCatching { GeminiShare.saveJpeg(this@BridgeService, bytes) }.getOrNull()
                if (uri == null) {
                    photoGuard.abort()
                    Notifier.notifyAlert(this@BridgeService, "사진을 저장하지 못했습니다")
                    return@launch
                }
                WakeActivity.launchShare(this@BridgeService, uri, mappingStore.loadPhotoPrompt())
                photoGuard.finish(System.currentTimeMillis())
                return@launch
            }
            keepScreenOn(20_000L)
            val pick = saveForPicker(bytes)
            if (pick == null) {
                photoGuard.abort()
                Notifier.notifyAlert(this@BridgeService, "사진을 갤러리에 저장하지 못했습니다")
                return@launch
            }
            val startedAt = System.currentTimeMillis()
            delay(350L)
            WakeActivity.launch(this@BridgeService, BridgeAction.OPEN_GEMINI)
            if (!awaitUnlocked()) return@launch
            delay(PHONE_PHOTO_GEMINI_SETTLE_MS) // Gemini 가 앞으로 와서 화면을 그릴 시간
            if (LiveClickerService.isLiveScreenVisible()) {
                EventLog.add("quick", "Live 가 켜져 있음 — X 로 끄고 첨부")
                LiveClickerService.request(app.geminibridge.a11y.Target.END_LIVE)
                delay(PHONE_PHOTO_END_LIVE_WAIT_MS)
            }
            LiveClickerService.requestLiveAttachAndAsk(mappingStore.loadPhotoPrompt(), pick.first, pick.second) {
                photoGuard.finish(System.currentTimeMillis())
                EventLog.add("quick", "폰 사진 ${if (LiveClickerService.lastAttachOnly) "첨부" else "첨부+질문 전송"} 완료 (+${System.currentTimeMillis() - startedAt}ms)")
            }
        }
    }

    private fun captureAndSharePhoto(needAiThumbnailTrigger: Boolean) {
        if (!photoCaptureActive.compareAndSet(false, true)) {
            // 앞 흐름이 실패로 끝나 막 정리 중(ECHO 대기)일 때 — 방금 잡은 겹침 방지를 풀어 둔다.
            // 안 풀면 주인 없는 잠금이 남아 다음 누름이 최대 60초 무시된다(2026-12-11 12:48:04 실측)
            photoGuard.abort()
            EventLog.add("photo", "사진 수신 진행 중 — 중복 요청 무시")
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            try {
                // Live 화면 사진(갤럭시, 통화 음성 쉼)도 일시정지 흐름으로 간다: Live 를 다시 켜야 안경 통화 연결이 살아나
                // 대답이 들린다(13:08 실측 — 바로 첨부만 하면 대답이 안 들렸다)
                val livePhoto = forceLivePauseFlow
                forceLivePauseFlow = false
                val liveWithSco = (scoAudioOn || livePhoto) && LiveClickerService.isEnabled(this@BridgeService)
                if (liveWithSco) {
                    pauseLiveSnapSendResume()
                    return@launch
                }
                if (needAiThumbnailTrigger) {
                    // 두 번째 촬영음을 잠깐 끄려고 음량 명령을 끼우면 사진 전송이 깨졌다(13:01·13:02 실측) — 음량은 건드리지 않는다.
                    val readyOk = triggerAiThumbnailAndAwaitReady()
                    if (!readyOk) {
                        EventLog.add("photo", "AI 썸네일 준비(0x02) 미수신 — 직접 수신 시도")
                    }
                }
                EventLog.add("photo", "안경 썸네일 수신 시작")
                val bytes = ThumbnailFetcher.fetchLatest(timeoutMs = 15_000L)
                if (bytes == null) {
                    photoGuard.abort()
                    Notifier.notifyAlert(this@BridgeService, "사진을 받지 못했습니다")
                    return@launch
                }

                // 2026-12-10: 'Live 중'은 앱 기억(liveActive) 대신 통화 음성(SCO)으로만 판단한다 — 통화가 끊겨도 기억이 남아
                // 첨부만 하고 안 보내는 옛 경로로 빠졌다(11:19 실측). SCO 꺼짐이면 아래 'Live 켜기 → 첨부 → 질문' 경로로 간다.

                // 2026-12-10: 공유 인텐트는 가끔 사진·문구 없이 빈 새 채팅만 열었다(10:53, 11:06 실측).
                // Live 일시정지 때 검증된 '+ → 사진 → 첫 사진 → 완료 → 보내기 → Live' 경로로 통일한다.
                if (LiveClickerService.isEnabled(this@BridgeService)) {
                    keepScreenOn(20_000L)
                    val pick = saveForPicker(bytes)
                    if (pick == null) {
                        photoGuard.abort()
                    Notifier.notifyAlert(this@BridgeService, "사진을 갤러리에 저장하지 못했습니다")
                        return@launch
                    }
                    delay(350L)
                    val startedAt = System.currentTimeMillis()
                    WakeActivity.launch(this@BridgeService, BridgeAction.OPEN_GEMINI)
                    if (!awaitUnlocked()) return@launch
                    LiveClickerService.requestLiveAttachAndAsk(mappingStore.loadPhotoPrompt(), pick.first, pick.second) {
                        photoGuard.finish(System.currentTimeMillis())
                        EventLog.add("photo", "Live 켜고 ${if (LiveClickerService.lastAttachOnly) "사진 첨부" else "사진+질문 전송"} 완료 (+${System.currentTimeMillis() - startedAt}ms)")
                    }
                    return@launch
                }
                val uri = runCatching { GeminiShare.saveJpeg(this@BridgeService, bytes) }
                    .onFailure { EventLog.add("photo", "JPEG 저장 실패: ${it.message}") }
                    .getOrNull()
                if (uri == null) {
                    photoGuard.abort()
                    Notifier.notifyAlert(this@BridgeService, "사진을 받지 못했습니다")
                    return@launch
                }
                val prompt = mappingStore.loadPhotoPrompt()
                WakeActivity.launchShare(this@BridgeService, uri, prompt)
                photoGuard.finish(System.currentTimeMillis())
            } finally {
                pendingPhotoReady = null
                if (needAiThumbnailTrigger) {
                    delay(ECHO_SUPPRESS_MS)
                }
                photoCaptureActive.set(false)
            }
        }
    }

    /**
     * Live 중(통화 음성 SCO 켜짐) 사진: SCO 가 켜져 있으면 BLE 썸네일이 17~23초 걸린다(2026-12-10 실측).
     * Live 의 X(일시정지)를 누르면 SCO 가 내려가 2.9~3.7초로 돌아오고, 재개해도 Gemini 가 맥락을 기억한다.
     * 순서: Gemini 앞으로 → X(END_LIVE) → SCO 꺼짐 확인 → BLE AI 사진 → 갤러리 저장
     *       → 채팅에서 + → 사진 → 방금 사진 → 완료 → 보내기 → Live 재개.
     */
    private suspend fun pauseLiveSnapSendResume() {
        keepScreenOn(25_000L)
        val ownShot = livePhotoFromOwnShot
        livePhotoFromOwnShot = false
        val startedAt = System.currentTimeMillis()
        fun elapsed() = "${System.currentTimeMillis() - startedAt}ms"
        EventLog.add("photo", "Live 중 사진: 일시정지 → BLE 촬영 → 채팅에 첨부·전송 → Live 재개")

        val scoOff = CompletableDeferred<Unit>()
        scoOffWaiter = scoOff
        WakeActivity.launch(this, BridgeAction.OPEN_GEMINI)
        // 화면이 꺼져 있으면 WakeActivity 가 화면을 켜고 잠금 해제를 요청한다 — 그동안 X 찾기를 길게 기다린다
        if (isScreenInteractive() && !LiveClickerService.isLiveScreenVisible()) {
            // 이미 꺼진 Live 에 X 를 찾으면 5초 헛돌고 '버튼 없음' 알림이 뜬다 — 건너뛴다
            EventLog.add("photo", "Live 가 이미 꺼져 있음 — X(일시정지) 생략")
        } else {
            LiveClickerService.request(app.geminibridge.a11y.Target.END_LIVE, timeoutMs = if (isScreenInteractive()) 5_000L else 15_000L)
        }

        // 통화 음성이 켜져 있을 때만 'X 와 동시에 미리 촬영'(SCO 가 꺼지는 몇 초를 아끼려는 것).
        // 이미 꺼져 있으면(갤럭시, 안경이 막 원본을 찍은 직후) 미리 찍기가 안경 촬영과 부딪혀 AI 사진 대신
        // 일반 사진이 찍히고 18초를 버렸다(13:10:03 실측) — 그땐 일반 방식으로 찍는다.
        val scoWasOn = scoAudioOn
        val earlyReady = CompletableDeferred<Unit>()
        var earlyShot: Long? = null
        if (scoWasOn) {
            pendingPhotoReady = earlyReady
            earlyShot = VendorGlassesLink.takeAiPhotoConfirmed(quality = 2, maxWaitMs = 3_000L)
            EventLog.add("photo", "X 와 동시 촬영 명령 ${if (earlyShot != null) "응답 받음" else "응답 없음"} (+${elapsed()})")
        }

        val paused = !scoWasOn || withTimeoutOrNull(PAUSE_SCO_OFF_TIMEOUT_MS) { scoOff.await() } != null
        scoOffWaiter = null
        EventLog.add("photo", if (paused) "일시정지 — 통화 음성 꺼짐 확인 (+${elapsed()})" else "일시정지 후에도 통화 음성이 안 꺼짐 — 그대로 진행 (+${elapsed()})")

        // 실측(09:41:50): 통화 음성 중 찍은 사진은 명령 후 약 5.9초에 준비된다 — 명령 시점 기준으로 기다린다.
        val earlyWaitMs = earlyShot?.let { (it + EARLY_PHOTO_READY_WAIT_MS - System.currentTimeMillis()).coerceAtLeast(0L) } ?: 0L
        val earlyOk = scoWasOn && withTimeoutOrNull(earlyWaitMs) { earlyReady.await() } != null
        if (pendingPhotoReady === earlyReady) pendingPhotoReady = null
        if (scoWasOn) {
            EventLog.add("photo", if (earlyOk) "미리 찍은 사진 준비(0x02) 확인 (+${elapsed()})" else "미리 찍은 사진 준비 신호 없음 — 다시 촬영 (+${elapsed()})")
        }
        if (!earlyOk) {
            val readyOk = triggerAiThumbnailAndAwaitReady(settleMs = if (ownShot) 350L else 0L)
            if (!readyOk) EventLog.add("photo", "AI 사진 준비(0x02) 미수신 — 직접 수신 시도")
        }
        val bytes = ThumbnailFetcher.fetchLatest(timeoutMs = 15_000L)
        EventLog.add("photo", "BLE 사진 ${if (bytes != null) "수신 ${bytes.size}B" else "실패"} (+${elapsed()})")
        if (bytes == null) {
            photoGuard.abort()
            Notifier.notifyAlert(this, "사진을 받지 못했습니다 — Live 를 다시 켭니다")
            LiveClickerService.request(app.geminibridge.a11y.Target.START_LIVE)
            return
        }
        val pick = saveForPicker(bytes)
        if (pick == null) {
            photoGuard.abort()
            Notifier.notifyAlert(this, "사진을 갤러리에 저장하지 못했습니다 — Live 를 다시 켭니다")
            LiveClickerService.request(app.geminibridge.a11y.Target.START_LIVE)
            return
        }
        delay(150L) // MediaStore 반영 대기(선택기 단계가 '방금 사진'인지 다시 확인한다)
        WakeActivity.launch(this, BridgeAction.OPEN_GEMINI) // Live 다시 켜기 전에 Gemini 를 앞으로
        if (!awaitUnlocked()) return
        LiveClickerService.requestLiveAttachAndAsk(mappingStore.loadPhotoPrompt(), pick.first, pick.second) {
            photoGuard.finish(System.currentTimeMillis())
            EventLog.add("photo", "Live 재개 후 ${if (LiveClickerService.lastAttachOnly) "사진 첨부" else "사진+질문 전송"} 완료 (+${elapsed()})")
        }
    }

    /**
     * 갤러리에 저장하고, 사진 선택기에서 '방금 사진'을 알아볼 분 표시와 기대 장수를 돌려준다.
     * 2026-12-10: 선택기가 새 사진을 늦게 반영해 이전 사진이 첨부되는 일이 있었다(사용자 보고).
     */
    private fun saveForPicker(bytes: ByteArray): Pair<String, Int>? {
        val before = System.currentTimeMillis()
        val existing = GeminiShare.countOwnPhotosInSameMinute(this, before)
        GeminiShare.saveToGallery(this, bytes) ?: return null
        val after = System.currentTimeMillis()
        val sameMinute = before / 60_000L == after / 60_000L
        return GeminiShare.pickerMinuteLabel(after) to (if (sameMinute) existing + 1 else 1)
    }

    private suspend fun triggerAiThumbnailAndAwaitReady(settleMs: Long = 350L): Boolean {
        // 일반 사진 저장 직후 안경이 잠깐 바쁠 수 있으므로 짧게 대기 후 AI 썸네일 요청
        // (안경이 직접 찍지 않은 경우 — '전화 끊기'로 들어온 Live 사진 — 는 기다릴 필요가 없다)
        if (settleMs > 0) delay(settleMs)
        repeat(2) { attempt ->
            val waiter = CompletableDeferred<Unit>()
            pendingPhotoReady = waiter
            try {
                EventLog.add("photo", "일반 사진 후 AI 썸네일 촬영 요청 (시도 #${attempt + 1})")
                // 공식 앱과 같이 AI 사진 명령 하나로 촬영(셔터를 따로 보내지 않는다)
                if (VendorGlassesLink.takeAiPhotoConfirmed(quality = 2) == null) {
                    EventLog.add("photo", "AI 사진 촬영 거절됨 (시도 #${attempt + 1})")
                }
                val arrived = withTimeoutOrNull(4_500L) { waiter.await() } != null
                if (arrived) return true
                EventLog.add("photo", "AI 썸네일 준비(0x02) 타임아웃 (시도 #${attempt + 1})")
            } finally {
                if (pendingPhotoReady === waiter) {
                    pendingPhotoReady = null
                }
            }
            if (attempt == 0) delay(500L)
        }
        return false
    }

    private fun tryConnectSavedDevice() {
        val mac = deviceStore.lastMac ?: return
        if (!hasBluetoothConnect()) {
            EventLog.add("service", "BLUETOOTH_CONNECT 권한 없음 — 연결 보류")
            return
        }
        VendorGlassesLink.connect(mac)
    }

    private fun statusTextFor(state: LinkState): String = when (state) {
        LinkState.READY -> "안경 연결됨"
        LinkState.CONNECTING -> "안경 재연결 중…"
        LinkState.DISCONNECTED -> "안경 연결 끊김"
    }

    private fun isBluetoothEnabled(): Boolean {
        val mgr = getSystemService(BluetoothManager::class.java)
        return mgr?.adapter?.isEnabled == true
    }

    private fun hasBluetoothConnect(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val CONNECT_WATCHDOG_MS = 15_000L
        private const val ECHO_SUPPRESS_MS = 1_500L
        private const val APP_SHUTTER_ECHO_MS = 6_000L
        private const val RECORDING_SESSION_GAP_MS = 8_000L
        private const val HANGUP_RECONNECT_WAIT_MS = 800L // Seeker 재연결은 0.5초 안(10:50:50 실측)
        private const val HANGUP_OWN_CLICK_IGNORE_MS = 4_000L
        private const val WORK_RECORDING = 8
        private const val WORK_VIDEO = 2
        const val ACTION_DEBUG_BUTTON = "app.geminibridge.DEBUG_BUTTON"
        const val ACTION_QUICK = "app.geminibridge.service.QUICK"
        const val EXTRA_QUICK = "quick"
        const val EXTRA_PHOTO_PATH = "photo_path"
        private const val PHONE_PHOTO_GEMINI_SETTLE_MS = 800L
        private const val PHONE_PHOTO_END_LIVE_WAIT_MS = 2_000L
        private const val PAUSE_SCO_OFF_TIMEOUT_MS = 9_000L
        private const val UNLOCK_WAIT_MS = 30_000L
        private const val BATTERY_REFRESH_MS = 300_000L
        private const val EARLY_PHOTO_READY_WAIT_MS = 8_000L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(ctx: Context) {
            DeviceStore(ctx).serviceEnabled = true
            val intent = Intent(ctx, BridgeService::class.java)
            ContextCompat.startForegroundService(ctx, intent)
        }

        /** 폰 빠른 실행을 서비스에 넘긴다(꺼져 있으면 켠다). photoPath 는 PHONE_PHOTO 에만. */
        fun runQuick(ctx: Context, action: app.geminibridge.shortcut.QuickAction, photoPath: String?) {
            DeviceStore(ctx).serviceEnabled = true
            val intent = Intent(ctx, BridgeService::class.java)
                .setAction(ACTION_QUICK)
                .putExtra(EXTRA_QUICK, action.id)
            if (photoPath != null) intent.putExtra(EXTRA_PHOTO_PATH, photoPath)
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun stop(ctx: Context) {
            DeviceStore(ctx).serviceEnabled = false
            ctx.stopService(Intent(ctx, BridgeService::class.java))
        }
    }
}
