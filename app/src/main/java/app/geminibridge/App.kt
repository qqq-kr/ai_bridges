package app.geminibridge

import android.app.Application
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import app.geminibridge.glasses.SdkBleReceiver
import app.geminibridge.glasses.VendorGlassesLink
import app.geminibridge.log.EventLog
import app.geminibridge.util.Notifier
import com.oudmon.ble.base.bluetooth.BleAction
import com.oudmon.ble.base.bluetooth.BleBaseControl
import com.oudmon.ble.base.bluetooth.BleOperateManager
import com.oudmon.ble.base.communication.LargeDataHandler

class App : Application() {
    private val sdkBleReceiver = SdkBleReceiver()

    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        VendorGlassesLink.init(this)

        LargeDataHandler.getInstance()
        BleOperateManager.getInstance(this)
        BleOperateManager.getInstance().setApplication(this)
        BleOperateManager.getInstance().init()
        LocalBroadcastManager.getInstance(this)
            .registerReceiver(sdkBleReceiver, BleAction.getIntentFilter())
        BleBaseControl.getInstance(this).setmContext(this)

        EventLog.add("app", "벤더 BLE SDK 초기화 완료")
    }
}
