package app.macndroid.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/** Keeps one encrypted connection to the paired Mac alive, reconnecting with backoff. */
object Link {
    /**
     * [AwaitingApproval]: another phone is paired with the computer, so it (or the computer) must allow this one.
     * [Denied]: it wasn't allowed; scanning the code again starts over.
     */
    enum class Status { Unpaired, Searching, Connecting, Connected, AuthFailed, AwaitingApproval, Denied }

    /** While [Status.AwaitingApproval]: the paired phone that can allow this one (or the computer can). */
    private val _approvalBy = MutableStateFlow<String?>(null)
    val approvalBy: StateFlow<String?> = _approvalBy

    private const val TAG = "Link"
    private const val MAX_FRAME = 8 * 1024 * 1024

    private val _status = MutableStateFlow(Status.Unpaired)
    val status: StateFlow<Status> = _status

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Called on the IO thread for every decrypted message, in order. */
    var onMessage: (JSONObject) -> Unit = {}
    var onConnected: () -> Unit = {}
    var onDisconnected: () -> Unit = {}

    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val writeLock = Mutex()
    @Volatile private var socket: Socket? = null
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var cipher: SessionCipher? = null
    /** When the computer last sent anything, to tell a working connection from one that died quietly. */
    @Volatile private var lastHeard = 0L

    val isConnected get() = _status.value == Status.Connected

    /** Features this app understands beyond the basics (PROTOCOL.md, v0.14.5 additions). */
    const val FILES2 = "files2"
    /** The computer does Play on phone / Play on computer when the phone asks. */
    const val PLAY_ON = "play_on"
    /** Pause, resume and stop a transfer from either end (`file_pause`, `file_resume`, `file_cancel`). */
    const val FILE_CTL = "file_ctl"
    private val CAPS = listOf(FILES2, FILE_CTL)

    /** What the connected computer announced in `welcome` (empty for computers before 0.14.5). */
    @Volatile var computerCaps: Set<String> = emptySet()
        private set

    /**
     * Unpaired on this phone: tell the computer (0.14.5+ forgets it too and shows its pairing code), then stop.
     * Waits up to a second for the message to go out.
     */
    fun unpair() {
        scope.launch {
            if (isConnected) withTimeoutOrNull(1000) { send(JSONObject().put("t", "unpair")) }
            stop()
        }
    }

    fun start(ctx: Context) {
        if (job?.isActive == true) { kick(); return }
        val app = ctx.applicationContext
        job = scope.launch { runLoop(app) }
    }

    fun stop() {
        job?.cancel()
        job = null
        closeSocket()
        _status.value = if (Prefs.pairing.value == null) Status.Unpaired else Status.Searching
    }

    /** Retry immediately (network changed, user tapped reconnect, …). */
    fun kick() { wake.trySend(Unit) }

    fun post(msg: JSONObject) { scope.launch { send(msg) } }

    /**
     * Make sure the computer is still there: ping it, and if nothing comes back within a few seconds, drop the
     * connection so it reconnects straight away. Phones that pause apps in the background (OnePlus, OPPO, vivo,
     * Xiaomi) can leave a connection that looks open but no longer delivers anything; without this, what was
     * sent would only arrive once the app is opened again. [onOk] runs once the computer has answered.
     */
    fun confirm(onOk: () -> Unit) {
        val since = System.currentTimeMillis()
        scope.launch {
            if (!send(JSONObject().put("t", "ping"))) { kick(); return@launch }
            val answered = withTimeoutOrNull(4_000) { while (lastHeard < since) delay(100); true } == true
            if (answered) onOk() else { Log.w(TAG, "no answer from the computer: reconnecting"); closeSocket(); kick() }
        }
    }

    suspend fun send(msg: JSONObject): Boolean {
        if (!Pause.allowsOut(msg.optString("t"))) return false   // sharing is paused
        val c = cipher ?: return false
        val o = out ?: return false
        return writeLock.withLock {
            try {
                writeFrame(o, c.seal(msg.toString().toByteArray()))
                true
            } catch (e: IOException) {
                Log.w(TAG, "send failed", e); closeSocket(); false
            }
        }
    }

    private suspend fun runLoop(ctx: Context) {
        var backoff = 1000L
        while (scope.isActive) {
            val pairing = Prefs.pairing.value
            if (pairing == null) { _status.value = Status.Unpaired; wake.receive(); continue }
            if (_status.value == Status.Denied) { wake.receive(); _status.value = Status.Searching; continue }
            if (_status.value != Status.AuthFailed) _status.value = Status.Searching

            val sock = connect(ctx, pairing)
            Log.i(TAG, "connect to ${pairing.hosts} → ${sock?.inetAddress}")
            if (sock == null) LocalNetworkBlocked.check(ctx)
            if (sock != null) {
                _status.value = Status.Connecting
                when (session(ctx, sock, pairing)) {
                    Outcome.AuthFailed -> _status.value = Status.AuthFailed
                    Outcome.Denied -> { _status.value = Status.Denied; continue }
                    Outcome.Ended -> backoff = 1000L
                    Outcome.Failed -> {}
                }
            }
            if (_status.value == Status.Connected || _status.value == Status.Connecting) _status.value = Status.Searching
            // Wait for backoff or an explicit wake-up, whichever comes first.
            withTimeoutOrNull(backoff) { wake.receive() }
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    private suspend fun connect(ctx: Context, p: Pairing): Socket? {
        for (host in p.hosts) tryConnect(host, p.port, 2500)?.let { return it }
        val found = Discovery.find(ctx, p.macId) ?: return null
        return tryConnect(found.first, found.second, 4000)?.also {
            Prefs.updateEndpoint(found.first, found.second)
        }
    }

    private fun tryConnect(host: String, port: Int, timeout: Int): Socket? = try {
        Socket().apply {
            tcpNoDelay = true
            keepAlive = true
            connect(InetSocketAddress(host, port), timeout)
            soTimeout = 15_000
        }
    } catch (e: IOException) {
        null
    }

    private enum class Outcome { Ended, Failed, AuthFailed, Denied }

    private suspend fun session(ctx: Context, sock: Socket, p: Pairing): Outcome {
        socket = sock
        val input = DataInputStream(sock.getInputStream().buffered(64 * 1024))
        val output = DataOutputStream(sock.getOutputStream().buffered(64 * 1024))
        var welcomed = false
        try {
            // 1. Plaintext hello exchange.
            // v2: which key this phone holds, and a one-time key for forward secrecy. Older computers ignore both.
            val phoneNonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val eph = Ephemeral()
            writeFrame(output, JSONObject()
                .put("t", "hello").put("v", 2).put("phoneId", Prefs.phoneId)
                .put("nonce", Base64.encodeToString(phoneNonce, Base64.NO_WRAP))
                .put("use", p.keyKind)
                .put("eph", Base64.encodeToString(eph.publicX963, Base64.NO_WRAP))
                .toString().toByteArray())
            val hello = JSONObject(String(readFrame(input)))
            if (hello.optString("t") != "hello" || hello.optString("macId") != p.macId) return Outcome.Failed
            val macNonce = Base64.decode(hello.getString("nonce"), Base64.DEFAULT)
            Prefs.updateComputerOs(hello.optString("os").ifEmpty { "mac" })
            val macEph = hello.optString("eph").takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.DEFAULT) }
            val c = if (macEph != null) SessionCipher(p.key, phoneNonce, macNonce, eph.publicX963, macEph, eph.shared(macEph))
                    else SessionCipher(p.key, phoneNonce, macNonce)

            // 2. Encrypted device info. A wrong key makes the Mac hang up before "welcome".
            writeFrame(output, c.seal(JSONObject()
                .put("t", "device")
                .put("name", deviceName(ctx))
                .put("model", "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}")
                .put("os", "Android ${Build.VERSION.RELEASE}")
                // The app's build number and features: newer computers offer what this version supports.
                .put("app", appVersion(ctx))
                .put("caps", org.json.JSONArray(CAPS))
                .toString().toByteArray()))
            var welcome = JSONObject(String(c.open(readFrame(input))))
            if (welcome.optString("t") == "approval") {
                // Another phone is paired: wait (up to two minutes) for it or the computer to allow this one.
                _approvalBy.value = welcome.optString("by").ifBlank { "your other phone" }
                _status.value = Status.AwaitingApproval
                sock.soTimeout = 140_000
                try { welcome = JSONObject(String(c.open(readFrame(input)))) } finally { _approvalBy.value = null }
            }
            if (welcome.optString("t") == "denied") return Outcome.Denied
            if (welcome.optString("t") != "welcome") return Outcome.Failed
            welcomed = true
            // Paired with the QR code: from now on this phone uses its own key, and the code stops working.
            val newKey = welcome.optString("deviceKey").takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.DEFAULT) }
            if (newKey != null && newKey.size == 32) Prefs.saveDeviceKey(newKey)
            welcome.optString("name").takeIf { it.isNotBlank() }?.let { Prefs.updateMacName(it) }
            computerCaps = welcome.optJSONArray("caps")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
                ?: emptySet()
            Prefs.updateEndpoint(sock.inetAddress.hostAddress ?: "", sock.port)

            cipher = c
            out = output
            sock.soTimeout = 60_000   // both sides ping every 20 s
            _status.value = Status.Connected
            if (newKey != null) send(JSONObject().put("t", "key_saved"))
            onConnected()
            val pinger = scope.launch {
                while (isActive) { delay(20_000); send(JSONObject().put("t", "ping")) }
            }
            try {
                while (true) {
                    val msg = JSONObject(String(c.open(readFrame(input))))
                    lastHeard = System.currentTimeMillis()
                    when (msg.optString("t")) {
                        "ping" -> post(JSONObject().put("t", "pong"))
                        "pong" -> {}
                        else -> runCatching { onMessage(msg) }.onFailure { Log.e(TAG, "handler", it) }
                    }
                }
            } finally {
                pinger.cancel()
            }
        } catch (e: EOFException) {
            Log.i(TAG, "session EOF (welcomed=$welcomed)")
            // Hung up while waiting for approval: nobody allowed it in time.
            if (!welcomed && _status.value == Status.AwaitingApproval) return Outcome.Denied
            return if (welcomed) Outcome.Ended else Outcome.AuthFailed
        } catch (e: Exception) {
            Log.i(TAG, "session ended: $e")
            if (!welcomed && _status.value == Status.AwaitingApproval) return Outcome.Denied
            return if (welcomed) Outcome.Ended else Outcome.Failed
        } finally {
            val wasConnected = cipher != null
            closeSocket()
            if (wasConnected) onDisconnected()
        }
    }

    private fun closeSocket() {
        cipher = null
        out = null
        runCatching { socket?.close() }
        socket = null
    }

    private fun writeFrame(o: DataOutputStream, payload: ByteArray) {
        synchronized(o) {
            o.writeInt(payload.size)
            o.write(payload)
            o.flush()
        }
    }

    private fun readFrame(i: DataInputStream): ByteArray {
        val len = i.readInt()
        if (len < 0 || len > MAX_FRAME) throw IOException("bad frame length $len")
        return ByteArray(len).also { i.readFully(it) }
    }

    fun deviceName(ctx: Context): String =
        Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    private fun appVersion(ctx: Context): Long = runCatching {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(0L)
}

/** Android 17+ can block the app from the local network. Then nothing connects, so say so (at most hourly). */
internal object LocalNetworkBlocked {
    private const val NOTIF = 44
    @Volatile private var last = 0L

    fun check(ctx: Context) {
        if (app.macndroid.ui.LocalNetwork.allowed(ctx)) return
        val now = System.currentTimeMillis()
        if (now - last < 3_600_000) return
        last = now
        Log.w("Link", "local network access is blocked")
        val open = android.content.Intent(ctx, app.macndroid.ui.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = android.app.PendingIntent.getActivity(ctx, NOTIF, open, android.app.PendingIntent.FLAG_IMMUTABLE)
        val n = androidx.core.app.NotificationCompat.Builder(ctx, app.macndroid.MacNDroidApp.CH_MIRROR)
            .setSmallIcon(app.macndroid.R.drawable.ic_stat_logo)
            .setContentTitle("Can't reach ${Computer.your}")
            .setContentText("Allow Mac n Droid to use your local network")
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(
                "Android is blocking Mac n Droid from your Wi-Fi network. Tap here, then Allow."))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(android.app.NotificationManager::class.java).notify(NOTIF, n) }
    }

}
