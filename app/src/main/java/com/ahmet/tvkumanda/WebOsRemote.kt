package com.ahmet.tvkumanda

import android.content.Context
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

class WebOsRemote(context: Context, private val host: String) {
    interface Listener { fun onStatus(message: String); fun onPaired(); fun onError(message: String) }
    private val prefs = context.getSharedPreferences("webos_remote", Context.MODE_PRIVATE)
    private val clientKey get() = prefs.getString("client_key_$host", "") ?: ""
    private val trustAll = object : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
        override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {}
    }
    private val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), java.security.SecureRandom()) }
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
    private var pendingAppsRequestId: String? = null
    private var pendingLaunchRequestId: String? = null

    fun connect(listener: Listener) { this.listener = listener; paired = false; pointerRequested = false; openControl(false) }
    private fun openControl(tls: Boolean) {
        secure = tls
        val port = if (tls) 3001 else 3000
        listener?.onStatus("TV yerel bağlantısı deneniyor ($port)…")
        socket = http.newWebSocket(Request.Builder().url((if (tls) "wss" else "ws") + "://$host:$port").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { listener?.onStatus("TV bağlantısı açıldı; izin kontrol ediliyor…"); register(webSocket) }
                override fun onMessage(webSocket: WebSocket, text: String) { handleMessage(webSocket, text) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!tls && !paired) openControl(true) else listener?.onError("TV bağlantı hatası: " + (t.message ?: t.javaClass.simpleName))
                }
            })
    }
    private fun register(ws: WebSocket) {
        val permissions = org.json.JSONArray(listOf("CONTROL_MOUSE_AND_KEYBOARD","CONTROL_AUDIO","CONTROL_POWER","READ_INSTALLED_APPS","LAUNCH"))
        val manifest = JSONObject().put("manifestVersion",1).put("appVersion","1.0")
            .put("signed",JSONObject().put("created","20140509").put("appId","com.ahmet.tvkumanda").put("vendorId","Ahmet"))
            .put("permissions",permissions)
        val payload = JSONObject().put("pairingType","PROMPT").put("manifest",manifest)
        if (clientKey.isNotBlank()) payload.put("client-key",clientKey)
        ws.send(JSONObject().put("type","register").put("id",nextId()).put("payload",payload).toString())
    }
    private fun handleMessage(ws: WebSocket, raw: String) {
        try {
            val j = JSONObject(raw)
            val type = j.optString("type")
            val p = j.optJSONObject("payload") ?: JSONObject()
            if (type == "registered" || (type == "response" && p.has("client-key"))) {
                p.optString("client-key").takeIf { it.isNotBlank() }?.let { prefs.edit().putString("client_key_$host",it).apply() }
                paired = true
                listener?.onPaired()
                listener?.onStatus("TV eşleştirildi; kumanda kanalı hazırlanıyor…")
                requestPointer()
            } else if (type == "response" && j.optString("id") == pendingAppsRequestId) {
                pendingAppsRequestId = null
                if (!p.optBoolean("returnValue", false)) {
                    listener?.onError("TV uygulama listesi alınamadı: " + p.optString("errorText", p.toString()))
                    return
                }
                val apps = p.optJSONArray("launchPoints")
                if (apps == null || apps.length() == 0) {
                    listener?.onError("TV uygulama listesi boş döndü. Yanıt: " + p.toString())
                    return
                }
                val candidates = (0 until apps.length()).mapNotNull { index ->
                    apps.optJSONObject(index)?.let { app ->
                        val id = app.optString("id")
                        val title = app.optString("title", id)
                        if (id.isNotBlank()) Pair(id, title) else null
                    }
                }
                val mediaApp = candidates.firstOrNull { (id, title) ->
                    val value = (id + " " + title).lowercase()
                    listOf("media", "video", "photo", "gallery", "player").any { value.contains(it) }
                }
                if (mediaApp == null) {
                    val summary = candidates.joinToString(" | ") { (id, title) -> "$title [$id]" }
                    listener?.onStatus("Medya uygulaması otomatik ayırt edilemedi. TV uygulamaları: $summary")
                } else {
                    launchMediaApp(mediaApp.first, mediaApp.second)
                }
            } else if (type == "response" && j.optString("id") == pendingLaunchRequestId) {
                pendingLaunchRequestId = null
                if (p.optBoolean("returnValue", false)) listener?.onStatus("TV medya uygulaması açıldı: " + p.optString("appId"))
                else listener?.onError("TV uygulamayı başlatamadı: " + p.optString("errorText", p.toString()))
            } else if (type == "response" && p.optBoolean("returnValue",false)) {
                val path = p.optString("socketPath")
                if (path.isNotBlank()) openPointer(path)
            } else if (type == "prompt") listener?.onStatus("TV ekranındaki bağlantı iznini fiziksel kumandayla onaylayın.")
            else if (type == "error") listener?.onError("TV yanıtı: " + j.optString("error", j.optString("errorText", raw)) + " | " + p.toString())
        } catch (e: Exception) { listener?.onError("TV yanıtı okunamadı: " + e.message) }
    }
    private fun requestPointer() {
        if (pointerRequested) return
        pointerRequested = true
        socket?.send(JSONObject().put("type","request").put("id",nextId()).put("uri","ssap://com.webos.service.networkinput/getPointerInputSocket").toString())
    }
    private fun openPointer(path: String) {
        val url = when {
            path.startsWith("ws://") || path.startsWith("wss://") -> path
            path.startsWith("/") -> (if (secure) "wss://" else "ws://") + host + ":" + (if (secure) 3001 else 3000) + path
            else -> return
        }
        pointer = http.newWebSocket(Request.Builder().url(url).build(),object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket,response: Response) { pointerReady = true; listener?.onStatus("TV kumandası hazır. Tuşları deneyebilirsiniz.") }
            override fun onFailure(webSocket: WebSocket,t: Throwable,response: Response?) { listener?.onError("Tuş kanalı açılamadı: " + t.message) }
        })
    }
    fun key(name: String) {
        val ws = pointer
        if (ws == null || !pointerReady) { listener?.onError("TV tuş kanalı henüz hazır değil."); return }
        ws.send("type:button\nname:$name\n\n")
    }
    fun volumeUp() = request("ssap://audio/volumeUp")
    fun volumeDown() = request("ssap://audio/volumeDown")
    fun mute() = request("ssap://audio/toggleMute")
    fun powerOff() = request("ssap://system/turnOff")
    fun openMediaPlayer() {
        val ws = socket
        if (ws == null || !paired) {
            listener?.onError("Önce TV bağlantısını tamamlayın.")
            return
        }
        val id = nextId()
        pendingAppsRequestId = id
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.applicationManager/listLaunchPoints").toString())
        listener?.onStatus("TV'de yüklü uygulamalar taranıyor; medya oynatıcısı aranıyor…")
    }
    private fun launchMediaApp(appId: String, title: String) {
        val ws = socket ?: return
        val id = nextId()
        pendingLaunchRequestId = id
        val payload = JSONObject().put("id", appId)
        ws.send(JSONObject().put("type", "request").put("id", id)
            .put("uri", "ssap://com.webos.applicationManager/launch")
            .put("payload", payload).toString())
        listener?.onStatus("Bulunan medya uygulaması açılıyor: $title ($appId)")
    }
    private fun request(uri: String) { socket?.send(JSONObject().put("type","request").put("id",nextId()).put("uri",uri).toString()) ?: listener?.onError("TV bağlantısı yok.") }
    private fun nextId() = "ahmet-${++requestId}"
    fun disconnect() { pointer?.close(1000,"disconnect"); socket?.close(1000,"disconnect"); pointer=null; socket=null; pointerReady=false }
}
