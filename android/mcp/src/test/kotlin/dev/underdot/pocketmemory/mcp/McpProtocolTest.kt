package dev.underdot.pocketmemory.mcp

import dev.underdot.pocketmemory.data.InMemoryGraphStore
import dev.underdot.pocketmemory.data.ProposalStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class McpProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun initializeAndListTools() {
        val protocol = McpProtocol(InMemoryGraphStore())
        val init = json.parseToJsonElement(protocol.handle("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""")!!)
            .jsonObject
        assertEquals("pocket-memory", init["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val listed = json.parseToJsonElement(protocol.handle("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")!!)
            .jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("get_schema", "read_cypher", "propose_write"), listed)
    }

    @Test
    fun notificationHasNoBody() {
        val protocol = McpProtocol(InMemoryGraphStore())
        assertNull(protocol.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
    }

    @Test
    fun readCypherReturnsRowsAndRefusesWrites() {
        val store = InMemoryGraphStore()
        val protocol = McpProtocol(store)
        val before = contentIds(store)

        val read = call(protocol, "read_cypher", """{"query":"MATCH (n) RETURN n"}""")
        assertFalse(read["isError"]!!.jsonPrimitive.boolean)
        val text = read["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("harnessfirst"))

        val refused = call(protocol, "read_cypher", """{"query":"CREATE (:Topic {name:'agents'})"}""")
        assertTrue(refused["isError"]!!.jsonPrimitive.boolean)
        assertTrue(refused["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content.contains("refused"))
        assertEquals(before, contentIds(store))
        assertTrue(store.snapshot().nodes.none { it.properties["name"] == "agents" })
    }

    @Test
    fun proposeWriteDoesNotApplyUntilAndAfterApprovalOnTheStub() {
        val store = InMemoryGraphStore()
        val protocol = McpProtocol(store)
        val before = contentIds(store)

        val proposed = call(
            protocol,
            "propose_write",
            """{"statement":"CREATE (:Topic {name:'agents'})","reason":"cover the gap","agent":"cursor"}""",
        )
        assertFalse(proposed["isError"]!!.jsonPrimitive.boolean)
        val text = proposed["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("\"applied\":false"))
        val id = json.parseToJsonElement(text).jsonObject["id"]!!.jsonPrimitive.content

        assertEquals(before, contentIds(store))
        assertTrue(store.snapshot().nodes.none { it.properties["name"] == "agents" })
        assertEquals(ProposalStatus.PENDING, store.snapshot().proposals.first { it.id == id }.status)

        val approved = store.approve(id)
        assertEquals(ProposalStatus.APPROVED, approved.status)
        assertTrue(store.snapshot().nodes.none { it.properties["name"] == "agents" })
    }

    @Test
    fun getSchemaListsSeedLabels() {
        val protocol = McpProtocol(InMemoryGraphStore())
        val result = call(protocol, "get_schema", "{}")
        val text = result["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("Platform"))
        assertTrue(text.contains("PUBLISHED_ON"))
    }

    @Test
    fun httpPostRoundTrip() {
        val store = InMemoryGraphStore()
        val server = McpServer(store)
        val port = server.start(port = 0, host = "127.0.0.1")
        try {
            val client = HttpClient.newHttpClient()
            val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/mcp"))
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"get_schema","arguments":{}}}""",
                    ),
                )
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            assertEquals(200, response.statusCode())
            assertTrue(response.body().contains("Platform"))
        } finally {
            server.stop()
        }
    }

    private fun contentIds(store: dev.underdot.pocketmemory.data.GraphStore): Set<String> =
        store.snapshot().nodes
            .filter { "Change" !in it.labels && "Rule" !in it.labels }
            .map { it.id }
            .toSet()

    private fun call(protocol: McpProtocol, name: String, arguments: String) =
        json.parseToJsonElement(
            protocol.handle(
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$arguments}}""",
            )!!,
        ).jsonObject["result"]!!.jsonObject
}
