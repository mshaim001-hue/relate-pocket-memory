package dev.underdot.pocketmemory.data

import ai.relatedb.Database
import ai.relatedb.Node
import ai.relatedb.QueryType
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.Instant

/**
 * Relate-backed store. The file at [path] is the single `.rl` master copy.
 * Agent statements are not executed here; [approve] is the only path that
 * runs a proposed write, and it runs it inside a transaction.
 */
class RelateGraphStore(
    private val database: Database,
    private val path: String,
) : GraphStore {
    private val connection = database.connect()
    private val lock = Any()
    private val proposals = linkedMapOf<String, WriteProposal>()
    private var nextId = 1
    private var lastError: String? = null
    private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    override val updates: SharedFlow<Unit> = ticks.asSharedFlow()

    override fun snapshot(): StoreSnapshot {
        val detail = buildString {
            append("Relate single-file store ")
            append(path)
            lastError?.let { append(". Last error: ").append(it) }
        }
        return StoreSnapshot(
            backend = "relate",
            backendDetail = detail,
            nodes = nodes(null),
            relationships = allRelationships(),
            proposals = synchronized(lock) { proposals.values.toList().sortedByDescending { it.proposedAt } },
        )
    }

    override fun search(query: String): List<GraphNode> {
        val q = query.trim()
        if (q.isEmpty()) return nodes(null)
        return readNodes(
            """
            MATCH (n)
            WHERE toLower(coalesce(n.name, '')) CONTAINS toLower(${'$'}q)
               OR any(label IN labels(n) WHERE toLower(label) CONTAINS toLower(${'$'}q))
            RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS props
            LIMIT 200
            """.trimIndent(),
            mapOf("q" to q),
        )
    }

    override fun relationshipsOf(nodeId: String): List<GraphRelationship> =
        allRelationships().filter { it.fromId == nodeId || it.toId == nodeId }

    override fun upsertNode(node: GraphNode): GraphNode {
        val label = ident(node.labels.firstOrNull() ?: "Node")
        val keys = node.properties.keys.filter { IDENT.matches(it) }
        val params = LinkedHashMap<String, Any?>()
        keys.forEach { params[it] = node.properties[it].orEmpty() }
        val assignments = keys.joinToString(", ") { "n.$it = \$$it" }
        val setClause = if (assignments.isEmpty()) "" else " SET $assignments"
        val cypher = if (node.id.isBlank()) {
            "CREATE (n:$label)$setClause RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS props"
        } else {
            params["id"] = node.id
            val set = if (assignments.isEmpty()) "SET n:$label" else "SET n:$label, $assignments"
            "MATCH (n) WHERE elementId(n) = \$id $set RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS props"
        }
        val rows = readNodes(cypher, params)
        tick()
        return rows.firstOrNull() ?: node
    }

    override fun upsertRelationship(relationship: GraphRelationship): GraphRelationship {
        val type = ident(relationship.type)
        val params = mapOf("from" to relationship.fromId, "to" to relationship.toId)
        val cypher = """
            MATCH (a), (b)
            WHERE elementId(a) = ${'$'}from AND elementId(b) = ${'$'}to
            CREATE (a)-[r:$type]->(b)
            RETURN elementId(r) AS id, type(r) AS type, elementId(a) AS fromId, elementId(b) AS toId
        """.trimIndent()
        val created = readRelationships(cypher, params)
        tick()
        return created.firstOrNull() ?: relationship
    }

    override fun schema(): SchemaInfo {
        val labels = readCypher(
            "MATCH (n) UNWIND labels(n) AS label RETURN DISTINCT label AS label ORDER BY label",
        ).rows.mapNotNull { it.firstOrNull() }
        val types = readCypher(
            "MATCH ()-[r]->() RETURN DISTINCT type(r) AS type ORDER BY type",
        ).rows.mapNotNull { it.firstOrNull() }
        return SchemaInfo(labels, types)
    }

    override fun classify(statement: String): StatementKind = synchronized(lock) {
        val type = connection.classify(statement).queryType
        when (type) {
            QueryType.READ -> StatementKind.READ
            QueryType.WRITE -> StatementKind.WRITE
            QueryType.READ_WRITE -> StatementKind.READ_WRITE
            QueryType.SCHEMA -> StatementKind.SCHEMA
            else -> StatementKind.UNKNOWN
        }
    }

    override fun readCypher(statement: String): CypherResult {
        if (classify(statement) != StatementKind.READ) {
            throw IllegalArgumentException("refused: not a read")
        }
        val result = synchronized(lock) { connection.query(statement) }
        lastError = null
        return CypherResult(
            columns = result.columns(),
            rows = result.rows().map { row -> row.map { render(it) } },
        )
    }

    override fun proposeWrite(statement: String, reason: String, agent: String): WriteProposal =
        synchronized(lock) {
            val proposal = WriteProposal(
                id = "c${nextId++}",
                statement = statement,
                reason = reason,
                agent = agent,
                status = ProposalStatus.PENDING,
                proposedAt = Instant.now().toString(),
            )
            proposals[proposal.id] = proposal
            tick()
            proposal
        }

    override fun approve(id: String): WriteProposal = synchronized(lock) {
        val current = proposals[id] ?: throw IllegalArgumentException("unknown proposal $id")
        require(current.status == ProposalStatus.PENDING) { "proposal $id is ${current.status}" }
        try {
            connection.begin()
            try {
                connection.query(current.statement)
                connection.commit()
            } catch (t: Throwable) {
                runCatching { connection.rollback() }
                throw t
            }
            val updated = current.copy(status = ProposalStatus.APPROVED, decidedAt = Instant.now().toString())
            proposals[id] = updated
            lastError = null
            tick()
            updated
        } catch (t: Throwable) {
            val updated = current.copy(error = t.message ?: t.javaClass.simpleName)
            proposals[id] = updated
            lastError = updated.error
            tick()
            updated
        }
    }

    override fun reject(id: String): WriteProposal = synchronized(lock) {
        val current = proposals[id] ?: throw IllegalArgumentException("unknown proposal $id")
        require(current.status == ProposalStatus.PENDING) { "proposal $id is ${current.status}" }
        val updated = current.copy(status = ProposalStatus.REJECTED, decidedAt = Instant.now().toString())
        proposals[id] = updated
        tick()
        updated
    }

    private fun nodes(label: String?): List<GraphNode> {
        val cypher = if (label.isNullOrBlank()) {
            "MATCH (n) RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS props LIMIT 200"
        } else {
            "MATCH (n) WHERE \$label IN labels(n) RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS props LIMIT 200"
        }
        val params: Map<String, Any?> = if (label.isNullOrBlank()) emptyMap() else mapOf("label" to label)
        return readNodes(cypher, params)
    }

    private fun allRelationships(): List<GraphRelationship> = readRelationships(
        """
        MATCH (a)-[r]->(b)
        RETURN elementId(r) AS id, type(r) AS type, elementId(a) AS fromId, elementId(b) AS toId
        LIMIT 400
        """.trimIndent(),
        emptyMap(),
    )

    private fun readNodes(cypher: String, params: Map<String, Any?>): List<GraphNode> = try {
        val result = synchronized(lock) { connection.query(cypher, params) }
        lastError = null
        val columns = result.columns()
        result.rows().map { row ->
            val byName = columns.zip(row).toMap()
            GraphNode(
                id = render(byName["id"]),
                labels = asLabels(byName["labels"]),
                properties = asStringMap(byName["props"]),
            )
        }
    } catch (t: Throwable) {
        lastError = t.message ?: t.javaClass.simpleName
        emptyList()
    }

    private fun readRelationships(cypher: String, params: Map<String, Any?>): List<GraphRelationship> = try {
        val result = synchronized(lock) { connection.query(cypher, params) }
        lastError = null
        val columns = result.columns()
        result.rows().map { row ->
            val byName = columns.zip(row).toMap()
            GraphRelationship(
                id = render(byName["id"]),
                type = render(byName["type"]),
                fromId = render(byName["fromId"]),
                toId = render(byName["toId"]),
            )
        }
    } catch (t: Throwable) {
        lastError = t.message ?: t.javaClass.simpleName
        emptyList()
    }

    private fun tick() {
        ticks.tryEmit(Unit)
    }

    private fun ident(raw: String): String {
        require(IDENT.matches(raw)) { "use a plain identifier, got '$raw'" }
        return raw
    }

    companion object {
        private val IDENT = Regex("[A-Za-z_][A-Za-z0-9_]*")

        private fun render(value: Any?): String = when (value) {
            null -> ""
            is Node -> value.properties.entries.joinToString(", ") { "${it.key}=${it.value}" }
            is Map<*, *> -> value.entries.joinToString(", ") { "${it.key}=${it.value}" }
            is List<*> -> value.joinToString(",") { render(it) }
            else -> value.toString()
        }

        private fun asLabels(value: Any?): List<String> = when (value) {
            is List<*> -> value.mapNotNull { it?.toString() }.ifEmpty { listOf("Node") }
            is String -> value.split(",").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("Node") }
            else -> listOf("Node")
        }

        private fun asStringMap(value: Any?): Map<String, String> = when (value) {
            is Map<*, *> -> value.entries.mapNotNull { (key, item) ->
                key?.toString()?.let { it to (item?.toString() ?: "") }
            }.toMap()
            else -> emptyMap()
        }
    }
}
