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
 * A proposed write runs only from [approve], [allowSimilar], or a matching
 * Rule. Each of those runs inside a transaction. Change and Rule nodes stay
 * in the graph.
 */
class RelateGraphStore(
    private val database: Database,
    private val path: String,
) : GraphStore {
    private val connection = database.connect()
    private val lock = Any()
    private var lastError: String? = null
    private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    override val updates: SharedFlow<Unit> = ticks.asSharedFlow()

    override fun snapshot(): StoreSnapshot {
        val detail = buildString {
            append("Relate single-file store ")
            append(path)
            lastError?.let { append(". Last error: ").append(it) }
        }
        val nodeList = nodes(null)
        val relList = allRelationships()
        return StoreSnapshot(
            backend = "relate",
            backendDetail = detail,
            nodes = nodeList,
            relationships = relList,
            proposals = Provenance.proposalsFrom(nodeList, relList),
            rules = Provenance.rulesFrom(nodeList, relList),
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
            val shape = shapeOf(statement)
            val canonical = shape.canonical()
            val now = Instant.now().toString()
            val ruleId = if (shape.canRemember) matchingRule(agent, canonical) else null
            if (ruleId != null) {
                val created = applyAndRecord(statement) {
                    val rows = exec(
                        """
                        CREATE (c:Change {
                          name: 'Change',
                          statement: ${'$'}statement,
                          shape: ${'$'}shape,
                          agent: ${'$'}agent,
                          reason: ${'$'}reason,
                          status: 'auto-approved',
                          createdAt: ${'$'}createdAt,
                          decidedAt: ${'$'}createdAt,
                          canRemember: 'true',
                          ruleId: ${'$'}ruleId
                        })
                        WITH c
                        MATCH (r) WHERE elementId(r) = ${'$'}ruleId
                        CREATE (c)-[:APPROVED_BY]->(r)
                        RETURN elementId(c) AS id
                        """.trimIndent(),
                        mapOf(
                            "statement" to statement,
                            "shape" to canonical,
                            "agent" to agent,
                            "reason" to reason,
                            "createdAt" to now,
                            "ruleId" to ruleId,
                        ),
                    )
                    rows.firstOrNull()?.get("id")?.toString().orEmpty()
                }
                if (created != null) {
                    tick()
                    return snapshot().proposals.first { it.id == created }
                }
                val failure = lastError
                val pending = insertChange(
                    statement = statement,
                    shape = canonical,
                    agent = agent,
                    reason = reason,
                    status = ProposalStatus.PENDING.wire(),
                    canRemember = shape.canRemember,
                    createdAt = now,
                    error = failure,
                )
                lastError = null
                tick()
                return pending
            }
            val pending = insertChange(
                statement = statement,
                shape = canonical,
                agent = agent,
                reason = reason,
                status = ProposalStatus.PENDING.wire(),
                canRemember = shape.canRemember,
                createdAt = now,
                error = null,
            )
            tick()
            pending
        }

    override fun approve(id: String): WriteProposal = decide(id, remember = false)

    override fun allowSimilar(id: String): WriteProposal = decide(id, remember = true)

    override fun reject(id: String): WriteProposal = synchronized(lock) {
        val current = requirePending(id)
        exec(
            """
            MATCH (c) WHERE elementId(c) = ${'$'}id AND c.status = 'pending'
            SET c.status = 'rejected', c.decidedAt = ${'$'}now, c.error = ''
            RETURN elementId(c) AS id
            """.trimIndent(),
            mapOf("id" to id, "now" to Instant.now().toString()),
        )
        tick()
        snapshot().proposals.first { it.id == current.id }
    }

    override fun revokeRule(id: String): ApprovalRule = synchronized(lock) {
        val rows = exec(
            """
            MATCH (r:Rule) WHERE elementId(r) = ${'$'}id
            SET r.revokedAt = ${'$'}now
            RETURN elementId(r) AS id
            """.trimIndent(),
            mapOf("id" to id, "now" to Instant.now().toString()),
        )
        if (rows.isEmpty()) throw IllegalArgumentException("unknown rule $id")
        tick()
        snapshot().rules.first { it.id == id }
    }

    private fun decide(id: String, remember: Boolean): WriteProposal = synchronized(lock) {
        val current = requirePending(id)
        val shape = shapeOf(current.statement)
        if (remember && !shape.canRemember) {
            throw IllegalArgumentException("this write cannot be remembered")
        }
        val now = Instant.now().toString()
        val canonical = shape.canonical()
        var ruleId: String? = null
        val created = applyAndRecord(current.statement) {
            exec(
                """
                MATCH (c) WHERE elementId(c) = ${'$'}id AND c.status = 'pending'
                SET c.status = 'approved', c.decidedAt = ${'$'}now, c.error = ''
                RETURN elementId(c) AS id
                """.trimIndent(),
                mapOf("id" to id, "now" to now),
            )
            if (remember) {
                val rows = exec(
                    """
                    MATCH (c) WHERE elementId(c) = ${'$'}id
                    CREATE (r:Rule {name: 'Rule', agent: ${'$'}agent, shape: ${'$'}shape, createdAt: ${'$'}now})
                    CREATE (r)-[:CREATED_FROM]->(c)
                    RETURN elementId(r) AS id
                    """.trimIndent(),
                    mapOf("id" to id, "agent" to current.agent, "shape" to canonical, "now" to now),
                )
                ruleId = rows.firstOrNull()?.get("id")?.let { render(it) }?.takeIf { it.isNotBlank() }
            }
            id
        }
        if (created == null) {
            val message = lastError ?: "write failed"
            runCatching {
                exec(
                    "MATCH (c) WHERE elementId(c) = \$id SET c.error = \$error RETURN elementId(c) AS id",
                    mapOf("id" to id, "error" to message),
                )
            }
            tick()
            return snapshot().proposals.first { it.id == id }
        }
        val savedRule = ruleId
        if (remember && !savedRule.isNullOrBlank()) {
            applyPendingMatches(savedRule, current.agent, canonical, exceptId = id)
        }
        tick()
        snapshot().proposals.first { it.id == id }
    }

    /**
     * Writes that were already waiting when the rule was saved. Each one is its
     * own transaction, in createdAt order, and is logged as auto-approved with
     * an APPROVED_BY link to the rule. A failure leaves that one pending.
     */
    private fun applyPendingMatches(ruleId: String, agent: String, canonical: String, exceptId: String) {
        val waiting = exec(
            """
            MATCH (c:Change {agent: ${'$'}agent, status: 'pending'})
            WHERE elementId(c) <> ${'$'}except
            RETURN elementId(c) AS id, c.statement AS statement, c.shape AS shape, c.createdAt AS createdAt
            ORDER BY c.createdAt, elementId(c)
            """.trimIndent(),
            mapOf("agent" to agent, "except" to exceptId),
        )
        for (row in waiting) {
            val changeId = render(row["id"])
            val statement = render(row["statement"])
            val stored = render(row["shape"])
            if (changeId.isBlank() || !matchesRule(agent, statement, stored, agent, canonical)) continue
            val now = Instant.now().toString()
            val applied = applyAndRecord(statement) {
                exec(
                    """
                    MATCH (c) WHERE elementId(c) = ${'$'}id AND c.status = 'pending'
                    SET c.status = 'auto-approved', c.decidedAt = ${'$'}now, c.error = '', c.ruleId = ${'$'}ruleId
                    WITH c
                    MATCH (r) WHERE elementId(r) = ${'$'}ruleId
                    CREATE (c)-[:APPROVED_BY]->(r)
                    RETURN elementId(c) AS id
                    """.trimIndent(),
                    mapOf("id" to changeId, "now" to now, "ruleId" to ruleId),
                )
                changeId
            }
            if (applied != null) continue
            val message = lastError ?: "write failed"
            runCatching {
                exec(
                    "MATCH (c) WHERE elementId(c) = \$id SET c.error = \$error RETURN elementId(c) AS id",
                    mapOf("id" to changeId, "error" to message),
                )
            }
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

    private fun matchingRule(agent: String, shape: String): String? {
        val rows = exec(
            """
            MATCH (r:Rule {agent: ${'$'}agent, shape: ${'$'}shape})
            WHERE r.revokedAt IS NULL
            RETURN elementId(r) AS id
            LIMIT 1
            """.trimIndent(),
            mapOf("agent" to agent, "shape" to shape),
        )
        return rows.firstOrNull()?.get("id")?.let { render(it) }?.takeIf { it.isNotBlank() }
    }

    private fun requirePending(id: String): WriteProposal {
        val current = snapshot().proposals.find { it.id == id }
            ?: throw IllegalArgumentException("unknown proposal $id")
        require(current.status == ProposalStatus.PENDING) { "proposal $id is ${current.status}" }
        return current
    }

    /**
     * Runs [statement] and [record] in one transaction.
     * @return the id from [record], or null when the transaction rolled back.
     */
    private fun applyAndRecord(statement: String, record: () -> String): String? {
        return try {
            connection.begin()
            try {
                connection.query(statement)
                val id = record()
                if (id.isBlank()) throw IllegalStateException("change was not stored")
                connection.commit()
                lastError = null
                id
            } catch (t: Throwable) {
                runCatching { connection.rollback() }
                throw t
            }
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            null
        }
    }

    private fun insertChange(
        statement: String,
        shape: String,
        agent: String,
        reason: String,
        status: String,
        canRemember: Boolean,
        createdAt: String,
        error: String?,
    ): WriteProposal {
        val rows = exec(
            """
            CREATE (c:Change {
              name: 'Change',
              statement: ${'$'}statement,
              shape: ${'$'}shape,
              agent: ${'$'}agent,
              reason: ${'$'}reason,
              status: ${'$'}status,
              createdAt: ${'$'}createdAt,
              canRemember: ${'$'}canRemember,
              error: ${'$'}error
            })
            RETURN elementId(c) AS id
            """.trimIndent(),
            mapOf(
                "statement" to statement,
                "shape" to shape,
                "agent" to agent,
                "reason" to reason,
                "status" to status,
                "createdAt" to createdAt,
                "canRemember" to if (canRemember) "true" else "false",
                "error" to error.orEmpty(),
            ),
        )
        val id = rows.firstOrNull()?.get("id")?.let { render(it) }.orEmpty()
        if (id.isBlank()) throw IllegalStateException("change was not stored")
        return WriteProposal(
            id = id,
            statement = statement,
            reason = reason,
            agent = agent,
            status = ProposalStatus.parse(status),
            proposedAt = createdAt,
            error = error?.takeIf { it.isNotBlank() },
            shape = shape,
            canRemember = canRemember,
        )
    }

    private fun exec(cypher: String, params: Map<String, Any?>): List<Map<String, Any?>> {
        val result = connection.query(cypher, params)
        val columns = result.columns()
        return result.rows().map { row -> columns.zip(row).toMap() }
    }

    private fun nodes(label: String?): List<GraphNode> {
        val cypher = if (label.isNullOrBlank()) {
            "MATCH (n) RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS props LIMIT 500"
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
        LIMIT 2000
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
            is Node -> asStringMap(value.properties)
            is Map<*, *> -> value.entries.mapNotNull { (key, item) ->
                val name = key?.toString() ?: return@mapNotNull null
                name to when (item) {
                    null -> ""
                    is Node -> asStringMap(item.properties).entries.joinToString(", ") { "${it.key}=${it.value}" }
                    else -> item.toString()
                }
            }.toMap()
            else -> emptyMap()
        }
    }
}
