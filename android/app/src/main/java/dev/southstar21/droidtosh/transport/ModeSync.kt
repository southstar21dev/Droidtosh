package dev.southstar21.droidtosh.transport

import android.content.Context
import dev.southstar21.droidtosh.protocol.v1.ConnectionSettings

/**
 * A connection mode chosen on the phone that the Mac hasn't acknowledged yet (protocol/PROTOCOL-v2.md
 * §1.6). While one is pending the phone sends its mode on the next session and ignores the Mac's, so a
 * change made while disconnected isn't undone by the Mac's older setting.
 */
object ModeSync {
    private const val PREFS = "droidtosh_mode_sync"
    private const val KEY_PENDING = "pending"
    const val ACK_TIMEOUT_MS = 3_000L

    fun pending(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PENDING, false)

    fun setPending(context: Context, pending: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PENDING, pending).apply()
    }

    /** Tells the Mac about [mode]; returns true once it acknowledged, and clears the pending flag then. */
    suspend fun send(context: Context, mode: ConnectionMode): Boolean {
        val acked = TransportHub.sendAndAwaitAck(
            newEnvelope { setConnectionSettings(ConnectionSettings.newBuilder().setMode(mode.wire)) },
            ACK_TIMEOUT_MS,
        )
        if (acked) setPending(context, false)
        return acked
    }
}
