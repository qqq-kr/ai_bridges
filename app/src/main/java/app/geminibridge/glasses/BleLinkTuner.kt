package app.geminibridge.glasses

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import app.geminibridge.log.EventLog
import com.oudmon.ble.base.bluetooth.BleBaseControl
import kotlinx.coroutines.delay

/**
 * Tunes the glasses BLE GATT link for fast thumbnail/frame transfers:
 * HIGH connection priority, LE 2M PHY, and 517-byte ATT MTU.
 * Critical when Bluetooth SCO voice (Gemini Live) shares the radio,
 * otherwise a single 1 KB packet exceeds the glasses' 3-second transfer timeout.
 */
object BleLinkTuner {
    private const val TARGET_MTU = 517

    @Volatile
    private var tunedGattId: Int? = null

    @SuppressLint("MissingPermission")
    suspend fun tuneForFastTransfer() {
        val control = runCatching { BleBaseControl.getInstance() }.getOrNull() ?: return
        val address = runCatching { control.getmDeviceAddress() }.getOrNull() ?: return
        val gatt = runCatching { control.getGatt(address) }.getOrNull() ?: return

        runCatching {
            val priorityOk = gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            val id = System.identityHashCode(gatt)
            if (tunedGattId != id) {
                runCatching {
                    gatt.setPreferredPhy(
                        BluetoothDevice.PHY_LE_2M_MASK,
                        BluetoothDevice.PHY_LE_2M_MASK,
                        BluetoothDevice.PHY_OPTION_NO_PREFERRED,
                    )
                }
                val mtuOk = gatt.requestMtu(TARGET_MTU)
                tunedGattId = id
                EventLog.add("ble", "BLE 고속 링크 튜닝 요청: priorityHigh=$priorityOk, 2M PHY, MTU=$TARGET_MTU($mtuOk)")
                delay(400L)
            } else {
                EventLog.add("ble", "BLE priority HIGH 갱신=$priorityOk")
            }
        }.onFailure { error ->
            EventLog.add("ble", "BLE 링크 튜닝 실패: ${error.message}")
        }
    }

    fun reset() {
        tunedGattId = null
    }
}
