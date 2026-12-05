package dev.underdot.pocketmemory.ui

import dev.underdot.pocketmemory.data.ApprovalRule
import dev.underdot.pocketmemory.data.GraphNode
import dev.underdot.pocketmemory.data.GraphRelationship
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.WriteProposal
import dev.underdot.pocketmemory.relay.RelayPhase
import dev.underdot.pocketmemory.relay.RelaySettingsStore

internal object DemoIds {
    const val TELEGRAM = "4:rl-id:n0"
    const val CHANNEL = "4:rl-id:n1"
    const val POST = "4:rl-id:n2"
    const val HACK = "4:rl-id:n3"
}

internal fun demoUiState(selectedId: String? = null): PocketUiState {
    val telegram = GraphNode(DemoIds.TELEGRAM, listOf("Platform"), mapOf("name" to "Telegram", "status" to "active"))
    val channel = GraphNode(DemoIds.CHANNEL, listOf("Channel"), mapOf("name" to "@harnessfirst", "language" to "en"))
    val post = GraphNode(DemoIds.POST, listOf("Post"), mapOf("name" to "Hackathon note"))
    val hack = GraphNode(DemoIds.HACK, listOf("Hackathon"), mapOf("name" to "Relate", "status" to "open"))
    return PocketUiState(
        backendDetail = "Relate single-file store /data/user/0/dev.underdot.pocketmemory/files/pocket.rl",
        nodes = listOf(telegram, channel, post, hack),
        relationships = listOf(
            GraphRelationship("r1", "ON_PLATFORM", channel.id, telegram.id),
            GraphRelationship("r2", "PUBLISHED_ON", post.id, channel.id),
            GraphRelationship("r3", "ABOUT", post.id, hack.id),
        ),
        relayPhase = RelayPhase.DISCONNECTED,
        relayDetail = "Not connected",
        relayUrl = RelaySettingsStore.DEFAULT_URL,
        proposals = listOf(
            WriteProposal(
                id = "4:rl-id:c1",
                statement = "CREATE (:Post {name: 'Note'})",
                reason = "Publish the note",
                agent = "editor",
                status = ProposalStatus.PENDING,
                proposedAt = "2026-12-05T00:00:00Z",
                shape = "ops:CREATE|labels:Post|rels:",
                canRemember = true,
            ),
        ),
        rules = listOf(
            ApprovalRule(
                id = "rule-1",
                agent = "editor",
                shape = "ops:CREATE,SET|labels:Post|rels:PUBLISHED_ON",
                createdAt = "2026-12-05T00:00:00Z",
                changeId = "c1",
                autoApproved = 2,
                revoked = false,
            ),
        ),
        selectedId = selectedId,
    )
}
