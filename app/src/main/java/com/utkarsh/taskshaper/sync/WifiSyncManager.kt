package com.utkarsh.taskshaper.sync

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.utkarsh.taskshaper.MainActivity
import com.utkarsh.taskshaper.R
import com.utkarsh.taskshaper.TaskShaperApp
import com.utkarsh.taskshaper.data.local.AppDatabase
import com.utkarsh.taskshaper.data.local.SyncPeerEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

data class DiscoveredPeer(
    val nodeId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val port: Int,
    val schemaVersion: Int,
    val isPaired: Boolean,
    val discoveredAtMs: Long = System.currentTimeMillis()
)

data class PendingPairingSession(
    val sessionId: String,
    val isIncoming: Boolean,
    val peerId: String,
    val peerName: String,
    val platform: String,
    val host: String,
    val port: Int,
    val sasCode: String,
    val statusText: String
)

data class SyncRuntimeState(
    val isWifiConnected: Boolean = false,
    val connectionMode: String = "Offline",
    val localIps: List<String> = emptyList(),
    val isSyncing: Boolean = false,
    val lastStatusMessage: String = "Idle (waiting for Wi-Fi or Hotspot)",
    val localNodeId: String = "",
    val localDeviceName: String = "",
    val listenPort: Int = WifiSyncManager.DEFAULT_TCP_PORT,
    val discoveredPeers: List<DiscoveredPeer> = emptyList(),
    val pendingPairing: PendingPairingSession? = null,
    val lastConvergenceDigest: String? = null
)

/**
 * Wi-Fi Triggered Decentralized P2P Sync Manager.
 *
 * Battery Efficiency:
 * - Uses ConnectivityManager.NetworkCallback(TRANSPORT_WIFI) only.
 * - Opens sockets ONLY while Wi-Fi is connected and tears them down immediately when Wi-Fi disconnects.
 *
 * Security:
 * - Unknown devices discovered on Wi-Fi are NEVER auto-synced; they require explicit one-time user pairing
 *   authenticated by 2048-bit DH + 6-digit SAS verification code.
 * - Paired devices verify mutual possession of the 256-bit sharedSecret via HMAC-SHA256 + ephemeral DH
 *   and encrypt all database deltas with RFC 8439 ChaCha20-Poly1305 AEAD.
 * - Non-paired devices are rejected immediately at the protocol handshake.
 */
class WifiSyncManager(
    private val context: Context,
    private val database: AppDatabase
) {
    val syncEngine = SqliteSyncEngine(database)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val _state = MutableStateFlow(SyncRuntimeState())
    val state: StateFlow<SyncRuntimeState> = _state.asStateFlow()

    private val ignoredUnknownPeers = ConcurrentHashMap.newKeySet<String>()
    private val discoveredMap = ConcurrentHashMap<String, DiscoveredPeer>()
    private val activeAutoSyncCooldown = ConcurrentHashMap<String, Long>()
    private val unicastReplyCooldown = ConcurrentHashMap<String, Long>()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var apStateReceiver: BroadcastReceiver? = null
    private var tcpServerSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var serverJob: Job? = null
    private var udpJob: Job? = null
    private var beaconJob: Job? = null
    private var debounceMutationJob: Job? = null

    private var nsdManager: NsdManager? = null
    private var nsdRegListener: NsdManager.RegistrationListener? = null
    private var nsdDiscListener: NsdManager.DiscoveryListener? = null

    // Active pairing decision latch
    @Volatile
    private var pairingDecisionDeferred: CompletableDeferred<Boolean>? = null
    @Volatile
    private var activePairingSessionId: String? = null

    fun startLifecycleObserver() {
        try {
            val local = syncEngine.getLocalNodeInfo()
            val digest = syncEngine.computeCanonicalStateDigest()
            _state.update {
                it.copy(
                    localNodeId = local.nodeId,
                    localDeviceName = local.deviceName,
                    lastConvergenceDigest = digest
                )
            }

            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.i(TAG, "Wi-Fi client connected -> evaluating P2P sync transport")
                    refreshNetworkState()
                }

                override fun onLost(network: Network) {
                    Log.i(TAG, "Wi-Fi client lost -> re-evaluating LAN/Hotspot state")
                    refreshNetworkState()
                }
            }
            networkCallback = callback
            cm.registerNetworkCallback(request, callback)

            // Also observe Mobile Hotspot / Tethering state changes!
            val apFilter = IntentFilter().apply {
                addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
                addAction("android.net.conn.TETHER_STATE_CHANGED")
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    Log.i(TAG, "Hotspot/Tether state changed (${intent?.action}) -> evaluating P2P transport")
                    scope.launch {
                        // Small delay allows Android AP interface (ap0/wlan1/swlan0) to acquire IP
                        delay(800L)
                        refreshNetworkState()
                    }
                }
            }
            apStateReceiver = receiver
            ContextCompat.registerReceiver(context, receiver, apFilter, ContextCompat.RECEIVER_EXPORTED)

            refreshNetworkState()
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to start Wi-Fi/Hotspot sync observer", e)
        }
    }

    fun refreshNetworkState() {
        scope.launch {
            val wifiClient = isWifiClientConnected()
            val lanInfo = inspectLocalLanInterfaces()
            val hotspotActive = isHotspotApEnabled() || (!wifiClient && lanInfo.localIps.isNotEmpty())
            val isReachable = wifiClient || hotspotActive || lanInfo.localIps.isNotEmpty()

            val modeLabel = when {
                wifiClient && hotspotActive -> "Wi-Fi + Hotspot"
                hotspotActive -> "Hotspot Ready"
                wifiClient -> "Wi-Fi Ready"
                else -> "Offline"
            }

            if (isReachable) {
                val wasConnected = _state.value.isWifiConnected
                _state.update {
                    it.copy(
                        isWifiConnected = true,
                        connectionMode = modeLabel,
                        localIps = lanInfo.localIps,
                        lastStatusMessage = if (!wasConnected) {
                            "$modeLabel • Discovering peers..."
                        } else {
                            it.lastStatusMessage
                        }
                    )
                }
                if (!wasConnected || tcpServerSocket == null || tcpServerSocket?.isClosed == true) {
                    startTcpServer()
                    startUdpDiscoveryListener()
                    startNsdDiscoveryAndRegistration()
                }
                sendDiscoveryBurst()
                autoSyncKnownPeersOnWifi()
            } else {
                onWifiDisconnected()
            }
        }
    }

    private fun isWifiClientConnected(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val activeNet = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNet) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isHotspotApEnabled(): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return false
            val method = wm.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            (method.invoke(wm) as? Boolean) == true
        } catch (_: Throwable) {
            false
        }
    }

    private data class LanInterfaceInfo(
        val localIps: List<String>,
        val broadcastIps: List<String>
    )

    private fun inspectLocalLanInterfaces(): LanInterfaceInfo {
        val localIps = mutableSetOf<String>()
        val broadcasts = mutableSetOf<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return LanInterfaceInfo(emptyList(), emptyList())
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback || iface.isPointToPoint) continue
                val name = iface.name.lowercase()
                // Strictly skip cellular radio, VPN tunnel, and dummy interfaces
                if (name.startsWith("rmnet") ||
                    name.startsWith("ccmni") ||
                    name.startsWith("pdp") ||
                    name.startsWith("tun") ||
                    name.startsWith("ppp") ||
                    name.startsWith("dummy") ||
                    name.startsWith("v4-")
                ) {
                    continue
                }
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { localIps.add(it) }
                        ia.broadcast?.hostAddress?.let { broadcasts.add(it) }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Interface scan error: ${e.message}")
        }
        return LanInterfaceInfo(localIps.toList(), broadcasts.toList())
    }

    private fun onWifiDisconnected() {
        scope.launch {
            stopNetworkTransports()
            discoveredMap.clear()
            _state.update {
                it.copy(
                    isWifiConnected = false,
                    connectionMode = "Offline",
                    localIps = emptyList(),
                    discoveredPeers = emptyList(),
                    lastStatusMessage = "Offline (connect Wi-Fi or turn on Hotspot)"
                )
            }
        }
    }

    private fun stopNetworkTransports() {
        try { serverJob?.cancel() } catch (_: Throwable) {}
        try { udpJob?.cancel() } catch (_: Throwable) {}
        try { beaconJob?.cancel() } catch (_: Throwable) {}
        try { tcpServerSocket?.close() } catch (_: Throwable) {}
        try { udpSocket?.close() } catch (_: Throwable) {}
        tcpServerSocket = null
        udpSocket = null

        try {
            nsdRegListener?.let { nsdManager?.unregisterService(it) }
        } catch (_: Throwable) {}
        try {
            nsdDiscListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Throwable) {}
        nsdRegListener = null
        nsdDiscListener = null
    }

    /**
     * Called when local SQLite data mutates (task/reminder/habit/streak).
     * If on Wi-Fi and a paired peer with autoSyncEnabled is reachable, pushes incremental delta automatically.
     */
    fun onLocalDataChanged() {
        if (!_state.value.isWifiConnected) return
        debounceMutationJob?.cancel()
        debounceMutationJob = scope.launch {
            delay(1500L)
            val digest = syncEngine.computeCanonicalStateDigest()
            _state.update { it.copy(lastConvergenceDigest = digest) }
            autoSyncKnownPeersOnWifi(bypassCooldown = true)
        }
    }

    fun triggerManualDiscoveryAndSync() {
        scope.launch {
            refreshNetworkState()
            delay(300L)
            if (!_state.value.isWifiConnected) {
                _state.update { it.copy(lastStatusMessage = "Connect Wi-Fi or turn on Mobile Hotspot to sync") }
                return@launch
            }
            sendDiscoveryBurst()
            autoSyncKnownPeersOnWifi(bypassCooldown = true)
        }
    }

    // ── TCP Server ──

    private fun startTcpServer() {
        if (tcpServerSocket != null && tcpServerSocket?.isClosed == false) return
        serverJob?.cancel()
        serverJob = scope.launch {
            try {
                val ss = try {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(DEFAULT_TCP_PORT))
                    }
                } catch (_: Throwable) {
                    ServerSocket(0).apply { reuseAddress = true }
                }
                tcpServerSocket = ss
                _state.update { it.copy(listenPort = ss.localPort) }
                Log.i(TAG, "TCP Sync Server listening on port ${ss.localPort}")

                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    launch {
                        handleIncomingTcpClient(client)
                    }
                }
            } catch (e: Throwable) {
                if (isActive) Log.w(TAG, "TCP server stopped: ${e.message}")
            }
        }
    }

    private suspend fun handleIncomingTcpClient(socket: Socket) {
        socket.soTimeout = 30_000
        try {
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            val firstMsg = JSONObject(String(readFrame(input), Charsets.UTF_8))

            when (firstMsg.optString("type")) {
                "PAIR_INIT" -> handleIncomingPairing(socket, input, output, firstMsg)
                "SYNC_HELLO" -> handleIncomingSync(socket, input, output, firstMsg)
                else -> {
                    writeFrame(output, JSONObject().put("type", "ERROR").put("code", "UNKNOWN_TYPE").toString().toByteArray())
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Incoming TCP connection error: ${e.message}")
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    // ── Pairing (Responder Side) ──

    private suspend fun handleIncomingPairing(
        socket: Socket,
        input: DataInputStream,
        output: DataOutputStream,
        initMsg: JSONObject
    ) {
        val protoVer = initMsg.optInt("protocolVersion", 0)
        val schemaVer = initMsg.optInt("schemaVersion", 0)
        if (protoVer != PROTOCOL_VERSION || schemaVer != AppDatabase.SCHEMA_VERSION) {
            writeFrame(
                output,
                JSONObject()
                    .put("type", "ERROR")
                    .put("code", "SCHEMA_MISMATCH")
                    .put("expectedSchema", AppDatabase.SCHEMA_VERSION)
                    .toString()
                    .toByteArray()
            )
            return
        }

        val peerId = initMsg.getString("nodeId")
        val peerName = initMsg.optString("deviceName", "GNOME Desktop")
        val platform = initMsg.optString("platform", "gnome")
        val dhPubI = initMsg.getString("dhPubHex")

        val localInfo = syncEngine.getLocalNodeInfo()
        val dhPairR = SyncCrypto.generateDhKeyPair()
        val dhSecret = SyncCrypto.computeDhSharedSecret(dhPairR.privateKey, dhPubI)
        val sasCode = SyncCrypto.computePairingSasCode(dhSecret, peerId, localInfo.nodeId)
        val candidateSecret = SyncCrypto.derivePermanentSharedSecret(dhSecret, peerId, localInfo.nodeId)

        val remoteHost = (socket.remoteSocketAddress as? InetSocketAddress)?.address?.hostAddress ?: ""
        val remotePort = initMsg.optInt("listenPort", DEFAULT_TCP_PORT)

        // Send PAIR_CHALLENGE with our DH public key
        val challenge = JSONObject().apply {
            put("type", "PAIR_CHALLENGE")
            put("protocolVersion", PROTOCOL_VERSION)
            put("schemaVersion", AppDatabase.SCHEMA_VERSION)
            put("nodeId", localInfo.nodeId)
            put("deviceName", localInfo.deviceName)
            put("platform", "android")
            put("dhPubHex", dhPairR.publicHex)
        }
        writeFrame(output, challenge.toString().toByteArray())

        // Prompt local Android user to approve/reject with 6-digit SAS verification
        val sessionId = "pair_${System.currentTimeMillis()}"
        val decision = CompletableDeferred<Boolean>()
        pairingDecisionDeferred = decision
        activePairingSessionId = sessionId

        _state.update {
            it.copy(
                pendingPairing = PendingPairingSession(
                    sessionId = sessionId,
                    isIncoming = true,
                    peerId = peerId,
                    peerName = peerName,
                    platform = platform,
                    host = remoteHost,
                    port = remotePort,
                    sasCode = sasCode,
                    statusText = "Allow \"$peerName\" to pair? Verify code $sasCode matches."
                )
            )
        }
        postPairingNotification(peerName, sasCode, isIncoming = true)

        // Wait concurrently for remote PAIR_CONFIRM_I and local user approval (up to 60s)
        socket.soTimeout = 60_000
        val confirmMsg = JSONObject(String(readFrame(input), Charsets.UTF_8))
        if (confirmMsg.optString("type") != "PAIR_CONFIRM_I") {
            clearPendingPairing(sessionId)
            return
        }

        val expectedHmacI = SyncCrypto.hmacSha256Hex(
            candidateSecret,
            "PAIR_I|$peerId|${localInfo.nodeId}|$dhPubI|${dhPairR.publicHex}".toByteArray()
        )
        if (!expectedHmacI.equals(confirmMsg.optString("hmacI"), ignoreCase = true)) {
            writeFrame(output, JSONObject().put("type", "PAIR_REJECT").toString().toByteArray())
            clearPendingPairing(sessionId)
            return
        }

        val approved = withTimeoutOrNull(60_000L) { decision.await() } == true
        clearPendingPairing(sessionId)

        if (!approved) {
            writeFrame(output, JSONObject().put("type", "PAIR_REJECT").toString().toByteArray())
            return
        }

        val hmacR = SyncCrypto.hmacSha256Hex(
            candidateSecret,
            "PAIR_R|$peerId|${localInfo.nodeId}|$dhPubI|${dhPairR.publicHex}".toByteArray()
        )
        writeFrame(output, JSONObject().put("type", "PAIR_ACCEPT_R").put("hmacR", hmacR).toString().toByteArray())

        // Save trusted paired peer!
        syncEngine.savePeer(
            SyncPeerEntity(
                peerId = peerId,
                peerName = peerName,
                platform = platform,
                sharedSecretHex = SyncCrypto.toHex(candidateSecret),
                lastHost = remoteHost,
                lastPort = remotePort,
                autoSyncEnabled = true,
                pairedAtMs = System.currentTimeMillis()
            )
        )
        ignoredUnknownPeers.remove(peerId)
        refreshDiscoveredList()
        _state.update { it.copy(lastStatusMessage = "Paired with $peerName! Syncing automatically...") }
    }

    // ── Pairing (Initiator Side) ──

    fun initiatePairing(host: String, port: Int) {
        scope.launch {
            var socket: Socket? = null
            val sessionId = "pair_out_${System.currentTimeMillis()}"
            try {
                _state.update { it.copy(lastStatusMessage = "Connecting to $host:$port for pairing...") }
                socket = Socket()
                socket.connect(InetSocketAddress(host, port), 8000)
                socket.soTimeout = 60_000

                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                val localInfo = syncEngine.getLocalNodeInfo()
                val dhPairI = SyncCrypto.generateDhKeyPair()

                val initMsg = JSONObject().apply {
                    put("type", "PAIR_INIT")
                    put("protocolVersion", PROTOCOL_VERSION)
                    put("schemaVersion", AppDatabase.SCHEMA_VERSION)
                    put("nodeId", localInfo.nodeId)
                    put("deviceName", localInfo.deviceName)
                    put("platform", "android")
                    put("listenPort", _state.value.listenPort)
                    put("dhPubHex", dhPairI.publicHex)
                }
                writeFrame(output, initMsg.toString().toByteArray())

                val resp = JSONObject(String(readFrame(input), Charsets.UTF_8))
                if (resp.optString("type") == "ERROR") {
                    _state.update { it.copy(lastStatusMessage = "Pairing error: ${resp.optString("code")}") }
                    return@launch
                }
                if (resp.optString("type") != "PAIR_CHALLENGE") return@launch

                val peerId = resp.getString("nodeId")
                val peerName = resp.optString("deviceName", "GNOME Desktop")
                val platform = resp.optString("platform", "gnome")
                val dhPubR = resp.getString("dhPubHex")

                val dhSecret = SyncCrypto.computeDhSharedSecret(dhPairI.privateKey, dhPubR)
                val sasCode = SyncCrypto.computePairingSasCode(dhSecret, localInfo.nodeId, peerId)
                val candidateSecret = SyncCrypto.derivePermanentSharedSecret(dhSecret, localInfo.nodeId, peerId)

                val decision = CompletableDeferred<Boolean>()
                pairingDecisionDeferred = decision
                activePairingSessionId = sessionId

                _state.update {
                    it.copy(
                        pendingPairing = PendingPairingSession(
                            sessionId = sessionId,
                            isIncoming = false,
                            peerId = peerId,
                            peerName = peerName,
                            platform = platform,
                            host = host,
                            port = port,
                            sasCode = sasCode,
                            statusText = "Verify code $sasCode matches \"$peerName\", then confirm."
                        )
                    )
                }

                val confirmed = withTimeoutOrNull(60_000L) { decision.await() } == true
                if (!confirmed) {
                    writeFrame(output, JSONObject().put("type", "PAIR_REJECT").toString().toByteArray())
                    clearPendingPairing(sessionId)
                    _state.update { it.copy(lastStatusMessage = "Pairing cancelled.") }
                    return@launch
                }

                val hmacI = SyncCrypto.hmacSha256Hex(
                    candidateSecret,
                    "PAIR_I|${localInfo.nodeId}|$peerId|${dhPairI.publicHex}|$dhPubR".toByteArray()
                )
                writeFrame(output, JSONObject().put("type", "PAIR_CONFIRM_I").put("hmacI", hmacI).toString().toByteArray())

                _state.update {
                    it.pendingPairing?.let { p ->
                        it.copy(pendingPairing = p.copy(statusText = "Waiting for $peerName to approve..."))
                    } ?: it
                }

                val acceptMsg = JSONObject(String(readFrame(input), Charsets.UTF_8))
                clearPendingPairing(sessionId)

                if (acceptMsg.optString("type") != "PAIR_ACCEPT_R") {
                    _state.update { it.copy(lastStatusMessage = "Pairing rejected by $peerName.") }
                    return@launch
                }

                val expectedHmacR = SyncCrypto.hmacSha256Hex(
                    candidateSecret,
                    "PAIR_R|${localInfo.nodeId}|$peerId|${dhPairI.publicHex}|$dhPubR".toByteArray()
                )
                if (!expectedHmacR.equals(acceptMsg.optString("hmacR"), ignoreCase = true)) {
                    _state.update { it.copy(lastStatusMessage = "Pairing verification failed!") }
                    return@launch
                }

                syncEngine.savePeer(
                    SyncPeerEntity(
                        peerId = peerId,
                        peerName = peerName,
                        platform = platform,
                        sharedSecretHex = SyncCrypto.toHex(candidateSecret),
                        lastHost = host,
                        lastPort = port,
                        autoSyncEnabled = true,
                        pairedAtMs = System.currentTimeMillis()
                    )
                )
                ignoredUnknownPeers.remove(peerId)
                refreshDiscoveredList()
                _state.update { it.copy(lastStatusMessage = "Paired with $peerName! Running initial sync...") }

                socket.close()
                // Run initial bidirectional encrypted sync!
                syncWithPairedPeer(peerId, host, port)
            } catch (e: Throwable) {
                clearPendingPairing(sessionId)
                _state.update { it.copy(lastStatusMessage = "Pairing failed: ${e.message}") }
            } finally {
                try { socket?.close() } catch (_: Throwable) {}
            }
        }
    }

    fun approvePendingPairing() {
        pairingDecisionDeferred?.complete(true)
    }

    fun rejectPendingPairing() {
        pairingDecisionDeferred?.complete(false)
    }

    private fun clearPendingPairing(sessionId: String) {
        if (activePairingSessionId == sessionId) {
            activePairingSessionId = null
            pairingDecisionDeferred = null
            _state.update { it.copy(pendingPairing = null) }
        }
    }

    // ── Authenticated Sync Session (Responder Side) ──

    private suspend fun handleIncomingSync(
        socket: Socket,
        input: DataInputStream,
        output: DataOutputStream,
        hello: JSONObject
    ) = syncMutex.withLock {
        val protoVer = hello.optInt("protocolVersion", 0)
        val schemaVer = hello.optInt("schemaVersion", 0)
        val peerId = hello.getString("nodeId")

        if (protoVer != PROTOCOL_VERSION || schemaVer != AppDatabase.SCHEMA_VERSION) {
            writeFrame(
                output,
                JSONObject().put("type", "ERROR").put("code", "SCHEMA_MISMATCH").put("expectedSchema", AppDatabase.SCHEMA_VERSION).toString().toByteArray()
            )
            return@withLock
        }

        val peer = syncEngine.getPeer(peerId)
        if (peer == null || !peer.autoSyncEnabled) {
            Log.w(TAG, "Rejected unauthorized/unpaired sync attempt from nodeId=$peerId")
            writeFrame(output, JSONObject().put("type", "ERROR").put("code", "UNAUTHORIZED_PEER").toString().toByteArray())
            return@withLock
        }

        val remoteHost = (socket.remoteSocketAddress as? InetSocketAddress)?.address?.hostAddress
        val remotePort = hello.optInt("listenPort", peer.lastPort)
        if (remoteHost != null) {
            syncEngine.updatePeerEndpoint(peerId, remoteHost, remotePort)
        }

        val localInfo = syncEngine.getLocalNodeInfo()
        val nonceA = SyncCrypto.fromHex(hello.getString("nonceA"))
        val ephPubA = hello.getString("ephPubHex")
        val nonceB = SyncCrypto.randomBytes(32)
        val ephPairB = SyncCrypto.generateDhKeyPair()
        val sharedSecret = SyncCrypto.fromHex(peer.sharedSecretHex)

        val authTranscriptB = "SYNC_AUTH_B|$peerId|${localInfo.nodeId}|${SyncCrypto.toHex(nonceA)}|${SyncCrypto.toHex(nonceB)}|$ephPubA|${ephPairB.publicHex}"
        val authB = SyncCrypto.hmacSha256Hex(sharedSecret, authTranscriptB.toByteArray())

        writeFrame(
            output,
            JSONObject().apply {
                put("type", "SYNC_CHALLENGE")
                put("nodeId", localInfo.nodeId)
                put("deviceName", localInfo.deviceName)
                put("platform", "android")
                put("nonceB", SyncCrypto.toHex(nonceB))
                put("ephPubHex", ephPairB.publicHex)
                put("authB", authB)
            }.toString().toByteArray()
        )

        val authMsg = JSONObject(String(readFrame(input), Charsets.UTF_8))
        if (authMsg.optString("type") != "SYNC_AUTH") return@withLock

        val expectedAuthA = SyncCrypto.hmacSha256Hex(
            sharedSecret,
            "SYNC_AUTH_A|$peerId|${localInfo.nodeId}|${SyncCrypto.toHex(nonceA)}|${SyncCrypto.toHex(nonceB)}|$ephPubA|${ephPairB.publicHex}".toByteArray()
        )
        if (!expectedAuthA.equals(authMsg.optString("authA"), ignoreCase = true)) {
            Log.e(TAG, "Peer authentication HMAC failed for $peerId")
            writeFrame(output, JSONObject().put("type", "ERROR").put("code", "AUTH_FAILED").toString().toByteArray())
            return@withLock
        }

        val dhShared = SyncCrypto.computeDhSharedSecret(ephPairB.privateKey, ephPubA)
        val sessionKey = SyncCrypto.deriveSessionKey(sharedSecret, dhShared, nonceA, nonceB)

        _state.update { it.copy(isSyncing = true, lastStatusMessage = "Syncing with ${peer.peerName}...") }
        try {
            runEncryptedSyncResponder(input, output, peer, sessionKey)
        } finally {
            _state.update { it.copy(isSyncing = false) }
        }
    }

    private fun runEncryptedSyncResponder(
        input: DataInputStream,
        output: DataOutputStream,
        peer: SyncPeerEntity,
        sessionKey: ByteArray
    ) {
        var rxSeq = 0L
        var txSeq = 0L
        val aad = PROTOCOL_AAD

        fun sendEnc(obj: JSONObject) {
            val nonce = SyncCrypto.makeFrameNonce("R2I_", txSeq++)
            val enc = SyncCrypto.aeadEncrypt(sessionKey, nonce, obj.toString().toByteArray(Charsets.UTF_8), aad)
            writeFrame(output, enc)
        }

        fun recvEnc(): JSONObject {
            val nonce = SyncCrypto.makeFrameNonce("I2R_", rxSeq++)
            val plain = SyncCrypto.aeadDecrypt(sessionKey, nonce, readFrame(input), aad)
            return JSONObject(String(plain, Charsets.UTF_8))
        }

        // 1. Exchange SYNC_STATUS
        val statusI = recvEnc()
        val peerLastInSeqSeenFromMe = statusI.getLong("lastInSeqSeen")
        val localMaxSeq = syncEngine.getMaxChangeSeq()

        sendEnc(
            JSONObject()
                .put("type", "SYNC_STATUS")
                .put("lastInSeqSeen", peer.lastInSeqSeen)
                .put("lastAckedOutSeq", peer.lastAckedOutSeq)
                .put("maxOutSeq", localMaxSeq)
        )

        // 2. Receive I -> R batch & commit atomically
        val batchI = recvEnc()
        val applyResI = syncEngine.applyInboundBatch(
            peerId = peer.peerId,
            changes = batchI.getJSONArray("changes"),
            remoteToSeq = batchI.getLong("toSeq"),
            expectedSha256 = batchI.getString("batchSha256"),
            isSnapshotReconcile = batchI.optBoolean("isSnapshot", false)
        )
        sendEnc(
            JSONObject()
                .put("type", "SYNC_ACK")
                .put("ackedSeq", batchI.getLong("toSeq"))
                .put("appliedCount", applyResI.appliedCount)
                .put("localDigest", applyResI.localDigest)
        )

        // 3. Send R -> I batch
        val sinceSeqForI = minOf(peer.lastAckedOutSeq, peerLastInSeqSeenFromMe)
        val outBatchR = syncEngine.buildOutboundBatch(sinceSeqForI)
        sendEnc(
            JSONObject()
                .put("type", "SYNC_BATCH")
                .put("fromSeq", outBatchR.fromSeq)
                .put("toSeq", outBatchR.toSeq)
                .put("batchSha256", outBatchR.batchSha256)
                .put("changes", outBatchR.changes)
                .put("isSnapshot", false)
        )

        val ackFromI = recvEnc()
        val remoteDigestAfterI = ackFromI.getString("localDigest")
        syncEngine.recordPeerAckAndCompact(peer.peerId, ackFromI.getLong("ackedSeq"), remoteDigestAfterI)

        // 4. Convergence check (+ snapshot reconciliation fallback if ever mismatched)
        val verifyI = recvEnc()
        val digestI = verifyI.getString("digest")
        var localDigest = syncEngine.computeCanonicalStateDigest()
        var converged = (digestI == localDigest)

        sendEnc(
            JSONObject()
                .put("type", "SYNC_VERIFY_RESP")
                .put("converged", converged)
                .put("digest", localDigest)
        )

        if (!converged) {
            Log.w(TAG, "Digest mismatch after delta exchange ($digestI vs $localDigest); running full state reconciliation")
            val snapI = recvEnc()
            syncEngine.applyInboundBatch(
                peerId = peer.peerId,
                changes = snapI.getJSONArray("changes"),
                remoteToSeq = snapI.getLong("toSeq"),
                expectedSha256 = snapI.getString("batchSha256"),
                isSnapshotReconcile = true
            )
            val snapR = syncEngine.buildFullStateSnapshot()
            sendEnc(
                JSONObject()
                    .put("type", "SYNC_BATCH")
                    .put("fromSeq", 0L)
                    .put("toSeq", snapR.toSeq)
                    .put("batchSha256", snapR.batchSha256)
                    .put("changes", snapR.changes)
                    .put("isSnapshot", true)
            )
            val finalVerify = recvEnc()
            localDigest = syncEngine.computeCanonicalStateDigest()
            converged = (finalVerify.getString("digest") == localDigest)
            sendEnc(JSONObject().put("type", "SYNC_DONE").put("converged", converged).put("digest", localDigest))
        }

        _state.update {
            it.copy(
                lastConvergenceDigest = localDigest,
                lastStatusMessage = if (converged) {
                    "Synced with ${peer.peerName} • Converged"
                } else {
                    "Synced with ${peer.peerName}"
                }
            )
        }
        try { TaskShaperApp.instance.autoBackupManager.triggerAutoBackup() } catch (_: Throwable) {}
    }

    // ── Authenticated Sync Session (Initiator Side) ──

    suspend fun syncWithPairedPeer(peerId: String, hostOverride: String? = null, portOverride: Int? = null): Boolean {
        return syncMutex.withLock {
            val peer = syncEngine.getPeer(peerId) ?: return@withLock false
            if (!peer.autoSyncEnabled) return@withLock false
            val host = hostOverride ?: peer.lastHost ?: return@withLock false
            val port = portOverride ?: peer.lastPort

            var socket: Socket? = null
            _state.update { it.copy(isSyncing = true, lastStatusMessage = "Syncing with ${peer.peerName}...") }
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(host, port), 5000)
                socket.soTimeout = 30_000
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())

                val localInfo = syncEngine.getLocalNodeInfo()
                val nonceA = SyncCrypto.randomBytes(32)
                val ephPairA = SyncCrypto.generateDhKeyPair()
                val sharedSecret = SyncCrypto.fromHex(peer.sharedSecretHex)

                writeFrame(
                    output,
                    JSONObject().apply {
                        put("type", "SYNC_HELLO")
                        put("protocolVersion", PROTOCOL_VERSION)
                        put("schemaVersion", AppDatabase.SCHEMA_VERSION)
                        put("nodeId", localInfo.nodeId)
                        put("deviceName", localInfo.deviceName)
                        put("platform", "android")
                        put("listenPort", _state.value.listenPort)
                        put("nonceA", SyncCrypto.toHex(nonceA))
                        put("ephPubHex", ephPairA.publicHex)
                    }.toString().toByteArray()
                )

                val challenge = JSONObject(String(readFrame(input), Charsets.UTF_8))
                if (challenge.optString("type") == "ERROR") {
                    _state.update { it.copy(lastStatusMessage = "Sync error: ${challenge.optString("code")}") }
                    return@withLock false
                }
                if (challenge.optString("type") != "SYNC_CHALLENGE") return@withLock false

                val nonceB = SyncCrypto.fromHex(challenge.getString("nonceB"))
                val ephPubB = challenge.getString("ephPubHex")
                val expectedAuthB = SyncCrypto.hmacSha256Hex(
                    sharedSecret,
                    "SYNC_AUTH_B|${localInfo.nodeId}|$peerId|${SyncCrypto.toHex(nonceA)}|${SyncCrypto.toHex(nonceB)}|${ephPairA.publicHex}|$ephPubB".toByteArray()
                )
                if (!expectedAuthB.equals(challenge.optString("authB"), ignoreCase = true)) {
                    _state.update { it.copy(lastStatusMessage = "Peer auth verification failed") }
                    return@withLock false
                }

                val authA = SyncCrypto.hmacSha256Hex(
                    sharedSecret,
                    "SYNC_AUTH_A|${localInfo.nodeId}|$peerId|${SyncCrypto.toHex(nonceA)}|${SyncCrypto.toHex(nonceB)}|${ephPairA.publicHex}|$ephPubB".toByteArray()
                )
                writeFrame(output, JSONObject().put("type", "SYNC_AUTH").put("authA", authA).toString().toByteArray())

                val dhShared = SyncCrypto.computeDhSharedSecret(ephPairA.privateKey, ephPubB)
                val sessionKey = SyncCrypto.deriveSessionKey(sharedSecret, dhShared, nonceA, nonceB)

                var rxSeq = 0L
                var txSeq = 0L
                val aad = PROTOCOL_AAD

                fun sendEnc(obj: JSONObject) {
                    val nonce = SyncCrypto.makeFrameNonce("I2R_", txSeq++)
                    writeFrame(output, SyncCrypto.aeadEncrypt(sessionKey, nonce, obj.toString().toByteArray(Charsets.UTF_8), aad))
                }

                fun recvEnc(): JSONObject {
                    val nonce = SyncCrypto.makeFrameNonce("R2I_", rxSeq++)
                    return JSONObject(String(SyncCrypto.aeadDecrypt(sessionKey, nonce, readFrame(input), aad), Charsets.UTF_8))
                }

                // 1. Exchange status
                val localMaxSeq = syncEngine.getMaxChangeSeq()
                sendEnc(
                    JSONObject()
                        .put("type", "SYNC_STATUS")
                        .put("lastInSeqSeen", peer.lastInSeqSeen)
                        .put("lastAckedOutSeq", peer.lastAckedOutSeq)
                        .put("maxOutSeq", localMaxSeq)
                )
                val statusR = recvEnc()
                val peerLastInSeqSeenFromMe = statusR.getLong("lastInSeqSeen")

                // 2. Send I -> R batch
                val sinceSeqForR = minOf(peer.lastAckedOutSeq, peerLastInSeqSeenFromMe)
                val outBatchI = syncEngine.buildOutboundBatch(sinceSeqForR)
                sendEnc(
                    JSONObject()
                        .put("type", "SYNC_BATCH")
                        .put("fromSeq", outBatchI.fromSeq)
                        .put("toSeq", outBatchI.toSeq)
                        .put("batchSha256", outBatchI.batchSha256)
                        .put("changes", outBatchI.changes)
                        .put("isSnapshot", false)
                )

                val ackFromR = recvEnc()
                syncEngine.recordPeerAckAndCompact(peerId, ackFromR.getLong("ackedSeq"), ackFromR.getString("localDigest"))

                // 3. Receive R -> I batch
                val batchR = recvEnc()
                val applyResR = syncEngine.applyInboundBatch(
                    peerId = peerId,
                    changes = batchR.getJSONArray("changes"),
                    remoteToSeq = batchR.getLong("toSeq"),
                    expectedSha256 = batchR.getString("batchSha256"),
                    isSnapshotReconcile = batchR.optBoolean("isSnapshot", false)
                )
                sendEnc(
                    JSONObject()
                        .put("type", "SYNC_ACK")
                        .put("ackedSeq", batchR.getLong("toSeq"))
                        .put("appliedCount", applyResR.appliedCount)
                        .put("localDigest", applyResR.localDigest)
                )

                // 4. Convergence verify
                var localDigest = syncEngine.computeCanonicalStateDigest()
                sendEnc(JSONObject().put("type", "SYNC_VERIFY").put("digest", localDigest))
                val verifyResp = recvEnc()
                var converged = verifyResp.getBoolean("converged")

                if (!converged) {
                    val snapI = syncEngine.buildFullStateSnapshot()
                    sendEnc(
                        JSONObject()
                            .put("type", "SYNC_BATCH")
                            .put("fromSeq", 0L)
                            .put("toSeq", snapI.toSeq)
                            .put("batchSha256", snapI.batchSha256)
                            .put("changes", snapI.changes)
                            .put("isSnapshot", true)
                    )
                    val snapR = recvEnc()
                    syncEngine.applyInboundBatch(
                        peerId = peerId,
                        changes = snapR.getJSONArray("changes"),
                        remoteToSeq = snapR.getLong("toSeq"),
                        expectedSha256 = snapR.getString("batchSha256"),
                        isSnapshotReconcile = true
                    )
                    localDigest = syncEngine.computeCanonicalStateDigest()
                    sendEnc(JSONObject().put("type", "SYNC_VERIFY").put("digest", localDigest))
                    val doneMsg = recvEnc()
                    converged = doneMsg.getBoolean("converged")
                }

                syncEngine.updatePeerEndpoint(peerId, host, port)
                _state.update {
                    it.copy(
                        lastConvergenceDigest = localDigest,
                        lastStatusMessage = if (converged) "Synced with ${peer.peerName} • Converged" else "Synced with ${peer.peerName}"
                    )
                }
                try { TaskShaperApp.instance.autoBackupManager.triggerAutoBackup() } catch (_: Throwable) {}
                true
            } catch (e: Throwable) {
                Log.w(TAG, "Sync to $host:$port failed: ${e.message}")
                _state.update { it.copy(lastStatusMessage = "Peer unreachable on Wi-Fi (${e.message ?: "offline"})") }
                false
            } finally {
                _state.update { it.copy(isSyncing = false) }
                try { socket?.close() } catch (_: Throwable) {}
            }
        }
    }

    private suspend fun autoSyncKnownPeersOnWifi(bypassCooldown: Boolean = false) {
        val peers = syncEngine.getAllPeers().filter { it.autoSyncEnabled && !it.lastHost.isNullOrBlank() }
        val now = System.currentTimeMillis()
        for (peer in peers) {
            val lastAttempt = activeAutoSyncCooldown[peer.peerId] ?: 0L
            if (!bypassCooldown && (now - lastAttempt) < 10_000L) continue
            activeAutoSyncCooldown[peer.peerId] = now
            syncWithPairedPeer(peer.peerId)
        }
    }

    // ── UDP Broadcast + NSD Discovery ──

    private fun startUdpDiscoveryListener() {
        if (udpSocket != null && udpSocket?.isClosed == false) return
        udpJob?.cancel()
        udpJob = scope.launch {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_UDP_PORT))
                }
                udpSocket = sock
                val buf = ByteArray(2048)
                while (isActive && !sock.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val payload = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                    val senderIp = pkt.address?.hostAddress ?: continue
                    handleDiscoveryBeacon(payload, senderIp)
                }
            } catch (e: Throwable) {
                if (isActive) Log.w(TAG, "UDP discovery listener stopped: ${e.message}")
            }
        }
    }

    private fun sendDiscoveryBurst() {
        beaconJob?.cancel()
        beaconJob = scope.launch {
            repeat(5) {
                if (!isActive || !_state.value.isWifiConnected) return@launch
                broadcastSingleBeacon()
                delay(3500L)
            }
        }
    }

    private fun broadcastSingleBeacon() {
        try {
            val local = syncEngine.getLocalNodeInfo()
            val json = JSONObject().apply {
                put("magic", DISCOVERY_MAGIC)
                put("nodeId", local.nodeId)
                put("deviceName", local.deviceName)
                put("platform", "android")
                put("tcpPort", _state.value.listenPort)
                put("schemaVersion", AppDatabase.SCHEMA_VERSION)
                put("protocolVersion", PROTOCOL_VERSION)
            }.toString().toByteArray(Charsets.UTF_8)

            DatagramSocket().use { ds ->
                ds.broadcast = true
                // 255.255.255.255 + Wi-Fi DHCP subnet broadcast + ALL Hotspot/LAN interface broadcasts + known peers
                val targets = mutableSetOf("255.255.255.255")
                getSubnetBroadcastAddress()?.let { targets.add(it) }
                inspectLocalLanInterfaces().broadcastIps.forEach { targets.add(it) }
                syncEngine.getAllPeers().forEach { peer ->
                    peer.lastHost?.takeIf { it.isNotBlank() }?.let { targets.add(it) }
                }
                for (ip in targets) {
                    try {
                        val addr = InetAddress.getByName(ip)
                        ds.send(DatagramPacket(json, json.size, addr, DISCOVERY_UDP_PORT))
                    } catch (_: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Beacon broadcast skipped: ${e.message}")
        }
    }

    private fun sendUnicastReplyBeacon(targetIp: String) {
        val now = System.currentTimeMillis()
        val last = unicastReplyCooldown[targetIp] ?: 0L
        if (now - last < 4000L) return
        unicastReplyCooldown[targetIp] = now

        scope.launch {
            try {
                val local = syncEngine.getLocalNodeInfo()
                val json = JSONObject().apply {
                    put("magic", DISCOVERY_MAGIC)
                    put("nodeId", local.nodeId)
                    put("deviceName", local.deviceName)
                    put("platform", "android")
                    put("tcpPort", _state.value.listenPort)
                    put("schemaVersion", AppDatabase.SCHEMA_VERSION)
                    put("protocolVersion", PROTOCOL_VERSION)
                }.toString().toByteArray(Charsets.UTF_8)

                DatagramSocket().use { ds ->
                    ds.send(DatagramPacket(json, json.size, InetAddress.getByName(targetIp), DISCOVERY_UDP_PORT))
                }
            } catch (_: Throwable) {}
        }
    }

    private fun handleDiscoveryBeacon(raw: String, senderIp: String) {
        try {
            val obj = JSONObject(raw)
            if (obj.optString("magic") != DISCOVERY_MAGIC) return
            val remoteNodeId = obj.optString("nodeId", "")
            val local = syncEngine.getLocalNodeInfo()
            if (remoteNodeId.isEmpty() || remoteNodeId == local.nodeId) return

            // Reply directly via unicast so Hotspot AP <-> Laptop discovery succeeds instantly
            sendUnicastReplyBeacon(senderIp)

            val deviceName = obj.optString("deviceName", "TaskShaper Peer")
            val platform = obj.optString("platform", "gnome")
            val port = obj.optInt("tcpPort", DEFAULT_TCP_PORT)
            val schemaVer = obj.optInt("schemaVersion", 0)

            val existingPeer = syncEngine.getPeer(remoteNodeId)
            val isPaired = existingPeer != null

            discoveredMap[remoteNodeId] = DiscoveredPeer(
                nodeId = remoteNodeId,
                deviceName = deviceName,
                platform = platform,
                host = senderIp,
                port = port,
                schemaVersion = schemaVer,
                isPaired = isPaired
            )
            refreshDiscoveredList()

            if (isPaired && existingPeer!!.autoSyncEnabled) {
                syncEngine.updatePeerEndpoint(remoteNodeId, senderIp, port)
                val now = System.currentTimeMillis()
                val lastAttempt = activeAutoSyncCooldown[remoteNodeId] ?: 0L
                if ((now - lastAttempt) >= 15_000L) {
                    activeAutoSyncCooldown[remoteNodeId] = now
                    scope.launch {
                        syncWithPairedPeer(remoteNodeId, senderIp, port)
                    }
                }
            } else if (!isPaired && !ignoredUnknownPeers.contains(remoteNodeId)) {
                // Unknown peer found on Wi-Fi -> prompt user once (do NOT auto-sync!)
                _state.update {
                    it.copy(lastStatusMessage = "Found device \"$deviceName\" on Wi-Fi — tap to connect")
                }
                postDiscoveryPromptNotification(deviceName, senderIp)
                ignoredUnknownPeers.add(remoteNodeId) // avoid notification spam during same Wi-Fi session
            }
        } catch (_: Throwable) {}
    }

    fun ignoreDiscoveredPeer(nodeId: String) {
        ignoredUnknownPeers.add(nodeId)
        discoveredMap.remove(nodeId)
        refreshDiscoveredList()
    }

    private fun refreshDiscoveredList() {
        val pairedIds = syncEngine.getAllPeers().map { it.peerId }.toSet()
        val list = discoveredMap.values
            .map { it.copy(isPaired = it.nodeId in pairedIds) }
            .sortedByDescending { it.discoveredAtMs }
        _state.update { it.copy(discoveredPeers = list) }
    }

    private fun startNsdDiscoveryAndRegistration() {
        try {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            val local = syncEngine.getLocalNodeInfo()

            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "TaskShaper-${local.nodeId.take(6)}"
                serviceType = NSD_SERVICE_TYPE
                port = _state.value.listenPort
            }

            val regListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {}
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            }
            nsdRegListener = regListener
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)

            val discListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType.contains("taskshaper")) {
                        try {
                            mgr.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                    // Trigger UDP beacon directly at resolved host
                                    serviceInfo.host?.hostAddress?.let { hostIp ->
                                        scope.launch {
                                            try {
                                                val localNode = syncEngine.getLocalNodeInfo()
                                                val beacon = JSONObject().apply {
                                                    put("magic", DISCOVERY_MAGIC)
                                                    put("nodeId", localNode.nodeId)
                                                    put("deviceName", localNode.deviceName)
                                                    put("platform", "android")
                                                    put("tcpPort", _state.value.listenPort)
                                                    put("schemaVersion", AppDatabase.SCHEMA_VERSION)
                                                    put("protocolVersion", PROTOCOL_VERSION)
                                                }.toString().toByteArray()
                                                DatagramSocket().use { ds ->
                                                    ds.send(DatagramPacket(beacon, beacon.size, InetAddress.getByName(hostIp), DISCOVERY_UDP_PORT))
                                                }
                                            } catch (_: Throwable) {}
                                        }
                                    }
                                }
                            })
                        } catch (_: Throwable) {}
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            nsdDiscListener = discListener
            mgr.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
        } catch (e: Throwable) {
            Log.d(TAG, "NSD optional setup skipped: ${e.message}")
        }
    }

    private fun getSubnetBroadcastAddress(): String? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            @Suppress("DEPRECATION")
            val dhcp = wm.dhcpInfo ?: return null
            val broadcastInt = (dhcp.ipAddress and dhcp.netmask) or dhcp.netmask.inv()
            val bytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(broadcastInt).array()
            InetAddress.getByAddress(bytes).hostAddress
        } catch (_: Throwable) {
            null
        }
    }

    // ── Notifications ──

    private fun postDiscoveryPromptNotification(deviceName: String, ip: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("open_tab", "settings")
            }
            val pi = PendingIntent.getActivity(context, 47821, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notif = NotificationCompat.Builder(context, SYNC_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("🔗 TaskShaper Device Found on Wi-Fi")
                .setContentText("\"$deviceName\" ($ip) is nearby. Open Settings to connect & pair.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(47821, notif)
        } catch (_: Throwable) {}
    }

    private fun postPairingNotification(deviceName: String, sasCode: String, isIncoming: Boolean) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("open_tab", "settings")
            }
            val pi = PendingIntent.getActivity(context, 47822, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val title = if (isIncoming) "🔐 Pairing Request: $deviceName" else "🔐 Confirm Pairing: $deviceName"
            val notif = NotificationCompat.Builder(context, SYNC_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText("Verify 6-digit code $sasCode in TaskShaper Settings to authorize sync.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(47822, notif)
        } catch (_: Throwable) {}
    }

    // ── Framing Helpers ──

    private fun writeFrame(output: DataOutputStream, payload: ByteArray) {
        output.writeInt(payload.size)
        output.write(payload)
        output.flush()
    }

    private fun readFrame(input: DataInputStream): ByteArray {
        val len = input.readInt()
        if (len <= 0 || len > MAX_FRAME_BYTES) {
            throw EOFException("Invalid frame length: $len")
        }
        val buf = ByteArray(len)
        input.readFully(buf)
        return buf
    }

    companion object {
        private const val TAG = "WifiSyncManager"
        const val DEFAULT_TCP_PORT = 47822
        const val DISCOVERY_UDP_PORT = 47821
        const val PROTOCOL_VERSION = 1
        const val MAX_FRAME_BYTES = 16 * 1024 * 1024
        const val DISCOVERY_MAGIC = "TASKSHAPER_DISCOVERY_V1"
        const val NSD_SERVICE_TYPE = "_taskshaper._tcp."
        const val SYNC_CHANNEL_ID = "taskshaper_p2p_sync"
        val PROTOCOL_AAD = "TASKSHAPER_SYNC_V1".toByteArray(Charsets.US_ASCII)
    }
}
