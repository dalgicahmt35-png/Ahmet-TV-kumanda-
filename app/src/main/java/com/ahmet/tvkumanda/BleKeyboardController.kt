package com.ahmet.tvkumanda

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import jp.kshoji.blehid.KeyboardPeripheral

/**
 * BLE HOGP keyboard wrapper.
 * Connection state is read from Android's GATT_SERVER profile; the upstream
 * library does not expose its private GATT server callback.
 */
class BleKeyboardController(context: Context) {
    private val appContext = context.applicationContext
    private val keyboard = KeyboardPeripheral(appContext)
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var connected = false
    @Volatile private var running = false
    private var lastDeviceAddress: String? = null
    private var onConnectionChanged: ((Boolean, String?) -> Unit)? = null

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            val devices = try {
                bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
            } catch (_: SecurityException) {
                emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            val device = devices.firstOrNull()
            val nowConnected = device != null
            val address = try { device?.address } catch (_: SecurityException) { null }
            if (nowConnected != connected || address != lastDeviceAddress) {
                connected = nowConnected
                lastDeviceAddress = address
                onConnectionChanged?.invoke(nowConnected, address)
            }
            handler.postDelayed(this, 1000)
        }
    }

    fun start(listener: ((Boolean, String?) -> Unit)? = null) {
        onConnectionChanged = listener
        keyboard.setManufacturer("Ahmet")
        keyboard.setDeviceName("Ahmet TV Keyboard")
        running = true
        keyboard.startAdvertising()
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    fun isConnected(): Boolean = connected

    fun sendKey(code: Int): Boolean {
        if (!connected) return false
        keyboard.sendKeyDown(0, code.toByte())
        keyboard.sendKeyUp()
        return true
    }

    fun stop() {
        running = false
        handler.removeCallbacks(poll)
        connected = false
        lastDeviceAddress = null
        keyboard.stopAdvertising()
    }
}
