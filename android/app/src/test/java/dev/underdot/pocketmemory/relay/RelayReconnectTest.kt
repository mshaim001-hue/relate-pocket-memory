package dev.underdot.pocketmemory.relay

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayReconnectTest {
    @Test
    fun delayDoublesThenCaps() {
        assertEquals(2_000L, retryDelayMs(0))
        assertEquals(4_000L, retryDelayMs(1))
        assertEquals(8_000L, retryDelayMs(2))
        assertEquals(16_000L, retryDelayMs(3))
        assertEquals(32_000L, retryDelayMs(4))
        assertEquals(60_000L, retryDelayMs(5))
        assertEquals(60_000L, retryDelayMs(12))
    }

    @Test
    fun reconnectsOnlyWhileATokenIsKept() {
        assertTrue(SavedRelay("https://relay.example", "tok", wanted = true).canReconnect())
        assertFalse(SavedRelay("https://relay.example", "", wanted = true).canReconnect())
        assertFalse(SavedRelay("https://relay.example", "tok", wanted = false).canReconnect())
        assertFalse(SavedRelay("", "tok", wanted = true).canReconnect())
    }

    @Test
    fun manifestStartsTheRelayAfterBootAndUpdate() {
        val xml = File("src/main/AndroidManifest.xml").readText()
        assertTrue(xml.contains("RECEIVE_BOOT_COMPLETED"))
        assertTrue(xml.contains("ACCESS_NETWORK_STATE"))
        assertTrue(xml.contains("RelayBootReceiver"))
        assertTrue(xml.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue(xml.contains("android.intent.action.MY_PACKAGE_REPLACED"))
    }
}
