package dev.underdot.pocketmemory.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthFramesTest {
    @Test
    fun readsAnAuthRequestAndTurnsTimeLeftIntoADeadline() {
        val frame = parseAuthFrame(
            """{"type":"auth_request","id":"a1","clientName":"Claude","clientDomain":null,"redirectHost":"claude.ai","redirectIsLoopback":false,"expiresInMs":300000}""",
            nowMs = 1_000L,
        ) as AuthFrame.Request
        assertEquals("Claude", frame.request.clientName)
        assertEquals("claude.ai", frame.request.redirectHost)
        assertEquals(301_000L, frame.request.deadlineMs)
        assertNull(frame.request.clientDomain)
    }

    @Test
    fun readsACancelAndIgnoresEverythingElse() {
        assertEquals(AuthFrame.Cancel("a1"), parseAuthFrame("""{"type":"auth_cancel","id":"a1"}""", 0L))
        assertNull(parseAuthFrame("""{"type":"welcome","queued":0}""", 0L))
        assertNull(parseAuthFrame("""{"type":"rpc","id":"x","body":"{}"}""", 0L))
        assertNull(parseAuthFrame("not json", 0L))
        assertNull(parseAuthFrame("""{"type":"auth_request","id":"a1"}""", 0L))
    }

    @Test
    fun encodesTheDecision() {
        assertEquals("""{"type":"auth_decision","id":"a1","decision":"allow"}""", encodeAuthDecision("a1", true))
        assertEquals("""{"type":"auth_decision","id":"a1","decision":"deny"}""", encodeAuthDecision("a1", false))
    }

    @Test
    fun inboxReplacesDuplicatesAndDropsExpiredCards() {
        var now = 0L
        val inbox = AuthInbox { now }
        fun request(id: String, deadline: Long) = AuthRequest(id, "Agent", null, "host", false, deadline)
        inbox.add(request("a", 1_000))
        inbox.add(request("a", 2_000))
        inbox.add(request("b", 500))
        assertEquals(listOf("a", "b"), inbox.pending.value.map { it.id })
        assertEquals(2_000L, inbox.pending.value.first().deadlineMs)
        now = 600
        inbox.prune()
        assertEquals(listOf("a"), inbox.pending.value.map { it.id })
        inbox.remove("a")
        assertTrue(inbox.pending.value.isEmpty())
    }

    @Test
    fun readsTheAgentList() {
        val agents = parseAgents(
            """{"agents":[{"clientId":"c1","name":"Claude","connectedAt":10,"lastUsedAt":20,"grants":1},{"clientId":"c2","name":"","connectedAt":5,"lastUsedAt":null,"grants":1}]}""",
        )
        assertEquals(listOf("Claude", "c2"), agents.map { it.name })
        assertEquals(20L, agents[0].lastUsedAtMs)
        assertNull(agents[1].lastUsedAtMs)
        assertTrue(parseAgents("oops").isEmpty())
    }

    @Test
    fun buildsRelayUrls() {
        assertEquals("https://r.example/agents", agentsUrl("r.example/"))
        assertEquals("http://127.0.0.1:8787/agents/revoke", agentsRevokeUrl("http://127.0.0.1:8787"))
        assertTrue(runCatching { agentsUrl("https://u:p@r.example") }.isFailure)
        assertEquals("""{"clientId":"c1"}""", revokeBody("c1"))
    }
}
