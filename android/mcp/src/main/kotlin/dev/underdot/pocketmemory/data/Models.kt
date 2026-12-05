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
    AUTO_APPROVED,
    ;

    /** Wire value stored on the Change node and shown in the UI. */
    fun wire(): String = when (this) {
        AUTO_APPROVED -> "auto-approved"
        else -> name.lowercase()
    }

    companion object {
        fun parse(raw: String): ProposalStatus = when (raw.trim().lowercase()) {
            "approved" -> APPROVED
            "rejected" -> REJECTED
            "auto-approved", "auto_approved" -> AUTO_APPROVED
            else -> PENDING
        }
    }
}

data class GraphNode(
    val id: String,
    val labels: List<String>,
    val properties: Map<String, String>,
) {
    val name: String
        get() = properties["name"] ?: properties["title"] ?: id

    /** Name a person would recognise. Never an element id. */
    fun displayName(): String {
        listOf(properties["name"], properties["title"]).forEach { raw ->
            val value = raw?.trim().orEmpty()
            if (value.isNotEmpty() && !value.isElementId(id)) return value
        }
        return labels.firstOrNull { it.isNotBlank() } ?: "Untitled"
    }
}

private fun String.isElementId(id: String): Boolean =
    this == id || "rl-id" in this || Regex("^\\d+:").containsMatchIn(this)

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
    val shape: String = "",
    val canRemember: Boolean = false,
    val ruleId: String? = null,
)

data class ApprovalRule(
    val id: String,
    val agent: String,
    val shape: String,
    val createdAt: String,
    val changeId: String,
    val autoApproved: Int,
    val revoked: Boolean,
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
    val rules: List<ApprovalRule> = emptyList(),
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

    /**
     * Record a write. Does not execute [statement] unless an active rule
     * matches the agent and the write shape, in which case the statement is
     * applied and logged as an auto-approved Change.
     */
    fun proposeWrite(statement: String, reason: String, agent: String): WriteProposal

    /** Run this one write. Does not save a rule. */
    fun approve(id: String): WriteProposal

    /**
     * Run this write and save a rule for the same agent and shape.
     * Every other pending proposal with that shape is applied in created order
     * and logged as auto-approved with an APPROVED_BY link to the rule.
     */
    fun allowSimilar(id: String): WriteProposal

    fun reject(id: String): WriteProposal

    fun rules(): List<ApprovalRule> = snapshot().rules

    fun revokeRule(id: String): ApprovalRule
}
