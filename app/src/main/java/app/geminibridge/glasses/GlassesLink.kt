package app.geminibridge.glasses

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanResult
import android.content.Context
import app.geminibridge.log.EventLog
import com.oudmon.ble.base.bluetooth.BleOperateManager
import com.oudmon.ble.base.communication.LargeDataHandler
import com.oudmon.ble.base.communication.bigData.resp.GlassesDeviceNotifyListener
import com.oudmon.ble.base.communication.bigData.resp.GlassesDeviceNotifyRsp
import com.oudmon.ble.base.scan.BleScannerHelper
import com.oudmon.ble.base.scan.ScanRecord
import com.oudmon.ble.base.scan.ScanWrapperCallback
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class ScannedGlasses(
    val name: String?,
    val mac: String,
    val rssi: Int,
)

enum class LinkState {
    DISCONNECTED,
    CONNECTING,
    READY,
}

interface GlassesLink {
    val state: StateFlow<LinkState>
    val events: SharedFlow<GlassesEvent>
    fun startScan(onFound: (ScannedGlasses) -> Unit)
    fun stopScan()
    fun connect(mac: String)
    fun disconnect()
    fun takePhoto()
}

object VendorGlassesLink : GlassesLink {
    private const val NOTIFY_LISTENER_ID = 100

    private lateinit var appContext: Context

    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<GlassesEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<GlassesEvent> = _events.asSharedFlow()

    private val notifyListener = object : GlassesDeviceNotifyListener() {
        override fun parseData(cmdType: Int, response: GlassesDeviceNotifyRsp) {
            val data = response.loadData ?: return
            val parsed = NotifyParser.parse(data)
            val rawDecimal = data.joinToString(",") { (it.toInt() and 0xFF).toString() }
            EventLog.add("event", "${parsed ?: "null"} raw=$rawDecimal")
            if (parsed != null) {
                _events.tryEmit(parsed)
            }
        }
    }

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
    }

    internal fun onServiceDiscovered() {
        EventLog.add("ble", "onServiceDiscovered")
        runCatching {
            LargeDataHandler.getInstance().initEnable()
            BleOperateManager.getInstance().isReady = true
            LargeDataHandler.getInstance().addOutDeviceListener(NOTIFY_LISTENER_ID, notifyListener)
            _state.value = LinkState.READY
            EventLog.add("ble", "연결 준비 완료 (READY, listener=$NOTIFY_LISTENER_ID)")
        }.onFailure { error ->
            EventLog.add("ble", "onServiceDiscovered 초기화 오류: ${error.message}")
            _state.value = LinkState.DISCONNECTED
        }
    }

    internal fun onConnectionStateChanged(device: BluetoothDevice?, connected: Boolean) {
        val addr = device?.address ?: "unknown"
        EventLog.add("ble", "connectStatue connected=$connected addr=$addr")
        if (!connected) {
            BleLinkTuner.reset()
            runCatching { BleOperateManager.getInstance().isReady = false }
            _state.value = LinkState.DISCONNECTED
        }
    }

    @SuppressLint("MissingPermission")
    override fun startScan(onFound: (ScannedGlasses) -> Unit) {
        check(::appContext.isInitialized) { "VendorGlassesLink.init() must be called first" }
        val callback = object : ScanWrapperCallback {
            override fun onStart() {
                EventLog.add("ble", "스캔 시작")
            }

            override fun onStop() {
                EventLog.add("ble", "스캔 중지")
            }

            override fun onLeScan(device: BluetoothDevice?, rssi: Int, scanRecord: ByteArray?) {
                val dev = device ?: return
                val address = dev.address ?: return
                val name = runCatching { dev.name }.getOrNull()
                onFound(ScannedGlasses(name = name, mac = address, rssi = rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                EventLog.add("ble", "스캔 실패 code=$errorCode")
            }

            override fun onParsedData(device: BluetoothDevice?, scanRecord: ScanRecord?) {
                val dev = device ?: return
                val address = dev.address ?: return
                val name = scanRecord?.deviceName ?: runCatching { dev.name }.getOrNull()
                onFound(ScannedGlasses(name = name, mac = address, rssi = 0))
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                results?.forEach { result ->
                    val dev = result.device ?: return@forEach
                    val address = dev.address ?: return@forEach
                    val name = result.scanRecord?.deviceName ?: runCatching { dev.name }.getOrNull()
                    onFound(ScannedGlasses(name = name, mac = address, rssi = result.rssi))
                }
            }
        }

        runCatching {
            BleScannerHelper.getInstance().reSetCallback()
            BleScannerHelper.getInstance().scanDevice(appContext, null, callback)
        }.onFailure { error ->
            EventLog.add("ble", "스캔 호출 실패: ${error.message}")
        }
    }

    override fun stopScan() {
        if (!::appContext.isInitialized) return
        runCatching {
            BleScannerHelper.getInstance().stopScan(appContext)
        }.onFailure { error ->
            EventLog.add("ble", "스캔 중지 오류: ${error.message}")
        }
    }

    override fun connect(mac: String) {
        EventLog.add("ble", "연결 시도: $mac")
        _state.value = LinkState.CONNECTING
        runCatching {
            BleOperateManager.getInstance().connectDirectly(mac)
        }.onFailure { error ->
            EventLog.add("ble", "연결 요청 실패: ${error.message}")
            _state.value = LinkState.DISCONNECTED
        }
    }

    override fun disconnect() {
        EventLog.add("ble", "연결 해제")
        runCatching {
            BleOperateManager.getInstance().disconnect()
            BleOperateManager.getInstance().isReady = false
        }.onFailure { error ->
            EventLog.add("ble", "연결 해제 오류: ${error.message}")
        }
        _state.value = LinkState.DISCONNECTED
    }

    override fun takePhoto() {
        // 공식 앱과 같이 02 01 06 q q 한 번이 곧 AI 촬영이다(뒤에 02 01 01 을 또 보내면 사진이 두 번 찍힌다)
        EventLog.add("ble", "AI 사진 촬영 명령 전송 (2,1,6,2,2)")
        requestAiPhotoConfig(quality = 2)
    }

    /**
     * AI 사진 촬영(02 01 06 q q). 안경 공식 앱 '스마트 이미지 인식'의 실제 패킷과 같다(2026-12-10 공식 앱 로그:
     * 이 명령 하나 → 약 2초 뒤 0x02 준비 알림 → 384x288 썸네일). 예전엔 뒤에 셔터(02 01 01)를 또 보내 사진이
     * 두 번 찍히고 'AI 촬영 중(ing=6)' 거절이 났다. 바쁨(err=0)이면 0.5초 간격으로 재시도한다.
     * @return 수락 시각(폰 시계) 또는 끝내 거절되면 null
     */
    suspend fun takeAiPhotoConfirmed(quality: Int = 2, maxWaitMs: Long = 10_000L): Long? {
        val q = quality.coerceIn(0, 5).toByte()
        val deadline = System.currentTimeMillis() + maxWaitMs
        var attempt = 0
        while (true) {
            attempt++
            lastAppShutterAtMs = System.currentTimeMillis()
            EventLog.add("ble", "AI 사진 촬영 명령 (2,1,6,$q,$q) 시도 #$attempt")
            val reply = GlassesCommands.queue.send(byteArrayOf(2, 1, 6, q, q), timeoutMs = 1_500L)
            if (!ModeReply.isBusy(reply)) return lastAppShutterAtMs
            if (System.currentTimeMillis() > deadline) {
                EventLog.add("ble", "AI 사진 촬영 계속 거절됨 (안경 작업=${reply?.workTypeIng}) — 포기")
                return null
            }
            EventLog.add("ble", "AI 사진 거절: 안경 바쁨(작업=${reply?.workTypeIng}) → 0.5초 뒤 재시도")
            if (reply?.workTypeIng == WORK_TRANSFER && attempt % 3 == 2) {
                EventLog.add("ble", "안경이 아직 전송 모드 — 종료 명령(02 01 09) 재전송")
                GlassesCommands.queue.send(byteArrayOf(2, 1, 9), timeoutMs = 1_500L)
            }
            kotlinx.coroutines.delay(500L)
        }
    }

    fun requestAiPhotoConfig(quality: Int = 2) {
        val q = quality.coerceIn(0, 5).toByte()
        EventLog.add("ble", "AI 썸네일 화질 설정 전송 (2,1,6,$q,$q)")
        GlassesCommands.queue.enqueue(byteArrayOf(2, 1, 6, q, q), timeoutMs = 1_500L)
    }

    /** 앱이 보낸 마지막 셔터 시각 — 그 직후 생긴 사진을 '안경 버튼 사진'으로 착각하지 않기 위해 쓴다. */
    private const val WORK_TRANSFER = 4

    @Volatile
    var lastAppShutterAtMs: Long = 0L
        private set

    fun triggerShutter() {
        lastAppShutterAtMs = System.currentTimeMillis()
        EventLog.add("ble", "셔터 명령 전송 (2,1,1)")
        GlassesCommands.queue.enqueue(byteArrayOf(2, 1, 1), timeoutMs = 1_500L)
    }

    /**
     * 셔터를 누르고 안경이 실제로 받아들였는지 확인한다. '바쁨'(전송 모드 종료 직후, AI 촬영 중 등)이면
     * 잠시 뒤 다시 누른다. 예전엔 확인 없이 진행해 사진 없이 Wi-Fi 단계로 넘어가 8초를 버렸다(03:00:25 실측).
     * @return 촬영을 받아들인 시각(폰 시계) 또는 끝내 거절되면 null
     */
    suspend fun triggerShutterConfirmed(maxWaitMs: Long = 10_000L): Long? {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var attempt = 0
        while (true) {
            attempt++
            lastAppShutterAtMs = System.currentTimeMillis()
            EventLog.add("ble", "셔터 명령 전송 (2,1,1) 시도 #$attempt")
            val reply = GlassesCommands.queue.send(byteArrayOf(2, 1, 1), timeoutMs = 1_500L)
            if (!ModeReply.isBusy(reply)) {
                if (attempt > 1) EventLog.add("ble", "셔터 수락 (시도 #$attempt)")
                return lastAppShutterAtMs
            }
            if (System.currentTimeMillis() > deadline) {
                EventLog.add("ble", "셔터 계속 거절됨 (안경 작업=${reply?.workTypeIng}) — 포기")
                return null
            }
            EventLog.add("ble", "셔터 거절: 안경 바쁨(작업=${reply?.workTypeIng}) → 0.5초 뒤 재시도")
            // 종료(02 01 09)에 '완료'라 답하고도 5초 넘게 전송 모드에 머문 적이 있다(03:06:06 실측) → 종료를 다시 보낸다
            if (reply?.workTypeIng == WORK_TRANSFER && attempt % 3 == 2) {
                EventLog.add("ble", "안경이 아직 전송 모드 — 종료 명령(02 01 09) 재전송")
                GlassesCommands.queue.send(byteArrayOf(2, 1, 9), timeoutMs = 1_500L)
            }
            kotlinx.coroutines.delay(500L)
        }
    }

    /**
     * 안경 시계를 폰 시각으로 맞춘다. 안경 전원을 껐다 켜면 시계가 초기화돼 새 사진 파일명에
     * 옛 시각이 붙고, Wi-Fi 원본 경로가 "최신" 사진을 잘못 고른다(2026-12-10 실측).
     * 참고: CyanBridge LegacyGlassesControlsBinder 도 같은 SDK 호출을 쓴다.
     */
    /**
     * 안경 시스템 음량(촬영음·안내음)을 앱 설정(0~10)에 맞춘다. 음악·통화 음량은 건드리지 않는다.
     * 명령 81: [음악 min,max,cur][통화 min,max,cur][시스템 min,max,cur][종류] (SDK setVolumeControl 역분석).
     */
    fun applySystemSoundLevel(store: DeviceStore) {
        val level = store.glassesSystemSoundLevel
        // SDK 는 이 응답 콜백을 지우지 않고 이후 음량 응답마다 다시 부른다 — 한 번만 처리(12:58 실측: 잠깐 끈 음량을 곧바로 되돌림)
        val handled = java.util.concurrent.atomic.AtomicBoolean(false)
        runCatching {
            LargeDataHandler.getInstance().getVolumeControl { _, r ->
                lastVolume = r
                if (handled.getAndSet(true)) return@getVolumeControl
                val cur = r.currVolumeSystem
                val target = SystemSoundLevel.toGlasses(level, r.minVolumeSystem, r.maxVolumeSystem)
                if (cur == target) {
                    EventLog.add("ble", "안경 시스템 음량 그대로 $cur (앱 설정 $level/10)")
                    return@getVolumeControl
                }
                LargeDataHandler.getInstance().setVolumeControl(
                    r.minVolumeMusic, r.maxVolumeMusic, r.currVolumeMusic,
                    r.minVolumeCall, r.maxVolumeCall, r.currVolumeCall,
                    r.minVolumeSystem, r.maxVolumeSystem, target, r.currVolumeType,
                )
                EventLog.add("ble", "안경 시스템 음량 $cur → $target (앱 설정 $level/10)")
            }
        }.onFailure { EventLog.add("ble", "안경 음량 설정 실패: ${it.message}") }
    }

    @Volatile
    private var lastVolume: com.oudmon.ble.base.communication.bigData.resp.VolumeControlResponse? = null

    /**
     * 안경에 배터리를 직접 묻는다(연결 직후 한 번). 평소엔 0x05 notify 로 온다.
     * 착용 여부는 SDK 에 없다 — wearCheck 응답(GlassesWearRsp.isOpen)은 '착용 감지 설정이 켜졌는지'일 뿐(2026-12-11 javap).
     */
    fun requestBattery(onResult: (BatteryReading) -> Unit) {
        runCatching {
            val h = LargeDataHandler.getInstance()
            h.addBatteryCallBack("bridge") { _, r ->
                if (r != null && r.battery in 0..100) {
                    EventLog.add("ble", "안경 배터리 조회: ${r.battery}% 충전=${r.isCharging}")
                    onResult(BatteryReading(r.battery, r.isCharging))
                }
            }
            h.syncBattery()
        }.onFailure { EventLog.add("ble", "안경 배터리 조회 실패: ${it.message}") }
    }

    fun syncClock() {
        EventLog.add("ble", "안경 시계 동기화 요청")
        runCatching {
            LargeDataHandler.getInstance().syncTime { _, rsp ->
                EventLog.add("ble", "안경 시계 동기화 응답: $rsp")
            }
        }.onFailure { error ->
            EventLog.add("ble", "안경 시계 동기화 실패: ${error.message}")
        }
    }

    /** 진단용: 펌웨어·Wi-Fi 펌웨어 버전과 모델 번호를 로그에 남긴다(스트리밍 지원 여부 판단 근거). */
    fun logDeviceInfo() {
        runCatching {
            LargeDataHandler.getInstance().syncDeviceInfo { _, rsp ->
                EventLog.add(
                    "ble",
                    "기기 정보: fw=${rsp?.firmwareVersion} hw=${rsp?.hardwareVersion} wifiFw=${rsp?.wifiFirmwareVersion} wifiHw=${rsp?.wifiHardwareVersion}",
                )
            }
        }.onFailure { EventLog.add("ble", "기기 정보 조회 실패: ${it.message}") }
        runCatching {
            LargeDataHandler.getInstance().wearFunctionSupport { _, rsp ->
                EventLog.add(
                    "ble",
                    "기능 지원: model=${rsp?.glassesModel} translation=${rsp?.isTranslationSupport} wear=${rsp?.isWearCheckSupport} volume=${rsp?.isVolumeControl}",
                )
            }
        }.onFailure { EventLog.add("ble", "기능 지원 조회 실패: ${it.message}") }
    }

    fun queryMediaCount(onResult: (photos: Int, videos: Int, audio: Int) -> Unit) {
        GlassesCommands.queue.enqueue(byteArrayOf(0x02, 0x04)) { rsp ->
            if (rsp != null) {
                EventLog.add("ble", "미디어 개수 조회: photos=${rsp.imageCount}, videos=${rsp.videoCount}, audio=${rsp.recordCount}")
                onResult(rsp.imageCount, rsp.videoCount, rsp.recordCount)
            }
        }
    }
}
