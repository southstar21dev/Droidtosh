package dev.southstar21.droidtosh.transport

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.ServiceCompat
import dev.southstar21.droidtosh.BuildConfig
import dev.southstar21.droidtosh.LegacyCompanionCleanup
import dev.southstar21.droidtosh.clipboard.ClipboardSyncManager
import dev.southstar21.droidtosh.clipboard.SendClipboardActivity
import dev.southstar21.droidtosh.data.CredentialStore
import dev.southstar21.droidtosh.data.PairingCredentials
import dev.southstar21.droidtosh.diagnostics.Diagnostics
import dev.southstar21.droidtosh.diagnostics.DisconnectReason
import dev.southstar21.droidtosh.protocol.v1.ConnectionSettings
import dev.southstar21.droidtosh.protocol.v1.Hello
import dev.southstar21.droidtosh.update.Updates
import dev.southstar21.droidtosh.push.PushTokenStore
import dev.southstar21.droidtosh.push.WakeProvider
import dev.southstar21.droidtosh.R
import dev.southstar21.droidtosh.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import dev.southstar21.droidtosh.sharing.ShareTarget
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ConnectionState {
    data object NotPaired : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(
        val deviceName: String,
        val macName: String = "",
        val macModel: String = "",
        val path: SessionPath = SessionPath.RELAY,
    ) : ConnectionState
    data class Disconnected(val reason: String, val cause: DisconnectCause = DisconnectCause.Other) : ConnectionState
}

class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var stateJob: Job? = null
    private var modeSyncJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var clipboardManager: ClipboardSyncManager? = null

    @Volatile
    private var notification = NotificationContent(ConnectionNotificationText.APP_TITLE, "Connecting")

    @Volatile
    private var lastMacName = ""

    /** The connected Mac's battery, shown in the notification; null while unknown. */
    @Volatile
    private var macBattery: MacBattery? = null

    /** The loop's latest state and status, so a battery report can redraw the notification. */
    @Volatile
    private var lastState: ConnectionState = ConnectionState.Connecting

    @Volatile
    private var lastStatusText: String? = null

    @Volatile
    private var connection: PhoneConnectionLoop? = null

    private val activeClient: ProtocolClient? get() = connection?.activeClient

    @Volatile
    private var destroyed = false

    @Volatile
    private var currentNetwork: Network? = null

    /** Wi-Fi and Ethernet networks, the only ones a Mac is reachable on directly (local mode). */
    private val localNetwork by lazy {
        LocalNetworkMonitor(applicationContext) { available -> onLocalNetworkChanged(available) }
    }

    /** Bonjour discovery of the Mac, running while the pairing's mode uses the local network. */
    private val localDiscovery by lazy {
        LocalDiscovery(applicationContext) {
            connection?.signalNetwork()
            waitSignal.trySend(Unit)
        }
    }

    // One send stream per service start (protocol/PROTOCOL-v2.md §4); it carries across reconnects.
    private val reliableStream = ReliableStream()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        instance = this
        LegacyCompanionCleanup.run(this)
        Updates.start(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (clipboardManager == null) {
            clipboardManager = ClipboardSyncManager(applicationContext) {
                dev.southstar21.droidtosh.clipboard.ClipboardPreference.isEnabled(applicationContext)
            }.also { it.start() }
        }
        // connectedDevice's runtime prerequisite is met by the CHANGE_NETWORK_STATE manifest permission.
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(notification),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        registerNetworkCallback()
        localNetwork.start()
        dev.southstar21.droidtosh.calls.CallManager.start(applicationContext)
        dev.southstar21.droidtosh.files.FileTransfers.start(applicationContext, scope)
        dev.southstar21.droidtosh.device.PhoneStatus.start(applicationContext, scope)
        dev.southstar21.droidtosh.device.FindPhone.start(applicationContext, scope)
        dev.southstar21.droidtosh.link.Links.start(applicationContext, scope)
        if (modeSyncJob?.isActive != true) {
            modeSyncJob = scope.launch {
                TransportHub.readySession.collect { session ->
                    if (session == null || !ModeSync.pending(applicationContext)) return@collect
                    val mode = runCatching { CredentialStore(applicationContext).load() }.getOrNull()?.mode
                        ?: return@collect
                    ModeSync.send(applicationContext, mode)
                }
            }
        }
        if (stateJob?.isActive != true) {
            stateJob = scope.launch { state.collect { diagnostics.onState(diagnosticsLabel(it)) } }
        }
        if (loopJob?.isActive != true) {
            loopJob = scope.launch { connectionLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        instance = null
        clipboardManager?.stop()
        clipboardManager = null
        networkCallback?.let { callback ->
            runCatching {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
            }
        }
        networkCallback = null
        localNetwork.stop()
        localDiscovery.close()
        loopJob?.cancel()
        dev.southstar21.droidtosh.files.FileTransfers.stop()
        dev.southstar21.droidtosh.device.PhoneStatus.stop()
        dev.southstar21.droidtosh.device.FindPhone.stop()
        dev.southstar21.droidtosh.link.Links.stop()
        scope.cancel()
        // The loop is blocked in a socket read that coroutine cancellation can't interrupt.
        activeClient?.let(::closeInBackground)
        TransportHub.releaseStream(reliableStream)
        dev.southstar21.droidtosh.calls.CallManager.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private suspend fun connectionLoop() {
        val credentialStore = CredentialStore(applicationContext)
        val pushTokens = PushTokenStore(applicationContext)
        // Start Bonjour early so the first local attempt already has results.
        runCatching { credentialStore.load() }.getOrNull()
            ?.takeIf { it.mode.usesLocal && localNetwork.available }
            ?.let { localDiscovery.start(it.fingerprint) }
        val loop = PhoneConnectionLoop(
            host = object : PhoneConnectionLoop.Host {
                override fun loadCredentials() = credentialStore.load()
                override fun fcmToken(): String? = pushTokens.joinToken()
                override fun deviceName(): String = deviceDisplayName(applicationContext)
                override fun hello(deviceName: String): Hello = Hello.newBuilder()
                    .setDeviceName(deviceName)
                    .setAndroidVersion(Build.VERSION.RELEASE ?: "unknown")
                    .setAppVersion(APP_VERSION)
                    .addAllCapabilities(Capabilities.SUPPORTED)
                    .build()
                override fun onState(state: ConnectionState, statusText: String?) {
                    mutableState.value = state
                    if (state is ConnectionState.Connected && state.macName.isNotBlank()) {
                        lastMacName = state.macName
                        val fingerprint = runCatching { credentialStore.load() }.getOrNull()?.fingerprint
                        ShareTarget.onMacName(applicationContext, fingerprint, state.macName)
                    }
                    lastState = state
                    lastStatusText = statusText
                    refreshNotification()
                }
                override fun onMacBattery(battery: MacBattery?) {
                    if (battery == macBattery) return
                    macBattery = battery
                    refreshNotification()
                }
                override fun onConnectionSettings(settings: ConnectionSettings): Boolean {
                    // A mode the user picked on the phone wins until the Mac has acknowledged it.
                    if (ModeSync.pending(applicationContext)) return false
                    val mode = ConnectionMode.fromWire(settings.mode) ?: return false
                    val changed = runCatching {
                        credentialStore.applyMacSettings(
                            mode,
                            settings.relayHost,
                            settings.relayPort,
                            settings.relayFingerprint.lowercase(),
                        )
                    }.getOrDefault(false)
                    if (changed) {
                        if (!mode.usesLocal) localDiscovery.stop()
                        mutablePairingRevision.value += 1
                    }
                    return changed
                }
                override fun onNotPaired() {
                    ShareTarget.remove(applicationContext)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                override val isDestroyed: Boolean get() = destroyed
                override fun localNetworkAvailable(): Boolean = localNetwork.available
                override suspend fun localCandidates(credentials: PairingCredentials): List<LocalEndpoint> {
                    localDiscovery.start(credentials.fingerprint)
                    // Give a just-started discovery a moment to resolve the Mac.
                    val sinceStart = System.currentTimeMillis() - localDiscovery.startedAtMs
                    if (localDiscovery.endpoints().isEmpty() && sinceStart < DISCOVERY_GRACE_MS) {
                        withTimeoutOrNull(DISCOVERY_GRACE_MS - sinceStart) {
                            while (localDiscovery.endpoints().isEmpty()) delay(100)
                        }
                    }
                    return localDiscovery.endpoints() + super.localCandidates(credentials)
                }
            },
            scope = scope,
            reliableStream = reliableStream,
            waitPolicy = WaitModePolicy(pushAvailable = {
                // A relay that refused the token never sends a wake-up, so the phone has to poll.
                pushTokens.provider() != WakeProvider.NONE && !runCatching {
                    val credentials = credentialStore.load()
                    credentials != null && pushTokens.refusals(APP_VERSION).refused(
                        RelayTokenRefusals.relayKey(credentials.host, credentials.port, credentials.relayFingerprint),
                        pushTokens.joinToken(),
                    )
                }.getOrDefault(false)
            }),
            waitSignal = waitSignal,
            tokenRefusals = pushTokens.refusals(APP_VERSION),
        )
        connection = loop
        loop.run()
    }

    /**
     * Wi-Fi or Ethernet came or went. Without one, Bonjour discovery stops (nothing to find) and local
     * mode waits; when one appears the loop is woken at once and discovery resumes.
     */
    private fun onLocalNetworkChanged(available: Boolean) {
        if (destroyed) return
        if (available) {
            runCatching { CredentialStore(applicationContext).load() }.getOrNull()
                ?.takeIf { it.mode.usesLocal }
                ?.let { localDiscovery.start(it.fingerprint) }
        } else {
            localDiscovery.stop()
        }
        connection?.signalNetwork()
        waitSignal.trySend(Unit)
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val previous = currentNetwork
                currentNetwork = network
                if (previous != null && previous != network) {
                    diagnostics.onNetworkChange("default network changed")
                    // A socket bound to the old default network would otherwise sit dead until the read timeout.
                    activeClient?.let { client ->
                        diagnostics.onSessionEnd(DisconnectReason.NETWORK_CHANGE)
                        closeInBackground(client)
                    }
                }
                connection?.signalNetwork()
                waitSignal.trySend(Unit)
            }
        }
        networkCallback = callback
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Connection", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(content: NotificationContent): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setSmallIcon(R.drawable.ic_brand_glyph)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_send),
                    "Send clipboard",
                    PendingIntent.getActivity(
                        this,
                        2,
                        Intent(this, SendClipboardActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).build()
            )
            .build()
    }

    private fun refreshNotification() {
        // The battery belongs to a live session; it is not shown once the Mac is gone.
        val battery = macBattery.takeIf { lastState is ConnectionState.Connected }
        ConnectionNotificationText.forState(lastState, lastStatusText, lastMacName, battery)?.let(::updateNotification)
    }

    private fun updateNotification(content: NotificationContent) {
        if (destroyed || content == notification) return
        notification = content
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(content))
    }

    private fun repostConnectionNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(notification))
    }

    /** Drops the current session (if any) and skips the backoff or wait so a new attempt starts now. */
    private fun forceReconnect() {
        val client = activeClient
        if (client != null) {
            diagnostics.onSessionEnd(DisconnectReason.MANUAL)
            closeInBackground(client)
        } else {
            diagnostics.onInfo("reconnect requested")
        }
        connection?.signalNetwork()
        waitSignal.trySend(Unit)
    }

    private fun closeInBackground(client: ProtocolClient) = PhoneConnectionLoop.closeInBackground(client)

    companion object {
        val APP_VERSION: String = BuildConfig.VERSION_NAME
        private const val DISCOVERY_GRACE_MS = 2_000L
        private const val CHANNEL_ID = "connection"
        const val NOTIFICATION_ID = 1

        @Volatile
        private var instance: ConnectionService? = null

        private val diagnostics get() = Diagnostics.recorder

        private fun diagnosticsLabel(state: ConnectionState): String = when (state) {
            ConnectionState.NotPaired -> "Not paired"
            ConnectionState.Connecting -> "Connecting"
            is ConnectionState.Connected -> {
                val name = if (state.macName.isBlank()) "Connected" else "Connected to ${state.macName}"
                if (state.path == SessionPath.LOCAL) "$name via local network" else name
            }
            is ConnectionState.Disconnected -> "Disconnected (${state.reason})"
        }

        /** "Reconnect now" from diagnostics; starts the service if it isn't running. */
        fun reconnectNow(context: Context) {
            val service = instance
            if (service == null) start(context) else service.forceReconnect()
        }

        fun repostNotification() {
            instance?.repostConnectionNotification()
        }

        private val mutablePairingRevision = MutableStateFlow(0)

        /** Bumped when the connection loop changed the stored pairing (the Mac's mode, §1.6). */
        val pairingRevision: StateFlow<Int> = mutablePairingRevision.asStateFlow()

        private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.NotPaired)
        val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

        private val waitSignal = Channel<Unit>(Channel.CONFLATED)

        fun wakeForMacOnline() {
            waitSignal.trySend(Unit)
        }

        /**
         * Starts the foreground service. From the background this only works while Android grants an
         * exemption (battery optimization off, high-priority FCM message, BOOT_COMPLETED, visible UI); a
         * refusal is recorded instead of crashing the caller.
         */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, ConnectionService::class.java))
            true
        } catch (error: ForegroundServiceStartNotAllowedException) {
            android.util.Log.w("DroidsyncConn", "foreground service start not allowed", error)
            diagnostics.onServiceStartBlocked(error.message ?: "not allowed from background")
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConnectionService::class.java))
        }

        fun restart(context: Context) {
            stop(context)
            start(context)
        }
    }
}

private fun deviceDisplayName(context: Context): String {
    val resolver = context.contentResolver
    val candidates = listOf(
        runCatching { Settings.Global.getString(resolver, "device_name") }.getOrNull(),
        runCatching { Settings.Secure.getString(resolver, "bluetooth_name") }.getOrNull(),
        Build.MODEL,
    )
    return candidates.firstOrNull { !it.isNullOrBlank() }?.trim() ?: "Android"
}
