package app.geminibridge.glasses

import android.content.Context

class DeviceStore(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var lastMac: String?
        get() = prefs.getString(KEY_LAST_MAC, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_MAC, value).apply()
        }

    var lastName: String?
        get() = prefs.getString(KEY_LAST_NAME, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_NAME, value).apply()
        }

    var serviceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SERVICE_ENABLED, value).apply()
        }

    /** 이 안경이 Wi-Fi(Direct/RTSP)를 켜지 못한다고 실측된 경우 true — 매번 Wi-Fi 대기를 건너뛴다. */
    var glassesWifiUnavailable: Boolean
        get() = prefs.getBoolean(KEY_WIFI_UNAVAILABLE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIFI_UNAVAILABLE, value).apply()
        }

    /** 안경의 Wi-Fi Direct 주소(BLE MAC 과 다름, 예: 60:c2:2a:b3:ca:e4). 검색 없이 바로 연결하는 데 쓴다. */
    var glassesP2pAddress: String?
        get() = prefs.getString(KEY_P2P_ADDRESS, null)
        set(value) {
            prefs.edit().putString(KEY_P2P_ADDRESS, value).apply()
        }

    /**
     * 안경 촬영음·안내음(시스템 음량) 크기 0(끔)~10. 안경 쪽 0~16 단계에 비례로 맞춘다.
     * 2026-12-10 실측: 시스템 음량 0 이면 촬영음이 안 난다. 음악·통화 음량과는 따로다.
     */
    var glassesSystemSoundLevel: Int
        get() = prefs.getInt(KEY_SYSTEM_SOUND_LEVEL, 0)
        set(value) {
            prefs.edit().putInt(KEY_SYSTEM_SOUND_LEVEL, value.coerceIn(0, 10)).apply()
        }

    /** 페어링 삭제: 앱이 기억하는 안경(주소·이름·Wi-Fi 주소)을 잊는다. 시스템 블루투스 페어링은 건드리지 않는다. */
    fun forget() {
        prefs.edit().remove(KEY_LAST_MAC).remove(KEY_LAST_NAME).remove(KEY_P2P_ADDRESS).apply()
    }

    private companion object {
        const val KEY_SYSTEM_SOUND_LEVEL = "glasses_system_sound_level"
        const val KEY_P2P_ADDRESS = "glasses_p2p_address"
        const val KEY_WIFI_UNAVAILABLE = "glasses_wifi_unavailable"
        const val PREFS_NAME = "device"
        const val KEY_LAST_MAC = "last_mac"
        const val KEY_LAST_NAME = "last_name"
        const val KEY_SERVICE_ENABLED = "service_enabled"
    }
}
