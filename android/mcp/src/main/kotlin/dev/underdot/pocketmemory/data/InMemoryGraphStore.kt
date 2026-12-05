package dev.underdot.pocketmemory.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory graph used when `librelate_ffi.so` is not loaded.
 * Proposals are recorded and never executed, including after approval.
 */
class InMemoryGraphStore : GraphStore {
    private val lock = Any()
    private val nodes = linkedMapOf<String, GraphNode>()
    private val relationships = linkedMapOf<String, GraphRelationship>()
    private val proposals = linkedMapOf<String, WriteProposal>()
    private val ids = AtomicLong(1)
    private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    override val updates: SharedFlow<Unit> = ticks.asSharedFlow()

    init {
        seed()
    }

    override fun snapshot(): StoreSnapshot = synchronized(lock) {
        StoreSnapshot(
            backend = "stub",
            backendDetail = "In-memory graph. Relate is not loaded in this process, so Cypher is not executed.",
            nodes = nodes.values.toList(),
            relationships = relationships.values.toList(),
            proposals = proposals.values.toList().sortedByDescending { it.proposedAt },
        )
    }

    override fun search(query: String): List<GraphNode> = synchronized(lock) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return nodes.values.toList()
        nodes.values.filter { node ->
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
            val proposal = WriteProposal(
                id = "c${ids.getAndIncrement()}",
                statement = statement,
                reason = reason,
                agent = agent,
                status = ProposalStatus.PENDING,
                proposedAt = Instant.now().toString(),
            )
            proposals[proposal.id] = proposal
            touch()
            proposal
        }

    override fun approve(id: String): WriteProposal = synchronized(lock) {
        val current = proposals[id] ?: throw IllegalArgumentException("unknown proposal $id")
        require(current.status == ProposalStatus.PENDING) { "proposal $id is ${current.status}" }
        val updated = current.copy(
            status = ProposalStatus.APPROVED,
            decidedAt = Instant.now().toString(),
            error = "Recorded only. The in-memory stub does not execute Cypher.",
        )
        proposals[id] = updated
        touch()
        updated
    }

    override fun reject(id: String): WriteProposal = synchronized(lock) {
        val current = proposals[id] ?: throw IllegalArgumentException("unknown proposal $id")
        require(current.status == ProposalStatus.PENDING) { "proposal $id is ${current.status}" }
        val updated = current.copy(
            status = ProposalStatus.REJECTED,
            decidedAt = Instant.now().toString(),
        )
        proposals[id] = updated
        touch()
        updated
    }

    private fun touch() {
        ticks.tryEmit(Unit)
    }

    private fun seed() {
        fun node(label: String, name: String, extra: Map<String, String> = emptyMap()): String {
            val id = "n${ids.getAndIncrement()}"
            nodes[id] = GraphNode(id, listOf(label), mapOf("name" to name) + extra)
            return id
        }

        fun link(type: String, from: String, to: String) {
            val id = "r${ids.getAndIncrement()}"
            relationships[id] = GraphRelationship(id, type, from, to)
        }

        val telegram = node("Platform", "Telegram", mapOf("status" to "active"))
        val youtube = node("Platform", "YouTube", mapOf("status" to "active"))
        val instagram = node("Platform", "Instagram", mapOf("status" to "disabled"))
        val threads = node("Platform", "Threads", mapOf("status" to "checkpoint"))
        val reddit = node("Platform", "Reddit", mapOf("status" to "banned"))

        val en = node("Channel", "harnessfirst", mapOf("language" to "en", "subscribers" to "1"))
        val ru = node("Channel", "harnessfirst_ru", mapOf("language" to "ru", "subscribers" to "4"))
        val shorts = node("Channel", "YouTube Shorts", mapOf("language" to "ru", "subscribers" to "0"))

        link("ON_PLATFORM", en, telegram)
        link("ON_PLATFORM", ru, telegram)
        link("ON_PLATFORM", shorts, youtube)

        val gguf = node("Post", "GGUF Short", mapOf("views" to "1250", "format" to "short"))
        val enShort = node("Post", "EN Short", mapOf("views" to "40", "format" to "short"))
        val tgPost = node("Post", "Telegram note", mapOf("views" to "2", "format" to "text"))
        link("PUBLISHED_ON", gguf, shorts)
        link("PUBLISHED_ON", enShort, shorts)
        link("PUBLISHED_ON", tgPost, en)

        val hackathon = node("Hackathon", "Relate", mapOf("status" to "open"))
        link("ABOUT", tgPost, hackathon)
        link("PLANNED_ON", hackathon, instagram)
        link("PLANNED_ON", hackathon, threads)
        link("PLANNED_ON", hackathon, reddit)

        val example = WriteProposal(
            id = "c-example",
            statement = "CREATE (:Topic {name: 'agents'})",
            reason = "Example proposal. It is not applied until you approve it, and the stub never executes it.",
            agent = "example-agent",
            status = ProposalStatus.PENDING,
            proposedAt = "2026-12-05T00:00:00Z",
        )
        proposals[example.id] = example
    }
}
