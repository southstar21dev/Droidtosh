package dev.southstar21.droidtosh.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionNotificationTextTest {
    private fun asleep() = ConnectionState.Disconnected("Mac asleep", DisconnectCause.MacAsleepOrOffline)

    @Test
    fun macAsleepWithoutNameSaysMacIsAsleep() {
        val content = ConnectionNotificationText.forState(asleep(), "Waiting for Mac")!!
        assertEquals("Mac is asleep", content.title)
        assertEquals("Connects when it wakes up or Droidtosh opens", content.text)
    }

    @Test
    fun macAsleepUsesKnownName() {
        val content = ConnectionNotificationText.forState(asleep(), "Waiting for Mac", "MacBook Pro")!!
        assertEquals("MacBook Pro is asleep", content.title)
    }

    @Test
    fun otherCausesGetPlainWords() {
        fun title(cause: DisconnectCause) =
            ConnectionNotificationText.forState(ConnectionState.Disconnected("x", cause), "Disconnected - reconnecting")!!.title
        assertEquals("Relay unreachable", title(DisconnectCause.RelayUnreachable))
        assertEquals("No Wi-Fi", title(DisconnectCause.NoWifiLocal))
        assertEquals("Pairing expired", title(DisconnectCause.PairingExpired))
        assertEquals("Mac not found", title(DisconnectCause.MacNotOnNetwork))
    }

    @Test
    fun connectedNamesTheMacAndThePath() {
        assertEquals(
            NotificationContent("Connected", "Via relay"),
            ConnectionNotificationText.forState(ConnectionState.Connected("Pixel"), "Connected"),
        )
        assertEquals(
            NotificationContent("Connected to MacBook Pro", "Via local network"),
            ConnectionNotificationText.forState(
                ConnectionState.Connected("Pixel", macName = "MacBook Pro", path = SessionPath.LOCAL),
                "Connected to MacBook Pro via local network",
            ),
        )
    }

    @Test
    fun connectedShowsTheMacBattery() {
        val state = ConnectionState.Connected("Pixel", macName = "MacBook Pro")
        assertEquals(
            NotificationContent("Connected to MacBook Pro", "Battery 74% (relay)"),
            ConnectionNotificationText.forState(state, null, macBattery = MacBattery(74, charging = false)),
        )
        assertEquals(
            "Battery 100%, charging (relay)",
            ConnectionNotificationText.forState(state, null, macBattery = MacBattery(100, charging = true))!!.text,
        )
    }

    @Test
    fun otherStatesKeepTheirStatusText() {
        assertEquals(
            NotificationContent("Droidtosh", "Connecting"),
            ConnectionNotificationText.forState(ConnectionState.Connecting, "Connecting"),
        )
        assertEquals(
            NotificationContent("Droidtosh", "Disconnected - reconnecting"),
            ConnectionNotificationText.forState(
                ConnectionState.Disconnected("x", DisconnectCause.Other), "Disconnected - reconnecting",
            ),
        )
    }

    @Test
    fun noStatusTextAndNoSpecificCauseMeansNoChange() {
        assertNull(ConnectionNotificationText.forState(ConnectionState.NotPaired, null))
    }
}
