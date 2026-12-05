package dev.underdot.pocketmemory.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalRuleTest {
    @Test
    fun allowSimilarStoresARuleLinkedToTheChange() {
        val store = InMemoryGraphStore()
        val first = store.proposeWrite("CREATE (:Post {name:'a', views:1})", "cover a gap", "agent-a")
        assertEquals(ProposalStatus.PENDING, first.status)
        assertTrue(first.canRemember)
        assertTrue(store.snapshot().nodes.none { it.properties["name"] == "a" })

        val allowed = store.allowSimilar(first.id)
        assertEquals(ProposalStatus.APPROVED, allowed.status)
        val rule = store.rules().single()
        assertEquals("agent-a", rule.agent)
        assertEquals(first.shape, rule.shape)
        assertEquals(first.id, rule.changeId)
        assertEquals(0, rule.autoApproved)
        assertFalse(rule.revoked)
        val link = store.snapshot().relationships.single { it.type == Provenance.CREATED_FROM }
        assertEquals(rule.id, link.fromId)
        assertEquals(first.id, link.toId)
        val ruleNode = store.snapshot().nodes.first { it.id == rule.id }
        assertTrue("Rule" in ruleNode.labels)
        assertFalse(ruleNode.properties["shape"].orEmpty().contains("views"))
    }

    @Test
    fun aLaterWriteWithDifferentLiteralsIsAutoApprovedUntilTheRuleIsRevoked() {
        val store = InMemoryGraphStore()
        val before = contentIds(store)
        val first = store.proposeWrite("CREATE (:Post {name:'a'})", "", "agent-a")
        store.allowSimilar(first.id)

        val second = store.proposeWrite("CREATE (:Post {name:'totally different', views:999})", "again", "agent-a")
        assertEquals(ProposalStatus.AUTO_APPROVED, second.status)
        assertEquals(first.shape, second.shape)
        assertEquals(store.rules().single().id, second.ruleId)
        assertEquals(1, store.rules().single().autoApproved)
        assertEquals(before, contentIds(store))
        assertTrue(store.snapshot().relationships.any { it.type == Provenance.APPROVED_BY && it.fromId == second.id })

        val otherAgent = store.proposeWrite("CREATE (:Post {name:'a'})", "", "agent-b")
        assertEquals(ProposalStatus.PENDING, otherAgent.status)
        val otherLabel = store.proposeWrite("CREATE (:Channel {name:'a'})", "", "agent-a")
        assertEquals(ProposalStatus.PENDING, otherLabel.status)

        store.revokeRule(store.rules().single().id)
        assertTrue(store.rules().single().revoked)
        val afterRevoke = store.proposeWrite("CREATE (:Post {views:3})", "", "agent-a")
        assertEquals(ProposalStatus.PENDING, afterRevoke.status)
    }

    @Test
    fun deleteIsNeverAutoApprovedEvenWhenARuleHasThatShape() {
        val store = InMemoryGraphStore()
        val statement = "MATCH (n:Post) DETACH DELETE n"
        val shape = approvalShape(statement, classifyCypher(statement))!!
        store.upsertNode(
            GraphNode(
                id = "",
                labels = listOf(Provenance.RULE),
                properties = mapOf(
                    "name" to "Rule",
                    "agent" to "agent-a",
                    "shape" to shape.canonical(),
                    "createdAt" to "2026-12-05T00:00:00Z",
                ),
            ),
        )
        val proposal = store.proposeWrite(statement, "cleanup", "agent-a")
        assertEquals(ProposalStatus.PENDING, proposal.status)
        assertFalse(proposal.canRemember)
        assertTrue(runCatching { store.allowSimilar(proposal.id) }.isFailure)
        val rejected = store.reject(proposal.id)
        assertEquals(ProposalStatus.REJECTED, rejected.status)
        assertTrue(store.snapshot().nodes.none { "SmokeTest" in it.labels })
    }

    @Test
    fun aQueuedSmokeTestCanBeRejectedWithoutChangingTheGraph() {
        val store = InMemoryGraphStore()
        val before = contentIds(store)
        val session = dev.underdot.pocketmemory.relay.RelaySession(
            dev.underdot.pocketmemory.mcp.McpProtocol(store),
        )
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"propose_write","arguments":{"statement":"CREATE (:SmokeTest {n:1})","agent":"smoke"}}}"""
        val reply = session.onMessage("""{"type":"rpc","id":"queued-smoke","body":${jsonString(body)}}""")
        val frame = Json.parseToJsonElement(reply!!).jsonObject
        val result = Json.parseToJsonElement(frame["body"]!!.jsonPrimitive.content).jsonObject
        assertFalse(result["result"]!!.jsonObject["isError"]!!.jsonPrimitive.content.toBoolean())
        val text = result["result"]!!.jsonObject["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("false", Json.parseToJsonElement(text).jsonObject["applied"]!!.jsonPrimitive.content)
        val proposal = store.snapshot().proposals.first { it.statement.contains("SmokeTest") }
        assertEquals(ProposalStatus.PENDING, proposal.status)
        assertTrue(proposal.canRemember)
        store.reject(proposal.id)
        assertEquals(ProposalStatus.REJECTED, store.snapshot().proposals.first { it.id == proposal.id }.status)
        assertEquals(before, contentIds(store))
        assertTrue(store.snapshot().nodes.none { "SmokeTest" in it.labels })
    }

    @Test
    fun demoSeedRunsOnceAndIncludesTheContentGraph() {
        val store = InMemoryGraphStore()
        val names = store.snapshot().nodes.filter(Provenance::isContent).map { it.name }.toSet()
        assertTrue(names.contains("@harnessfirst"))
        assertTrue(names.contains("@harnessfirst_ru"))
        assertTrue(names.contains("TikTok"))
        assertTrue(names.contains("YouTube"))
        assertTrue(names.contains("Relate"))
        assertTrue(store.snapshot().nodes.any { "Hackathon" in it.labels })
        assertTrue(store.snapshot().nodes.any { "Post" in it.labels })
        assertTrue(store.snapshot().relationships.any { it.type == "ON_PLATFORM" })
        assertTrue(store.snapshot().relationships.any { it.type == "PUBLISHED_ON" })
        val count = store.snapshot().nodes.size
        seedDemoIfEmpty(store)
        assertEquals(count, store.snapshot().nodes.size)
        assertTrue(store.snapshot().proposals.isEmpty())
    }

    private fun contentIds(store: GraphStore): Set<String> =
        store.snapshot().nodes.filter(Provenance::isContent).map { it.id }.toSet()

    private fun jsonString(value: String): String =
        buildString {
            append('"')
            value.forEach { char ->
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    else -> append(char)
                }
            }
            append('"')
        }
}
