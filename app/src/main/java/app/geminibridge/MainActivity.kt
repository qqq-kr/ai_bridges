package app.geminibridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.geminibridge.a11y.LiveClickerService
import app.geminibridge.gemini.WakeActivity
import app.geminibridge.glasses.DeviceStore
import app.geminibridge.glasses.GlassesStatusStore
import app.geminibridge.glasses.LinkState
import app.geminibridge.glasses.ScannedGlasses
import app.geminibridge.glasses.VendorGlassesLink
import app.geminibridge.log.EventLog
import app.geminibridge.mapping.BridgeAction
import app.geminibridge.mapping.MappingStore
import app.geminibridge.service.BridgeService
import app.geminibridge.video.GlassesCameraActivity
import app.geminibridge.video.GlassesLiveVideoController
import app.geminibridge.ui.ChecklistRow
import app.geminibridge.ui.GlassesCard
import app.geminibridge.ui.LogScreen
import app.geminibridge.ui.MappingSummary
import app.geminibridge.ui.PHOTO_BUTTON_TIP
import app.geminibridge.ui.QuickActionsCard
import app.geminibridge.ui.Screen
import app.geminibridge.ui.SectionCard
import app.geminibridge.ui.SetupWarning

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                BridgeScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BridgeScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val deviceStore = remember { DeviceStore(context) }
    val mappingStore = remember { MappingStore(context) }

    val linkState by VendorGlassesLink.state.collectAsStateWithLifecycle()
    val serviceRunning by BridgeService.running.collectAsStateWithLifecycle()
    val liveActive by LiveClickerService.liveActive.collectAsStateWithLifecycle()
    val logLines by EventLog.lines.collectAsStateWithLifecycle()

    var hasBtPerm by remember { mutableStateOf(hasBluetoothPermissions(context)) }
    var hasWifiP2pPerm by remember { mutableStateOf(GlassesLiveVideoController.hasWifiP2pPermission(context)) }
    var hasNotifPerm by remember { mutableStateOf(hasNotificationPermission(context)) }
    var ignoringBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var a11yEnabled by remember { mutableStateOf(LiveClickerService.isEnabled(context)) }

    var lastMac by remember { mutableStateOf(deviceStore.lastMac) }
    var isScanning by remember { mutableStateOf(false) }
    val scannedDevices = remember { mutableStateListOf<ScannedGlasses>() }

    var mapping by remember { mutableStateOf(mappingStore.load()) }
    var photoPrompt by remember { mutableStateOf(mappingStore.loadPhotoPrompt()) }
    var glassesSoundLevel by remember { mutableStateOf(deviceStore.glassesSystemSoundLevel.toFloat()) }

    fun refreshChecklist() {
        hasBtPerm = hasBluetoothPermissions(context)
        hasWifiP2pPerm = GlassesLiveVideoController.hasWifiP2pPermission(context)
        hasNotifPerm = hasNotificationPermission(context)
        ignoringBattery = isIgnoringBatteryOptimizations(context)
        a11yEnabled = LiveClickerService.isEnabled(context)
        lastMac = deviceStore.lastMac
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshChecklist()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (isScanning) {
                VendorGlassesLink.stopScan()
            }
        }
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshChecklist()
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshChecklist()
    }

    val wifiP2pPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshChecklist()
    }


    val status by GlassesStatusStore.status.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }

    val problems = buildList {
        if (!hasBtPerm) add("블루투스 권한")
        if (!hasNotifPerm) add("알림 권한")
        if (!a11yEnabled) add("접근성")
        if (!ignoringBattery) add("배터리 최적화")
        if (!serviceRunning) add("서비스 꺼짐")
    }

    fun ensureBt(): Boolean {
        if (hasBluetoothPermissions(context)) return true
        btPermissionLauncher.launch(requiredBluetoothPermissions())
        return false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (screen) {
                            Screen.HOME -> "Gemini Bridge"
                            Screen.LOG -> "로그"
                            Screen.SETTINGS -> "설정"
                            Screen.SCAN -> "새 안경"
                        },
                    )
                },
                navigationIcon = {
                    if (screen != Screen.HOME) {
                        TextButton(onClick = { screen = Screen.HOME }) { Text("←", fontSize = 20.sp) }
                    }
                },
                actions = {
                    if (screen == Screen.HOME) {
                        TextButton(onClick = { screen = Screen.LOG }) { Text("📜", fontSize = 20.sp) }
                        TextButton(onClick = { screen = Screen.SETTINGS }) { Text("⚙️", fontSize = 20.sp) }
                    }
                },
            )
        },
    ) { innerPadding ->
        if (screen == Screen.LOG) {
            LogScreen(logLines, innerPadding, context)
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (screen) {
                Screen.HOME -> {
                    if (problems.isNotEmpty()) {
                        item { SetupWarning(problems) { screen = Screen.SETTINGS } }
                    }
                    item {
                        GlassesCard(
                            status = status.copy(name = status.name ?: deviceStore.lastName),
                            hasSavedGlasses = !lastMac.isNullOrBlank(),
                            onReconnect = { lastMac?.let { if (ensureBt()) VendorGlassesLink.connect(it) } },
                            onDisconnect = { VendorGlassesLink.disconnect() },
                            onForget = {
                                VendorGlassesLink.disconnect()
                                deviceStore.forget()
                                lastMac = null
                                EventLog.add("ble", "페어링 삭제 — 앱이 기억한 안경을 지움")
                            },
                            onOpenBluetoothSettings = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                            },
                            onNewGlasses = { screen = Screen.SCAN },
                        )
                    }
                    item {
                        QuickActionsCard { action ->
                            context.startActivity(app.geminibridge.shortcut.QuickActionActivity.intent(context, action))
                        }
                    }
                    item { MappingSummary(mapping) }
                    item {
                        Text(
                            text = "💡 $PHOTO_BUTTON_TIP",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 24.dp),
                        )
                    }
                }
                Screen.SCAN -> item {
                SectionCard(title = "안경 찾기 (탭하여 연결)") {
                    Text(
                        text = "저장된 기기: ${lastMac ?: "없음"}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        Button(
                            onClick = {
                                if (!hasBluetoothPermissions(context)) {
                                    btPermissionLauncher.launch(requiredBluetoothPermissions())
                                    return@Button
                                }
                                if (isScanning) {
                                    VendorGlassesLink.stopScan()
                                    isScanning = false
                                } else {
                                    scannedDevices.clear()
                                    isScanning = true
                                    VendorGlassesLink.startScan { found ->
                                        val idx = scannedDevices.indexOfFirst { it.mac.equals(found.mac, ignoreCase = true) }
                                        if (idx >= 0) {
                                            val old = scannedDevices[idx]
                                            scannedDevices[idx] = found.copy(
                                                name = found.name ?: old.name,
                                                rssi = if (found.rssi != 0) found.rssi else old.rssi,
                                            )
                                        } else {
                                            scannedDevices.add(found)
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(if (isScanning) "스캔 중지" else "안경 스캔")
                        }

                        if (linkState == LinkState.DISCONNECTED && !lastMac.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = {
                                    if (!hasBluetoothPermissions(context)) {
                                        btPermissionLauncher.launch(requiredBluetoothPermissions())
                                        return@OutlinedButton
                                    }
                                    VendorGlassesLink.connect(lastMac!!)
                                },
                            ) {
                                Text("다시 연결")
                            }
                        } else if (linkState != LinkState.DISCONNECTED) {
                            OutlinedButton(onClick = { VendorGlassesLink.disconnect() }) {
                                Text("연결 해제")
                            }
                        }
                    }

                    if (scannedDevices.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "검색된 기기 (탭하여 연결)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        scannedDevices.forEach { device ->
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        VendorGlassesLink.stopScan()
                                        isScanning = false
                                        deviceStore.lastMac = device.mac
                                        deviceStore.lastName = device.name
                                        lastMac = device.mac
                                        VendorGlassesLink.connect(device.mac)
                                    }
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column {
                                    Text(
                                        text = device.name ?: "(이름 없음)",
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = device.mac,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "${device.rssi} dBm",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
                }
                Screen.SETTINGS -> {
                    item {
                SectionCard(title = "설정 체크리스트") {
                    ChecklistRow(
                        label = "블루투스 권한",
                        ok = hasBtPerm,
                        actionLabel = "권한 요청",
                        onAction = { btPermissionLauncher.launch(requiredBluetoothPermissions()) },
                    )
                    ChecklistRow(
                        label = "근처 Wi-Fi 권한 (실시간 영상)",
                        ok = hasWifiP2pPerm,
                        actionLabel = "권한 요청",
                        onAction = { wifiP2pPermissionLauncher.launch(requiredWifiP2pPermission()) },
                    )
                    ChecklistRow(
                        label = "알림 권한",
                        ok = hasNotifPerm,
                        actionLabel = "권한 요청",
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openAppInfo(context)
                            }
                        },
                    )
                    ChecklistRow(
                        label = "배터리 최적화 제외",
                        ok = ignoringBattery,
                        actionLabel = "열기",
                        onAction = { requestIgnoreBatteryOptimizations(context) },
                    )
                    ChecklistRow(
                        label = "접근성 서비스 (Live 클릭)",
                        ok = a11yEnabled,
                        actionLabel = "설정 열기",
                        onAction = { openAccessibilitySettings(context) },
                    )
                    Text(
                        text = "사이드로드 앱은 '앱 정보 → 우측 상단 ⋮ → 제한된 설정 허용' 후 접근성을 켤 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${if (serviceRunning) "✅" else "❌"} 백그라운드 서비스 실행 중",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(
                            checked = serviceRunning,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    BridgeService.start(context)
                                } else {
                                    BridgeService.stop(context)
                                }
                            },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${if (linkState == LinkState.READY) "✅" else "❌"} 안경 연결 준비 (READY)" +
                                if (liveActive) " · Live 활성" else "",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Text(
                        text = "삼성 갤럭시 안내: 배터리 > 백그라운드 사용 제한 > '절전 상태가 아닌 앱'에 Gemini Bridge 를 추가하고, Smart Lock(확장 잠금 해제) 신뢰할 수 있는 기기에 안경을 등록해 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { openAppInfo(context) },
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Text("앱 정보 열기 (제한된 설정·배터리)")
                    }
                }
                    }
                    item {
                SectionCard(title = "버튼 매핑·사진 질문") {
                    val levelInt = glassesSoundLevel.toInt()
                    Text(
                        "안경 촬영음·안내음 크기: ${if (levelInt == 0) "끔" else "$levelInt / 10"}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Slider(
                        value = glassesSoundLevel,
                        onValueChange = { glassesSoundLevel = it },
                        valueRange = 0f..10f,
                        steps = 9,
                        onValueChangeFinished = {
                            deviceStore.glassesSystemSoundLevel = glassesSoundLevel.toInt()
                            EventLog.add("mapping", "안경 촬영음 크기 -> ${glassesSoundLevel.toInt()}/10")
                            if (VendorGlassesLink.state.value == LinkState.READY) {
                                VendorGlassesLink.applySystemSoundLevel(deviceStore)
                            }
                        },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("녹음(AI) 버튼 1회 동작", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BridgeAction.entries.forEach { action ->
                            FilterChip(
                                selected = mapping.ai == action,
                                onClick = {
                                    val updated = mapping.copy(ai = action)
                                    mapping = updated
                                    mappingStore.save(updated)
                                    EventLog.add("mapping", "AI 버튼 매핑 변경 -> $action")
                                },
                                label = { Text(action.labelKo) },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("녹음(AI) 버튼 2회 동작 (안경이 찍은 AI 사진)", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BridgeAction.entries.forEach { action ->
                            FilterChip(
                                selected = mapping.aiDouble == action,
                                onClick = {
                                    val updated = mapping.copy(aiDouble = action)
                                    mapping = updated
                                    mappingStore.save(updated)
                                    EventLog.add("mapping", "AI 버튼 2회 매핑 변경 -> $action")
                                },
                                label = { Text(action.labelKo) },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("녹음(AI) 버튼 길게 (Live 밖, 안경이 녹음 시작)", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BridgeAction.entries.forEach { action ->
                            FilterChip(
                                selected = mapping.aiLong == action,
                                onClick = {
                                    val updated = mapping.copy(aiLong = action)
                                    mapping = updated
                                    mappingStore.save(updated)
                                    EventLog.add("mapping", "AI 버튼 길게 매핑 변경 -> $action")
                                },
                                label = { Text(action.labelKo) },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("사진 버튼 동작", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BridgeAction.entries.forEach { action ->
                            FilterChip(
                                selected = mapping.photo == action,
                                onClick = {
                                    val updated = mapping.copy(photo = action)
                                    mapping = updated
                                    mappingStore.save(updated)
                                    EventLog.add("mapping", "사진 버튼 매핑 변경 -> $action")
                                },
                                label = { Text(action.labelKo) },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = photoPrompt,
                        onValueChange = {
                            photoPrompt = it
                            mappingStore.savePhotoPrompt(it)
                        },
                        label = { Text("사진 버튼 질문 (메뉴·안내판 읽기)") },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = {
                            if (!hasWifiP2pPerm) {
                                wifiP2pPermissionLauncher.launch(requiredWifiP2pPermission())
                                return@Button
                            }
                            GlassesCameraActivity.launch(context, autoShareLive = true)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    ) {
                        Text("안경 실시간 카메라 + Live 화면 공유 시작")
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!hasWifiP2pPerm) {
                                    wifiP2pPermissionLauncher.launch(requiredWifiP2pPermission())
                                    return@OutlinedButton
                                }
                                GlassesCameraActivity.launch(context, autoShareLive = false)
                            },
                        ) {
                            Text("안경 영상만 보기")
                        }
                        OutlinedButton(
                            onClick = { WakeActivity.launch(context, mapping.ai) },
                        ) {
                            Text("AI 동작 테스트")
                        }
                    }
                }
                    }
                    item { Spacer(modifier = Modifier.height(24.dp)) }
                }
                Screen.LOG -> Unit
            }
        }
    }
}

private fun requiredBluetoothPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

private fun requiredWifiP2pPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.NEARBY_WIFI_DEVICES
    } else {
        Manifest.permission.ACCESS_FINE_LOCATION
    }

private fun hasBluetoothPermissions(ctx: Context): Boolean =
    requiredBluetoothPermissions().all { perm ->
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
    }

private fun hasNotificationPermission(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

private fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
    val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

@SuppressLint("BatteryLife")
private fun requestIgnoreBatteryOptimizations(ctx: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${ctx.packageName}")
    }
    runCatching { ctx.startActivity(intent) }.onFailure { openAppInfo(ctx) }
}

private fun openAccessibilitySettings(ctx: Context) {
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    ctx.startActivity(intent)
}

private fun openAppInfo(ctx: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${ctx.packageName}")
    }
    ctx.startActivity(intent)
}
