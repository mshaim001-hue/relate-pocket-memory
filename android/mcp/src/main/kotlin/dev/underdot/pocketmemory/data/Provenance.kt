package dev.underdot.pocketmemory.data

/**
 * Change and Rule nodes are the approval record. They live in the same graph
 * as the owner's data. The graph screen hides these two labels.
 */
object Provenance {
    const val CHANGE = "Change"
    const val RULE = "Rule"
    const val CREATED_FROM = "CREATED_FROM"
    const val APPROVED_BY = "APPROVED_BY"
    const val STUB_NOTE = "Recorded only. The in-memory stub does not execute Cypher."

    fun isContent(node: GraphNode): Boolean = CHANGE !in node.labels && RULE !in node.labels

    fun proposalsFrom(nodes: List<GraphNode>, relationships: List<GraphRelationship>): List<WriteProposal> =
        nodes.filter { CHANGE in it.labels }.map { node ->
            val linked = relationships.firstOrNull { it.type == APPROVED_BY && it.fromId == node.id }?.toId
            val stored = node.properties["ruleId"]?.takeIf { it.isNotBlank() }
            WriteProposal(
                id = node.id,
                statement = node.properties["statement"].orEmpty(),
                reason = node.properties["reason"].orEmpty(),
                agent = node.properties["agent"].orEmpty(),
                status = ProposalStatus.parse(node.properties["status"].orEmpty()),
                proposedAt = node.properties["createdAt"].orEmpty(),
                decidedAt = node.properties["decidedAt"]?.takeIf { it.isNotBlank() },
                error = node.properties["error"]?.takeIf { it.isNotBlank() },
                shape = node.properties["shape"].orEmpty(),
                canRemember = node.properties["canRemember"] == "true",
                ruleId = linked ?: stored,
            )
        }.sortedByDescending { it.proposedAt }

    fun rulesFrom(nodes: List<GraphNode>, relationships: List<GraphRelationship>): List<ApprovalRule> =
        nodes.filter { RULE in it.labels }.map { node ->
            ApprovalRule(
                id = node.id,
                agent = node.properties["agent"].orEmpty(),
                shape = node.properties["shape"].orEmpty(),
                createdAt = node.properties["createdAt"].orEmpty(),
                changeId = relationships.firstOrNull { it.type == CREATED_FROM && it.fromId == node.id }?.toId.orEmpty(),
                autoApproved = relationships.count { it.type == APPROVED_BY && it.toId == node.id },
                revoked = node.properties["revokedAt"].orEmpty().isNotBlank(),
            )
        }.sortedByDescending { it.createdAt }
}
