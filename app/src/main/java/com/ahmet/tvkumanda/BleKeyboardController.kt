package com.ahmet.tvkumanda

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import jp.kshoji.blehid.KeyboardPeripheral

/**
 * BLE HOGP keyboard wrapper.
 * Records the library's actual BluetoothGattServerCallback connection status
 * in addition to Android's GATT_SERVER profile polling.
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
    private var onDiagnostic: ((String) -> Unit)? = null
    private var connectedSinceMs: Long = 0L
    private var pollCount: Long = 0L
    private var lastGattCallbackState = "Henüz callback yok"

    private fun stateLabel(state: Int): String = when (state) {
        BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
        BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
        BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
        BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
        else -> "UNKNOWN($state)"
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            pollCount++
            val devices = try {
                bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
            } catch (e: SecurityException) {
                onDiagnostic?.invoke("BLE GATT_SERVER sorgusu SecurityException: ${e.message}")
                emptyList()
            } catch (e: Exception) {
                onDiagnostic?.invoke("BLE GATT_SERVER sorgusu ${e.javaClass.simpleName}: ${e.message}")
                emptyList()
            }
            val device = devices.firstOrNull()
            val nowConnected = device != null
            val address = try { device?.address } catch (_: SecurityException) { null }
            if (nowConnected != connected || address != lastDeviceAddress) {
                val elapsed = if (connectedSinceMs > 0L) System.currentTimeMillis() - connectedSinceMs else 0L
                onDiagnostic?.invoke("BLE GATT_SERVER POLL: ${if (nowConnected) "CONNECTED" else "DISCONNECTED"}; cihaz=${device?.name ?: "-"}; adres=${address ?: lastDeviceAddress ?: "-"}; önceki bağlantı süresi=${elapsed}ms; poll=$pollCount; cihaz sayısı=${devices.size}")
                connected = nowConnected
                connectedSinceMs = if (nowConnected) System.currentTimeMillis() else 0L
                lastDeviceAddress = address
                onConnectionChanged?.invoke(nowConnected, address)
            }
            handler.postDelayed(this, 1000)
        }
    }

    fun start(listener: ((Boolean, String?) -> Unit)? = null, diagnostic: ((String) -> Unit)? = null) {
        onConnectionChanged = listener
        onDiagnostic = diagnostic
        onDiagnostic?.invoke("BLE HOGP start: reklam ve gerçek GATT callback tanılaması başlatılıyor")
        keyboard.setManufacturer("Ahmet")
        keyboard.setDeviceName("Ahmet TV Keyboard")
        keyboard.setConnectionStateCallback { event ->
            val address = try { event.device.address } catch (_: SecurityException) { "-" }
            val name = try { event.device.name ?: "-" } catch (_: SecurityException) { "-" }
            val message = "BLE GATT CALLBACK: status=${event.status} (${if (event.status == 0) "GATT_SUCCESS" else "GATT_ERROR"}) newState=${stateLabel(event.newState)}; cihaz=$name; adres=$address"
            lastGattCallbackState = message
            onDiagnostic?.invoke(message)
            if (event.newState == BluetoothProfile.STATE_DISCONNECTED) {
                onDiagnostic?.invoke("BLE GATT callback kopma: status=${event.status}; newState=${event.newState}; cihaz=$name; adres=$address")
            }
        }
        running = true
        try {
            keyboard.startAdvertising()
            onDiagnostic?.invoke("BLE keyboard.startAdvertising() çağrısı tamamlandı")
        } catch (e: Exception) {
            onDiagnostic?.invoke("BLE advertising başlatma hatası: ${e.javaClass.simpleName}: ${e.message}")
            throw e
        }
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
        connectedSinceMs = 0L
        try { keyboard.stopAdvertising(); onDiagnostic?.invoke("BLE advertising durduruldu") }
        catch (e: Exception) { onDiagnostic?.invoke("BLE advertising durdurma hatası: ${e.javaClass.simpleName}: ${e.message}") }
    }
}
