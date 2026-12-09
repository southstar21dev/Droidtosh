package dev.southstar21.droidtosh.transport

/** Title and body of the ongoing connection notification. */
data class NotificationContent(val title: String, val text: String)

/** The Mac's battery as it last reported it (protocol/PROTOCOL-v2.md §8.4). */
data class MacBattery(val percent: Int, val charging: Boolean) {
    val text: String get() = if (charging) "$percent%, charging" else "$percent%"
}

object ConnectionNotificationText {
    const val APP_TITLE = "Droidtosh"

    /**
     * Maps a connection state to the ongoing notification. [statusText] is the loop's plain status, used
     * whenever the state has no more specific wording. [macName] is the last Mac this phone connected to,
     * or empty when unknown. [macBattery] is the connected Mac's battery, or null when it has none or
     * hasn't said.
     */
    fun forState(
        state: ConnectionState,
        statusText: String?,
        macName: String = "",
        macBattery: MacBattery? = null,
    ): NotificationContent? {
        val mac = macName.ifBlank { "Mac" }
        when (state) {
            is ConnectionState.Connected -> {
                val name = state.macName.ifBlank { macName }
                val title = if (name.isBlank()) "Connected" else "Connected to $name"
                val path = if (state.path == SessionPath.LOCAL) "local network" else "relay"
                val text = macBattery?.let { "Battery ${it.text} ($path)" } ?: "Via $path"
                return NotificationContent(title, text)
            }
            is ConnectionState.Disconnected -> when (state.cause) {
                DisconnectCause.MacAsleepOrOffline ->
                    return NotificationContent("$mac is asleep", "Connects when it wakes up or Droidtosh opens")
                DisconnectCause.MacNotOnNetwork ->
                    return NotificationContent("$mac not found", "It may be asleep or on another network")
                DisconnectCause.RelayUnreachable ->
                    return NotificationContent("Relay unreachable", "Check the internet connection")
                DisconnectCause.NoWifiLocal ->
                    return NotificationContent("No Wi-Fi", "Local mode resumes when Wi-Fi is back")
                DisconnectCause.PairingExpired ->
                    return NotificationContent("Pairing expired", "Scan the pairing code on the Mac again")
                else -> Unit
            }
            else -> Unit
        }
        return statusText?.let { NotificationContent(APP_TITLE, it) }
    }
}
