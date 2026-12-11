package com.ahmet.tvkumanda

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import jp.kshoji.blehid.KeyboardPeripheral

/**
 * BLE HOGP keyboard wrapper.
 * Uses the BLE-HID library's actual GATT-server callback instead of querying
 * BluetoothProfile.GATT_SERVER, which does not reliably report peripheral links.
 */
class BleKeyboardController(context: Context) {
    private val appContext = context.applicationContext
    private val keyboard = KeyboardPeripheral(appContext)

    @Volatile private var connected = false
    @Volatile private var running = false
    @Volatile private var onConnectionChanged: ((Boolean, String?) -> Unit)? = null

    fun start(listener: ((Boolean, String?) -> Unit)? = null) {
        onConnectionChanged = listener
        keyboard.setManufacturer("Ahmet")
        keyboard.setDeviceName("Ahmet TV Keyboard")

        // This callback comes directly from the library's BluetoothGattServer.
        keyboard.setConnectionStateCallback { state ->
            val device: BluetoothDevice = state.device
            val isConnected = state.newState == BluetoothProfile.STATE_CONNECTED
            val address = try { device.address } catch (_: SecurityException) { null }
            if (running) {
                connected = isConnected
                onConnectionChanged?.invoke(isConnected, address)
            }
        }

        running = true
        keyboard.startAdvertising()
    }

    fun isConnected(): Boolean = connected

    fun sendKey(code: Int): Boolean {
        if (!running || !connected) return false
        return try {
            keyboard.sendKeyDown(0, code.toByte())
            keyboard.sendKeyUp()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stop() {
        running = false
        connected = false
        keyboard.stopAdvertising()
    }
}
