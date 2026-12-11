package app.geminibridge.glasses

import android.bluetooth.BluetoothDevice
import com.oudmon.ble.base.bluetooth.QCBluetoothCallbackCloneReceiver

class SdkBleReceiver : QCBluetoothCallbackCloneReceiver() {
    override fun connectStatue(device: BluetoothDevice?, connected: Boolean) {
        VendorGlassesLink.onConnectionStateChanged(device, connected)
    }

    override fun onServiceDiscovered() {
        VendorGlassesLink.onServiceDiscovered()
    }

    /** 안경 → 폰 원본 패킷. SDK 응답 객체가 버리는 지연 응답(0x41 의 SSID/비밀번호/상태)을 보려고 쓴다. */
    override fun onCharacteristicChange(address: String?, uuid: String?, data: ByteArray?) {
        RawFrameLog.onIncoming(uuid, data)
    }

    /** 폰 → 안경 원본 패킷. */
    override fun onCommandSend(data: ByteArray?) {
        RawFrameLog.onOutgoing(data)
    }
}
