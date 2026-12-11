package app.geminibridge.video

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import app.geminibridge.glasses.DeviceStore
import app.geminibridge.glasses.GlassesCommands
import app.geminibridge.glasses.GlassesEvent
import app.geminibridge.glasses.LinkState
import app.geminibridge.glasses.VendorGlassesLink
import app.geminibridge.log.EventLog
import app.geminibridge.photo.ThumbnailFetcher
import com.oudmon.ble.base.communication.LargeDataHandler
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// 선언 순서 = 모드 버튼 순환 순서 (WifiTransportPolicy.next)
// q=5(960x720, 77KB)는 Gemini Live(SCO) 중 전송이 80초까지 늘어 제외함 (2026-12-10 실측).
enum class CaptureMode(val label: String, val bleQuality: Int?) {
    BLE_CLEAR("BLE선명", 2),
    BLE_FAST("BLE빠름", 0),
    WIFI_HD("Wi-Fi원본", null),
}

sealed interface LiveVideoState {
    data object Idle : LiveVideoState
    data class Connecting(val step: String) : LiveVideoState
    data class RtspReady(
        val urls: List<String>,
        val glassesIp: String,
        val p2pNetwork: Network?,
    ) : LiveVideoState
    data class BleFrameStream(
        val frame: Bitmap?,
        val frameCount: Int,
        val capturing: Boolean,
        val statusText: String,
    ) : LiveVideoState
    data class Error(val message: String) : LiveVideoState
}

object GlassesLiveVideoController {
    private val START_LIVE_COMMAND = byteArrayOf(0x02, 0x01, 0x14, 0x01)
    private val STOP_LIVE_COMMAND = byteArrayOf(0x02, 0x01, 0x15, 0x01)
    private val WIFI_IP_COMMAND = byteArrayOf(0x02, 0x03)

    private val RTSP_PORTS = intArrayOf(8554, 554)
    private val STREAM_PATHS = listOf("ch0", "testH264VideoStreamer", "live", "stream")

    private const val BLE_IP_TIMEOUT_MS = 45_000L
    private const val PHYSICAL_PHOTO_VALID_MS = 15_000L

    // TODO(실험 2026-12-10): 성공했던 HEAD WifiPhotoFetcher 재검증용. RTSP 생략 + Wi-Fi 원본 강제. 실험 후 false 로 되돌릴 것.
    private const val EXPERIMENT_FORCE_WIFI_PHOTO = false

    // 실험(2026-12-10) 종료: 원본 BLE 패킷으로 확인 — 이 펌웨어(AM01SPW_1.00.04)는 실시간 명령을 명시적으로 거부한다.
    //   02 01 14 01 → 02 01 14 FF FF, 02 01 14 02(AP) → 02 01 14 FF FF, 02 01 15 01 → FF FF.
    //   (SDK 는 workType 20/21 을 파싱하지 못해 err=1 처럼 보였다.) 공식 앱에도 미리보기가 없다.
    private const val EXPERIMENT_RETRY_RTSP = false

    /** 펌웨어가 실시간(RTSP) 모드를 지원하는지. 위 실측으로 false. 펌웨어가 바뀌면 다시 확인할 것. */
    private const val RTSP_SUPPORTED_BY_FIRMWARE = false
    private const val P2P_CONNECT_TIMEOUT_MS = 20_000L
    private const val BLE_FRAME_INTERVAL_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<LiveVideoState>(LiveVideoState.Idle)
    val state: StateFlow<LiveVideoState> = _state.asStateFlow()

    private val _autoRefresh = MutableStateFlow(false)
    val autoRefresh: StateFlow<Boolean> = _autoRefresh.asStateFlow()

    private val _captureMode = MutableStateFlow(
        if (EXPERIMENT_FORCE_WIFI_PHOTO) CaptureMode.WIFI_HD else WifiTransportPolicy.DEFAULT_MODE,
    )
    val captureMode: StateFlow<CaptureMode> = _captureMode.asStateFlow()

    private var rtspSupportedCache: Boolean? = null

    private var sessionJob: Job? = null
    private var appCtx: Context? = null
    private var wifiP2pManager: WifiP2pManager? = null
    private var wifiP2pChannel: WifiP2pManager.Channel? = null
    private var p2pReceiver: BroadcastReceiver? = null
    private var liveCommandSent = false
    private var boundNetwork = false

    @Volatile
    private var pendingPhotoReady: CompletableDeferred<Unit>? = null

    private var manualTrigger = Channel<Unit>(Channel.CONFLATED)

    val isActive: Boolean
        get() = sessionJob?.isActive == true

    fun hasWifiP2pPermission(ctx: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun toggleAutoRefresh() {
        val next = !_autoRefresh.value
        _autoRefresh.value = next
        EventLog.add("video", "연속 프레임 갱신: ${if (next) "자동" else "수동"}")
        if (next) {
            manualTrigger.trySend(Unit)
        }
    }

    fun cycleCaptureMode() {
        val wifiUnavailable = appCtx?.let { DeviceStore(it).glassesWifiUnavailable } ?: false
        val next = WifiTransportPolicy.next(_captureMode.value, wifiUnavailable)
        _captureMode.value = next
        EventLog.add("video", "카메라 촬영 모드 변경: ${next.label} (Wi-Fi 불가 기록=$wifiUnavailable)")
        manualTrigger.trySend(Unit)
    }

    /** 안경 버튼으로 막 찍힌 원본이 있다는 표시(폰 시각). Wi-Fi 원본 모드에서 앱 셔터를 생략하게 한다. */
    @Volatile
    private var physicalPhotoAtMs: Long? = null

    fun onPhysicalPhotoTaken(nowMs: Long) {
        physicalPhotoAtMs = nowMs
        if (isActive) {
            manualTrigger.trySend(Unit)
        }
    }

    private fun consumePhysicalPhoto(): Long? {
        val at = physicalPhotoAtMs
        physicalPhotoAtMs = null
        return at?.takeIf { System.currentTimeMillis() - it < PHYSICAL_PHOTO_VALID_MS }
    }

    fun requestImmediateFrame() {
        EventLog.add("video", "즉시 카메라 프레임 갱신 요청")
        manualTrigger.trySend(Unit)
    }

    fun onPhotoReadyEvent(): Boolean {
        val waiter = pendingPhotoReady ?: return false
        waiter.complete(Unit)
        return true
    }

    fun start(ctx: Context) {
        if (sessionJob?.isActive == true) {
            EventLog.add("video", "이미 실시간 영상 세션이 실행 중입니다")
            return
        }
        val app = ctx.applicationContext
        appCtx = app
        manualTrigger = Channel(Channel.CONFLATED)
        sessionJob = scope.launch {
            runSession(app)
        }
    }

    fun stop() {
        EventLog.add("video", "실시간 영상 중지 요청")
        WifiPhotoFetcher.releaseKeptSession("카메라 화면 종료")
        sessionJob?.cancel()
        sessionJob = null
        pendingPhotoReady = null
        cleanupP2pAndRtsp()
        _state.value = LiveVideoState.Idle
    }

    private suspend fun runSession(ctx: Context) {
        try {
            _state.value = LiveVideoState.Connecting("안경 연결 확인 중…")
            if (VendorGlassesLink.state.value != LinkState.READY) {
                _state.value = LiveVideoState.Error("안경이 BLE 연결(READY) 상태가 아닙니다.")
                return
            }

            // 1. RTSP 실시간 스트림 지원 여부 빠르게 확인 (세션당 1회만 확인 후 캐시)
            val deviceStore = DeviceStore(ctx)
            val canTryRtsp = WifiTransportPolicy.shouldTryRtsp(
                wifiUnavailable = deviceStore.glassesWifiUnavailable && !EXPERIMENT_RETRY_RTSP,
                rtspFailedThisProcess = rtspSupportedCache == false,
            ) &&
                hasWifiP2pPermission(ctx) &&
                ctx.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
            if (canTryRtsp && RTSP_SUPPORTED_BY_FIRMWARE && !EXPERIMENT_FORCE_WIFI_PHOTO) {
                // 0x14 응답의 errorCode 는 판단 근거가 아니다(종료 명령 02 01 09 도 err=1 을 돌려줌).
                // 참고 구현(CyanBridge LivePreviewManager)처럼 리스너·P2P 검색을 먼저 켠 뒤
                // 시작 명령을 보내고, 안경 IP(0x08) 수신 여부로 지원 여부를 판단한다.
                _state.value = LiveVideoState.Connecting("안경 실시간(RTSP) 모드 시작 중…")
                val rtspOk = runRtspSession(ctx)
                if (rtspOk) return
                rtspSupportedCache = false
                deviceStore.glassesWifiUnavailable = true
                EventLog.add("video", "RTSP 연결 실패 — Wi-Fi 불가로 기록, 이후 BLE 로 바로 진행")
                cleanupP2pAndRtsp()
            } else {
                EventLog.add("video", "RTSP 시도 생략 (Wi-Fi 불가 기록=${deviceStore.glassesWifiUnavailable})")
            }

            // 2. Wi-Fi Direct 원본 고화질 / BLE 스냅샷 스트림 (Gemini Live 인터넷 유지!)
            runFrameStream(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            EventLog.add("video", "실시간 영상 오류: ${e.message}")
            _state.value = LiveVideoState.Error("실시간 영상 오류: ${e.message}")
        } finally {
            pendingPhotoReady = null
            cleanupP2pAndRtsp()
        }
    }

    /**
     * 실험: AP 방식 실시간 시작(02 01 14 02). 공식 앱 1.0.103 에서 발견됐다는 명령(미검증,
     * CyanBridge LIVE_STREAM_INTEGRATION.md:140-155). 안경이 SSID/비밀번호/상태를 지연 0x41 프레임으로
     * 보내는지 원본 패킷으로 본다. 끝나면 종료 명령으로 되돌린다.
     */
    private suspend fun probeApLiveMode() {
        EventLog.add("video", "AP 모드 시험 시작: 02 01 15 01 → 02 01 14 02 (30초 원본 기록)")
        GlassesCommands.queue.send(STOP_LIVE_COMMAND, timeoutMs = 2_000L)
        delay(1_000L)
        app.geminibridge.glasses.RawFrameLog.enableFor(32_000L, "AP 실시간 02 01 14 02")
        val reply = GlassesCommands.queue.send(byteArrayOf(0x02, 0x01, 0x14, 0x02), timeoutMs = 4_000L)
        EventLog.add("video", "AP 실시간 시작 응답: ${reply?.summary() ?: "없음"}")
        delay(30_000L)
        GlassesCommands.queue.send(byteArrayOf(0x02, 0x01, 0x15, 0x02), timeoutMs = 2_000L)
        app.geminibridge.glasses.RawFrameLog.disable()
        EventLog.add("video", "AP 모드 시험 끝")
    }

    /**
     * 실시간 시작(02 01 14 01). 응답을 정확히 기록하고, 카메라가 바쁘다는 응답(err=0, 작업 1/6)이면 재전송한다.
     * 오늘 오전 시험은 버튼 사진 저장 중에 이 명령을 보냈고 응답도 다른 명령과 섞여 판단할 수 없었다.
     * SDK 는 workType 20(0x14)의 errorCode 를 파싱하지 않을 수 있어, 작업 1/6 일 때만 '바쁨'으로 본다.
     */
    private suspend fun sendRtspStartCommand() {
        // 응답과 무관하게 종료 명령(02 01 15 01)이 반드시 나가도록 먼저 표시한다.
        liveCommandSent = true
        app.geminibridge.glasses.RawFrameLog.enableFor(BLE_IP_TIMEOUT_MS + 5_000L, "실시간 02 01 14 01")
        for (attempt in 1..8) {
            EventLog.add("video", "실시간 영상 시작 명령 전송 (02 01 14 01) 시도 #$attempt")
            val reply = GlassesCommands.queue.send(START_LIVE_COMMAND, timeoutMs = 4_000L)
            EventLog.add("video", "실시간 시작 응답: ${reply?.summary() ?: "없음"}")
            val cameraBusy = reply != null && reply.errorCode == 0 && (reply.workTypeIng == 1 || reply.workTypeIng == 6)
            if (!cameraBusy) return
            EventLog.add("video", "카메라 바쁨(작업=${reply?.workTypeIng}) → 1초 뒤 재전송")
            delay(1_000L)
        }
    }

    private suspend fun runFrameStream(ctx: Context) {
        var frameCount = 0
        var lastBitmap: Bitmap? = null
        _state.value = LiveVideoState.BleFrameStream(
            frame = null,
            frameCount = 0,
            capturing = true,
            statusText = "${_captureMode.value.label} 첫 프레임 수신 중…",
        )

        while (scope.isActive) {
            if (VendorGlassesLink.state.value != LinkState.READY) {
                _state.value = LiveVideoState.BleFrameStream(
                    frame = lastBitmap,
                    frameCount = frameCount,
                    capturing = false,
                    statusText = "안경 재연결 대기 중…",
                )
                delay(1_000L)
                continue
            }

            val mode = _captureMode.value
            val updateStatus: (String) -> Unit = { msg ->
                _state.value = LiveVideoState.BleFrameStream(
                    frame = lastBitmap,
                    frameCount = frameCount,
                    capturing = true,
                    statusText = msg,
                )
            }
            updateStatus(if (frameCount == 0) "${mode.label} 첫 프레임 수신 중…" else "${mode.label} 촬영/수신 중…")

            var resultLabel = mode.label
            val wifiUnavailable = !EXPERIMENT_FORCE_WIFI_PHOTO && DeviceStore(ctx).glassesWifiUnavailable
            val bitmap: Bitmap? = when {
                mode == CaptureMode.WIFI_HD && !WifiTransportPolicy.shouldTryWifiPhoto(mode, wifiUnavailable) -> {
                    resultLabel = "BLE 선명(Wi-Fi 불가)"
                    withContext(Dispatchers.IO) {
                        captureSingleBleFrame(quality = 2, onProgress = { r, t ->
                            val pct = if (t > 0) (r * 100 / t) else 0
                            updateStatus("BLE 수신 중(Wi-Fi 불가)… $r/$t ($pct%)")
                        })
                    }
                }

                mode == CaptureMode.WIFI_HD -> {
                    val wifiRes = WifiPhotoFetcher.captureFullResPhoto(
                        ctx = ctx,
                        scope = scope,
                        onStatus = updateStatus,
                        existingPhotoAtMs = consumePhysicalPhoto(),
                    )
                    if (wifiRes != null) {
                        val sec = String.format("%.1f", wifiRes.elapsedMs / 1000.0)
                        resultLabel = "Wi-Fi 원본 ${wifiRes.rawWidth}x${wifiRes.rawHeight} (${sec}초)"
                        wifiRes.bitmap
                    } else {
                        if (WifiPhotoFetcher.lastFailureWasStalePhoto) {
                            EventLog.add("video", "Wi-Fi 원본이 옛 사진이라 거부 → BLE 선명(q=2) 폴백 (Wi-Fi 불가 기록 안 함)")
                        } else {
                            DeviceStore(ctx).glassesWifiUnavailable = true
                            EventLog.add("video", "Wi-Fi 원본 수신 실패 → Wi-Fi 불가로 기록, BLE 선명(q=2) 폴백 시도")
                        }
                        updateStatus("Wi-Fi 연결 실패 — BLE 선명으로 폴백 중…")
                        delay(1_200L) // 안경 02 01 09 종료 후 카메라 복귀 대기
                        resultLabel = "BLE 선명(폴백)"
                        withContext(Dispatchers.IO) {
                            captureSingleBleFrame(quality = 2, onProgress = { r, t ->
                                val pct = if (t > 0) (r * 100 / t) else 0
                                updateStatus("BLE 폴백 수신 중… $r/$t ($pct%)")
                            })
                        }
                    }
                }

                else -> {
                    consumePhysicalPhoto() // BLE 썸네일은 AI 셔터가 따로 필요하므로 표시만 비운다
                    val q = mode.bleQuality ?: 2
                    withContext(Dispatchers.IO) {
                        captureSingleBleFrame(quality = q, onProgress = { r, t ->
                            val pct = if (t > 0) (r * 100 / t) else 0
                            updateStatus("${mode.label} 수신 중… $r/$t ($pct%)")
                        })
                    }
                }
            }

            if (bitmap != null) {
                frameCount++
                lastBitmap = bitmap
                EventLog.add("video", "프레임 #$frameCount 렌더링 준비: ${bitmap.width}x${bitmap.height} ($resultLabel)")
                _state.value = LiveVideoState.BleFrameStream(
                    frame = bitmap,
                    frameCount = frameCount,
                    capturing = false,
                    statusText = "#$frameCount · $resultLabel · 화면탭/안경버튼=새 촬영",
                )
            } else {
                _state.value = LiveVideoState.BleFrameStream(
                    frame = lastBitmap,
                    frameCount = frameCount,
                    capturing = false,
                    statusText = "수신 실패 · 화면을 탭해서 다시 시도하세요",
                )
            }

            if (_autoRefresh.value) {
                withTimeoutOrNull(BLE_FRAME_INTERVAL_MS) {
                    manualTrigger.receive()
                }
            } else {
                manualTrigger.receive()
            }
        }
    }

    private suspend fun captureSingleBleFrame(
        quality: Int,
        onProgress: ((received: Int, total: Int) -> Unit)? = null,
    ): Bitmap? {
        app.geminibridge.glasses.BleLinkTuner.tuneForFastTransfer()
        val waiter = CompletableDeferred<Unit>()
        pendingPhotoReady = waiter
        try {
            // 공식 앱과 같이 AI 사진 명령 하나로 촬영(셔터를 따로 보내지 않는다)
            if (VendorGlassesLink.takeAiPhotoConfirmed(quality = quality) == null) {
                EventLog.add("video", "AI 사진 촬영이 끝내 거절됨 — 프레임 건너뜀")
                return null
            }
            val ready = withTimeoutOrNull(5_000L) { waiter.await() } != null
            if (!ready) {
                EventLog.add("video", "BLE 프레임 0x02 대기 타임아웃")
                return null
            }
        } finally {
            if (pendingPhotoReady === waiter) {
                pendingPhotoReady = null
            }
        }

        val bytes = ThumbnailFetcher.fetchLatest(
            timeoutMs = 90_000L,
            ahead = 2,
            stallMs = 4_500L,
            onProgress = onProgress,
        ) ?: return null
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private suspend fun runRtspSession(ctx: Context): Boolean {
        val p2pMgr = ctx.getSystemService(WifiP2pManager::class.java) ?: return false
        wifiP2pManager = p2pMgr
        val channel = p2pMgr.initialize(ctx, Looper.getMainLooper()) {
            EventLog.add("video", "Wi-Fi P2P 채널 끊김")
        }
        wifiP2pChannel = channel

        val deviceStore = DeviceStore(ctx)
        val pairedMac = deviceStore.lastMac
        val pairedName = deviceStore.lastName

        val ipDeferred = CompletableDeferred<String>()
        val p2pDeferred = CompletableDeferred<WifiP2pInfo>()
        var connectRequested = false

        val eventCollector = scope.launch {
            VendorGlassesLink.events.collect { event ->
                if (event is GlassesEvent.WifiIp) {
                    EventLog.add("video", "안경 Wi-Fi IP 수신(0x08): ${event.ip}")
                    ipDeferred.complete(event.ip)
                }
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        if (connectRequested || p2pDeferred.isCompleted) return
                        p2pMgr.requestPeers(channel) { peerList ->
                            val peers = peerList?.deviceList.orEmpty()
                            EventLog.add("video", "P2P 피어 목록(${peers.size}): " + peers.joinToString { "${it.deviceName}/${it.deviceAddress}/st=${it.status}" })
                            val match = peers.firstOrNull { peer ->
                                peer.status == WifiP2pDevice.AVAILABLE &&
                                    P2pPeerMatcher.matchesPairedPeer(peer.deviceName, peer.deviceAddress, pairedName, pairedMac)
                            } ?: peers.firstOrNull { peer ->
                                P2pPeerMatcher.matchesPairedPeer(peer.deviceName, peer.deviceAddress, pairedName, pairedMac)
                            }
                            if (match != null && !connectRequested) {
                                connectRequested = true
                                EventLog.add("video", "RTSP용 P2P 피어 발견: ${match.deviceName} (${match.deviceAddress})")
                                _state.value = LiveVideoState.Connecting("안경 Wi-Fi Direct 연결 중 (${match.deviceName})…")
                                val config = WifiP2pConfig().apply {
                                    deviceAddress = match.deviceAddress
                                    wps.setup = WpsInfo.PBC
                                }
                                p2pMgr.connect(
                                    channel,
                                    config,
                                    object : WifiP2pManager.ActionListener {
                                        override fun onSuccess() = Unit
                                        override fun onFailure(reason: Int) {
                                            connectRequested = false
                                        }
                                    },
                                )
                            }
                        }
                    }

                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        p2pMgr.requestConnectionInfo(channel) { info ->
                            if (info != null && info.groupFormed) {
                                p2pDeferred.complete(info)
                            }
                        }
                    }
                }
            }
        }
        p2pReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        p2pMgr.discoverPeers(channel, null)

        // IP 알림(0x08)과 P2P 피어는 시작 직후 바로 올 수 있으므로 리스너·검색을 켠 뒤에 보낸다.
        sendRtspStartCommand()

        val heartbeatJob = scope.launch {
            while (isActive) {
                delay(5_000L)
                if (VendorGlassesLink.state.value == LinkState.READY) {
                    runCatching { LargeDataHandler.getInstance().syncHeartBeat(4) }
                }
            }
        }

        return try {
            val ipPollJob = scope.launch {
                delay(350L)
                while (isActive && !ipDeferred.isCompleted) {
                    val ip = GlassesCommands.queue.send(WIFI_IP_COMMAND, timeoutMs = 1_500L)?.p2pIp
                    if (!ip.isNullOrBlank() && ip.startsWith("192.168.")) {
                        ipDeferred.complete(ip)
                    } else if (!ip.isNullOrBlank()) {
                        EventLog.add("video", "BLE 폴링 IP 무시(유효하지 않음): $ip")
                    }
                    delay(3_000L)
                }
            }

            val glassesIp = withTimeoutOrNull(BLE_IP_TIMEOUT_MS) { ipDeferred.await() }
            ipPollJob.cancel()
            if (glassesIp == null) {
                EventLog.add("video", "RTSP 실패 지점: 안경 IP(0x08) ${BLE_IP_TIMEOUT_MS}ms 내 미수신 (peerConnectRequested=$connectRequested)")
                if (EXPERIMENT_RETRY_RTSP) probeApLiveMode()
                return false
            }

            val p2pInfo = withTimeoutOrNull(P2P_CONNECT_TIMEOUT_MS) { p2pDeferred.await() }
            if (p2pInfo == null) {
                EventLog.add("video", "RTSP 실패 지점: IP=$glassesIp 수신했으나 P2P 그룹 미형성 (peerConnectRequested=$connectRequested)")
                return false
            }

            EventLog.add("video", "P2P 그룹 완료 owner=${p2pInfo.isGroupOwner} ip=$glassesIp")
            val p2pNetwork = findAndBindP2pNetwork(ctx, glassesIp)
            val openPort = withContext(Dispatchers.IO) { probeOpenRtspPort(glassesIp, p2pNetwork) }
            if (openPort == null) {
                EventLog.add("video", "RTSP 실패 지점: $glassesIp 의 8554/554 포트 응답 없음 (network=${p2pNetwork != null})")
                return false
            }
            EventLog.add("video", "RTSP 포트 열림: $glassesIp:$openPort")

            val urls = STREAM_PATHS.map { path -> "rtsp://$glassesIp:$openPort/$path" }
            _state.value = LiveVideoState.RtspReady(
                urls = urls,
                glassesIp = glassesIp,
                p2pNetwork = p2pNetwork,
            )
            CompletableDeferred<Unit>().await()
            true
        } finally {
            heartbeatJob.cancel()
            eventCollector.cancel()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun findAndBindP2pNetwork(ctx: Context, glassesIp: String): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val deadline = System.currentTimeMillis() + 8_000L
        while (System.currentTimeMillis() < deadline) {
            val matched = cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@firstOrNull false
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstOrNull false
                val lp = cm.getLinkProperties(net) ?: return@firstOrNull false
                val ifName = lp.interfaceName.orEmpty()
                val addrs = lp.linkAddresses.mapNotNull { it.address.hostAddress }
                P2pPeerMatcher.isVerifiedP2pInterface(ifName, addrs, glassesIp)
            }
            if (matched != null) {
                delay(400L)
                boundNetwork = runCatching { cm.bindProcessToNetwork(matched) }.getOrDefault(false)
                return matched
            }
            delay(300L)
        }
        return null
    }

    private fun probeOpenRtspPort(host: String, network: Network?): Int? {
        for (attempt in 1..4) {
            for (port in RTSP_PORTS) {
                val ok = runCatching {
                    val socket = network?.socketFactory?.createSocket() ?: Socket()
                    socket.use { s ->
                        s.connect(InetSocketAddress(host, port), 1_500)
                        true
                    }
                }.getOrDefault(false)
                if (ok) return port
            }
            Thread.sleep(600L)
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun cleanupP2pAndRtsp() {
        if (liveCommandSent) {
            liveCommandSent = false
            GlassesCommands.queue.enqueue(STOP_LIVE_COMMAND)
        }

        val ctx = appCtx
        if (boundNetwork && ctx != null) {
            runCatching {
                ctx.getSystemService(ConnectivityManager::class.java)?.bindProcessToNetwork(null)
            }
            boundNetwork = false
        }

        val recv = p2pReceiver
        if (recv != null && ctx != null) {
            runCatching { ctx.unregisterReceiver(recv) }
            p2pReceiver = null
        }

        val mgr = wifiP2pManager
        val ch = wifiP2pChannel
        if (mgr != null && ch != null) {
            runCatching { mgr.stopPeerDiscovery(ch, null) }
            runCatching { mgr.removeGroup(ch, null) }
        }
        wifiP2pChannel = null
        wifiP2pManager = null
    }
}
