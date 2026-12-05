package dev.underdot.pocketmemory.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayNameTest {
    @Test
    fun usesTheNameAndNeverTheElementId() {
        val named = GraphNode("4:rl-id:n0", listOf("Platform"), mapOf("name" to "Telegram"))
        assertEquals("Telegram", named.displayName())

        val missing = GraphNode("4:rl-id:n0", listOf("Platform"), emptyMap())
        assertEquals("Platform", missing.displayName())

        val raw = GraphNode("4:rl-id:n0", listOf("Channel"), mapOf("name" to "4:rl-id:n0"))
        assertEquals("Channel", raw.displayName())
    }
}
