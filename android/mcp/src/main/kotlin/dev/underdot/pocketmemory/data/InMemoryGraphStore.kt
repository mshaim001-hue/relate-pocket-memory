package dev.underdot.pocketmemory.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory graph used when `librelate_ffi.so` is not loaded.
 * Change and Rule nodes are stored here. Arbitrary Cypher is not executed:
 * approving a proposal records the decision and leaves the content graph as it was.
 */
class InMemoryGraphStore : GraphStore {
    private val lock = Any()
    private val nodes = linkedMapOf<String, GraphNode>()
    private val relationships = linkedMapOf<String, GraphRelationship>()
    private val ids = AtomicLong(1)
    private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    override val updates: SharedFlow<Unit> = ticks.asSharedFlow()

    init {
        seedDemoIfEmpty(this)
    }

    override fun snapshot(): StoreSnapshot = synchronized(lock) {
        val nodeList = nodes.values.toList()
        val relList = relationships.values.toList()
        StoreSnapshot(
            backend = "stub",
            backendDetail = "In-memory graph. Relate is not loaded in this process, so Cypher is not executed.",
            nodes = nodeList,
            relationships = relList,
            proposals = Provenance.proposalsFrom(nodeList, relList),
            rules = Provenance.rulesFrom(nodeList, relList),
        )
    }

    override fun search(query: String): List<GraphNode> = synchronized(lock) {
        val needle = query.trim().lowercase()
        val content = nodes.values.filter(Provenance::isContent)
        if (needle.isEmpty()) return content.toList()
        content.filter { node ->
            node.labels.any { it.lowercase().contains(needle) } ||
                node.name.lowercase().contains(needle) ||
                node.properties.values.any { it.lowercase().contains(needle) }
        }
    }

    override fun relationshipsOf(nodeId: String): List<GraphRelationship> = synchronized(lock) {
        relationships.values.filter { it.fromId == nodeId || it.toId == nodeId }
    }

    override fun upsertNode(node: GraphNode): GraphNode = synchronized(lock) {
        val id = node.id.ifBlank { "n${ids.getAndIncrement()}" }
        val stored = node.copy(id = id)
        nodes[id] = stored
        touch()
        stored
    }

    override fun upsertRelationship(relationship: GraphRelationship): GraphRelationship = synchronized(lock) {
        require(nodes.containsKey(relationship.fromId)) { "unknown from node ${relationship.fromId}" }
        require(nodes.containsKey(relationship.toId)) { "unknown to node ${relationship.toId}" }
        val id = relationship.id.ifBlank { "r${ids.getAndIncrement()}" }
        val stored = relationship.copy(id = id)
        relationships[id] = stored
        touch()
        stored
    }

    override fun schema(): SchemaInfo = synchronized(lock) {
        SchemaInfo(
            labels = nodes.values.flatMap { it.labels }.distinct().sorted(),
            relationshipTypes = relationships.values.map { it.type }.distinct().sorted(),
        )
    }

    override fun classify(statement: String): StatementKind = classifyCypher(statement)

    override fun readCypher(statement: String): CypherResult {
        val kind = classify(statement)
        if (kind != StatementKind.READ) {
            throw IllegalArgumentException("refused: classify=$kind")
        }
        return synchronized(lock) {
            val lower = statement.lowercase()
            if (lower.contains("-[") || lower.contains("type(r)") || lower.contains("relationship")) {
                CypherResult(
                    columns = listOf("id", "type", "from", "to"),
                    rows = relationships.values.map { rel ->
                        listOf(rel.id, rel.type, rel.fromId, rel.toId)
                    },
                )
            } else {
                CypherResult(
                    columns = listOf("id", "labels", "name"),
                    rows = nodes.values.map { node ->
                        listOf(node.id, node.labels.joinToString(":"), node.name)
                    },
                )
            }
        }
    }

    override fun proposeWrite(statement: String, reason: String, agent: String): WriteProposal =
        synchronized(lock) {
            val shape = shapeOf(statement)
            val canonical = shape.canonical()
            val rule = if (shape.canRemember) {
                activeRule(agent, canonical)
            } else {
                null
            }
            val now = Instant.now().toString()
            if (rule != null) {
                val change = insertChange(
                    statement = statement,
                    shape = canonical,
                    agent = agent,
                    reason = reason,
                    status = ProposalStatus.AUTO_APPROVED,
                    canRemember = true,
                    createdAt = now,
                    decidedAt = now,
                    error = Provenance.STUB_NOTE,
                    ruleId = rule.id,
                )
                link(change.id, Provenance.APPROVED_BY, rule.id)
                touch()
                return proposal(change.id)
            }
            val change = insertChange(
                statement = statement,
                shape = canonical,
                agent = agent,
                reason = reason,
                status = ProposalStatus.PENDING,
                canRemember = shape.canRemember,
                createdAt = now,
            )
            touch()
            proposal(change.id)
        }

    override fun approve(id: String): WriteProposal = decide(id, remember = false)

    override fun allowSimilar(id: String): WriteProposal = decide(id, remember = true)

    override fun reject(id: String): WriteProposal = synchronized(lock) {
        val current = requirePending(id)
        val now = Instant.now().toString()
        nodes[id] = current.copy(
            properties = current.properties + mapOf(
                "status" to ProposalStatus.REJECTED.wire(),
                "decidedAt" to now,
            ),
        )
        touch()
        proposal(id)
    }

    override fun revokeRule(id: String): ApprovalRule = synchronized(lock) {
        val node = nodes[id] ?: throw IllegalArgumentException("unknown rule $id")
        require(Provenance.RULE in node.labels) { "unknown rule $id" }
        nodes[id] = node.copy(properties = node.properties + mapOf("revokedAt" to Instant.now().toString()))
        touch()
        snapshot().rules.first { it.id == id }
    }

    private fun decide(id: String, remember: Boolean): WriteProposal = synchronized(lock) {
        val current = requirePending(id)
        val shape = shapeOf(current.properties["statement"].orEmpty())
        if (remember && !shape.canRemember) {
            throw IllegalArgumentException("this write cannot be remembered")
        }
        val now = Instant.now().toString()
        nodes[id] = current.copy(
            properties = current.properties + mapOf(
                "status" to ProposalStatus.APPROVED.wire(),
                "decidedAt" to now,
                "error" to Provenance.STUB_NOTE,
            ),
        )
        if (remember) {
            val agent = current.properties["agent"].orEmpty()
            val canonical = shape.canonical()
            val rule = insertRule(agent, canonical, now)
            link(rule.id, Provenance.CREATED_FROM, id)
            applyPendingMatches(rule.id, agent, canonical, exceptId = id)
        }
        touch()
        proposal(id)
    }

    /** Apply older and newer pending writes that already share the new rule's shape. */
    private fun applyPendingMatches(ruleId: String, agent: String, canonical: String, exceptId: String) {
        val pending = nodes.values
            .filter { node ->
                node.id != exceptId &&
                    Provenance.CHANGE in node.labels &&
                    ProposalStatus.parse(node.properties["status"].orEmpty()) == ProposalStatus.PENDING &&
                    matchesRule(
                        node.properties["agent"].orEmpty(),
                        node.properties["statement"].orEmpty(),
                        node.properties["shape"].orEmpty(),
                        agent,
                        canonical,
                    )
            }
            .sortedWith(compareBy({ it.properties["createdAt"].orEmpty() }, { it.id }))
        val now = Instant.now().toString()
        for (node in pending) {
            nodes[node.id] = node.copy(
                properties = node.properties + mapOf(
                    "status" to ProposalStatus.AUTO_APPROVED.wire(),
                    "decidedAt" to now,
                    "error" to Provenance.STUB_NOTE,
                    "ruleId" to ruleId,
                ),
            )
            link(node.id, Provenance.APPROVED_BY, ruleId)
        }
    }

    private fun matchesRule(agent: String, statement: String, storedShape: String, ruleAgent: String, canonical: String): Boolean {
        if (agent != ruleAgent) return false
        val computed = runCatching { shapeOf(statement).canonical() }.getOrNull()
        return computed == canonical || (computed == null && storedShape == canonical)
    }

    private fun shapeOf(statement: String): WriteShape {
        val kind = classify(statement)
        return approvalShape(statement, kind)
            ?: throw IllegalArgumentException("refused: statement is a read")
    }

    private fun activeRule(agent: String, canonical: String): GraphNode? =
        nodes.values.firstOrNull { node ->
            Provenance.RULE in node.labels &&
                node.properties["agent"] == agent &&
                node.properties["shape"] == canonical &&
                node.properties["revokedAt"].isNullOrBlank()
        }

    private fun requirePending(id: String): GraphNode {
        val node = nodes[id] ?: throw IllegalArgumentException("unknown proposal $id")
        require(Provenance.CHANGE in node.labels) { "unknown proposal $id" }
        require(ProposalStatus.parse(node.properties["status"].orEmpty()) == ProposalStatus.PENDING) {
            "proposal $id is ${node.properties["status"]}"
        }
        return node
    }

    private fun insertChange(
        statement: String,
        shape: String,
        agent: String,
        reason: String,
        status: ProposalStatus,
        canRemember: Boolean,
        createdAt: String,
        decidedAt: String? = null,
        error: String? = null,
        ruleId: String? = null,
    ): GraphNode {
        val id = "n${ids.getAndIncrement()}"
        val properties = buildMap {
            put("name", "Change")
            put("statement", statement)
            put("shape", shape)
            put("agent", agent)
            put("reason", reason)
            put("status", status.wire())
            put("createdAt", createdAt)
            put("canRemember", if (canRemember) "true" else "false")
            if (!decidedAt.isNullOrBlank()) put("decidedAt", decidedAt)
            if (!error.isNullOrBlank()) put("error", error)
            if (!ruleId.isNullOrBlank()) put("ruleId", ruleId)
        }
        val node = GraphNode(id, listOf(Provenance.CHANGE), properties)
        nodes[id] = node
        return node
    }

    private fun insertRule(agent: String, shape: String, createdAt: String): GraphNode {
        val id = "n${ids.getAndIncrement()}"
        val node = GraphNode(
            id,
            listOf(Provenance.RULE),
            mapOf(
                "name" to "Rule",
                "agent" to agent,
                "shape" to shape,
                "createdAt" to createdAt,
            ),
        )
        nodes[id] = node
        return node
    }

    private fun link(fromId: String, type: String, toId: String) {
        val id = "r${ids.getAndIncrement()}"
        relationships[id] = GraphRelationship(id, type, fromId, toId)
    }

    private fun proposal(id: String): WriteProposal =
        Provenance.proposalsFrom(nodes.values.toList(), relationships.values.toList()).first { it.id == id }

    private fun touch() {
        ticks.tryEmit(Unit)
    }
}
