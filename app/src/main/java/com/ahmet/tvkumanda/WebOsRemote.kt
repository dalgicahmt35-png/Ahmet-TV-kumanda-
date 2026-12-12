package com.ahmet.tvkumanda

import android.content.Context
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

data class TvVideo(val title: String, val uri: String)

class WebOsRemote(context: Context, private val host: String) {
    interface Listener {
        fun onStatus(message: String)
        fun onPaired()
        fun onError(message: String)
        fun onVideosFound(videos: List<TvVideo>)
    }

    private val prefs = context.getSharedPreferences("webos_remote", Context.MODE_PRIVATE)
    private val clientKey get() = prefs.getString("client_key_$host", "") ?: ""
    private val trustAll = object : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
        override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
    }
    private val sslContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustAll), java.security.SecureRandom())
    }
    private val http = OkHttpClient.Builder().sslSocketFactory(sslContext.socketFactory, trustAll)
        .hostnameVerifier(HostnameVerifier { _, _ -> true })
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()

    private var socket: WebSocket? = null
    private var pointer: WebSocket? = null
    private var listener: Listener? = null
    private var requestId = 0
    private var secure = false
    private var paired = false
    private var pointerRequested = false
    private var pointerReady = false
    private var pendingDeviceRequestId: String? = null
    private var pendingMediaLaunchRequestId: String? = null
    private var pendingLaunchPointsRequestId: String? = null
    private var pendingLegacyLaunchRequestId: String? = null
    private var pendingVideoRequestId: String? = null
    private var pendingLoadRequestId: String? = null
    private var pendingPlayRequestId: String? = null
    private var selectedVideoUri: String? = null
    private var activeMediaId: String? = null
    private var muted = false

    fun connect(listener: Listener) {
        this.listener = listener
        paired = false
        pointerRequested = false
        openControl(false)
    }

    private fun openControl(tls: Boolean) {
        secure = tls
        val port = if (tls) 3001 else 3000
        listener?.onStatus("TV yerel bağlantısı deneniyor ($port)…")
        socket = http.newWebSocket(
            Request.Builder().url((if (tls) "wss" else "ws") + "://$host:$port").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    listener?.onStatus("TV bağlantısı açıldı; izin kontrol ediliyor…")
                    register(webSocket)
                }
                override fun onMessage(webSocket: WebSocket, text: String) = handleMessage(webSocket, text)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!tls && !paired) openControl(true)
                    else listener?.onError("TV bağlantı hatası: " + (t.message ?: t.javaClass.simpleName))
                }
            })
    }

    private fun register(ws: WebSocket) {
        val permissions = JSONArray(listOf(
            "CONTROL_MOUSE_AND_KEYBOARD", "CONTROL_AUDIO", "CONTROL_POWER",
            "READ_INSTALLED_APPS", "LAUNCH", "mediaindexer.operation", "media.operation"
        ))
        val manifest = JSONObject().put("manifestVersion", 1).put("appVersion", "1.1")
            .put("signed", JSONObject().put("created", "20140509")
                .put("appId", "com.ahmet.tvkumanda").put("vendorId", "Ahmet"))
            .put("permissions", permissions)
        val payload = JSONObject().put("pairingType", "PROMPT").put("manifest", manifest)
        if (clientKey.isNotBlank()) payload.put("client-key", clientKey)
        ws.send(JSONObject().put("type", "register").put("id", nextId()).put("payload", payload).toString())
    }

    private fun handleMessage(ws: WebSocket, raw: String) {
        try {
            val j = JSONObject(raw)
            val type = j.optString("type")
            val id = j.optString("id")
            val p = j.optJSONObject("payload") ?: JSONObject()

            if (type == "registered" || (type == "response" && p.has("client-key"))) {
                p.optString("client-key").takeIf { it.isNotBlank() }
                    ?.let { prefs.edit().putString("client_key_$host", it).apply() }
                paired = true
                listener?.onPaired()
                listener?.onStatus("TV eşleştirildi; kumanda kanalı hazırlanıyor…")
                requestPointer()
                return
            }

            if ((type == "response" || type == "error") && id == pendingMediaLaunchRequestId) {
                pendingMediaLaunchRequestId = null
                if (type == "response" && p.optBoolean("returnValue", false)) {
                    listener?.onStatus("Medya oynatıcı açıldı; Babam Köy klasörüne giriliyor…")
                    val handler = android.os.Handler(android.os.Looper.getMainLooper())
                    // Kullanıcının TV'de doğruladığı gerçek kumanda sırası:
                    // Elements 25A2: SAĞ, ENTER (media son)
                    // media son: SAĞ x5, AŞAĞI, ENTER (usb)
                    // usb: SAĞ, ENTER (Babam Köy)
                    // Babam Köy: SAĞ, ENTER (ilk video)
                    val commands = listOf(
                        "RIGHT" to 700L,
                        "ENTER" to 2200L,
                        "RIGHT" to 350L, "RIGHT" to 350L, "RIGHT" to 350L,
                        "RIGHT" to 350L, "RIGHT" to 350L,
                        "DOWN" to 500L,
                        "ENTER" to 2200L,
                        "RIGHT" to 500L,
                        "ENTER" to 2200L,
                        "RIGHT" to 500L,
                        "ENTER" to 1800L
                    )
                    var delay = 4000L
                    commands.forEachIndexed { index, command ->
                        handler.postDelayed({
                            if (pointerReady) {
                                key(command.first)
                                listener?.onStatus("USB klasör gezinme: ${index + 1}/${commands.size} ${command.first} gönderildi.")
                            } else {
                                listener?.onError("TV tuş kanalı hazır değil; klasör gezinme durduruldu.")
                            }
                        }, delay)
                        delay += command.second
                    }
                    handler.postDelayed({
                        listener?.onStatus("Babam Köy klasöründeki ilk video için oynatma komutu gönderildi.")
                    }, delay)
                } else {
                    listener?.onError("Bulunan medya uygulaması açılamadı: " + errorText(p))
                }
                return
            }

            if ((type == "response" || type == "error") && id == pendingLegacyLaunchRequestId) {
                pendingLegacyLaunchRequestId = null
                if (type == "response" && p.optBoolean("returnValue", false))
                    listener?.onStatus("TV alternatif başlatma komutunu kabul etti. Medya uygulamasını kontrol edin.")
                else listener?.onError("TV medya uygulamasını başlatmayı reddetti: " + errorText(p))
                return
            }

            if (type == "response" && id == pendingLaunchPointsRequestId) {
                pendingLaunchPointsRequestId = null
                val points = p.optJSONArray("launchPoints") ?: JSONArray()
                val entries = mutableListOf<Pair<String, String>>()
                for (i in 0 until points.length()) {
                    val item = points.optJSONObject(i) ?: continue
                    val appId = item.optString("id")
                    val title = item.optString("title")
                    if (appId.isNotBlank()) entries.add(title.ifBlank { appId } to appId)
                }
                val candidate = entries
                    .filter { (title, _) ->
                        val t = title.lowercase()
                        listOf("media", "video", "photo", "player", "usb", "medya", "foto", "galeri").any { t.contains(it) }
                    }
                    .sortedBy { (title, _) ->
                        val t = title.lowercase()
                        when {
                            t.contains("media player") || t.contains("medya oynat") -> 0
                            t.contains("video") -> 1
                            t.contains("photo") || t.contains("foto") -> 2
                            t.contains("media") || t.contains("medya") -> 3
                            else -> 4
                        }
                    }.firstOrNull()
                if (candidate != null) {
                    listener?.onStatus("TV'de '${candidate.first}' uygulaması bulundu. Gerçek uygulama kimliğiyle açılıyor…")
                    launchMediaApp(candidate.second)
                } else {
                    val list = entries.take(18).joinToString(" | ") { "${it.first} (${it.second})" }
                    listener?.onError("TV uygulama listesini verdi ancak medya oynatıcı adı bulunamadı. TV'nin bildirdiği uygulamalar: " + list.ifBlank { "Liste boş." })
                }
                return
            }

            if ((type == "response" || type == "error") && id == pendingDeviceRequestId) {
                pendingDeviceRequestId = null
                if (type == "error" || !p.optBoolean("returnValue", false)) {
                    listener?.onStatus("TV USB listesini vermedi; medya oynatıcı alternatif yolla açılıyor…")
                    discoverMediaPlayer()
                    return
                }
                val devices = findDeviceNames(p)
                val targetDisk = devices.firstOrNull { normalizeFolderName(it) == "elements 25a2" }
                if (targetDisk == null) {
                    listener?.onStatus("Elements 25A2 USB adı doğrulanamadı; medya oynatıcı alternatif yolla açılıyor…")
                    discoverMediaPlayer()
                    return
                }
                listener?.onStatus("Elements 25A2 doğrulandı; hedef klasör aranıyor…")
                requestVideoList()
                return
            }

            if (type == "response" && id == pendingVideoRequestId) {
                pendingVideoRequestId = null
                if (!p.optBoolean("returnValue", false)) {
                    listener?.onError("TV USB video listesini vermedi: " + errorText(p))
                    return
                }
                val all = mutableListOf<TvVideo>()
                collectVideoObjects(p, all)
                val unique = all.distinctBy { it.uri }
                // Medya indeksindeki tam yol alanları her TV yazılımında aynı gelmeyebilir.
                // Üstte görünen klasör adı bazı ekranlarda GERİ/ebeveyn klasörüdür;
                // bu yüzden "media son -> usb -> babam köy" sırasını zorunlu tutma.
                // Yalnızca kaydın kendi yolu/adı içinde Babam Köy klasörünü ara.
                fun normalizePath(value: String): String = normalizeFolderName(android.net.Uri.decode(value))
                val targetFileName = normalizePath("Akkuş çavdar köyü mahallesi Hıdırellez programı.mp4")
                val targetVideo = unique.firstOrNull { video ->
                    val title = normalizePath(video.title.ifBlank { video.uri.substringAfterLast('/') })
                    val uriName = normalizePath(video.uri.substringAfterLast('/'))
                    title == targetFileName || uriName == targetFileName
                }
                if (targetVideo == null) {
                    val sample = unique.take(8).joinToString(" | ") { it.title + " [" + it.uri + "]" }
                    listener?.onError(
                        "TV video listesini verdi ancak hedef dosya bulunamadı: Akkuş çavdar köyü mahallesi Hıdırellez programı.mp4. " +
                            "Toplam kayıt: ${unique.size}. Örnekler: ${sample.ifBlank { "TV boş liste döndürdü." }}"
                    )
                } else {
                    listener?.onStatus("Hedef video bulundu; oynatılıyor: ${targetVideo.title}")
                    playVideo(targetVideo)
                }
                return
            }

            if (type == "response" && id == pendingLoadRequestId) {
                pendingLoadRequestId = null
                if (!p.optBoolean("returnValue", false)) {
                    listener?.onError("TV videoyu yükleyemedi: " + errorText(p))
                    return
                }
                val mediaId = p.optString("mediaId")
                if (mediaId.isBlank()) {
                    listener?.onError("TV video yükleme yanıtı verdi fakat mediaId göndermedi: " + p)
                    return
                }
                activeMediaId = mediaId
                val playId = nextId()
                pendingPlayRequestId = playId
                ws.send(JSONObject().put("type", "request").put("id", playId)
                    .put("uri", "ssap://com.webos.media/play")
                    .put("payload", JSONObject().put("mediaId", mediaId)).toString())
                listener?.onStatus("Video TV'ye yüklendi; oynatma başlatılıyor…")
                return
            }

            if (type == "response" && id == pendingPlayRequestId) {
                pendingPlayRequestId = null
                if (p.optBoolean("returnValue", false))
                    listener?.onStatus("Video oynatma komutu TV tarafından kabul edildi.")
                else listener?.onError("TV oynatmayı başlatamadı: " + errorText(p))
                return
            }

            if (type == "response" && p.optBoolean("returnValue", false)) {
                val path = p.optString("socketPath")
                if (path.isNotBlank()) openPointer(path)
            } else if (type == "prompt") {
                listener?.onStatus("TV ekranındaki bağlantı iznini fiziksel kumandayla onaylayın.")
            } else if (type == "error") {
                listener?.onError("TV yanıtı: " + j.optString("error", j.optString("errorText", raw)) + " | " + p)
            }
        } catch (e: Exception) {
            listener?.onError("TV yanıtı okunamadı: " + e.message)
        }
    }

    private fun errorText(p: JSONObject): String =
        p.optString("errorText").ifBlank { p.optString("error", p.toString()) }

    private fun normalizeFolderName(value: String): String =
        value.lowercase().replace('ı', 'i').replace('İ', 'i')
            .replace('ö', 'o').replace('ü', 'u').replace('ş', 's')
            .replace('ğ', 'g').replace('ç', 'c')
            .replace("%20", " ").replace('_', ' ').replace('-', ' ').trim()

    private fun findDeviceNames(root: JSONObject): List<String> {
        val found = linkedSetOf<String>()
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> {
                    val name = value.optString("name")
                    val uri = value.optString("uri")
                    if (name.isNotBlank() && (uri.startsWith("msc") || name.contains("Elements", true) || name.contains("USB", true)))
                        found.add(name)
                    val keys = value.keys()
                    while (keys.hasNext()) walk(value.opt(keys.next()))
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
            }
        }
        walk(root)
        return found.toList()
    }

    private fun collectVideoObjects(root: JSONObject, out: MutableList<TvVideo>) {
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> {
                    val uri = value.optString("file_path").ifBlank {
                        value.optString("uri")
                    }
                    val title = value.optString("title").ifBlank {
                        value.optString("file_name").ifBlank { uri.substringAfterLast('/') }
                    }
                    if (uri.isNotBlank() && (uri.startsWith("msc://") || uri.startsWith("file://")))
                        out.add(TvVideo(title, uri))
                    val keys = value.keys()
                    while (keys.hasNext()) walk(value.opt(keys.next()))
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
            }
        }
        walk(root)
    }

    private fun requestPointer() {
        if (pointerRequested) return
        pointerRequested = true
        socket?.send(JSONObject().put("type", "request").put("id", nextId())
            .put("uri", "ssap://com.webos.service.networkinput/getPointerInputSocket").toString())
    }

    private fun openPointer(path: String) {
        val url = when {
            path.startsWith("ws://") || path.startsWith("wss://") -> path
            path.startsWith("/") -> (if (secure) "wss://" else "ws://") + host +
                ":" + (if (secure) 3001 else 3000) + path
            else -> return
        }
        pointer = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                pointerReady = true
                listener?.onStatus("TV kumandası hazır. Tuşları deneyebilirsiniz.")
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener?.onError("Tuş kanalı açılamadı: " + t.message)
            }
        })
    }

    fun key(name: String) {
        val ws = pointer
        if (ws == null || !pointerReady) {
            listener?.onError("TV tuş kanalı henüz hazır değil.")
            return
        }
        ws.send("type:button\nname:$name\n\n")
    }

    // Kanal numarasını TV'ye rakam rakam gönder; sonrasında OK ile onayla.
    fun tuneChannel(channelNumber: String) {
        if (channelNumber.isBlank() || channelNumber.any { !it.isDigit() }) {
            listener?.onError("Geçersiz kanal numarası.")
            return
        }
        if (pointer == null || !pointerReady) {
            listener?.onError("Önce Wi-Fi ile TV bağlantısını tamamlayın.")
            return
        }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        channelNumber.forEachIndexed { index, digit ->
            handler.postDelayed({ key(digit.toString()) }, index * 250L)
        }
        handler.postDelayed({ key("ENTER") }, channelNumber.length * 250L + 300L)
        listener?.onStatus("$channelNumber numaralı kanal seçiliyor…")
    }

    // Tek buton için eski çalışan doğrudan medya oynatıcı akışı:
    // medya uygulamasını bul, aç; launch yanıtından sonra iki ENTER gönder.
    // Medya indeks taraması ve dosya URI'siyle yükleme bu butonda kullanılmaz.
    fun openBabamKoyDirect() {
        if (socket == null || !paired) {
            listener?.onError("Önce Wi-Fi ile TV bağlantısını tamamlayın.")
            return
        }
        listener?.onStatus("TV medya oynatıcısı bulunuyor…")
        discoverMediaPlayer()
    }

    fun scanBabamKoyFolder() {
        val ws = socket
        if (ws == null || !paired) {
            listener?.onError("Önce Wi-Fi ile TV bağlantısını tamamlayın.")
            return
        }
        val id = nextId()
        pendingDeviceRequestId = id
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.service.mediaindexer/getDeviceList")
            .put("payload", JSONObject().put("subscribe", false)).toString())
        listener?.onStatus("TV'den harici disk bilgileri isteniyor…")
    }

    // Uygulama kimliğini tahmin etmek yerine doğrudan Sunny TV'nin bildirdiği
    // launch point listesinden medya/video oynatıcıyı bul.
    private fun discoverMediaPlayer() {
        val ws = socket ?: run {
            listener?.onError("TV bağlantısı yok.")
            return
        }
        val id = nextId()
        pendingLaunchPointsRequestId = id
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.applicationManager/listLaunchPoints")
            .put("payload", JSONObject().put("subscribe", false)).toString())
    }

    private fun launchMediaApp(appId: String) {
        val ws = socket ?: return
        val id = nextId()
        pendingMediaLaunchRequestId = id
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.applicationManager/launch")
            .put("payload", JSONObject().put("id", appId)).toString())
    }

    private fun requestVideoList() {
        val ws = socket ?: return
        val id = nextId()
        pendingVideoRequestId = id
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.service.mediaindexer/getVideoList")
            .put("payload", JSONObject().put("subscribe", false).put("count", 1000)).toString())
    }

    fun playVideo(video: TvVideo) {
        val ws = socket
        if (ws == null || !paired) {
            listener?.onError("TV bağlantısı yok.")
            return
        }
        selectedVideoUri = video.uri
        val id = nextId()
        pendingLoadRequestId = id
        val payload = JSONObject()
            .put("uri", video.uri)
            .put("type", "media")
            .put("payload", JSONObject().put("option",
                JSONObject().put("appId", "com.ahmet.tvkumanda").put("windowId", "")))
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.media/load")
            .put("payload", payload).toString())
        listener?.onStatus("TV'ye video yükleme isteği gönderildi: ${video.title}")
    }

    fun setMediaPlaying(playing: Boolean) = request(if (playing) "ssap://media.controls/play" else "ssap://media.controls/pause")

    fun volumeUp() = request("ssap://audio/volumeUp")
    fun volumeDown() = request("ssap://audio/volumeDown")
    fun mute() {
        muted = !muted
        request("ssap://audio/setMute", JSONObject().put("mute", muted))
    }
    fun powerOff() = request("ssap://system/turnOff")

    private fun request(uri: String) = request(uri, null)

    private fun request(uri: String, payload: JSONObject?) {
        val message = JSONObject().put("type", "request").put("id", nextId()).put("uri", uri)
        if (payload != null) message.put("payload", payload)
        socket?.send(message.toString()) ?: listener?.onError("TV bağlantısı yok.")
    }

    private fun nextId() = "ahmet-${++requestId}"

    fun disconnect() {
        pointer?.close(1000, "disconnect")
        socket?.close(1000, "disconnect")
        pointer = null
        socket = null
        pointerReady = false
        activeMediaId = null
    }
}
