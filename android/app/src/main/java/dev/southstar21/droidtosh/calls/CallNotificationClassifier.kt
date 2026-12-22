package dev.southstar21.droidtosh.calls

import android.app.Notification
import android.app.PendingIntent
import dev.southstar21.droidtosh.protocol.v1.CallPhase

data class VoipCallSignal(
    val packageName: String,
    val title: String,
    val text: String,
    val actions: List<Notification.Action>,
    val actionIndices: Map<VoipAction, Int>,
    val isOngoing: Boolean,
) {
    /**
     * The button that does [role], or null when none is known to. Never a guess: pressing the wrong
     * one could answer a call the user meant to decline.
     */
    fun actionIndex(role: VoipAction): Int? = when (role) {
        VoipAction.ACCEPT -> actionIndices[VoipAction.ACCEPT]
        VoipAction.DECLINE -> actionIndices[VoipAction.DECLINE] ?: actionIndices[VoipAction.END]
        VoipAction.END -> actionIndices[VoipAction.END] ?: actionIndices[VoipAction.DECLINE]
    }
}

class CallNotificationClassifier(
    private val matcher: VoipActionMatcher,
    private val defaultDialerPackage: String? = null,
) {
    /**
     * The call [notification] stands for, or null when it is not a live call. [answeredCall] is true when
     * it updates a call already in progress, which keeps counting as one even with no buttons left.
     */
    fun classify(packageName: String, notification: Notification, answeredCall: Boolean = false): VoipCallSignal? {
        if (!defaultDialerPackage.isNullOrEmpty() && packageName == defaultDialerPackage) return null
        if (packageName == "android" ||
            packageName.startsWith("com.android.server") ||
            packageName.startsWith("com.android.internal")
        ) {
            return null
        }
        val actions = notification.actions.orEmpty().toList()
        // No titles: a button can carry a code or a name, and this log is part of shared diagnostics.
        android.util.Log.d("DroidsyncCalls", "classify pkg=$packageName category=${notification.category} actions=${actions.size}")
        val isCategoryCall = notification.category == Notification.CATEGORY_CALL
        val matches = matcher.match(
            packageName,
            actions,
            allowGeneric = isCategoryCall || matcher.hasProfile(packageName),
        ) + callStyleActions(notification, actions)
        val hasAnswerAndDecline =
            matches.containsKey(VoipAction.ACCEPT) &&
                (matches.containsKey(VoipAction.DECLINE) || matches.containsKey(VoipAction.END))
        val isOngoing = notification.flags and Notification.FLAG_ONGOING_EVENT != 0
        // An answered call swaps the incoming notification for an ongoing one with only "Hang up";
        // for a known calling app that is the call in progress even without CATEGORY_CALL.
        val isOngoingCall =
            isOngoing && matcher.hasProfile(packageName) && matches.containsKey(VoipAction.END)
        if (!isCategoryCall && !hasAnswerAndDecline && !isOngoingCall) return null
        if (isCategoryCall && !hasAnswerAndDecline && !isOngoing && !answeredCall &&
            !looksLikeLiveCall(notification, matches)
        ) {
            // A call-category notification that can't be answered or hung up and isn't ongoing is about a
            // call, not a call: a missed call, a call invite in a group chat, a "call back" reminder.
            // Treating it as ringing left the Mac's call panel up until the notification went away.
            return null
        }
        val extras = notification.extras
        return VoipCallSignal(
            packageName = packageName,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(),
            actions = actions,
            actionIndices = matches,
            isOngoing = isOngoing,
        )
    }

    /**
     * The buttons a CallStyle notification declares itself, whatever language they are in. They win over
     * the title tables, which only know some languages.
     */
    private fun callStyleActions(
        notification: Notification,
        actions: List<Notification.Action>,
    ): Map<VoipAction, Int> = CALL_STYLE_INTENTS.mapNotNull { (role, extra) ->
        val intent = notification.extras.getParcelable(extra, PendingIntent::class.java) ?: return@mapNotNull null
        val index = actions.indexOfFirst { it.actionIntent == intent }
        if (index >= 0) role to index else null
    }.toMap()

    /** A ringing call without the usual buttons still rings full screen or uses CallStyle. */
    private fun looksLikeLiveCall(notification: Notification, matches: Map<VoipAction, Int>): Boolean {
        // Not DECLINE alone: the generic table reads "Dismiss" as decline, and a missed call has one.
        if (VoipAction.ACCEPT in matches || VoipAction.END in matches) return true
        if (notification.fullScreenIntent != null) return true
        val callType = notification.extras.getInt(EXTRA_CALL_TYPE, CALL_TYPE_UNKNOWN)
        return callType in LIVE_CALL_TYPES
    }

    companion object {
        private val CALL_STYLE_INTENTS = listOf(
            VoipAction.ACCEPT to Notification.EXTRA_ANSWER_INTENT,
            VoipAction.DECLINE to Notification.EXTRA_DECLINE_INTENT,
            VoipAction.END to Notification.EXTRA_HANG_UP_INTENT,
        )

        /** Notification.EXTRA_CALL_TYPE and its values (API 31), spelled out so older SDKs compile. */
        private const val EXTRA_CALL_TYPE = "android.callType"
        private const val CALL_TYPE_UNKNOWN = 0
        private val LIVE_CALL_TYPES = setOf(1, 2, 3) // incoming, ongoing, screening

        fun phaseFor(signal: VoipCallSignal, wasActive: Boolean): CallPhase =
            when {
                signal.actionIndices.containsKey(VoipAction.ACCEPT) -> CallPhase.CALL_PHASE_RINGING
                signal.isOngoing || wasActive -> CallPhase.CALL_PHASE_ACTIVE
                else -> CallPhase.CALL_PHASE_RINGING
            }
    }
}
