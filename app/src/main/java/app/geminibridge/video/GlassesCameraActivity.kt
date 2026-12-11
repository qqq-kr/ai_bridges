package app.geminibridge.video

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Network
import android.os.Bundle
import android.view.WindowManager
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.geminibridge.a11y.LiveClickerService
import app.geminibridge.gemini.GeminiTargets
import app.geminibridge.log.EventLog
import app.geminibridge.util.Notifier

class GlassesCameraActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val autoShareLive = intent.getBooleanExtra(EXTRA_AUTO_SHARE_LIVE, false)
        if (!GlassesLiveVideoController.isActive) {
            GlassesLiveVideoController.start(this)
        }

        setContent {
            MaterialTheme {
                GlassesCameraScreen(
                    autoShareLive = autoShareLive,
                    onStartGeminiScreenShare = { startGeminiLiveScreenShare() },
                    onStopAndClose = {
                        GlassesLiveVideoController.stop()
                        finish()
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            GlassesLiveVideoController.stop()
        }
        super.onDestroy()
    }

    private fun startGeminiLiveScreenShare() {
        val pkg = GeminiTargets.resolveInstalled(packageManager)
        if (pkg == null) {
            Notifier.notifyAlert(this, "Gemini 앱을 찾을 수 없습니다")
            return
        }
        if (!LiveClickerService.isEnabled(this)) {
            Notifier.notifyAlert(this, "접근성 서비스를 켜 주세요")
            return
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            Notifier.notifyAlert(this, "Gemini 앱을 열 수 없습니다")
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        EventLog.add("video", "Gemini Live 화면 공유 자동 시작 요청")
        LiveClickerService.requestLiveScreenShare(
            alreadyInLive = LiveClickerService.liveActive.value,
            onCompleted = {
                launch(this@GlassesCameraActivity, autoShareLive = false)
            },
        )
        startActivity(launchIntent)
    }

    companion object {
        private const val EXTRA_AUTO_SHARE_LIVE = "auto_share_live"

        fun launch(ctx: Context, autoShareLive: Boolean = false) {
            val intent = Intent(ctx, GlassesCameraActivity::class.java).apply {
                putExtra(EXTRA_AUTO_SHARE_LIVE, autoShareLive)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
            }
            ctx.startActivity(intent)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun GlassesCameraScreen(
    autoShareLive: Boolean,
    onStartGeminiScreenShare: () -> Unit,
    onStopAndClose: () -> Unit,
) {
    val videoState by GlassesLiveVideoController.state.collectAsStateWithLifecycle()
    val autoRefresh by GlassesLiveVideoController.autoRefresh.collectAsStateWithLifecycle()
    val captureMode by GlassesLiveVideoController.captureMode.collectAsStateWithLifecycle()

    var firstFrameRendered by remember { mutableStateOf(false) }
    var autoShareTriggered by remember { mutableStateOf(false) }
    var urlIndex by remember { mutableIntStateOf(0) }
    var playerError by remember { mutableStateOf<String?>(null) }

    val hasBleFrame = (videoState as? LiveVideoState.BleFrameStream)?.frame != null
    LaunchedEffect(firstFrameRendered, hasBleFrame, autoShareLive) {
        if ((firstFrameRendered || hasBleFrame) && autoShareLive && !autoShareTriggered) {
            autoShareTriggered = true
            onStartGeminiScreenShare()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ComposeColor.Black)
            .clickable {
                if (videoState is LiveVideoState.BleFrameStream) {
                    GlassesLiveVideoController.requestImmediateFrame()
                }
            },
    ) {
        when (val st = videoState) {
            is LiveVideoState.RtspReady -> {
                val currentUrl = st.urls.getOrNull(urlIndex)
                if (currentUrl != null) {
                    RtspVideoSurface(
                        url = currentUrl,
                        p2pNetwork = st.p2pNetwork,
                        onFirstFrame = {
                            firstFrameRendered = true
                            playerError = null
                        },
                        onError = { err ->
                            EventLog.add("video", "ExoPlayer RTSP 오류($currentUrl): $err")
                            if (urlIndex + 1 < st.urls.size) {
                                urlIndex++
                            } else {
                                playerError = "RTSP 재생 실패: $err"
                            }
                        },
                    )
                }

                if (!firstFrameRendered && playerError == null) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(color = ComposeColor.White)
                        Text(
                            text = "영상 버퍼링 중… (${currentUrl ?: ""})",
                            color = ComposeColor.White,
                        )
                    }
                }

                if (playerError != null) {
                    Text(
                        text = playerError!!,
                        color = ComposeColor(0xFFFF8A80),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                    )
                }
            }

            is LiveVideoState.BleFrameStream -> {
                val bmp = st.frame
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "안경 실시간 카메라",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(color = ComposeColor.White)
                        Text(text = st.statusText, color = ComposeColor.White)
                    }
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 44.dp, start = 12.dp, end = 12.dp)
                        .background(ComposeColor.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (st.capturing && bmp != null) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = ComposeColor.White,
                        )
                    }
                    Text(
                        text = st.statusText,
                        color = ComposeColor.White.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                    )
                }
            }

            is LiveVideoState.Connecting -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(color = ComposeColor.White)
                    Text(
                        text = st.step,
                        color = ComposeColor.White,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            }

            is LiveVideoState.Error -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(text = st.message, color = ComposeColor(0xFFFF8A80))
                }
            }

            LiveVideoState.Idle -> {
                Text(
                    text = "실시간 영상 대기 중…",
                    color = ComposeColor.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        // 하단 최소 오버레이 컨트롤 (화면 대부분을 안경 영상에 할애, 우측 Gemini 플로팅 버블 여백 확보)
        val compactPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 10.dp, end = 72.dp, bottom = 28.dp)
                .background(
                    color = ComposeColor.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(20.dp),
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onStartGeminiScreenShare,
                contentPadding = compactPadding,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ComposeColor(0xFF1A73E8),
                ),
            ) {
                Text("Live 공유", fontSize = 12.sp, maxLines = 1)
            }
            if (videoState is LiveVideoState.BleFrameStream) {
                OutlinedButton(
                    onClick = { GlassesLiveVideoController.cycleCaptureMode() },
                    contentPadding = compactPadding,
                ) {
                    Text(captureMode.label, color = ComposeColor.White, fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { GlassesLiveVideoController.toggleAutoRefresh() },
                    contentPadding = compactPadding,
                ) {
                    Text(
                        text = if (autoRefresh) "자동" else "수동",
                        color = ComposeColor.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
            OutlinedButton(
                onClick = onStopAndClose,
                contentPadding = compactPadding,
            ) {
                Text("닫기", color = ComposeColor.White, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun RtspVideoSurface(
    url: String,
    p2pNetwork: Network?,
    onFirstFrame: () -> Unit,
    onError: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val player = remember(url) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(200, 1_000, 100, 200)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
            .apply {
                volume = 0f
                playWhenReady = true
            }
    }

    DisposableEffect(player, url) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                EventLog.add("video", "첫 프레임 렌더링 성공! ($url)")
                onFirstFrame()
            }

            override fun onPlayerError(error: PlaybackException) {
                onError("${error.errorCodeName}: ${error.message}")
            }
        }
        player.addListener(listener)

        val factory = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(8_000L)
            .apply {
                if (p2pNetwork != null) {
                    setSocketFactory(p2pNetwork.socketFactory)
                }
            }
        val mediaSource = factory.createMediaSource(MediaItem.fromUri(url))
        player.setMediaSource(mediaSource)
        player.prepare()

        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlayerView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(Color.BLACK)
                this.player = player
            }
        },
        update = { view ->
            if (view.player !== player) {
                view.player = player
            }
        },
    )
}
