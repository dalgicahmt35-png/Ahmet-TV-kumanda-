package com.ahmet.tvkumanda

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.ActivityManager
import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.*
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.ClipData
import android.content.ClipboardManager
import android.provider.Settings
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.widget.*
import java.util.concurrent.Executor

class MainActivity : Activity() {
    private val adapter: BluetoothAdapter? get() = BluetoothAdapter.getDefaultAdapter()
    private var hid: BluetoothHidDevice? = null
    private var bleKeyboard: BleKeyboardController? = null
    private var bleConnected = false
    private var bleLastDevice = "Henüz bağlanmadı"
    private var bleLastEvent = "Henüz BLE olayı yok"
    private var bleEventCount = 0L
    private var lastTvConnectTapMs = 0L
    private var bondReceiverRegistered = false
    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (intent?.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED) {
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                val label = when (state) { BluetoothDevice.BOND_BONDED -> "BONDED"; BluetoothDevice.BOND_BONDING -> "BONDING"; BluetoothDevice.BOND_NONE -> "BOND_NONE"; else -> state.toString() }
                val previousLabel = when (previous) { BluetoothDevice.BOND_BONDED -> "BONDED"; BluetoothDevice.BOND_BONDING -> "BONDING"; BluetoothDevice.BOND_NONE -> "BOND_NONE"; else -> previous.toString() }
                addDiagnostic("BOND STATE: ${device?.name ?: "-"} ${device?.address ?: "-"} $previousLabel -> $label")
                refreshDetails()
            }
        }
    }
    private var connected: BluetoothDevice? = null
    private var profileRequested = false
    private var pendingStart = false
    private var appRegistered = false
    private var discoverabilityRequested = false
    private var activityResumed = false
    private var lastProcessImportance = "bilinmiyor"
    private var registrationInProgress = false
    private var startupTriggered = false
    private var discoverabilityPending = false
    private var lastRegisterRequest = "Henüz gönderilmedi"
    private var lastProfileEvent = "Henüz olay yok"
    private val diagnosticEvents = ArrayDeque<String>()
    private lateinit var status: TextView
    private lateinit var connectButton: TextView
    private lateinit var details: TextView
    private val executor = Executor { it.run() }
    private val hidStateHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastHidPolledAddress: String? = null
    private var lastHidPolledState = "UNKNOWN"
    private val hidConnectAttempts = mutableMapOf<String, Long>()
    private var lastBondedSummary = "Henüz sorgulanmadı"
    private var bondedSummaryForLog = ""
    private var webOsRemote: WebOsRemote? = null
    private var webOsConnected = false
    private var voice: TextToSpeech? = null
    private var voiceReady = false
    private var pendingSpeech: String? = null
    private var welcomeSpoken = false
    private lateinit var tvIpInput: EditText

    private fun inspectBondedHidHosts(profile: BluetoothHidDevice) {
        if (!hasBluetoothPermissions()) return
        try {
            val bonded = adapter?.bondedDevices.orEmpty()
            lastBondedSummary = if (bonded.isEmpty()) "Eşleştirilmiş cihaz yok" else bonded.joinToString(" | ") { d ->
                val state = try { profile.getConnectionState(d) } catch (_: Exception) { -1 }
                "${d.name ?: "Adsız"}:${d.address}:bond=${d.bondState}:hid=$state"
            }
            // Polling sırasında aynı listeyi sürekli yazmak, gerçek HID bağlantı
            // olaylarını tanılama geçmişinden siliyordu. Yalnız değişiklikte kaydet.
            if (lastBondedSummary != bondedSummaryForLog) {
                bondedSummaryForLog = lastBondedSummary
                addDiagnostic("Eşleştirilmiş Bluetooth cihazları değişti: $lastBondedSummary")
            }
        } catch (e: Exception) {
            lastBondedSummary = "Sorgu hatası: ${e.javaClass.simpleName}"
            addDiagnostic("Eşleştirilmiş cihaz sorgusu hata: ${e.message}")
        }
    }

    private fun connectToTvManually() {
        lastTvConnectTapMs = System.currentTimeMillis()
        addDiagnostic("KULLANICI TV BAĞLANTI İŞLEMİ BAŞLATTI; registered=$appRegistered; BLE_connected=$bleConnected; scanMode=${try { adapter?.scanMode } catch (_: Exception) { -1 }}")
        if (!hasBluetoothPermissions()) { requestBluetoothPermissionsOrInitialize(); return }
        val profile = hid ?: run { status.text = "HID profili henüz hazır değil."; return }
        try {
            val tv = adapter?.bondedDevices.orEmpty().firstOrNull { d ->
                d.bondState == BluetoothDevice.BOND_BONDED &&
                    (d.name?.contains("webOS TV", ignoreCase = true) == true || d.name?.contains("SN50UPRL", ignoreCase = true) == true)
            }
            if (tv == null) { status.text = "Önce TV ile telefonu Bluetooth ayarlarından eşleştirin."; return }
            val state = profile.getConnectionState(tv)
            if (state == BluetoothProfile.STATE_CONNECTED) { status.text = "TV zaten bağlı: ${tv.name}"; return }
            if (state == BluetoothProfile.STATE_CONNECTING) { status.text = "TV'ye bağlantı isteği zaten sürüyor…"; return }
            addDiagnostic("MANUEL TV HID CONNECT İSTEĞİ: tv=${tv.name} address=${tv.address} stateBefore=$state registered=$appRegistered")
            val accepted = profile.connect(tv)
            addDiagnostic("MANUEL TV HID CONNECT SONUCU: returned=$accepted; bu değer bağlantının kurulduğunu göstermez.")
            status.text = if (accepted) "Android bağlantı isteğini gönderdi. TV'nin yanıtı bekleniyor…" else "Android bağlantı isteğini reddetti."
        } catch (e: Exception) {
            addDiagnostic("Manuel TV bağlantı hatası: ${e.javaClass.simpleName}: ${e.message}")
            status.text = "TV bağlantı hatası: ${e.message ?: e.javaClass.simpleName}"
        }
        refreshDetails()
    }
    private val hidStatePoll = object : Runnable {
        override fun run() {
            val profile = hid
            if (profile != null && hasBluetoothPermissions()) {
                try {
                    inspectBondedHidHosts(profile)
                    val device = profile.connectedDevices.firstOrNull()
                    val address = device?.address
                    val state = if (device != null) "CONNECTED" else "DISCONNECTED"
                    if (address != lastHidPolledAddress || state != lastHidPolledState) {
                        lastHidPolledAddress = address
                        lastHidPolledState = state
                        addDiagnostic("HID profil sorgusu: $state device=${device?.name ?: "-"} address=${address ?: "-"}")
                        if (device != null && connected?.address != address) {
                            connected = device
                            status.text = "TV BAĞLANDI (profil sorgusu): ${device.name ?: "Bluetooth cihazı"}"
                        } else if (device == null && connected != null) {
                            connected = null
                            status.text = "TV HID bağlantısı kesildi."
                        }
                        refreshDetails()
                    }
                } catch (e: SecurityException) {
                    addDiagnostic("HID profil sorgusu izin hatası: ${e.javaClass.simpleName}")
                } catch (e: Exception) {
                    addDiagnostic("HID profil sorgusu hata: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            hidStateHandler.postDelayed(this, 1500)
        }
    }

    // USB HID Boot Keyboard descriptor: 8-byte input report + LED output report.
    // LED output report is important for hosts that perform full keyboard initialization.
    private val descriptor = intArrayOf(
        0x05,0x01,0x09,0x06,0xA1,0x01,
        0x05,0x07,0x19,0xE0,0x29,0xE7,0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x08,0x81,0x02,
        0x95,0x01,0x75,0x08,0x81,0x01,
        0x05,0x08,0x19,0x01,0x29,0x05,0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x05,0x91,0x02,
        0x95,0x01,0x75,0x03,0x91,0x01,
        0x05,0x07,0x19,0x00,0x29,0x65,0x15,0x00,0x25,0x65,0x75,0x08,0x95,0x06,0x81,0x00,
        0xC0
    ).map { it.toByte() }.toByteArray()

    private fun importanceLabel(value: Int): String = when (value) {
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "FOREGROUND"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "FOREGROUND_SERVICE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "VISIBLE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "PERCEPTIBLE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "SERVICE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "CACHED"
        else -> "OTHER"
    }

    private fun addDiagnostic(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        diagnosticEvents.addFirst("$stamp  $message")
        while (diagnosticEvents.size > 150) diagnosticEvents.removeLast()
    }

    private fun diagnosticReport(): String {
        val a = adapter
        val permissionNames = if (Build.VERSION.SDK_INT >= 31) listOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_SCAN
        ) else emptyList()
        val permissions = permissionNames.joinToString { "${it.substringAfterLast('.')}=${if (checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED) "OK" else "YOK"}" }
        val state = try { if (a?.isEnabled == true) "AÇIK" else "KAPALI" } catch (e: Exception) { "HATA: ${e.javaClass.simpleName}" }
        val name = try { a?.name ?: "okunamadı" } catch (e: Exception) { "izin/hata" }
        val scan = try { a?.scanMode?.toString() ?: "bilinmiyor" } catch (e: Exception) { "izin/hata" }
        val processImportance = try {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            lastProcessImportance = "${info.importance} (${importanceLabel(info.importance)})"
            lastProcessImportance
        } catch (e: Exception) { "okunamadı: ${e.javaClass.simpleName}" }
        return buildString {
            appendLine("AHMET TV KUMANDA - BLUETOOTH TANILAMA")
            appendLine("Telefon: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Bluetooth: $state")
            appendLine("Bluetooth adı: $name")
            appendLine("scanMode: $scan")
            appendLine("İzinler: ${permissions.ifBlank { "Android 11 veya altı / izin listesi yok" }}")
            appendLine("HID proxy: ${if (hid != null) "ALINDI" else "YOK"}")
            appendLine("Klasik HID profil sorgusu: $lastHidPolledState")
            appendLine("Klasik HID bağlı cihaz adresi: ${lastHidPolledAddress ?: "Yok"}")
            appendLine("Klasik HID Activity bağlantı nesnesi: ${connected?.name ?: "Yok"}")
            appendLine("Eşleştirilmiş cihazlar: $lastBondedSummary")
            appendLine("BLE GATT bağlantısı: ${if (bleConnected) "CONNECTED" else "DISCONNECTED"}")
            appendLine("BLE TV cihazı: $bleLastDevice")
            appendLine("BLE son olay: $bleLastEvent")
            appendLine("BLE olay sayısı: $bleEventCount")
            appendLine("TV adına son dokunma: ${if (lastTvConnectTapMs == 0L) "yok" else "${System.currentTimeMillis() - lastTvConnectTapMs}ms önce"}")
            appendLine("Tanılama kapsamı: BLE reklam gerçek callback sonucu + GATT hizmet ekleme sonuçları + TV GATT okuma/yazma/descriptor istekleri + gerçek GATT bağlantı callback + Android GATT_SERVER polling + klasik HID olayları. Reklam isteğinin kuyruğa verilmesi, reklamın başarılı başladığı veya TV bağlantısı kurulduğu anlamına gelmez.")
            appendLine("HID kayıt callback durumu: ${if (appRegistered) "REGISTERED" else "NOT REGISTERED"}")
            appendLine("registerApp isteği: $lastRegisterRequest")
            appendLine("Son profil olayı: $lastProfileEvent")
            appendLine("Activity ön planda: $activityResumed")
            appendLine("Uygulama süreç önemi: $processImportance")
            appendLine("Kayıt işlemi sürüyor: $registrationInProgress")
            appendLine("Otomatik başlatma: $startupTriggered")
            appendLine("Görünürlük onayı bekleniyor: $discoverabilityPending")
            appendLine("Son olaylar:")
            diagnosticEvents.forEach { appendLine(it) }
        }
    }

    private fun copyDiagnostics() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Bluetooth tanılama", diagnosticReport()))
        Toast.makeText(this, "Tanılama bilgileri kopyalandı. Buraya yapıştırabilirsin.", Toast.LENGTH_LONG).show()
    }

    private fun refreshDetails(extra: String = "") {
        val a = adapter
        val btState = if (a == null) "Bluetooth donanımı yok" else if (a.isEnabled) "Açık" else "Kapalı"
        val profileState = when {
            hid != null -> "HID profili bağlı"
            profileRequested -> "HID profili bekleniyor"
            else -> "HID profili alınamadı"
        }
        val registration = if (appRegistered) "KAYITLI" else "KAYITLI DEĞİL"
        val visibility = if (discoverabilityRequested) "Görünürlük isteği verildi" else "Görünürlük isteği verilmedi"
        val notificationState = if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) "Açık" else "Kapalı"
        val localName = try { a?.name ?: "Okunamadı" } catch (_: Exception) { "İzin gerekli" }
        val scanMode = try { when (a?.scanMode) { BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE -> "Görünür ve bağlanabilir"; BluetoothAdapter.SCAN_MODE_CONNECTABLE -> "Yalnız bağlanabilir"; else -> "Görünür değil" } } catch (_: Exception) { "Okunamadı" }
        details.text = "Bluetooth: $btState\nBluetooth cihaz adı: $localName\nTarama durumu: $scanMode\nTelefon profili: $profileState\nHID kayıt onayı: $registration\nÖn planda: $activityResumed\nSon kayıt isteği: $lastRegisterRequest\nSon profil olayı: $lastProfileEvent\nGörünürlük isteği: $visibility\nBildirim izni: $notificationState" +
            if (extra.isBlank()) "" else "\n$extra"
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            addDiagnostic("onAppStatusChanged registered=$registered host=${device?.name ?: "-"} address=${device?.address ?: "-"}")
            lastProfileEvent = "onAppStatusChanged registered=$registered"
            runOnUiThread {
                appRegistered = registered
                registrationInProgress = false
                if (registered) {
                    device?.let { host -> addDiagnostic("HID kayıt callback host cihazı: ${host.name ?: "Adsız"} ${host.address} bond=${host.bondState}") }
                    hid?.let { inspectBondedHidHosts(it) }
                }
                addDiagnostic("HID kayıt callback işlendi; registered=$registered")
                status.text = if (registered) {
                    "Android HID kaydını onayladı. Bu, TV'nin telefonu gördüğü anlamına gelmez. Uygulamayı açık tutun."
                } else {
                    "Android HID kaydını kapattı. Uygulama ön planda değilse tekrar açıp başlatın."
                }
                connectButton.isEnabled = true
                connectButton.text = if (registered) "TV'ye bağlan" else "Bluetooth yayını başlat"
                refreshDetails("Android kayıt bildirimi: registered=$registered")
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val profile = hid
            val payload = when (type) {
                BluetoothHidDevice.REPORT_TYPE_INPUT -> ByteArray(8)
                BluetoothHidDevice.REPORT_TYPE_OUTPUT -> ByteArray(1)
                else -> ByteArray(0)
            }
            val reply = try {
                if (profile != null && payload.isNotEmpty())
                    profile.replyReport(device, type, id, payload)
                else false
            } catch (e: Exception) {
                addDiagnostic("HID GET_REPORT yanıt hatası: ${e.javaClass.simpleName}: ${e.message}")
                false
            }
            addDiagnostic("HID GET_REPORT type=$type id=$id buffer=$bufferSize reply=$reply")
            lastProfileEvent = "GET_REPORT type=$type id=$id reply=$reply"
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            addDiagnostic("HID SET_REPORT type=$type id=$id bytes=${data.size}")
            lastProfileEvent = "SET_REPORT type=$type id=$id"
            try {
                hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            } catch (e: Exception) {
                addDiagnostic("HID SET_REPORT onay hatası: ${e.javaClass.simpleName}")
            }
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            addDiagnostic("HID SET_PROTOCOL protocol=$protocol")
            lastProfileEvent = "SET_PROTOCOL=$protocol"
        }

        override fun onInterruptData(device: BluetoothDevice, reportId: Byte, data: ByteArray) {
            addDiagnostic("HID INTERRUPT_DATA reportId=$reportId bytes=${data.size}")
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            addDiagnostic("HID VIRTUAL_CABLE_UNPLUG host=${device.name ?: "-"}")
            lastProfileEvent = "VIRTUAL_CABLE_UNPLUG"
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            val stateName = when (state) { BluetoothProfile.STATE_CONNECTED -> "CONNECTED"; BluetoothProfile.STATE_CONNECTING -> "CONNECTING"; BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"; BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"; else -> state.toString() }
            addDiagnostic("onConnectionStateChanged $stateName hostName=${device.name ?: "unknown"}")
            lastProfileEvent = "Bağlantı: $stateName"
            runOnUiThread {
                connected = if (state == BluetoothProfile.STATE_CONNECTED) device else null
                status.text = when (state) {
                    BluetoothProfile.STATE_CONNECTED -> "TV BAĞLANDI: ${device.name ?: "Bluetooth cihazı"}"
                    BluetoothProfile.STATE_CONNECTING -> "TV'ye bağlanıyor…"
                    BluetoothProfile.STATE_DISCONNECTED -> if (appRegistered)
                        "TV bağlantısı kesildi. TV menüsünden tekrar bağlanın."
                    else "TV bağlantısı yok."
                    else -> "Bluetooth bağlantı durumu: $state"
                }
                connectButton.text = if (connected != null) "Bağlantı hazır" else if (appRegistered) "TV'ye bağlan" else "Bluetooth yayını başlat"
                refreshDetails()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        addDiagnostic("Activity onResume")
        if (pendingStart && hid != null && !registrationInProgress && !appRegistered) {
            addDiagnostic("onResume: bekleyen HID başlatma devam ettiriliyor")
            window.decorView.post { continueStart() }
        }
        refreshDetails()
    }

    override fun onPause() {
        activityResumed = false
        addDiagnostic("Activity onPause")
        refreshDetails()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pendingSpeech = "Hüseyin Amca, hoş geldin!"
        voice = TextToSpeech(this) { result ->
            voiceReady = result == TextToSpeech.SUCCESS
            if (voiceReady) {
                voice?.language = Locale("tr", "TR")
                val queued = pendingSpeech
                pendingSpeech = null
                if (queued != null) speak(queued)
            }
        }
        buildUi()
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), RECEIVER_NOT_EXPORTED)
        else registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        bondReceiverRegistered = true
        addDiagnostic("Tanılama alıcısı hazır: Bluetooth eşleştirme durumları izleniyor")
        if (adapter == null) {
            status.text = "Bu telefonda Bluetooth bulunamadı."
            connectButton.isEnabled = false
            refreshDetails()
            return
        }
        requestBluetoothPermissionsOrInitialize()
    }

    private fun buildUi() {
        val bg = android.graphics.Color.rgb(13, 20, 34)
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun rounded(color: Int, radius: Int = 14): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(color); cornerRadius = dp(radius).toFloat()
                setStroke(dp(1), android.graphics.Color.rgb(59, 74, 96))
            }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(bg)
        }
        val connection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(android.graphics.Color.rgb(27, 38, 55), 14)
        }
        tvIpInput = EditText(this).apply {
            setSingleLine(true); hint = "TV IP adresi"; setText("192.168.142.90")
            textSize = 14f; setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(android.graphics.Color.LTGRAY)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = rounded(android.graphics.Color.rgb(16, 29, 45), 10)
        }
        connection.addView(tvIpInput, LinearLayout.LayoutParams(-1, dp(42)))
        val wifi = TextView(this).apply {
            text = "WI-FI İLE TV'YE BAĞLAN"; gravity = Gravity.CENTER
            textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            background = rounded(android.graphics.Color.rgb(12, 130, 100), 10)
            isClickable = true; isFocusable = true
            setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); connectWebOs() }
        }
        connection.addView(wifi, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })
        connectButton = TextView(this).apply {
            text = "BLUETOOTH YAYININI BAŞLAT"; gravity = Gravity.CENTER
            textSize = 12f; setTextColor(android.graphics.Color.WHITE)
            background = rounded(android.graphics.Color.rgb(48, 62, 82), 10)
            isClickable = true; isFocusable = true
            setOnClickListener { if (appRegistered) connectToTvManually() else startHid() }
        }
        connection.addView(connectButton, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(5) })
        status = TextView(this).apply {
            text = "Yerel Wi-Fi bağlantısı bekleniyor…"; textSize = 11f
            setTextColor(android.graphics.Color.rgb(169, 181, 197))
            gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(2))
        }
        connection.addView(status)
        root.addView(connection)
        val web = android.webkit.WebView(this).apply {
            setBackgroundColor(bg)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            isVerticalScrollBarEnabled = false
            addJavascriptInterface(RemoteBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/sunny_remote.html")
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        details = TextView(this).apply { textSize = 9f; setTextColor(android.graphics.Color.GRAY) }
        refreshDetails()
        setContentView(root)
        window.statusBarColor = bg
        window.navigationBarColor = bg
    }

    private inner class RemoteBridge {
        @android.webkit.JavascriptInterface
        fun action(action: String, isPlaying: Boolean) {
            runOnUiThread {
                vibrateButton(action)
                val remote = webOsRemote
                if (!webOsConnected || remote == null) {
                    Toast.makeText(this@MainActivity, "Önce Wi-Fi ile TV'ye bağlanın.", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val channel = action.substringBefore(" / ")
                val channelNumber = action.substringAfter(" / ", "")
                when {
                    channelNumber.isNotBlank() && channelNumber.all { it.isDigit() } -> {
                        speak("$channel kanalına geçiliyor.")
                        remote.tuneChannel(channelNumber)
                    }
                    action == "TV Aç" -> remote.key("POWER")
                    action == "TV Kapat" -> remote.powerOff()
                    action == "Ana Sayfa" -> remote.key("HOME")
                    action == "Giriş" || action == "Seç / OK" || action == "Onay" -> remote.key("ENTER")
                    action == "Geri" || action == "Geri al" -> remote.key("BACK")
                    action == "Yukarı" -> remote.key("UP")
                    action == "Aşağı" -> remote.key("DOWN")
                    action == "Sola" -> remote.key("LEFT")
                    action == "Sağa" -> remote.key("RIGHT")
                    action == "Ses artır" -> remote.volumeUp()
                    action == "Ses azalt" -> remote.volumeDown()
                    action == "Sessiz" || action == "Ses" -> remote.mute()
                    action == "Babam Köy videolarını oynat" -> {
                        speak("Hüseyin Amca, köy videoların açılıyor.")
                        remote.scanBabamKoyFolder()
                    }
                    action == "Oynat / Durdur" -> remote.setMediaPlaying(isPlaying)
                    action == "Geri sar" -> remote.key("REWIND")
                    action == "İleri sar" -> remote.key("FASTFORWARD")
                    action.matches(Regex("\\d")) -> remote.key(action)
                    else -> Toast.makeText(this@MainActivity, "Bu tuş için komut tanımlı değil: $action", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 23)
        } else {
            try {
                val intent = if (Build.VERSION.SDK_INT >= 26)
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        return Build.VERSION.SDK_INT < 31 ||
            (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
             checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
             checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED)
    }

    private fun requestBluetoothPermissionsOrInitialize() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBluetoothPermissions()) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_SCAN), 20)
        } else initializeProfile()
    }

    private fun initializeProfile() {
        if (profileRequested) return
        try {
            profileRequested = true
            status.text = "Android Bluetooth HID klavye profili açılıyor…"
            refreshDetails()
            val a = adapter ?: return
            val accepted = a.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        hid = proxy as BluetoothHidDevice
                        lastProfileEvent = "HID_SERVICE_CONNECTED"
                        addDiagnostic("HID profile proxy connected")
                        hidStateHandler.removeCallbacks(hidStatePoll)
                        hidStateHandler.post(hidStatePoll)
                        runOnUiThread {
                            status.text = "HID profili alındı. Bluetooth klavye kaydı otomatik başlatılıyor…"
                            refreshDetails("HID hizmeti hazır; otomatik başlatma devrede")
                            if (!startupTriggered) {
                                startupTriggered = true
                                addDiagnostic("HID proxy hazır; startHid otomatik çağrılıyor")
                                window.decorView.post { startHid() }
                            } else if (pendingStart) {
                                continueStart()
                            }
                        }
                    }
                }
                override fun onServiceDisconnected(profile: Int) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        addDiagnostic("HID profile proxy disconnected")
                        lastProfileEvent = "HID_SERVICE_DISCONNECTED"
                        hidStateHandler.removeCallbacks(hidStatePoll)
                        lastHidPolledAddress = null
                        lastHidPolledState = "UNKNOWN"
                        connected = null
                        hid = null
                        appRegistered = false
                        profileRequested = false
                        status.text = "Android HID profili bağlantısı kesildi."
                        refreshDetails()
                    }
                }
            }, BluetoothProfile.HID_DEVICE)
            addDiagnostic("getProfileProxy accepted=$accepted")
            if (!accepted) {
                lastProfileEvent = "getProfileProxy=false"
                profileRequested = false
                status.text = "Android bu telefonda HID Device profilini açmayı reddetti."
                refreshDetails()
            }
        } catch (e: SecurityException) {
            profileRequested = false
            status.text = "Bluetooth izni eksik: ${e.message ?: "izin verilmedi"}"
            refreshDetails()
        } catch (e: Exception) {
            profileRequested = false
            status.text = "HID profili açılamadı: ${e.message ?: "bilinmeyen hata"}"
            refreshDetails()
        }
    }

    private fun startHid() {
        try { if (Build.VERSION.SDK_INT >= 26) startForegroundService(Intent(this, HidKeepAliveService::class.java)) else startService(Intent(this, HidKeepAliveService::class.java)) } catch (e: Exception) { status.text = "Bluetooth hizmeti başlatılamadı: ${e.message ?: "bilinmeyen hata"}"; refreshDetails(); return }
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
            addDiagnostic("startHid çağrıldı; foreground=$activityResumed")
            if (bleKeyboard == null) {
                try {
                    bleKeyboard = BleKeyboardController(this)
                    bleKeyboard?.start({ isConnected, address ->
                        runOnUiThread {
                            bleConnected = isConnected
                            bleLastDevice = address ?: "Henüz bağlanmadı"
                            addDiagnostic("BLE GATT ${if (isConnected) "CONNECTED" else "DISCONNECTED"} address=${address ?: "-"}")
                            if (isConnected) status.text = "BLE TV bağlantısı kuruldu."
                            else if (connected == null) status.text = "BLE TV bağlantısı yok; TV menüsünden yeniden bağlanmayı deneyin."
                            refreshDetails()
                        }
                    }, { message ->
                        bleEventCount++
                        bleLastEvent = message
                        addDiagnostic(message)
                    })
                    addDiagnostic("BLE HOGP yayını başlatıldı; GATT bağlantı takibi etkin")
                } catch (e: Exception) {
                    addDiagnostic("BLE HOGP başlatılamadı: " + e.javaClass.simpleName + ": " + e.message)
                    bleKeyboard = null
                }
            }
            val renamed = a.setName("Ahmet TV Keyboard")
            refreshDetails(if (renamed) "Bluetooth adı Ahmet TV Keyboard yapıldı." else "Bluetooth adı değiştirilemedi; mevcut ad kullanılacak.")
            if (hid == null) {
                pendingStart = true
                status.text = "HID profili bekleniyor; hazır olunca otomatik devam edecek."
                initializeProfile()
                return
            }
            pendingStart = true
            continueStart()
        } catch (e: Exception) {
            status.text = "Başlatma hatası: ${e.message ?: "bilinmeyen hata"}"
            refreshDetails()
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
            val renamed = a.setName("Ahmet TV Keyboard")
            refreshDetails(if (renamed) "Bluetooth cihaz adı: Ahmet TV Keyboard" else "Bluetooth adı değiştirilemedi; mevcut ad: ${a.name}")
            if (appRegistered) {
                status.text = "Telefon zaten Bluetooth klavye olarak yayın yapıyor. Ekranı açık tutun."
                refreshDetails()
                return
            }
            if (!discoverabilityRequested) {
                discoverabilityRequested = true
                discoverabilityPending = true
                addDiagnostic("ACTION_REQUEST_DISCOVERABLE başlatılıyor")
                status.text = "Telefonun Bluetooth görünürlüğü için Android onayı bekleniyor…"
                startActivityForResult(
                    Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                        .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300), 22
                )
                return
            }
            registerHidApp()
        } catch (e: SecurityException) {
            status.text = "Bluetooth izni eksik: ${e.message ?: "izin verilmedi"}"
            refreshDetails()
        } catch (e: Exception) {
            status.text = "Bluetooth başlatma hatası: ${e.message ?: "bilinmeyen hata"}"
            refreshDetails()
        }
    }

    private fun registerHidApp() {
        if (!activityResumed) {
            pendingStart = true
            addDiagnostic("registerApp engellendi: Activity ön planda değil")
            status.text = "Kayıt için uygulamanın ekranda açık olması gerekiyor. Uygulamaya geri dönün."
            refreshDetails()
            return
        }
        if (registrationInProgress) {
            addDiagnostic("registerApp atlandı: önceki istek hâlâ sürüyor")
            return
        }
        val processInfo = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(processInfo)
        lastProcessImportance = "${processInfo.importance} (${importanceLabel(processInfo.importance)})"
        if (processInfo.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            pendingStart = true
            addDiagnostic("registerApp engellendi: process importance=$lastProcessImportance")
            status.text = "Android uygulamayı ön planda görmüyor. Uygulamayı ekranda açık tutup tekrar deneyin."
            refreshDetails()
            return
        }
        val profile = hid ?: run {
            pendingStart = true
            initializeProfile()
            return
        }
        try {
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Ahmet TV Keyboard",
                "Bluetooth Keyboard",
                "Ahmet",
                BluetoothHidDevice.SUBCLASS1_KEYBOARD,
                descriptor
            )
            connectButton.isEnabled = false
            registrationInProgress = true
            pendingStart = false
            status.text = "Android'e standart Bluetooth KLAVYE kaydı gönderiliyor…"
            refreshDetails("registerApp çağrısı bekleniyor")
            val accepted = profile.registerApp(sdp, null, null, executor, callback)
            lastRegisterRequest = if (accepted) "true (istek gönderildi; kayıt onayı değil)" else "false (istek reddedildi)"
            addDiagnostic("registerApp returned=$accepted; callback bekleniyor")
            if (!accepted) {
                registrationInProgress = false
                connectButton.isEnabled = true
                status.text = "Android registerApp isteğini reddetti. Uygulama ön planda; başka bir HID uygulaması kaydı meşgul ediyor olabilir."
                addDiagnostic("registerApp false; foreground=$activityResumed importance=$lastProcessImportance")
                refreshDetails("registerApp=false; ön plan kontrol edildi")
            } else {
                status.text = "Android kayıt isteğini aldı; gerçek kayıt bildirimi bekleniyor. Bu ekranı kapatmayın."
                refreshDetails("registerApp=true; callback onayı henüz bekleniyor")
            }
        } catch (e: SecurityException) {
            connectButton.isEnabled = true
            status.text = "HID kaydı için Bluetooth izni reddedildi: ${e.message ?: "izin hatası"}"
            refreshDetails()
        } catch (e: Exception) {
            connectButton.isEnabled = true
            status.text = "HID kaydı başarısız: ${e.message ?: "bilinmeyen hata"}"
            refreshDetails()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            21 -> if (resultCode == RESULT_OK) {
                pendingStart = true
                if (hid == null) initializeProfile() else continueStart()
            } else {
                status.text = "Bluetooth açılmadı."
                refreshDetails()
            }
            22 -> if (resultCode > 0) {
                discoverabilityPending = false
                addDiagnostic("discoverability sonucu kabul edildi; süre=$resultCode")
                pendingStart = true
                if (activityResumed) window.decorView.post { continueStart() }
                else status.text = "Görünürlük izni tamam. Uygulamaya dönün; kayıt ön planda başlatılacak."
            } else {
                discoverabilityPending = false
                discoverabilityRequested = false
                pendingStart = false
                addDiagnostic("discoverability sonucu REDDEDİLDİ veya iptal edildi: resultCode=$resultCode")
                status.text = "Bluetooth görünürlük izni verilmedi; Android'in görünürlük penceresini onaylayıp tekrar deneyin."
                connectButton.isEnabled = true
                refreshDetails()
            }
        }
    }

    private fun connectWebOs() {
        val ip = tvIpInput.text.toString().trim()
        if (ip.isBlank()) { status.text = "TV IP adresini girin."; return }
        webOsRemote?.disconnect()
        webOsConnected = false
        welcomeSpoken = false
        webOsRemote = WebOsRemote(this, ip).also { remote ->
            remote.connect(object : WebOsRemote.Listener {
                override fun onStatus(message: String) {
                    runOnUiThread {
                        status.text = message
                        if (message.contains("TV kumandası hazır")) {
                            webOsConnected = true
                            if (!welcomeSpoken) {
                                welcomeSpoken = true
                                    }
                        }
                    }
                }
                override fun onPaired() { runOnUiThread { status.text = "TV eşleştirildi; kumanda kanalı açılıyor…" } }
                override fun onError(message: String) { runOnUiThread { status.text = message; Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show() } }
                override fun onVideosFound(videos: List<TvVideo>) {
                    runOnUiThread {
                        // Tek tuş akışı: klasördeki hedef Hıdırellez videosunu
                        // kullanıcıya liste göstermeden doğrudan oynat.
                        val target = videos.firstOrNull { video ->
                            video.title.contains("Akkuş çavdar köyü mahallesi Hıdırellez programı", ignoreCase = true)
                        } ?: videos.firstOrNull()
                        if (target != null) {
                            status.text = "Babam Köy videosu açılıyor: ${target.title}"
                            remote.playVideo(target)
                        } else {
                            val message = "Babam Köy klasöründe oynatılabilir video bulunamadı."
                            status.text = message
                            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            })
        }
    }

    private fun sendKey(code: Int) {
        val device = connected
        val profile = hid
        try {
            if (device != null && profile != null) {
                profile.sendReport(device, 0, byteArrayOf(0, 0, code.toByte(), 0, 0, 0, 0, 0))
                window.decorView.postDelayed({
                    try { profile.sendReport(device, 0, ByteArray(8)) } catch (_: Exception) {}
                }, 90)
            } else if (webOsConnected && webOsRemote != null) {
                val name = when (code) { 0x52 -> "UP"; 0x50 -> "LEFT"; 0x4F -> "RIGHT"; 0x51 -> "DOWN"; 0x28 -> "ENTER"; 0x29 -> "BACK"; 0x4A -> "HOME"; 0x65 -> "MENU"; else -> "" }
                if (name.isNotBlank()) webOsRemote?.key(name)
            } else if (bleKeyboard != null && bleConnected) {
                val sent = bleKeyboard?.sendKey(code) == true
                if (!sent) Toast.makeText(this, "BLE bağlantısı yok; tuş gönderilmedi.", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "TV bağlantısı kurulmadı. TV Bluetooth menüsünden Ahmet TV Keyboard cihazına bağlanın.", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            status.text = "Tuş gönderilemedi: " + (e.message ?: "bağlantı hatası")
            refreshDetails()
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 23) {
            refreshDetails(if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) "Bildirim izni verildi." else "Bildirim izni verilmedi; Bluetooth için zorunlu değil.")
            return
        }
        if (requestCode == 20) {
            if (hasBluetoothPermissions()) {
                pendingStart = true
                initializeProfile()
                status.text = "Bluetooth izinleri tamam. HID profili gelince kayıt otomatik başlayacak."
                refreshDetails()
            } else {
                status.text = "Yakındaki cihazlar ve Bluetooth yayın izinleri gerekli."
                refreshDetails()
            }
        }
    }

    private fun vibrateButton(action: String) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                val manager = getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager
                manager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(android.content.Context.VIBRATOR_SERVICE) as android.os.Vibrator
            }
            if (Build.VERSION.SDK_INT >= 26) {
                val strong = action in setOf("Giriş", "Seç / OK", "TV Aç", "TV Kapat", "Yukarı", "Aşağı", "Sola", "Sağa", "Oynat / Durdur")
                vibrator.vibrate(android.os.VibrationEffect.createOneShot(if (strong) 75L else 55L, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(65L)
            }
        } catch (_: Exception) {
            window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    private fun speak(message: String) {
        if (voiceReady) voice?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "ahmet-tv-${System.currentTimeMillis()}")
        else pendingSpeech = message
    }

    override fun onDestroy() {
        voice?.stop()
        voice?.shutdown()
        voice = null
        webOsRemote?.disconnect()
        if (bondReceiverRegistered) {
            try { unregisterReceiver(bondReceiver) } catch (_: Exception) {}
            bondReceiverRegistered = false
        }
        // Activity yeniden oluşturulurken HID kaydını kendimiz iptal etmiyoruz.
        super.onDestroy()
    }
}

class HidKeepAliveService : Service() {
    override fun onCreate() {
        super.onCreate()
        val channelId = "ahmet_hid_active"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "Bluetooth TV Kumandası", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val stopIntent = Intent(this, HidKeepAliveService::class.java).putExtra("stop_service", true)
        val pending = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Ahmet TV Kumanda etkin")
            .setContentText("Bluetooth klavye yayını için hizmet çalışıyor.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Durdur", pending)
            .build()
        startForeground(41, notification)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("stop_service", false) == true) {
            stopForeground(true); stopSelf(); return START_NOT_STICKY
        }
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
}