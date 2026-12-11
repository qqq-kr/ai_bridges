package app.geminibridge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.geminibridge.mapping.BridgeAction
import app.geminibridge.mapping.ButtonMapping

/** 설정에 문제가 있으면 첫 화면 맨 위에 띄우는 경고 줄(누르면 설정 화면) */
@Composable
fun SetupWarning(problems: List<String>, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Text(
            text = "⚠️ 설정 필요: ${problems.joinToString(", ")} — 눌러서 설정",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(12.dp),
        )
    }
}

/** 버튼 매핑 요약(설정 화면에서 바꾼다) */
@Composable
fun MappingSummary(mapping: ButtonMapping) {
    SectionCard(title = "버튼 매핑") {
        MappingRow("🎙 녹음 1회", shortLabel(mapping.ai))
        MappingRow("🎙 녹음 길게", shortLabel(mapping.aiLong))
        MappingRow("🎙 녹음 2회", shortLabel(mapping.aiDouble) + " (셔터음 1번)")
        MappingRow("📷 사진 1회", shortLabel(mapping.photo))
        MappingRow("📷 사진 2회", "비어 있음")
    }
}

@Composable
private fun MappingRow(button: String, action: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(button, style = MaterialTheme.typography.bodyMedium)
        Text(action, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}

private fun shortLabel(a: BridgeAction): String = when (a) {
    BridgeAction.TOGGLE_LIVE -> "Live 켜기"
    BridgeAction.OPEN_TRANSLATE -> "실시간 번역"
    BridgeAction.SHARE_PHOTO -> "글자 읽기·번역"
    else -> a.labelKo
}

const val PHOTO_BUTTON_TIP = "Gemini 가 말하는 중에는 사진 버튼이 안 먹습니다. 말을 끊고(아무 말이나) 누르세요."

/** 안경 없이 폰에서 바로 시작하는 버튼(알림창 타일·앱 아이콘 길게 누르기와 같은 동작) */
@Composable
fun QuickActionsCard(onAction: (app.geminibridge.shortcut.QuickAction) -> Unit) {
    SectionCard(title = "폰에서 바로 시작") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickButton("📷 찍어서 묻기", Modifier.weight(1f)) { onAction(app.geminibridge.shortcut.QuickAction.PHONE_PHOTO) }
            QuickButton("🌐 번역", Modifier.weight(1f)) { onAction(app.geminibridge.shortcut.QuickAction.TRANSLATE) }
            QuickButton("🎙 Live", Modifier.weight(1f)) { onAction(app.geminibridge.shortcut.QuickAction.LIVE) }
        }
        Text(
            text = QUICK_TIP,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun QuickButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    androidx.compose.material3.FilledTonalButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 8.dp),
    ) { Text(label, style = MaterialTheme.typography.labelLarge) }
}

const val QUICK_TIP = "알림창을 내려 ✏️(편집)에서 같은 버튼을 타일로 추가하거나, 앱 아이콘을 길게 눌러 홈 화면에 끌어 놓을 수 있습니다."
