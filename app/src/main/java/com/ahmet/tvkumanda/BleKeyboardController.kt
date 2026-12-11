package com.ahmet.tvkumanda

import android.content.Context
import jp.kshoji.blehid.KeyboardPeripheral

class BleKeyboardController(context: Context) {
    private val keyboard = KeyboardPeripheral(context.applicationContext)

    fun start() {
        keyboard.setManufacturer("Ahmet")
        keyboard.setDeviceName("Ahmet TV Keyboard")
        keyboard.startAdvertising()
    }

    fun sendKey(code: Int) {
        keyboard.sendKeyDown(0, code.toByte())
        keyboard.sendKeyUp()
    }

    fun stop() {
        keyboard.stopAdvertising()
    }
}
