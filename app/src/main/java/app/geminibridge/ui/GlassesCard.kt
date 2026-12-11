package app.geminibridge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.geminibridge.glasses.BatteryReading
import app.geminibridge.glasses.GlassesStatus
import app.geminibridge.glasses.LinkState

/** 첫 화면 맨 위 안경 카드(시안 B): 이름·연결 상태·배터리·Live/번역 + 다시 연결/끊기/페어링 삭제/새 안경 */
@Composable
fun GlassesCard(
    status: GlassesStatus,
    hasSavedGlasses: Boolean,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onNewGlasses: () -> Unit,
) {
    var confirmForget by remember { mutableStateOf(false) }
    SectionCard(title = null) {
        if (!hasSavedGlasses) {
            Text("👓 등록된 안경이 없습니다", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onNewGlasses, modifier = Modifier.fillMaxWidth()) { Text("안경 추가") }
            return@SectionCard
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("👓", fontSize = 28.sp, modifier = Modifier.padding(end = 10.dp))
            Column {
                Text(status.name ?: "안경", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (color, label) = when (status.link) {
                        LinkState.READY -> Color(0xFF2E7D32) to "연결됨"
                        LinkState.CONNECTING -> Color(0xFFEF6C00) to "연결 중…"
                        LinkState.DISCONNECTED -> Color(0xFF9E9E9E) to "끊김"
                    }
                    Box(Modifier.size(10.dp).background(color, CircleShape))
                    Text(
                        text = " $label" + when (status.worn) {
                            true -> " · 착용 중"
                            false -> " · 벗음"
                            null -> ""
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (status.link == LinkState.READY) status.battery?.let { BatteryBadge(it) }
            if (status.liveOn) AssistChip(onClick = {}, label = { Text("Live 켜짐") })
            if (status.translating) AssistChip(onClick = {}, label = { Text("번역 중") })
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            CardAction("🔄", "다시 연결", enabled = status.link != LinkState.READY, onClick = onReconnect)
            CardAction("⏏️", "연결 끊기", enabled = status.link != LinkState.DISCONNECTED, onClick = onDisconnect)
            CardAction("🗑️", "페어링 삭제", onClick = { confirmForget = true })
            CardAction("➕", "새 안경", onClick = onNewGlasses)
        }
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("페어링 삭제") },
            text = { Text("앱에서 이 안경을 잊고 연결을 끊습니다. 휴대폰의 블루투스 페어링(통화 연결)까지 지우려면 블루투스 설정에서 해제하세요.") },
            confirmButton = {
                TextButton(onClick = { confirmForget = false; onForget() }) { Text("삭제") }
            },
            dismissButton = {
                TextButton(onClick = { confirmForget = false; onForget(); onOpenBluetoothSettings() }) {
                    Text("삭제 + 블루투스 설정")
                }
            },
        )
    }
}

@Composable
private fun BatteryBadge(b: BatteryReading) {
    val fill = when {
        b.charging -> Color(0xFF2E7D32)
        b.percent <= 10 -> Color(0xFFC62828)
        b.percent <= 20 -> Color(0xFFEF6C00)
        else -> Color(0xFF2E7D32)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.width(28.dp).height(13.dp)
                .border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(2.dp))
                .padding(2.dp),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(b.percent.coerceIn(0, 100) / 100f).background(fill))
        }
        Text(
            text = " ${b.percent}%" + if (b.charging) " ⚡" else "",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CardAction(icon: String, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(icon, fontSize = 20.sp)
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}
