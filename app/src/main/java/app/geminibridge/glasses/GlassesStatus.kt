package app.geminibridge.glasses

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 첫 화면·상시 알림·음성 안내가 함께 보는 안경 상태 */
data class GlassesStatus(
    val link: LinkState = LinkState.DISCONNECTED,
    val name: String? = null,
    val battery: BatteryReading? = null,
    /** 착용 여부 — 안경이 알려 주지 않으면 null(화면에서 숨김) */
    val worn: Boolean? = null,
    val lastConnectedAtMs: Long? = null,
    val liveOn: Boolean = false,
    val translating: Boolean = false,
)

fun GlassesStatus.notificationText(): String = when (link) {
    LinkState.READY -> buildString {
        append("안경 연결됨")
        battery?.let {
            append(" · 배터리 ${it.percent}%")
            if (it.charging) append(" 충전 중")
        }
    }
    LinkState.CONNECTING -> "안경 재연결 중…"
    LinkState.DISCONNECTED -> "안경 연결 끊김"
}

object GlassesStatusStore {
    private val _status = MutableStateFlow(GlassesStatus())
    val status: StateFlow<GlassesStatus> = _status.asStateFlow()

    fun update(f: (GlassesStatus) -> GlassesStatus) = _status.update(f)
}
