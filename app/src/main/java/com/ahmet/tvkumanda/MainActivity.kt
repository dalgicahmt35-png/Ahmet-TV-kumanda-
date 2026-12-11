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
    private lateinit var status: TextView
    private lateinit var connectButton: Button
    private val executor = Executor { it.run() }
    private val descriptor = byteArrayOf(
        0x05,0x01,0x09,0x06,0xA1.toByte(),0x01,0x05,0x07,0x19,0xE0.toByte(),0x29,0xE7.toByte(),
        0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x08,0x81.toByte(),0x02,0x95,0x01,0x75,0x08,0x81.toByte(),0x01,
        0x95,0x06,0x75,0x08,0x15,0x00,0x25,0x65,0x05,0x07,0x19,0x00,0x29,0x65,0x81.toByte(),0x00,0xC0.toByte()
    )
    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            runOnUiThread { status.text = if (registered) "Bluetooth kumanda hazır. TV'den telefonu seçin." else "Kumanda kaydı kapandı." }
        }
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            runOnUiThread {
                connected = if (state == BluetoothProfile.STATE_CONNECTED) device else null
                status.text = when (state) {
                    BluetoothProfile.STATE_CONNECTED -> "TV bağlandı: ${device.name ?: "Bluetooth cihazı"}"
                    BluetoothProfile.STATE_CONNECTING -> "TV'ye bağlanıyor…"
                    BluetoothProfile.STATE_DISCONNECTED -> "Bağlantı yok. TV menüsünden yeniden bağlanın."
                    else -> "Bluetooth durumu: $state"
                }
                connectButton.text = if (connected != null) "Bağlantı hazır" else "Bluetooth kumandayı başlat"
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (adapter == null) { status.text = "Bu telefonda Bluetooth bulunamadı."; connectButton.isEnabled = false; return }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE), 20)
        else initializeProfile()
    }
    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(24,24,24,24) }
        root.addView(TextView(this).apply { text = "AHMET TV KUMANDA"; textSize = 25f; gravity = Gravity.CENTER })
        status = TextView(this).apply { text = "Bluetooth hazırlanıyor…"; textSize = 16f; gravity = Gravity.CENTER; setPadding(0,24,0,24) }
        connectButton = Button(this).apply { text = "Bluetooth kumandayı başlat"; setOnClickListener { startHid() } }
        root.addView(status); root.addView(connectButton)
        root.addView(TextView(this).apply {
            text = "Başlat'a dokunun. Sunny TV'de Bluetooth Kumanda Bağlayın menüsünü açıp telefon adını seçin.\n\nBu uygulama standart Bluetooth klavye (HID) olarak çalışır; Magic Remote özellikleri garanti edilmez."
            textSize = 14f; setPadding(0,18,0,18)
        })
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun row(vararg keys: Pair<String, Int>) {
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER }
            keys.forEach { (label, code) ->
                line.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { sendKey(code) } },
                    LinearLayout.LayoutParams(0,64,1f).apply { setMargins(4,4,4,4) })
            }
            grid.addView(line)
        }
        row("▲" to 0x52); row("◀" to 0x50, "OK" to 0x28, "▶" to 0x4F); row("▼" to 0x51)
        row("Geri" to 0x29, "Ana ekran" to 0x4A, "Menü" to 0x65)
        root.addView(grid); setContentView(root)
    }
    private fun initializeProfile() {
        try {
            adapter?.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile == BluetoothProfile.HID_DEVICE) { hid = proxy as BluetoothHidDevice; status.text = "Bluetooth profili hazır. Başlat'a dokunun." }
                }
                override fun onServiceDisconnected(profile: Int) { hid = null; status.text = "Bluetooth profili kesildi." }
            }, BluetoothProfile.HID_DEVICE)
        } catch (e: SecurityException) { status.text = "Bluetooth izni gerekli: ${e.message}" }
    }
    private fun startHid() {
        val a = adapter ?: return
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE),20); return
        }
        try {
            if (!a.isEnabled) { startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),21); return }
            val profile = hid ?: run { status.text = "Bluetooth profili açılıyor; birkaç saniye sonra tekrar deneyin."; initializeProfile(); return }
            val sdp = BluetoothHidDeviceAppSdpSettings("Ahmet TV Kumanda","Bluetooth TV Remote","Ahmet",BluetoothHidDevice.SUBCLASS1_COMBO,descriptor)
            val ok = profile.registerApp(sdp,null,null,executor,callback)
            status.text = if (ok) "Kumanda kaydediliyor. TV'den telefonunuzu seçin." else "Bluetooth kumanda kaydı başlatılamadı."
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED)
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,300),22)
        } catch (e: Exception) { status.text = "Başlatılamadı: ${e.message}" }
    }
    private fun sendKey(code: Int) {
        val device = connected; val profile = hid
        if (device == null || profile == null) { Toast.makeText(this,"Önce TV ile Bluetooth bağlantısı kurun.",Toast.LENGTH_SHORT).show(); return }
        try {
            profile.sendReport(device,0,byteArrayOf(0,0,code.toByte(),0,0,0,0,0))
            window.decorView.postDelayed({ try { profile.sendReport(device,0,ByteArray(8)) } catch (_: Exception) {} },90)
        } catch (e: Exception) { status.text = "Tuş gönderilemedi: ${e.message}" }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if (requestCode == 20 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) initializeProfile()
        else if (requestCode == 20) status.text = "Bluetooth izinleri verilmedi."
    }
    override fun onDestroy() {
        try { hid?.unregisterApp() } catch (_: Exception) {}
        try { if (hid != null) adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE,hid) } catch (_: Exception) {}
        super.onDestroy()
    }
}
