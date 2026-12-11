package app.geminibridge.video

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import androidx.core.content.ContextCompat
import app.geminibridge.glasses.DeviceStore
import app.geminibridge.glasses.GlassesCommands
import app.geminibridge.glasses.GlassesEvent
import app.geminibridge.glasses.LinkState
import app.geminibridge.glasses.VendorGlassesLink
import app.geminibridge.log.EventLog
import com.oudmon.ble.base.communication.LargeDataHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object WifiPhotoFetcher {
    private val CMD_TRANSFER_WIFI_DIRECT = byteArrayOf(0x02, 0x01, 0x04)
    private val CMD_EXIT_TRANSFER = byteArrayOf(0x02, 0x01, 0x09)
    private val CMD_RESET_P2P = byteArrayOf(0x02, 0x01, 0x0F)
    private val CMD_WIFI_IP = byteArrayOf(0x02, 0x03)

    // 피어 발견(+8~11초) 후 6초 재요청까지 들어가도록 여유를 둔다.
    private const val P2P_CONNECT_TIMEOUT_MS = 25_000L
    private const val CONNECT_RETRY_AFTER_MS = 6_000L
    private const val MAX_CONNECT_ATTEMPTS = 2
    private const val TRANSFER_MODE_MAX_ATTEMPTS = 8

    // Wi-Fi Direct 연결 유지 실험 — 2026-12-10 실기기 결과로 끔:
    //  ① 안경이 유휴 약 30초 뒤 스스로 Wi-Fi 를 끊는다(0x09 err=255 후 HTTP 연결 실패).
    //  ② 전송 모드 중엔 셔터를 거절한다(02 01 01 → err=0 ing=4 = 전송 모드라 바쁨).
    //  찍으려면 전송 모드를 꺼야 하므로 유지해도 시간이 줄지 않는다. 코드는 재검증용으로 남긴다.
    // 2차 실험(2026-12-10) 결과로 끔: heartbeat 로 연결은 20초 넘게 살아 있었지만(A),
    // 전송 모드 중엔 안경 '버튼'으로도 사진이 안 찍힌다(B 실패 — 03:14:54 버튼 후 새 파일·알림 없음).
    // 찍기와 전송이 배타적인 펌웨어라 연결 유지로 시간을 줄일 수 없다.
    private const val KEEP_ALIVE_EXPERIMENT = false
    private const val KEEP_ALIVE_HEARTBEAT_MS = 5_000L

    // 실험(2026-12-10): 저장된 안경 P2P 주소로 검색 없이 바로 연결
    // 결과(2026-12-10): 목록에 없는 주소는 connect 가 즉시 거절(reason=0). 켜짐→피어 발견도 1.1~1.5초뿐이라 이득 없음 → 끔
    private const val QUICK_CONNECT_EXPERIMENT = false
    /** 유지 연결에서 방금 찍은 사진이 media.config 에 나타날 때까지 기다리는 한도. */
    private const val KEPT_FRESH_WAIT_MS = 5_000L
    private const val TRANSFER_BUSY_RETRY_MS = 1_000L
    private const val MAX_SHOTS = 2
    private const val ERROR255_RECOVERY_EXTRA_MS = 12_000L
    private const val PHOTO_SAVED_WAIT_MS = 3_000L
    private const val MEDIA_SAVE_WAIT_MS = 2_500L
    private const val MAX_BITMAP_EDGE = 2048

    /** 마지막 실패가 '옛 사진 거부'였는지 — 연결 실패가 아니므로 Wi-Fi 불가로 기록하면 안 된다. */
    @Volatile
    var lastFailureWasStalePhoto: Boolean = false
        private set

    /** 재사용을 위해 남겨 둔 Wi-Fi Direct 연결. */
    private class KeptSession(
        val p2pMgr: WifiP2pManager,
        val channel: WifiP2pManager.Channel,
        val ip: String,
        val network: Network?,
        val sinceMs: Long = android.os.SystemClock.elapsedRealtime(),
    ) {
        var monitorJob: kotlinx.coroutines.Job? = null
    }

    @Volatile
    private var kept: KeptSession? = null

    /**
     * 받은 원본을 폰 갤러리에 저장한다. 안경 펌웨어는 HTTP 로 가져간 파일을 다음 전송 때 목록에서 지운다
     * (2026-12-10 실측: 024728985·030145003·030205988 이 다운로드 직후 사라지고 개수가 1씩 감소).
     * 저장하지 않으면 그 사진은 안경에도 폰에도 남지 않는다.
     */
    private suspend fun saveOriginalToGallery(ctx: Context, bytes: ByteArray, fileName: String) {
        val uri = withContext(Dispatchers.IO) {
            runCatching { app.geminibridge.photo.GeminiShare.saveToGallery(ctx, bytes, displayName = fileName) }.getOrNull()
        }
        EventLog.add("wifi_photo", if (uri != null) "원본 갤러리 저장: $fileName" else "원본 갤러리 저장 실패: $fileName")
    }

    /** 유지 중인 연결을 끊는다: 전송 모드 종료(02 01 09) + 연결 취소 + 그룹 제거 + 채널 닫기. */
    @SuppressLint("MissingPermission")
    fun releaseKeptSession(reason: String) {
        val s = kept ?: return
        kept = null
        s.monitorJob?.cancel()
        val heldSec = (android.os.SystemClock.elapsedRealtime() - s.sinceMs) / 1000
        EventLog.add("wifi_photo", "유지 연결 해제 ($reason, 유지 ${heldSec}초)")
        GlassesCommands.queue.enqueue(CMD_EXIT_TRANSFER)
        runCatching { s.p2pMgr.cancelConnect(s.channel, null) }
        runCatching { s.p2pMgr.removeGroup(s.channel, null) }
        runCatching { s.channel.close() }
    }

    /**
     * 유지 연결로 바로 받기. (결과, 이 함수가 누른 셔터 시각) 을 돌려준다.
     * 결과가 null 이면 호출자가 연결을 정리하고 처음부터 다시 연결한다.
     */
    private suspend fun tryKeptSession(
        ctx: Context,
        s: KeptSession,
        existingPhotoAtMs: Long?,
        scope: CoroutineScope,
        onStatus: (String) -> Unit,
        startedAt: Long,
    ): Pair<Result?, Long?> {
        val heldSec = (android.os.SystemClock.elapsedRealtime() - s.sinceMs) / 1000
        EventLog.add("wifi_photo", "유지 연결 사용 시도 (ip=${s.ip}, 유지 ${heldSec}초)")
        var tookShutterAt: Long? = null
        val freshAfter: Long
        if (existingPhotoAtMs != null) {
            freshAfter = existingPhotoAtMs - 5_000L
        } else {
            val saved = CompletableDeferred<Unit>()
            val collector = scope.launch {
                VendorGlassesLink.events.collect { ev ->
                    if (ev is GlassesEvent.MediaCount || ev is GlassesEvent.PhotoReady) saved.complete(Unit)
                }
            }
            val now = System.currentTimeMillis()
            tookShutterAt = now
            freshAfter = now
            onStatus("안경 고화질 촬영 중(유지 연결)…")
            VendorGlassesLink.triggerShutter()
            val ok = withTimeoutOrNull(MEDIA_SAVE_WAIT_MS) { saved.await() } != null
            collector.cancel()
            EventLog.add("wifi_photo", "유지 연결 중 앱 셔터 → 저장 알림 ${if (ok) "수신" else "없음"}")
        }
        onStatus("원본 사진 수신 중(유지 연결)…")
        val waitUntil = android.os.SystemClock.elapsedRealtime() + KEPT_FRESH_WAIT_MS
        var tries = 0
        while (true) {
            tries++
            val config = withContext(Dispatchers.IO) {
                httpGetBytes(URL("http://${s.ip}/files/media.config"), s.network, connectMs = 1_500, readMs = 2_500)
            }?.toString(Charsets.UTF_8)
            if (config == null) {
                EventLog.add("wifi_photo", "유지 연결 HTTP 실패 (시도 #$tries) — 안경이 전송 모드를 끝냈거나 연결이 끊김")
                return null to tookShutterAt
            }
            val latest = WifiPhotoParser.selectLatestPhoto(config)
            EventLog.add("wifi_photo", "유지 연결 목록 조회 #$tries: 최신=$latest, JPG=${WifiPhotoParser.parsePhotoFileNames(config).size}개")
            if (latest != null && WifiPhotoParser.isFreshCapture(latest, shutterAtMs = freshAfter)) {
                val bytes = withContext(Dispatchers.IO) {
                    httpGetBytes(URL("http://${s.ip}/files/$latest"), s.network, connectMs = 2_000, readMs = 15_000)
                } ?: run {
                    EventLog.add("wifi_photo", "유지 연결 원본 다운로드 실패: $latest")
                    return null to tookShutterAt
                }
                saveOriginalToGallery(ctx, bytes, latest)
                val decoded = withContext(Dispatchers.Default) { decodeCrispBitmap(bytes) } ?: return null to tookShutterAt
                val total = android.os.SystemClock.elapsedRealtime() - startedAt
                EventLog.add("wifi_photo", "유지 연결로 원본 수신 완료(총 ${total}ms, 목록 조회 ${tries}회): $latest (${bytes.size / 1024} KB)")
                return Result(decoded.bitmap, decoded.rawWidth, decoded.rawHeight, bytes.size, latest, total) to tookShutterAt
            }
            if (android.os.SystemClock.elapsedRealtime() > waitUntil) {
                EventLog.add("wifi_photo", "유지 연결 중 새 사진이 목록에 안 나타남 (최신=$latest) — 전송 모드 중 촬영 미반영 추정")
                return null to tookShutterAt
            }
            delay(500L)
        }
    }

    data class Result(
        val bitmap: Bitmap,
        val rawWidth: Int,
        val rawHeight: Int,
        val sizeBytes: Int,
        val fileName: String,
        val elapsedMs: Long,
    )

    @SuppressLint("MissingPermission")
    suspend fun captureFullResPhoto(
        ctx: Context,
        scope: CoroutineScope,
        onStatus: (String) -> Unit,
        /** 안경 버튼으로 이미 찍힌 원본이 있으면 그 시각(폰 시계). 있으면 앱 셔터를 생략한다. */
        existingPhotoAtMs: Long? = null,
    ): Result? {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        lastFailureWasStalePhoto = false
        if (VendorGlassesLink.state.value != LinkState.READY) {
            EventLog.add("wifi_photo", "안경 BLE 연결(READY) 아님")
            return null
        }
        if (!GlassesLiveVideoController.hasWifiP2pPermission(ctx)) {
            EventLog.add("wifi_photo", "Wi-Fi P2P 권한 없음")
            return null
        }
        val wifiMgr = ctx.getSystemService(WifiManager::class.java)
        if (wifiMgr?.isWifiEnabled != true) {
            EventLog.add("wifi_photo", "휴대폰 Wi-Fi가 꺼져 있음")
            return null
        }
        var existingPhotoAtMs = existingPhotoAtMs
        kept?.let { session ->
            val (fast, shutterUsed) = tryKeptSession(ctx, session, existingPhotoAtMs, scope, onStatus, startedAt)
            if (fast != null) return fast
            releaseKeptSession("유지 연결로 실패 — 처음부터 다시 연결")
            // 유지 연결 시도에서 이미 셔터를 눌렀다면 또 누르지 않는다
            if (existingPhotoAtMs == null && shutterUsed != null) existingPhotoAtMs = shutterUsed + 5_000L
            delay(1_000L)
        }
        val p2pMgr = ctx.getSystemService(WifiP2pManager::class.java) ?: return null
        val channel = p2pMgr.initialize(ctx, Looper.getMainLooper()) {
            EventLog.add("wifi_photo", "Wi-Fi P2P 채널 끊김")
        } ?: return null

        val deviceStore = DeviceStore(ctx)
        val pairedMac = deviceStore.lastMac
        val pairedName = deviceStore.lastName

        // 1. 사진 촬영 (고해상도 원본 저장)
        onStatus("안경 고화질 촬영 중…")
        val mediaSaved = CompletableDeferred<Unit>()
        // 셔터 '수락' 이후에 만든 대기표 — 수락 전에 온 옛 알림을 새 사진으로 착각하지 않게 한다.
        var shotWaiter: CompletableDeferred<Unit>? = null
        @Suppress("VARIABLE_WITH_REDUNDANT_INITIALIZER")
        var wifiError255At = 0L
        val bleIpDeferred = CompletableDeferred<String>()
        val eventCollector = scope.launch {
            VendorGlassesLink.events.collect { ev ->
                when (ev) {
                    is GlassesEvent.MediaCount,
                    is GlassesEvent.PhotoReady,
                    is GlassesEvent.GlassesAiPhoto,
                    -> {
                        mediaSaved.complete(Unit)
                        shotWaiter?.complete(Unit)
                    }

                    is GlassesEvent.WifiIp -> {
                        EventLog.add("wifi_photo", "BLE Wi-Fi IP 수신(0x08): ${ev.ip}")
                        bleIpDeferred.complete(ev.ip)
                    }

                    is GlassesEvent.WifiError -> {
                        EventLog.add("wifi_photo", "안경 Wi-Fi 오류(0x09): code=${ev.code}")
                        if (ev.code == 255) wifiError255At = android.os.SystemClock.elapsedRealtime()
                    }

                    else -> Unit
                }
            }
        }

        var receiver: BroadcastReceiver? = null
        var connectWatchdog: kotlinx.coroutines.Job? = null
        var transferStarted = false
        var keepForReuse = false
        try {
            val shutterAtWallMs: Long
            if (existingPhotoAtMs != null) {
                // 안경 버튼이 이미 원본을 찍고 저장까지 마쳤다(MediaCount 수신 시각). 셔터를 또 누르지 않는다.
                // 파일명 시각은 저장 알림보다 1~2초 앞서므로 여유를 두고 기준을 잡는다.
                shutterAtWallMs = existingPhotoAtMs - 5_000L
                EventLog.add("wifi_photo", "안경 버튼으로 찍힌 원본 사용 — 앱 셔터 생략")
            } else {
                // 셔터 '수락'(err=-1)만으로는 부족하다: 전송 모드 종료 직후엔 수락해 놓고 실제로 안 찍었다
                // (03:02:19 실측 — 수락 뒤 새 사진 알림도, 목록의 새 파일도 없었음). 알림이 와야 다음 단계로.
                var confirmedAt: Long? = null
                for (shot in 1..MAX_SHOTS) {
                    val acceptedAt = VendorGlassesLink.triggerShutterConfirmed() ?: break
                    val waiter = CompletableDeferred<Unit>()
                    shotWaiter = waiter
                    val saved = withTimeoutOrNull(PHOTO_SAVED_WAIT_MS) { waiter.await() } != null
                    shotWaiter = null
                    if (saved) {
                        confirmedAt = acceptedAt
                        EventLog.add("wifi_photo", "새 사진 저장 알림 확인 (촬영 #$shot)")
                        break
                    }
                    EventLog.add("wifi_photo", "셔터는 수락됐지만 ${PHOTO_SAVED_WAIT_MS}ms 안에 새 사진 알림 없음 → 다시 촬영 (#$shot)")
                }
                if (confirmedAt == null) {
                    EventLog.add("wifi_photo", "새 사진이 생기지 않음 — Wi-Fi 단계 생략")
                    // 연결 실패가 아니므로 'Wi-Fi 불가'로 기록되지 않게 한다
                    lastFailureWasStalePhoto = true
                    return null
                }
                shutterAtWallMs = confirmedAt
                delay(400L)
            }

            // 2. 기존 P2P 그룹 정리 + 리시버 등록
            onStatus("안경 Wi-Fi Direct 연결 준비 중…")
            removeGroupQuietly(p2pMgr, channel)

            val p2pDeferred = CompletableDeferred<WifiP2pInfo>()
            var connectRequested = false
            var nextConnectAttempt = 1

            // 참고 구현(CyanBridge WifiP2pManagerSingleton)처럼: 연결 요청 후 일정 시간 안에 그룹이
            // 안 맺어지면 진행 중 연결을 취소하고 한 번 더 요청한다. BUSY 로 거절되면 정리 후 재요청.
            fun requestConnect(deviceAddress: String, attempt: Int) {
                val config = WifiP2pConfig().apply {
                    this.deviceAddress = deviceAddress
                    wps.setup = WpsInfo.PBC
                    groupOwnerIntent = 0 // 안경이 Group Owner(HTTP 서버)가 되도록 유도
                }
                p2pMgr.connect(
                    channel,
                    config,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            EventLog.add("wifi_photo", "P2P connect 요청 성공 (시도 #$attempt)")
                            if (attempt >= MAX_CONNECT_ATTEMPTS) return
                            connectWatchdog?.cancel()
                            connectWatchdog = scope.launch {
                                delay(CONNECT_RETRY_AFTER_MS)
                                if (p2pDeferred.isCompleted) return@launch
                                // 취소하면 안경이 피어 목록에서 빠져 같은 주소로 바로 재요청하면 reason=0 으로 거절된다
                                // (03:05:01 실측). 검색을 다시 시작하고, 피어가 다시 보이면 그때 연결한다.
                                EventLog.add("wifi_photo", "P2P 그룹 ${CONNECT_RETRY_AFTER_MS}ms 내 미형성 — 연결 취소, 재검색 후 재요청")
                                removeGroupQuietly(p2pMgr, channel)
                                if (p2pDeferred.isCompleted) return@launch
                                nextConnectAttempt = attempt + 1
                                connectRequested = false
                                p2pMgr.discoverPeers(channel, null)
                            }
                        }

                        override fun onFailure(reason: Int) {
                            EventLog.add("wifi_photo", "P2P connect 실패 reason=$reason (시도 #$attempt)")
                            if (reason == WifiP2pManager.BUSY && attempt < MAX_CONNECT_ATTEMPTS) {
                                scope.launch {
                                    EventLog.add("wifi_photo", "P2P BUSY — 진행 중 연결 취소·그룹 정리 후 재검색")
                                    removeGroupQuietly(p2pMgr, channel)
                                    if (p2pDeferred.isCompleted) return@launch
                                    nextConnectAttempt = attempt + 1
                                    connectRequested = false
                                    p2pMgr.discoverPeers(channel, null)
                                }
                            } else {
                                connectRequested = false
                            }
                        }
                    },
                )
            }

            val p2pReceiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    when (intent.action) {
                        WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                            if (connectRequested || p2pDeferred.isCompleted) return
                            p2pMgr.requestPeers(channel) { peerList ->
                                val peers = peerList?.deviceList.orEmpty()
                                EventLog.add("wifi_photo", "P2P 피어 목록(${peers.size}, +${android.os.SystemClock.elapsedRealtime() - startedAt}ms): " + peers.joinToString { "${it.deviceName}/${it.deviceAddress}/st=${it.status}" })
                                val match = peers.firstOrNull { peer ->
                                    peer.status == WifiP2pDevice.AVAILABLE &&
                                        P2pPeerMatcher.matchesPairedPeer(
                                            peer.deviceName,
                                            peer.deviceAddress,
                                            pairedName,
                                            pairedMac,
                                        )
                                } ?: peers.firstOrNull { peer ->
                                    P2pPeerMatcher.matchesPairedPeer(
                                        peer.deviceName,
                                        peer.deviceAddress,
                                        pairedName,
                                        pairedMac,
                                    )
                                }
                                if (match != null && !connectRequested) {
                                    connectRequested = true
                                    EventLog.add("wifi_photo", "안경 P2P 피어 발견(+${android.os.SystemClock.elapsedRealtime() - startedAt}ms): ${match.deviceName} (${match.deviceAddress})")
                                    if (deviceStore.glassesP2pAddress != match.deviceAddress) {
                                        deviceStore.glassesP2pAddress = match.deviceAddress
                                    }
                                    onStatus("안경 Wi-Fi Direct 연결 중 (${match.deviceName})…")
                                    if (nextConnectAttempt > MAX_CONNECT_ATTEMPTS) {
                                        EventLog.add("wifi_photo", "연결 재시도 한도 초과 — 더 요청하지 않음")
                                    } else {
                                        requestConnect(match.deviceAddress, attempt = nextConnectAttempt)
                                    }
                                }
                            }
                        }

                        WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                            p2pMgr.requestConnectionInfo(channel) { info ->
                                if (info != null && info.groupFormed) {
                                    EventLog.add(
                                        "wifi_photo",
                                        "P2P 그룹 연결됨(+${android.os.SystemClock.elapsedRealtime() - startedAt}ms): isGO=${info.isGroupOwner}, goIp=${info.groupOwnerAddress?.hostAddress}",
                                    )
                                    p2pDeferred.complete(info)
                                }
                            }
                        }
                    }
                }
            }
            receiver = p2pReceiver
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(ctx, p2pReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

            // 3. 안경 전송 모드 시작 (02 01 04) + P2P 피어 검색을 병렬로 즉시 시작 (대기시간 단축)
            transferStarted = true
            p2pMgr.discoverPeers(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        EventLog.add("wifi_photo", "P2P 피어 검색 시작됨")
                    }

                    override fun onFailure(reason: Int) {
                        EventLog.add("wifi_photo", "P2P 피어 검색 실패 reason=$reason")
                    }
                },
            )
            val transferAccepted = enterTransferModeWithRetry()
            if (!transferAccepted) {
                EventLog.add("wifi_photo", "안경 Wi-Fi 전송 모드(02 01 04) 거절됨")
                return null
            }
            // 실험(2026-12-10): 안경 Wi-Fi Direct 주소는 매번 같다 → 기기 목록에 나타나길(약 4~5초)
            // 기다리지 않고 '켜짐' 응답 즉시 그 주소로 연결 요청. 거절되면 기존 검색 경로가 이어받는다.
            val knownAddress = deviceStore.glassesP2pAddress
            if (QUICK_CONNECT_EXPERIMENT && knownAddress != null && !connectRequested && !p2pDeferred.isCompleted) {
                connectRequested = true
                EventLog.add("wifi_photo", "저장된 주소로 바로 연결 요청(+${android.os.SystemClock.elapsedRealtime() - startedAt}ms): $knownAddress")
                onStatus("안경 Wi-Fi Direct 바로 연결 중…")
                requestConnect(knownAddress, attempt = 1)
            }
            // 안경 Wi-Fi 부팅 완료 시점에 한 번 더 검색 갱신
            if (!connectRequested && !p2pDeferred.isCompleted) {
                p2pMgr.discoverPeers(channel, null)
            }

            // 4. P2P 연결 + 안경 IP 대기 (BLE 0x08 + 02 03 폴링 병행)
            val ipPollJob = scope.launch {
                delay(1_200L)
                while (isActive && !bleIpDeferred.isCompleted) {
                    val ip = GlassesCommands.queue.send(CMD_WIFI_IP, timeoutMs = 1_500L)?.p2pIp
                    if (!ip.isNullOrBlank() && ip.startsWith("192.168.")) {
                        EventLog.add("wifi_photo", "BLE 폴링 Wi-Fi IP 수신(0x03): $ip")
                        bleIpDeferred.complete(ip)
                    }
                    delay(2_000L)
                }
            }

            val p2pInfo = try {
                // 참고 구현(CUSTOM 흐름, GlassesMediaSyncCoordinator.kt:3246-3259): 연결 시도 중이 아닐 때 오류 255 가
                // 오면 안경 P2P 를 리셋(02 01 0F)하고 다시 연다 — 10초에 한 번까지. 연결 중엔 리셋하지 않는다.
                var lastResetAt = 0L
                var handled255At = 0L
                withTimeoutOrNull(P2P_CONNECT_TIMEOUT_MS + ERROR255_RECOVERY_EXTRA_MS) {
                    while (!p2pDeferred.isCompleted) {
                        withTimeoutOrNull(200L) { p2pDeferred.await() }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (wifiError255At > handled255At && !connectRequested && now - lastResetAt > 10_000L) {
                            handled255At = wifiError255At
                            lastResetAt = now
                            EventLog.add("wifi_photo", "연결 대기 중 오류 255 — 안경 P2P 리셋(02 01 0F) 후 전송 모드 재진입")
                            GlassesCommands.queue.send(CMD_RESET_P2P, timeoutMs = 3_000L)
                            delay(500L)
                            enterTransferModeWithRetry()
                            p2pMgr.discoverPeers(channel, null)
                        }
                    }
                    p2pDeferred.await()
                }
            } finally {
                ipPollJob.cancel()
            }
            if (p2pInfo == null) {
                EventLog.add("wifi_photo", "Wi-Fi Direct P2P 연결 타임아웃 (${P2P_CONNECT_TIMEOUT_MS}ms)")
                return null
            }

            // BLE IP는 짧게만 확인 (안경이 GO이면 goIp가 이미 192.168.x.1)
            val bleIp = withTimeoutOrNull(if (p2pInfo.isGroupOwner) 1_500L else 300L) {
                bleIpDeferred.await()
            }
            val goIp = p2pInfo.groupOwnerAddress?.hostAddress
            val candidateIps = WifiPhotoParser.buildCandidateIps(
                bleIp = bleIp,
                groupOwnerIp = goIp,
                isPhoneGroupOwner = p2pInfo.isGroupOwner,
            )
            EventLog.add("wifi_photo", "후보 HTTP IP=$candidateIps (bleIp=$bleIp, goIp=$goIp, isPhoneGO=${p2pInfo.isGroupOwner})")

            // 5. P2P Network 객체 찾기 (프로세스 전역 바인딩 안 함 → Gemini Live 인터넷 100% 유지!)
            onStatus("원본 사진 목록 수신 중…")
            val p2pNetwork = findP2pNetwork(ctx, candidateIps.firstOrNull())
            EventLog.add("wifi_photo", "P2P Network 조회 결과: ${p2pNetwork != null}")

            // 6. media.config 다운로드 + 최신 원본 JPG 선택
            val (resolvedIp, mediaConfig) = withContext(Dispatchers.IO) {
                fetchMediaConfig(candidateIps, p2pNetwork)
            } ?: run {
                EventLog.add("wifi_photo", "media.config 수신 실패 (candidates=$candidateIps)")
                return null
            }

            val allPhotos = WifiPhotoParser.parsePhotoFileNames(mediaConfig)
            val latestFile = WifiPhotoParser.selectLatestPhoto(mediaConfig) ?: run {
                EventLog.add("wifi_photo", "media.config에 JPG 파일이 없음")
                return null
            }
            EventLog.add("wifi_photo", "media.config JPG=${allPhotos.size}개, 선택=$latestFile, 전체=$allPhotos")
            if (!WifiPhotoParser.isFreshCapture(latestFile, shutterAtMs = shutterAtWallMs)) {
                EventLog.add(
                    "wifi_photo",
                    "선택 파일이 셔터(${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(shutterAtWallMs))})보다 오래됨 — 안경 시계 불일치 추정, 옛 사진 대신 BLE 로 폴백",
                )
                lastFailureWasStalePhoto = true
                return null
            }

            // 7. 최신 원본 JPG 다운로드
            onStatus("원본 사진 다운로드 중 ($latestFile)…")
            EventLog.add("wifi_photo", "원본 JPG 다운로드 시작: http://$resolvedIp/files/$latestFile")
            val jpegBytes = withContext(Dispatchers.IO) {
                httpGetBytes(URL("http://$resolvedIp/files/$latestFile"), p2pNetwork, connectMs = 5_000, readMs = 15_000)
            } ?: run {
                EventLog.add("wifi_photo", "원본 JPG 다운로드 실패: $latestFile")
                return null
            }

            EventLog.add("wifi_photo", "원본 JPG 수신 완료: ${jpegBytes.size / 1024} KB ($latestFile)")
            saveOriginalToGallery(ctx, jpegBytes, latestFile)
            onStatus("원본 사진 디코딩 중…")
            val decoded = withContext(Dispatchers.Default) {
                decodeCrispBitmap(jpegBytes)
            } ?: run {
                EventLog.add("wifi_photo", "원본 JPG 디코딩 실패 (${jpegBytes.size} bytes)")
                return null
            }

            EventLog.add(
                "wifi_photo",
                "원본 사진 준비 완료: 원본 ${decoded.rawWidth}x${decoded.rawHeight} → 표시 ${decoded.bitmap.width}x${decoded.bitmap.height} (${jpegBytes.size / 1024} KB)",
            )
            if (KEEP_ALIVE_EXPERIMENT) {
                val session = KeptSession(p2pMgr, channel, resolvedIp, p2pNetwork)
                kept = session
                // A: 5초마다 heartbeat(공식 실시간 미리보기와 같은 syncHeartBeat(4)), 10초마다 서버 생존 확인을 기록
                session.monitorJob = scope.launch {
                    var tick = 0
                    while (isActive && kept === session) {
                        delay(KEEP_ALIVE_HEARTBEAT_MS)
                        tick++
                        runCatching { LargeDataHandler.getInstance().syncHeartBeat(4) }
                        if (tick % 2 == 0) {
                            val alive = withContext(Dispatchers.IO) {
                                httpGetBytes(URL("http://${session.ip}/files/media.config"), session.network, connectMs = 1_000, readMs = 1_500)
                            } != null
                            val held = (android.os.SystemClock.elapsedRealtime() - session.sinceMs) / 1000
                            EventLog.add("wifi_photo", "유지 연결 점검 ${held}초: ${if (alive) "살아 있음" else "끊김"} (heartbeat ${tick}회)")
                            if (!alive) {
                                releaseKeptSession("점검에서 끊김 확인")
                                break
                            }
                        }
                    }
                }
                keepForReuse = true
                EventLog.add("wifi_photo", "Wi-Fi Direct 연결 유지 (ip=$resolvedIp) — 다음 촬영에 재사용")
            }
            return Result(
                bitmap = decoded.bitmap,
                rawWidth = decoded.rawWidth,
                rawHeight = decoded.rawHeight,
                sizeBytes = jpegBytes.size,
                fileName = latestFile,
                elapsedMs = android.os.SystemClock.elapsedRealtime() - startedAt,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            EventLog.add("wifi_photo", "Wi-Fi 원본 수신 오류: ${e.message}")
            return null
        } finally {
            eventCollector.cancel()
            receiver?.let { r -> runCatching { ctx.unregisterReceiver(r) } }
            connectWatchdog?.cancel()
            runCatching { p2pMgr.stopPeerDiscovery(channel, null) }
            // 연결 유지 실험이면 전송 모드·그룹·채널을 남겨 둔다 (releaseKeptSession 에서 정리)
            if (!keepForReuse) {
                if (transferStarted) {
                    GlassesCommands.queue.enqueue(CMD_EXIT_TRANSFER)
                }
                runCatching { p2pMgr.cancelConnect(channel, null) }
                runCatching { p2pMgr.removeGroup(channel, null) }
                // 촬영마다 새 채널을 만들므로 닫지 않으면 계속 누적된다.
                runCatching { channel.close() }
            }
        }
    }

    /**
     * 전송 모드 진입(02 01 04). 응답이 ON(err=1) 일 때만 성공으로 본다.
     * - BUSY(err=0): 셔터 직후 원본 저장 중이면 거절된다(2026-12-10 02:40 실측) → 잠시 뒤 재요청.
     * - 응답 없음: 참고 구현처럼 P2P 리셋(02 01 0F) 후 재요청.
     */
    private suspend fun enterTransferModeWithRetry(): Boolean {
        var noReplyCount = 0
        for (attempt in 1..TRANSFER_MODE_MAX_ATTEMPTS) {
            EventLog.add("wifi_photo", "전송 모드 진입 명령(02 01 04) 시도 #$attempt")
            val reply = GlassesCommands.queue.send(CMD_TRANSFER_WIFI_DIRECT, timeoutMs = 6_000L)
            when (TransferModeReply.of(reply)) {
                TransferModeReply.ON -> {
                    EventLog.add("wifi_photo", "전송 모드 켜짐 (${reply?.summary()})")
                    return true
                }
                TransferModeReply.BUSY -> {
                    EventLog.add("wifi_photo", "안경 바쁨 — 전송 모드 거절 (작업=${reply?.workTypeIng}) → ${TRANSFER_BUSY_RETRY_MS}ms 뒤 재요청")
                    delay(TRANSFER_BUSY_RETRY_MS)
                }
                TransferModeReply.NO_REPLY -> {
                    noReplyCount++
                    if (noReplyCount > 2) break
                    EventLog.add("wifi_photo", "전송 모드 응답 없음 → P2P 리셋(02 01 0F) 후 재요청")
                    GlassesCommands.queue.send(CMD_RESET_P2P, timeoutMs = 5_000L)
                    delay(500L)
                }
            }
        }
        EventLog.add("wifi_photo", "전송 모드 진입 실패 — 안경이 Wi-Fi 를 켜지 않음")
        return false
    }

    @SuppressLint("MissingPermission")
    private suspend fun removeGroupQuietly(p2pMgr: WifiP2pManager, channel: WifiP2pManager.Channel) {
        // 이전 시도의 '연결 중' 상태가 남아 있으면 discoverPeers/connect 가 BUSY(reason=2)로 거절된다
        // (2026-12-10 02:38:39 실측). 그룹 제거 전에 진행 중인 연결을 먼저 취소한다.
        val cancelled = CompletableDeferred<Unit>()
        runCatching {
            p2pMgr.cancelConnect(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        cancelled.complete(Unit)
                    }

                    override fun onFailure(reason: Int) {
                        cancelled.complete(Unit)
                    }
                },
            )
        }.onFailure { cancelled.complete(Unit) }
        withTimeoutOrNull(1_000L) { cancelled.await() }

        val done = CompletableDeferred<Unit>()
        runCatching {
            p2pMgr.removeGroup(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        done.complete(Unit)
                    }

                    override fun onFailure(reason: Int) {
                        done.complete(Unit)
                    }
                },
            )
        }.onFailure { done.complete(Unit) }
        withTimeoutOrNull(1_000L) { done.await() }
    }

    @Suppress("DEPRECATION")
    private suspend fun findP2pNetwork(ctx: Context, targetIp: String?): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val deadline = System.currentTimeMillis() + 350L
        while (System.currentTimeMillis() <= deadline) {
            val networks = cm.allNetworks
            val verified = if (targetIp != null) {
                networks.firstOrNull { net ->
                    val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@firstOrNull false
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstOrNull false
                    val lp = cm.getLinkProperties(net) ?: return@firstOrNull false
                    val ifName = lp.interfaceName.orEmpty()
                    val addrs = lp.linkAddresses.mapNotNull { it.address.hostAddress }
                    P2pPeerMatcher.isVerifiedP2pInterface(ifName, addrs, targetIp)
                }
            } else {
                null
            }
            if (verified != null) return verified

            val byName = networks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@firstOrNull false
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstOrNull false
                val ifName = cm.getLinkProperties(net)?.interfaceName.orEmpty()
                ifName.contains("p2p", ignoreCase = true)
            }
            if (byName != null) return byName
            delay(250L)
        }
        return null
    }

    private fun fetchMediaConfig(candidateIps: List<String>, p2pNetwork: Network?): Pair<String, String>? {
        for (attempt in 1..6) {
            for (ip in candidateIps) {
                val url = URL("http://$ip/files/media.config")
                val bytes = httpGetBytes(url, p2pNetwork, connectMs = 2_500, readMs = 4_000)
                if (bytes != null && bytes.isNotEmpty()) {
                    return ip to bytes.toString(Charsets.UTF_8)
                }
            }
            Thread.sleep(700L)
        }
        return null
    }

    private fun httpGetBytes(url: URL, network: Network?, connectMs: Int, readMs: Int): ByteArray? {
        val conn = runCatching {
            (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        }.getOrNull() ?: return null
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Connection", "close")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                EventLog.add("wifi_photo", "HTTP $code from $url")
                return null
            }
            conn.inputStream.use { input ->
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                }
                bos.toByteArray()
            }
        } catch (e: Exception) {
            EventLog.add("wifi_photo", "HTTP 실패 ($url): ${e.message}")
            null
        } finally {
            conn.disconnect()
        }
    }

    private data class DecodedBitmap(val bitmap: Bitmap, val rawWidth: Int, val rawHeight: Int)

    private fun decodeCrispBitmap(bytes: ByteArray): DecodedBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sample = 1
        while (maxOf(rawW / sample, rawH / sample) > MAX_BITMAP_EDGE) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val rotated = applyExifOrientation(bmp, bytes)
        return DecodedBitmap(rotated, rawW, rawH)
    }

    private fun applyExifOrientation(bitmap: Bitmap, jpegBytes: ByteArray): Bitmap {
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(jpegBytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return runCatching {
            val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (out !== bitmap) bitmap.recycle()
            out
        }.getOrDefault(bitmap)
    }
}
