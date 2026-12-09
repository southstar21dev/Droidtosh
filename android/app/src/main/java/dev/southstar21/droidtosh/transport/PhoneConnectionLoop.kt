package dev.southstar21.droidtosh.transport

import dev.southstar21.droidtosh.data.CredentialsUnavailableException
import dev.southstar21.droidtosh.data.PairingCredentials
import dev.southstar21.droidtosh.diagnostics.Diagnostics
import dev.southstar21.droidtosh.diagnostics.DisconnectReason
import dev.southstar21.droidtosh.protocol.v1.Ack
import dev.southstar21.droidtosh.protocol.v1.ConnectionSettings
import dev.southstar21.droidtosh.protocol.v1.Hello
import dev.southstar21.droidtosh.protocol.v1.Ping
import dev.southstar21.droidtosh.protocol.v1.Pong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

/**
 * The phone's relay connection loop (connect, handshake, Resume, read loop, backoff and the
 * Mac-asleep wait), free of Android framework types so the end-to-end harness runs the same code
 * on a plain JVM. [ConnectionService] supplies credentials, the Hello and the UI/notification side
 * through [Host].
 */
class PhoneConnectionLoop(
    private val host: Host,
    private val scope: CoroutineScope,
    private val reliableStream: ReliableStream,
    private val waitPolicy: WaitModePolicy,
    /** Wake-ups for the Mac-asleep / relay-WAIT wait (FCM `mac_online`, network, "reconnect now"). */
    private val waitSignal: Channel<Unit>,
    private val connector: TlsConnector = TlsConnector(),
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
    private val timing: Timing = Timing(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Capabilities advertised in the handshake; the e2e harness narrows them to test gating. */
    private val capabilities: List<String> = Capabilities.SUPPORTED,
    /** Relays that refused the push token; the default forgets on restart (tests). */
    private val tokenRefusals: RelayTokenRefusals = RelayTokenRefusals(MemoryRefusalStore(), ""),
) {
    data class Timing(
        val pingIntervalMs: Long = 45_000L,
        val ackCheckMs: Long = 1_000L,
        val resumeTimeoutMs: Long = 10_000L,
    )

    interface Host {
        /** The stored pairing, or null when unpaired; may throw [CredentialsUnavailableException]. */
        fun loadCredentials(): PairingCredentials?
        fun fcmToken(): String?
        fun deviceName(): String
        fun hello(deviceName: String): Hello
        /** Publishes [state]; [statusText] (when non-null) is the connection notification's text. */
        fun onState(state: ConnectionState, statusText: String?)
        /** Called once when there's no pairing; the loop then returns. */
        fun onNotPaired()
        /** True once the owner is shutting down; the loop returns instead of reconnecting. */
        val isDestroyed: Boolean

        /**
         * Where to find the Mac on the local network, best first (protocol/PROTOCOL-v2.md §1.4). The app
         * puts Bonjour results ahead of this default, the pairing's `lhost:lport`.
         */
        /**
         * Whether the phone is on Wi-Fi or Ethernet, the only networks a Mac can be reached on
         * directly. False makes local mode wait for one instead of probing.
         */
        fun localNetworkAvailable(): Boolean = true

        suspend fun localCandidates(credentials: PairingCredentials): List<LocalEndpoint> =
            listOfNotNull(
                credentials.localHost?.let { LocalEndpoint(it, credentials.localPort ?: LocalEndpoint.DEFAULT_PORT) },
            )

        /** The connected Mac's battery (§8.4); null when the session ended or the Mac has none. */
        fun onMacBattery(battery: MacBattery?) {}

        /**
         * The Mac's connection settings (§1.6). Returns true when the stored pairing changed, so the
         * loop ends the session and dials again with it.
         */
        fun onConnectionSettings(settings: ConnectionSettings): Boolean = false
    }

    private val networkSignal = Channel<Unit>(Channel.CONFLATED)

    /** The current session's client, so the owner can close a socket blocked in a read. */
    @Volatile
    var activeClient: ProtocolClient? = null
        private set

    /**
     * Set when the Mac said it is going to sleep, cleared by the next session. While it is set, failing to
     * reach the Mac on the local network is expected: the loop keeps the "asleep" state and its slow
     * probe instead of reporting a failure and backing off fast.
     */
    @Volatile
    private var macAsleep = false

    /** Skips the current backoff (network came back). */
    fun signalNetwork() {
        networkSignal.trySend(Unit)
    }

    suspend fun run() {
        var attempt = 0
        // How soon a WAIT is retried before falling back to the long Mac-asleep wait.
        val grace = RejoinGrace(clock).apply { onStart() }
        while (currentCoroutineContext().isActive) {
            val credentials = try {
                host.loadCredentials()
            } catch (error: CredentialsUnavailableException) {
                TransportLog.w(TAG, "credentials unavailable; retrying", error)
                host.onState(ConnectionState.Disconnected("Credentials unavailable"), "Disconnected - reconnecting")
                delay(reconnectPolicy.delayMs(attempt))
                attempt += 1
                continue
            }
            if (credentials == null) {
                host.onState(ConnectionState.NotPaired, null)
                host.onNotPaired()
                return
            }
            val mode = credentials.mode
            val plan = LocalNetworkPlan.decide(mode, credentials.hasRelay, host.localNetworkAvailable())
            if (plan.waitForLocalNetwork) {
                // Nothing to dial and nothing to back off from: sleep until a Wi-Fi or Ethernet network
                // comes up (the owner signals it) or the user asks to reconnect.
                host.onState(
                    ConnectionState.Disconnected("No Wi-Fi or Ethernet network", DisconnectCause.NoWifiLocal),
                    "Waiting for Wi-Fi",
                )
                attempt = 0
                select {
                    networkSignal.onReceive {}
                    waitSignal.onReceive {}
                }
                continue
            }
            diagnostics.onEndpoint(
                credentials.host,
                credentials.port,
                credentials.relayFingerprint,
                credentials.fingerprint,
                mode.wire,
                credentials.localHost?.let { "$it:${credentials.localPort ?: LocalEndpoint.DEFAULT_PORT}" },
            )
            diagnostics.onConnectAttempt()
            // A probe for a sleeping Mac stays quiet, so the notification doesn't flicker every minute.
            if (!macAsleep) host.onState(ConnectionState.Connecting, "Connecting")
            var client: ProtocolClient? = null
            var waitingForMac = false
            /** Set when a WAIT should be retried after this delay rather than the normal backoff. */
            var retryWaitMs: Long? = null
            var authenticated = false
            try {
                // §1.5: the relay first (unless local-only), then the local network on WAIT or failure.
                val relayResult = if (plan.dialRelay) dialRelay(credentials, attempt) else null
                var socket = (relayResult as? RelayConnectResult.Connected)?.socket
                var path = SessionPath.RELAY
                var localError: Exception? = null
                if (socket == null && plan.dialLocal) {
                    try {
                        socket = dialLocal(credentials)
                        path = SessionPath.LOCAL
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        localError = error
                    }
                }
                when {
                    socket != null -> {
                        client = ProtocolClient(SocketDuplexStream(socket), credentials.psk, capabilities = capabilities)
                        activeClient = client
                        if (host.isDestroyed) return
                        TransportLog.d(TAG, "${path.label} connected; handshaking")
                        client.performHandshake()
                        authenticated = true
                        macAsleep = false
                        attempt = 0
                        waitingForMac = runSession(client, path, mode)
                    }
                    relayResult == RelayConnectResult.Waiting -> {
                        retryWaitMs = grace.retryDelayMs(reconnectPolicy.delayMs(attempt))
                        if (retryWaitMs != null) {
                            TransportLog.d(TAG, "relay WAIT soon after a start or session; retrying in ${retryWaitMs}ms")
                            diagnostics.onSessionEnd(DisconnectReason.RELAY_WAIT, "Mac not re-parked yet")
                            host.onState(
                                // Not "Mac asleep": during the grace the Mac is most likely re-parking.
                                ConnectionState.Disconnected("Reconnecting to Mac", DisconnectCause.ConnectionLost),
                                "Disconnected - reconnecting",
                            )
                        } else {
                            TransportLog.d(TAG, "relay WAIT (no mac parked)")
                            diagnostics.onSessionEnd(DisconnectReason.RELAY_WAIT)
                            waitingForMac = true
                        }
                    }
                    relayResult is RelayConnectResult.Failed -> throw relayResult.cause
                    localError != null -> throw localError
                    else -> throw IOException("This pairing has no relay; choose Local network or re-pair")
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (host.isDestroyed) return
                TransportLog.d(TAG, "session error: ${error.javaClass.simpleName}: ${error.message}", error)
                diagnostics.onSessionEnd(
                    DisconnectReason.classify(error),
                    "${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                )
                val cause = DisconnectCauses.fromError(error, mode, wasConnected = authenticated)
                if (macAsleep && !authenticated && cause == DisconnectCause.MacNotOnNetwork) {
                    // The Mac said it was going to sleep, so it can't answer: keep waiting for it.
                    waitingForMac = true
                } else {
                    host.onState(
                        ConnectionState.Disconnected(error.message ?: error.javaClass.simpleName, cause),
                        "Disconnected - reconnecting",
                    )
                }
            } finally {
                if (authenticated) host.onMacBattery(null)
                client?.let { TransportHub.detach(it) }
                if (activeClient === client) activeClient = null
                runCatching { client?.close() }
                if (authenticated) grace.onSessionEnded(macAsleep = waitingForMac)
            }
            if (host.isDestroyed) return
            val retryMs = retryWaitMs
            if (waitingForMac) {
                waitForMac()
                attempt = 0
            } else if (retryMs != null) {
                // A push or "reconnect now" ends the wait early, as does the network coming back.
                withTimeoutOrNull(retryMs) {
                    select {
                        networkSignal.onReceive {}
                        waitSignal.onReceive {}
                    }
                }
                attempt += 1
            } else {
                withTimeoutOrNull(reconnectPolicy.delayMs(attempt)) { networkSignal.receive() }
                attempt += 1
            }
        }
    }

    /** Runs an authenticated session until it ends; returns true when the Mac went to sleep. */
    private suspend fun runSession(client: ProtocolClient, path: SessionPath, mode: ConnectionMode): Boolean {
        val capabilities = client.capabilities
        diagnostics.onSessionStart(client.negotiatedVersion, capabilities, path.label)
        val via = if (path == SessionPath.LOCAL) " via local network" else ""
        val stream = reliableStream.takeIf { Capabilities.RELIABLE in capabilities }
        val peerResumed = AtomicBoolean(false)
        val deviceName = host.deviceName()
        val sendHello = { client.send(newEnvelope { setHello(host.hello(deviceName)) }) }
        if (stream != null) {
            // Feature traffic waits until both Resumes are exchanged (§5).
            client.reliable = stream
            stream.beginSession()
            TransportHub.attach(client, stream, capabilities, ready = false)
            client.send(newEnvelope { setResume(stream.resume()) })
            // Without the Mac's Resume nothing would ever be sent; reconnect instead.
            scope.launch {
                delay(timing.resumeTimeoutMs)
                if (!peerResumed.get() && activeClient === client) {
                    diagnostics.onSessionEnd(DisconnectReason.RESUME_TIMEOUT)
                    closeInBackground(client)
                }
            }
        } else {
            sendHello()
            TransportHub.attach(client, null, capabilities, ready = true)
        }
        host.onState(ConnectionState.Connected(deviceName, path = path), "Connected$via")
        val ackSignal = Channel<Unit>(Channel.CONFLATED)
        val pinger = scope.launch {
            while (isActive) {
                delay(timing.pingIntervalMs)
                runCatching {
                    client.send(newEnvelope {
                        setPing(Ping.newBuilder().setSentAtMs(System.currentTimeMillis()))
                    })
                }
            }
        }
        // The ack check only runs while an ack is owed, instead of polling for the whole session.
        val acker = if (stream == null) null else scope.launch {
            for (signal in ackSignal) {
                while (isActive && stream.ackPending()) {
                    delay(timing.ackCheckMs)
                    runCatching {
                        if (stream.ackDue()) client.send(newEnvelope { setAckOnly(Ack.getDefaultInstance()) })
                    }
                }
            }
        }
        try {
            while (currentCoroutineContext().isActive) {
                val envelope = client.receive()
                when (stream?.onReceive(envelope)) {
                    ReliableStream.Decision.DUPLICATE -> continue
                    ReliableStream.Decision.REJECTED -> throw java.io.IOException("implausible sequence number ${envelope.seq}")
                    else -> Unit
                }
                if (envelope.seq > 0L) ackSignal.trySend(Unit)
                when {
                    envelope.hasResume() && stream != null -> {
                        val retransmit = stream.onPeerResume(envelope.resume)
                        if (retransmit.isNotEmpty()) TransportLog.d(TAG, "retransmitting ${retransmit.size}")
                        retransmit.forEach(client::send)
                        if (!peerResumed.getAndSet(true)) sendHello()
                        TransportHub.markReady(client)
                    }
                    envelope.hasAckOnly() -> Unit
                    envelope.hasPong() -> {
                        val sentAt = envelope.pong.sentAtMs
                        if (sentAt > 0) diagnostics.onRtt(System.currentTimeMillis() - sentAt)
                    }
                    envelope.hasPing() -> client.send(newEnvelope {
                        setPong(Pong.newBuilder().setSentAtMs(envelope.ping.sentAtMs))
                    })
                    envelope.hasServerInfo() -> {
                        val info = envelope.serverInfo
                        host.onState(
                            ConnectionState.Connected(
                                deviceName = deviceName,
                                macName = info.deviceName,
                                macModel = info.model,
                                path = path,
                            ),
                            "Connected to ${info.deviceName}$via",
                        )
                    }
                    envelope.hasHostStatus() && envelope.hostStatus.sleeping -> {
                        // Drop wake-ups that predate the Mac going to sleep.
                        while (waitSignal.tryReceive().isSuccess) {
                        }
                        diagnostics.onSessionEnd(DisconnectReason.MAC_ASLEEP)
                        host.onState(ConnectionState.Disconnected("Mac asleep", DisconnectCause.MacAsleepOrOffline), "Waiting for Mac")
                        macAsleepMode = mode
                        macAsleep = true
                        return true
                    }
                    envelope.hasHostStatus() -> {
                        val status = envelope.hostStatus
                        host.onMacBattery(
                            if (status.batteryPresent) MacBattery(status.batteryPercent.coerceIn(0, 100), status.charging) else null,
                        )
                    }
                    envelope.hasConnectionSettings() -> {
                        if (host.onConnectionSettings(envelope.connectionSettings)) {
                            // Acknowledge at once so the Mac can switch paths, then dial again with the new mode.
                            runCatching { client.send(newEnvelope { setAckOnly(Ack.getDefaultInstance()) }) }
                            diagnostics.onInfo("connection mode changed on the Mac (${envelope.connectionSettings.mode}); reconnecting")
                            return false
                        }
                    }
                    else -> TransportHub.dispatchAwait(envelope)
                }
            }
        } finally {
            pinger.cancel()
            acker?.cancel()
            ackSignal.close()
        }
        return false
    }

    /** The mode of the session that ended with the Mac asleep; a local-only wait can't count on FCM. */
    private var macAsleepMode = ConnectionMode.RELAY

    private suspend fun waitForMac() {
        host.onState(ConnectionState.Disconnected("Waiting for Mac", DisconnectCause.MacAsleepOrOffline), "Waiting for Mac")
        withTimeoutOrNull(waitPolicy.nextDelayMs(fcmUsable = macAsleepMode.usesRelay)) { waitSignal.receive() }
    }

    private fun dialRelay(credentials: PairingCredentials, attempt: Int): RelayConnectResult {
        val relayHost = checkNotNull(credentials.host)
        val relayPort = checkNotNull(credentials.port)
        val relayFingerprint = checkNotNull(credentials.relayFingerprint)
        val relayKey = RelayTokenRefusals.relayKey(relayHost, relayPort, relayFingerprint)
        val wanted = host.fcmToken()
        val token = tokenRefusals.tokenFor(relayKey, wanted)
        TransportLog.d(
            TAG,
            "attempt=$attempt token=${if (token.isNullOrEmpty()) "none" else "present"}" +
                if (token == null && !wanted.isNullOrEmpty()) " (relay refused it)" else "",
        )
        fun join(token: String?) = connector.connect(
            relayHost,
            relayPort,
            RelayJoinLine.format(credentials.room, PHONE_ROLE, token),
            relayFingerprint,
            credentials.fingerprint,
        )
        val result = join(token)
        if (token != null && RelayTokenRefusals.shouldRetryWithoutToken(true, result)) {
            // An older relay caps the token field below a UnifiedPush endpoint; join without it, at once.
            tokenRefusals.remember(relayKey, token)
            diagnostics.onInfo("relay refused the wake-up token (bad-join); joining without it, the relay needs updating for UnifiedPush")
            return join(null)
        }
        return result
    }

    /** Tries each local candidate in turn (§1.4); throws the last failure when none answers. */
    private suspend fun dialLocal(credentials: PairingCredentials): SSLSocket {
        val candidates = host.localCandidates(credentials).distinct()
        var lastError: Exception = IOException("Mac not found on the local network")
        for (candidate in candidates) {
            try {
                TransportLog.d(TAG, "trying local ${candidate.host}:${candidate.port}")
                return connector.connectDirect(candidate.host, candidate.port, credentials.fingerprint)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                TransportLog.d(TAG, "local ${candidate.host}:${candidate.port} failed: ${error.message}")
                lastError = error
            }
        }
        throw lastError
    }

    companion object {
        private const val TAG = "DroidsyncConn"
        private const val PHONE_ROLE = "phone"

        private val diagnostics get() = Diagnostics.recorder

        fun closeInBackground(client: ProtocolClient) {
            // Closing a TLS socket writes close_notify, which isn't allowed on the main thread.
            Thread { runCatching { client.close() } }.start()
        }
    }
}

private class MemoryRefusalStore : RelayTokenRefusals.Store {
    private val values = HashMap<String, String>()
    override fun get(key: String) = values[key]
    override fun put(key: String, value: String) {
        values[key] = value
    }
    override fun remove(key: String) {
        values.remove(key)
    }
}
