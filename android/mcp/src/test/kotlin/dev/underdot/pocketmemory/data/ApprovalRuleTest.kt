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
    fun alwaysAllowAppliesPendingMatchesInCreatedOrder() {
        val store = InMemoryGraphStore()
        val earlier = store.proposeWrite(hackathonWrites[1], "p3", "agent-a")
        val later = store.proposeWrite(hackathonWrites[2], "p4", "agent-a")
        val chosen = store.proposeWrite(hackathonWrites[0], "p2", "agent-a")
        val otherAgent = store.proposeWrite(hackathonWrites[0], "other", "agent-b")
        val otherShape = store.proposeWrite("CREATE (:Post {name:'x'})", "", "agent-a")
        assertEquals(chosen.shape, earlier.shape)
        assertEquals(chosen.shape, later.shape)
        assertEquals(
            "ops:MERGE,SET|labels:Hackathon,Person,Platform|rels:HOSTED_ON,PARTICIPATES_IN",
            chosen.shape,
        )

        store.allowSimilar(chosen.id)

        val snap = store.snapshot()
        assertEquals(ProposalStatus.APPROVED, snap.proposals.first { it.id == chosen.id }.status)
        val rule = store.rules().single { !it.revoked }
        assertEquals(chosen.shape, rule.shape)
        val expectedOrder = listOf(earlier, later)
            .sortedWith(compareBy({ it.proposedAt }, { it.id }))
            .map { it.id }
        val approvedBy = snap.relationships
            .filter { it.type == Provenance.APPROVED_BY && it.toId == rule.id }
            .map { it.fromId }
        assertEquals(expectedOrder, approvedBy)
        for (id in expectedOrder) {
            val proposal = snap.proposals.first { it.id == id }
            assertEquals(ProposalStatus.AUTO_APPROVED, proposal.status)
            assertEquals(rule.id, proposal.ruleId)
        }
        assertEquals(2, rule.autoApproved)
        assertEquals(ProposalStatus.PENDING, snap.proposals.first { it.id == otherAgent.id }.status)
        assertEquals(ProposalStatus.PENDING, snap.proposals.first { it.id == otherShape.id }.status)

        val incoming = store.proposeWrite(
            "MERGE (a:Person {name:'new'})\nMERGE (b:Hackathon {name:'new'})\nMERGE (c:Platform {name:'new'})\nMERGE (b)-[:HOSTED_ON]->(c)\nMERGE (a)-[:PARTICIPATES_IN]->(b)\nSET b.phase = 'live'",
            "after the rule",
            "agent-a",
        )
        assertEquals(ProposalStatus.AUTO_APPROVED, incoming.status)
        assertEquals(rule.id, incoming.ruleId)
        assertEquals(3, store.rules().single { it.id == rule.id }.autoApproved)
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

    private val hackathonWrites = listOf(
        """
        MERGE (h:Hackathon {name:'Relate'})
        MERGE (person:Person {name:'Max'})
        MERGE (platform:Platform {name:'YouTube'})
        MERGE (h)-[:HOSTED_ON]->(platform)
        MERGE (person)-[:PARTICIPATES_IN]->(h)
        SET h.status = 'open'
        """.trimIndent(),
        """
        MERGE (event:Hackathon {title:'Other', year:2026})
        MERGE (who:Person {email:'a@b.c'})
        MERGE (site:Platform {id:3})
        MERGE (event)-[:HOSTED_ON]->(site)
        MERGE (who)-[:PARTICIPATES_IN]->(event)
        SET event.note = 'later'
        """.trimIndent(),
        """
        MERGE   (platform:Platform{name:'Telegram'})
        MERGE (who:Person {name:'Ada'})
          MERGE (event:Hackathon {name:'X'})
        MERGE (event)-[:PARTICIPATES_IN]->(who)
        MERGE (event)-[hosted:HOSTED_ON]->(platform)
        SET   event.n = 1
        """.trimIndent(),
    )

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
