package app.geminibridge.shortcut

import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.geminibridge.glasses.GlassesStatusStore

/** 알림창 빠른 설정 타일: 누르면 중간 화면을 거쳐 동작을 시작한다(잠금 화면이면 시스템이 잠금 해제를 먼저 묻는다). */
abstract class QuickTileService(private val action: QuickAction) : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = if (isOn()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    protected open fun isOn(): Boolean = false

    override fun onClick() {
        super.onClick()
        val intent = QuickActionActivity.intent(this, action)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, action.ordinal, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class LiveTileService : QuickTileService(QuickAction.LIVE) {
    override fun isOn() = GlassesStatusStore.status.value.liveOn
}

class TranslateTileService : QuickTileService(QuickAction.TRANSLATE) {
    override fun isOn() = GlassesStatusStore.status.value.translating
}

class PhonePhotoTileService : QuickTileService(QuickAction.PHONE_PHOTO)
