package dev.underdot.pocketmemory.relay

import dev.underdot.pocketmemory.data.InMemoryGraphStore
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.mcp.McpProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class RelaySessionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun rpcFrameUsesTheMcpHandlerAndDoesNotApplyAWrite() {
        val store = InMemoryGraphStore()
        val session = RelaySession(McpProtocol(store))
        val before = store.snapshot().nodes.count { "Change" !in it.labels && "Rule" !in it.labels }
        val reply = session.onMessage(
            """{"type":"rpc","id":"frame-1","body":"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"propose_write\",\"arguments\":{\"statement\":\"CREATE (:Topic {name:'agents'})\"}}}"}""",
        )
        val frame = json.parseToJsonElement(reply!!).jsonObject
        assertEquals("rpc_result", frame["type"]!!.jsonPrimitive.content)
        assertEquals("frame-1", frame["id"]!!.jsonPrimitive.content)
        val body = json.parseToJsonElement(frame["body"]!!.jsonPrimitive.content).jsonObject
        assertFalse(body["result"]!!.jsonObject["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(before, store.snapshot().nodes.count { "Change" !in it.labels && "Rule" !in it.labels })
        assertEquals(ProposalStatus.PENDING, store.snapshot().proposals.last().status)
    }

    @Test
    fun welcomeDoesNotProduceAFrame() {
        val session = RelaySession(McpProtocol(InMemoryGraphStore()))
        assertNull(session.onMessage("""{"type":"welcome","queued":0}"""))
    }

    @Test
    fun urlsPointAtThePhoneAndSnapshotPaths() {
        assertEquals("wss://relay.example/phone", phoneWebSocketUrl("https://relay.example"))
        assertEquals("wss://relay.example/phone", phoneWebSocketUrl("https://relay.example/"))
        assertEquals("ws://127.0.0.1:8787/phone", phoneWebSocketUrl("http://127.0.0.1:8787"))
        assertEquals("https://relay.example/snapshot", snapshotUrl("relay.example"))
    }

    @Test
    fun urlRejectsUserinfo() {
        val error = runCatching { phoneWebSocketUrl("https://user:secret@relay.example") }
        assertTrue(error.isFailure)
    }
}

class SnapshotCipherTest {
    @Test
    fun roundTripAndAWrongKeyFails() {
        val key = aesKey()
        val other = aesKey()
        val plaintext = "pocket.rl-bytes harnessfirst".encodeToByteArray()
        val payload = SnapshotCipher.encrypt(plaintext, key)
        assertEquals(SnapshotCipher.FORMAT, "aes-gcm-v1")
        assertFalse(payload.contentEquals(plaintext))
        assertTrue(String(SnapshotCipher.decrypt(payload, key), Charsets.UTF_8).contains("harnessfirst"))
        assertTrue(runCatching { SnapshotCipher.decrypt(payload, other) }.isFailure)
    }

    private fun aesKey(): SecretKey {
        val generator = KeyGenerator.getInstance("AES")
        generator.init(256)
        return generator.generateKey()
    }
}
