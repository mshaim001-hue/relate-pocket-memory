package dev.underdot.pocketmemory.data

import kotlinx.coroutines.flow.Flow

/** Plan-time classification of a Cypher statement. */
enum class StatementKind {
    READ,
    WRITE,
    READ_WRITE,
    SCHEMA,
    UNKNOWN,
}

enum class ProposalStatus {
    PENDING,
    APPROVED,
    REJECTED,
}

data class GraphNode(
    val id: String,
    val labels: List<String>,
    val properties: Map<String, String>,
) {
    val name: String
        get() = properties["name"] ?: properties["title"] ?: id
}

data class GraphRelationship(
    val id: String,
    val type: String,
    val fromId: String,
    val toId: String,
    val properties: Map<String, String> = emptyMap(),
)

data class WriteProposal(
    val id: String,
    val statement: String,
    val reason: String,
    val agent: String,
    val status: ProposalStatus,
    val proposedAt: String,
    val decidedAt: String? = null,
    val error: String? = null,
)

data class SchemaInfo(
    val labels: List<String>,
    val relationshipTypes: List<String>,
)

data class CypherResult(
    val columns: List<String>,
    val rows: List<List<String>>,
)

data class StoreSnapshot(
    val backend: String,
    val backendDetail: String,
    val nodes: List<GraphNode>,
    val relationships: List<GraphRelationship>,
    val proposals: List<WriteProposal>,
)

/**
 * Pocket graph. Owner edits go through the upsert methods.
 * Agent writes go through [proposeWrite] and stay unapplied until [approve].
 */
interface GraphStore {
    val updates: Flow<Unit>

    fun snapshot(): StoreSnapshot

    fun search(query: String): List<GraphNode>

    fun relationshipsOf(nodeId: String): List<GraphRelationship>

    fun upsertNode(node: GraphNode): GraphNode

    fun upsertRelationship(relationship: GraphRelationship): GraphRelationship

    fun schema(): SchemaInfo

    fun classify(statement: String): StatementKind

    /**
     * Execute a statement that [classify] reports as [StatementKind.READ].
     * Implementations must refuse anything else.
     */
    fun readCypher(statement: String): CypherResult

    /** Record a write proposal. Must not execute [statement]. */
    fun proposeWrite(statement: String, reason: String, agent: String): WriteProposal

    fun approve(id: String): WriteProposal

    fun reject(id: String): WriteProposal
}
