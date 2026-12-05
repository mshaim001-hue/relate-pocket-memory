package dev.underdot.pocketmemory.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.underdot.pocketmemory.data.ApprovalRule
import dev.underdot.pocketmemory.data.GraphNode
import dev.underdot.pocketmemory.data.GraphRelationship
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.WriteProposal
import dev.underdot.pocketmemory.relay.RelayPhase
import dev.underdot.pocketmemory.relay.RelaySettingsStore

@Composable
fun GraphScreen(state: PocketUiState, model: PocketViewModel) {
    val labels = state.nodes.flatMap { it.labels }.distinct().sorted()
    val selected = state.nodes.find { it.id == state.selectedId }
    val links = selected?.let { node -> state.relationships.filter { it.fromId == node.id || it.toId == node.id } }.orEmpty()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Pocket Memory", style = MaterialTheme.typography.headlineMedium)
        Text(state.relayDetail, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(state.backendDetail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Message(state, model)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = state.label == null, onClick = { model.selectLabel(null) }, label = { Text("All") })
            labels.forEach { label ->
                FilterChip(
                    selected = state.label == label,
                    onClick = { model.selectLabel(label) },
                    label = { Text(label) },
                )
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.nodes, key = { it.id }) { node ->
                NodeCard(node, selected = node.id == state.selectedId, onClick = { model.selectNode(node.id) })
            }
            if (state.nodes.isEmpty()) {
                item { Text("No nodes for this label.") }
            }
        }
        if (selected != null) {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(selected.name, style = MaterialTheme.typography.titleMedium)
                    Text(selected.labels.joinToString(" · "), color = MaterialTheme.colorScheme.primary)
                    selected.properties.forEach { (key, value) ->
                        Text("$key  $value", style = MaterialTheme.typography.bodyMedium)
                    }
                    Text("Links", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                    if (links.isEmpty()) {
                        Text("No relationships.", style = MaterialTheme.typography.bodySmall)
                    }
                    links.forEach { rel -> Text(formatLink(rel, state.nodes), style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = {
                        model.loadSelectedIntoEditor()
                    }) { Text("Edit this node") }
                }
            }
        }
    }
}

@Composable
fun SearchScreen(state: PocketUiState, model: PocketViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Search", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            value = state.search,
            onValueChange = model::setSearch,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Name, label, or property") },
            singleLine = true,
        )
        Button(onClick = model::runSearch) { Text("Search") }
        state.hits.forEach { node ->
            NodeCard(node, selected = false, onClick = { model.selectNode(node.id) })
        }
        Text("Read-only Cypher", style = MaterialTheme.typography.titleMedium)
        Text(
            "A statement that is not a read is refused. It can be stored as a proposal, which does not change the graph.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = state.cypher,
            onValueChange = model::setCypher,
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            label = { Text("Cypher") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = model::runCypher) { Text("Run read") }
            OutlinedButton(onClick = model::proposeCypher) { Text("Propose write") }
        }
        state.cypherText?.let { text ->
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Message(state, model)
    }
}

@Composable
fun EditScreen(state: PocketUiState, model: PocketViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Edit", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Owner edits are applied directly. Agent writes stay on the Approvals screen until you accept them.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Node", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = state.editLabel,
            onValueChange = { model.setEdit(label = it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Label") },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.editName,
            onValueChange = { model.setEdit(name = it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Name") },
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = state.editKey,
                onValueChange = { model.setEdit(key = it) },
                modifier = Modifier.weight(1f),
                label = { Text("Property") },
                singleLine = true,
            )
            OutlinedTextField(
                value = state.editValue,
                onValueChange = { model.setEdit(value = it) },
                modifier = Modifier.weight(1f),
                label = { Text("Value") },
                singleLine = true,
            )
        }
        Button(onClick = model::saveNode) {
            Text(if (state.selectedId == null) "Add node" else "Save selected node")
        }
        Text("Relationship", style = MaterialTheme.typography.titleMedium)
        Text("Use node ids from the graph list.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = state.relType,
            onValueChange = { model.setRel(type = it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Type") },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.relFrom,
            onValueChange = { model.setRel(from = it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("From id") },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.relTo,
            onValueChange = { model.setRel(to = it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("To id") },
            singleLine = true,
        )
        Button(onClick = model::saveRelationship) { Text("Add relationship") }
        state.nodes.take(12).forEach { node ->
            AssistChip(
                onClick = {
                    if (state.relFrom.isBlank()) model.setRel(from = node.id) else model.setRel(to = node.id)
                },
                label = { Text("${node.name}  ${node.id}") },
            )
        }
        Message(state, model)
    }
}

@Composable
fun ApprovalsScreen(state: PocketUiState, model: PocketViewModel) {
    val pending = state.proposals.filter { it.status == ProposalStatus.PENDING }
    val recent = state.proposals.filter { it.status != ProposalStatus.PENDING }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Approvals", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Allow runs this write. Always allow similar remembers the agent and the shape, not the text. Delete is never remembered.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(state.relayDetail, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
        Notice(state, model)
        Message(state, model)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(pending, key = { it.id }) { proposal ->
                ProposalCard(
                    proposal,
                    onAllow = { model.approve(proposal.id) },
                    onAlways = { model.allowSimilar(proposal.id) },
                    onReject = { model.reject(proposal.id) },
                )
            }
            if (pending.isEmpty()) {
                item { Text("No writes waiting. Connect in Settings to receive queued proposals.") }
            }
            if (recent.isNotEmpty()) {
                item { Text("Recent", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(recent, key = { "recent-${it.id}" }) { proposal ->
                    Text(
                        "${proposal.status.wire()}  ${proposal.shape.ifBlank { proposal.statement }}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
fun RulesScreen(state: PocketUiState, model: PocketViewModel) {
    val active = state.rules.filter { !it.revoked }
    val revoked = state.rules.filter { it.revoked }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Rules", style = MaterialTheme.typography.headlineMedium)
        Text(
            "A rule is the agent plus the write shape. Revoke stops future auto-approval. The rule stays in the graph.",
            style = MaterialTheme.typography.bodySmall,
        )
        Notice(state, model)
        Message(state, model)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (active.isEmpty()) {
                item { Text("No rules yet. On a proposal, Always allow similar saves one.") }
            }
            items(active, key = { it.id }) { rule ->
                RuleCard(rule, onRevoke = { model.revokeRule(rule.id) })
            }
            if (revoked.isNotEmpty()) {
                item { Text("Revoked", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(revoked, key = { "revoked-${it.id}" }) { rule ->
                    RuleCard(rule, onRevoke = null)
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(state: PocketUiState, model: PocketViewModel) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.connectRelay()
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Text(state.relayDetail, color = MaterialTheme.colorScheme.primary)
        Text(
            "The phone token is stored in encrypted preferences on this device. It is not written to logs.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = state.relayUrl,
            onValueChange = model::setRelayUrl,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Relay URL") },
            placeholder = { Text(RelaySettingsStore.DEFAULT_URL) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.relayToken,
            onValueChange = model::setRelayToken,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Phone token") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = model::saveRelay) { Text("Save") }
            if (state.relayPhase == RelayPhase.DISCONNECTED) {
                Button(onClick = {
                    val needsPermission = Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (needsPermission) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else model.connectRelay()
                }) { Text("Connect") }
            } else {
                Button(onClick = model::disconnectRelay) { Text("Disconnect") }
            }
        }
        OutlinedButton(onClick = model::uploadSnapshot) { Text("Upload snapshot") }
        Text(
            "The snapshot is AES-GCM ciphertext. The relay stores it and cannot decrypt it. On Xiaomi, allow autostart if the connection drops with the screen off.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = model::toggleMcp) {
                Text(if (state.mcpRunning) "Stop MCP" else "Start MCP")
            }
            if (state.mcpPort != null) {
                Text("POST /mcp  port ${state.mcpPort}", modifier = Modifier.padding(top = 12.dp))
            }
        }
        Notice(state, model)
        Message(state, model)
    }
}

@Composable
private fun NodeCard(node: GraphNode, selected: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(node.name, style = MaterialTheme.typography.titleMedium)
            Text(
                node.labels.joinToString(" · ") + "  " + node.id,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProposalCard(
    proposal: WriteProposal,
    onAllow: () -> Unit,
    onAlways: () -> Unit,
    onReject: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${proposal.status.wire()}  ${proposal.agent}", style = MaterialTheme.typography.labelLarge)
            Text(proposal.statement, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
            if (proposal.shape.isNotBlank()) {
                Text(proposal.shape, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (proposal.reason.isNotBlank()) {
                Text(proposal.reason, style = MaterialTheme.typography.bodySmall)
            }
            proposal.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (proposal.status == ProposalStatus.PENDING) {
                Button(onClick = onAllow, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
                if (proposal.canRemember) {
                    OutlinedButton(onClick = onAlways, modifier = Modifier.fillMaxWidth()) { Text("Always allow similar") }
                }
                TextButton(onClick = onReject) { Text("Reject") }
            }
        }
    }
}

@Composable
private fun RuleCard(rule: ApprovalRule, onRevoke: (() -> Unit)?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(rule.agent, style = MaterialTheme.typography.titleMedium)
            Text(rule.shape, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Text("Auto-approved ${rule.autoApproved}", style = MaterialTheme.typography.bodyMedium)
            Text(rule.createdAt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onRevoke != null) {
                OutlinedButton(onClick = onRevoke) { Text("Revoke") }
            } else {
                Text("Revoked", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun Message(state: PocketUiState, model: PocketViewModel) {
    val text = state.message ?: return
    TextButton(onClick = model::clearMessage) { Text(text) }
}

@Composable
private fun Notice(state: PocketUiState, model: PocketViewModel) {
    val text = state.notice ?: return
    TextButton(onClick = model::clearNotice) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatLink(rel: GraphRelationship, nodes: List<GraphNode>): String {
    fun name(id: String) = nodes.find { it.id == id }?.name ?: id
    return "${name(rel.fromId)}  —${rel.type}→  ${name(rel.toId)}"
}
