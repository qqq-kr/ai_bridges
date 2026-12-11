package app.geminibridge.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.geminibridge.glasses.DeviceStore
import app.geminibridge.log.EventLog

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 앱 업데이트(adb install -r 포함) 시 프로세스가 죽고 포그라운드 서비스는 자동 재시작되지 않으므로
        // MY_PACKAGE_REPLACED 에서도 다시 띄운다.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        if (DeviceStore(context).serviceEnabled) {
            EventLog.add("boot", "${intent.action} — BridgeService 자동 시작")
            BridgeService.start(context)
        }
    }
}
