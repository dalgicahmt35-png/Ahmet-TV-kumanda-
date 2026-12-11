package com.ahmet.tvkumanda

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import java.util.concurrent.Executor

class MainActivity : Activity() {
    private val adapter: BluetoothAdapter? get() = BluetoothAdapter.getDefaultAdapter()
    private var hid: BluetoothHidDevice? = null
    private var connected: BluetoothDevice? = null
    private var profileRequested = false
    private var pendingStart = false
    private var appRegistered = false
    private var discoverabilityRequested = false
    private lateinit var status: TextView
    private lateinit var connectButton: Button
    private val executor = Executor { it.run() }

    private val descriptor = intArrayOf(
        0x05,0x01,0x09,0x06,0xA1,0x01,0x05,0x07,0x19,0xE0,0x29,0xE7,
        0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x08,0x81,0x02,0x95,0x01,0x75,0x08,0x81,0x01,
        0x95,0x06,0x75,0x08,0x15,0x00,0x25,0x65,0x05,0x07,0x19,0x00,0x29,0x65,0x81,0x00,0xC0
    ).map { it.toByte() }.toByteArray()

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            runOnUiThread {
                appRegistered = registered
                status.text = if (registered) {
                    "Bluetooth kumanda hazır ve yayın yapıyor. Şimdi TV'de yeniden tara."
                } else {
                    "Bluetooth kumanda kaydı kapandı. Başlat'a yeniden dokunun."
                }
                connectButton.isEnabled = true
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            runOnUiThread {
                connected = if (state == BluetoothProfile.STATE_CONNECTED) device else null
                status.text = when (state) {
                    BluetoothProfile.STATE_CONNECTED -> "TV bağlandı: ${device.name ?: "Bluetooth cihazı"}"
                    BluetoothProfile.STATE_CONNECTING -> "TV'ye bağlanıyor…"
                    BluetoothProfile.STATE_DISCONNECTED -> if (appRegistered)
                        "TV bağlantısı kesildi. TV menüsünden yeniden bağlanın."
                    else "Bağlantı yok."
                    else -> "Bluetooth durumu: $state"
                }
                connectButton.text = if (connected != null) "Bağlantı hazır" else "Bluetooth kumandayı başlat"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (adapter == null) {
            status.text = "Bu telefonda Bluetooth bulunamadı."
            connectButton.isEnabled = false
            return
        }
        requestBluetoothPermissionsOrInitialize()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
        }
        root.addView(TextView(this).apply {
            text = "AHMET TV KUMANDA"
            textSize = 25f
            gravity = Gravity.CENTER
        })
        status = TextView(this).apply {
            text = "Bluetooth hazırlanıyor…"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 24)
        }
        connectButton = Button(this).apply {
            text = "Bluetooth kumandayı başlat"
            setOnClickListener { startHid() }
        }
        root.addView(status)
        root.addView(connectButton)
        root.addView(TextView(this).apply {
            text = "1. Bluetooth kumandayı başlat'a dokunun.\n2. Telefon görünürlük izni isterse izin verin.\n3. Ekranda 'Bluetooth kumanda hazır ve yayın yapıyor' yazınca Sunny TV'de yeniden tarayın.\n\nBu uygulama standart Bluetooth klavye (HID) olarak çalışır. Magic Remote işaretçisi ve sesli komut özellikleri desteklenmez."
            textSize = 14f
            setPadding(0, 18, 0, 18)
        })

        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        fun row(vararg keys: Pair<String, Int>) {
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER }
            keys.forEach { (label, code) ->
                line.addView(Button(this).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener { sendKey(code) }
                }, LinearLayout.LayoutParams(0, 64, 1f).apply {
                    setMargins(4, 4, 4, 4)
                })
            }
            grid.addView(line)
        }
        row("▲" to 0x52)
        row("◀" to 0x50, "OK" to 0x28, "▶" to 0x4F)
        row("▼" to 0x51)
        row("Geri" to 0x29, "Ana ekran" to 0x4A, "Menü" to 0x65)
        root.addView(grid)
        setContentView(root)
    }

    private fun hasBluetoothPermissions(): Boolean {
        return Build.VERSION.SDK_INT < 31 ||
            (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
             checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED)
    }

    private fun requestBluetoothPermissionsOrInitialize() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBluetoothPermissions()) {
            requestPermissions(
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE),
                20
            )
        } else {
            initializeProfile()
        }
    }

    private fun initializeProfile() {
        if (profileRequested) return
        try {
            profileRequested = true
            status.text = "Telefonun Bluetooth kumanda profili hazırlanıyor…"
            val a = adapter ?: return
            val accepted = a.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        hid = proxy as BluetoothHidDevice
                        status.text = "Bluetooth profili hazır. Başlat'a dokunun."
                        if (pendingStart) continueStart()
                    }
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        hid = null
                        appRegistered = false
                        profileRequested = false
                        status.text = "Bluetooth kumanda profili kesildi. Yeniden başlatın."
                    }
                }
            }, BluetoothProfile.HID_DEVICE)
            if (!accepted) {
                profileRequested = false
                status.text = "Telefon Bluetooth kumanda profilini açamadı."
            }
        } catch (e: SecurityException) {
            profileRequested = false
            status.text = "Bluetooth izni gerekli: ${e.message ?: "izin verilmedi"}"
        } catch (e: Exception) {
            profileRequested = false
            status.text = "Bluetooth profili açılamadı: ${e.message ?: "bilinmeyen hata"}"
        }
    }

    private fun startHid() {
        if (!hasBluetoothPermissions()) {
            requestBluetoothPermissionsOrInitialize()
            return
        }
        val a = adapter ?: return
        try {
            if (!a.isEnabled) {
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 21)
                return
            }
            if (hid == null) {
                pendingStart = true
                status.text = "Bluetooth profili açılıyor. Hazır olunca kumanda otomatik başlatılacak…"
                initializeProfile()
                return
            }
            pendingStart = true
            continueStart()
        } catch (e: Exception) {
            status.text = "Başlatılamadı: ${e.message ?: "bilinmeyen hata"}"
        }
    }

    private fun continueStart() {
        val a = adapter ?: return
        val profile = hid ?: return
        if (!hasBluetoothPermissions()) {
            pendingStart = false
            requestBluetoothPermissionsOrInitialize()
            return
        }
        try {
            if (!a.isEnabled) {
                pendingStart = false
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 21)
                return
            }
            if (appRegistered) {
                status.text = "Bluetooth kumanda hazır ve yayın yapıyor. TV'de yeniden tara."
                return
            }
            if (!discoverabilityRequested) {
                discoverabilityRequested = true
                status.text = "Telefonun diğer Bluetooth cihazlarına görünmesi için izin verin…"
                startActivityForResult(
                    Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                        .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300),
                    22
                )
                return
            }
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Ahmet TV Kumanda",
                "Bluetooth TV Remote",
                "Ahmet",
                BluetoothHidDevice.SUBCLASS1_COMBO,
                descriptor
            )
            connectButton.isEnabled = false
            status.text = "Bluetooth kumanda kaydediliyor…"
            val accepted = profile.registerApp(sdp, null, null, executor, callback)
            if (!accepted) {
                connectButton.isEnabled = true
                status.text = "Telefon Bluetooth kumanda kaydını kabul etmedi. Telefon bu HID özelliğini desteklemiyor olabilir."
            }
        } catch (e: SecurityException) {
            connectButton.isEnabled = true
            status.text = "Bluetooth izni eksik: ${e.message ?: "izin verilmedi"}"
        } catch (e: Exception) {
            connectButton.isEnabled = true
            status.text = "Bluetooth başlatma hatası: ${e.message ?: "bilinmeyen hata"}"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            21 -> {
                if (resultCode == RESULT_OK) {
                    pendingStart = true
                    if (hid == null) initializeProfile() else continueStart()
                } else {
                    status.text = "Bluetooth açılmadı. Kumandayı kullanmak için Bluetooth'u açın."
                }
            }
            22 -> {
                if (resultCode > 0) {
                    pendingStart = false
                    registerHidApp()
                } else {
                    discoverabilityRequested = false
                    pendingStart = false
                    status.text = "Telefon görünürlük izni verilmedi. TV telefonu bulamayabilir."
                    connectButton.isEnabled = true
                }
            }
        }
    }

    private fun registerHidApp() {
        val profile = hid ?: run {
            pendingStart = true
            initializeProfile()
            return
        }
        try {
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Ahmet TV Kumanda",
                "Bluetooth TV Remote",
                "Ahmet",
                BluetoothHidDevice.SUBCLASS1_COMBO,
                descriptor
            )
            connectButton.isEnabled = false
            status.text = "Bluetooth kumanda kaydediliyor…"
            val accepted = profile.registerApp(sdp, null, null, executor, callback)
            if (!accepted) {
                connectButton.isEnabled = true
                status.text = "Telefon Bluetooth kumanda kaydını kabul etmedi. HID desteği bulunmayabilir."
            }
        } catch (e: Exception) {
            connectButton.isEnabled = true
            status.text = "Kumanda kaydı başlatılamadı: ${e.message ?: "bilinmeyen hata"}"
        }
    }

    private fun sendKey(code: Int) {
        val device = connected
        val profile = hid
        if (device == null || profile == null) {
            Toast.makeText(this, "Önce TV ile Bluetooth bağlantısı kurun.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            profile.sendReport(device, 0, byteArrayOf(0, 0, code.toByte(), 0, 0, 0, 0, 0))
            window.decorView.postDelayed({
                try {
                    profile.sendReport(device, 0, ByteArray(8))
                } catch (_: Exception) {
                }
            }, 90)
        } catch (e: Exception) {
            status.text = "Tuş gönderilemedi: ${e.message ?: "bağlantı hatası"}"
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 20) {
            if (hasBluetoothPermissions()) {
                initializeProfile()
                status.text = "Bluetooth izinleri tamam. Başlat'a dokunun."
            } else {
                status.text = "Bluetooth Yakındaki cihazlar izinlerini ve görünürlük iznini vermelisiniz."
            }
        }
    }

    override fun onDestroy() {
        try {
            hid?.unregisterApp()
        } catch (_: Exception) {
        }
        try {
            if (hid != null) adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
