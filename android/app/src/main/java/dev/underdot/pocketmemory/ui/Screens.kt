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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.underdot.pocketmemory.data.GraphNode
import dev.underdot.pocketmemory.data.GraphRelationship
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.WriteProposal

@Composable
fun GraphScreen(state: PocketUiState, model: PocketViewModel) {
    val labels = state.nodes.flatMap { it.labels }.distinct().sorted()
    val selected = state.nodes.find { it.id == state.selectedId }
    val links = selected?.let { node -> state.relationships.filter { it.fromId == node.id || it.toId == node.id } }.orEmpty()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Pocket Memory", style = MaterialTheme.typography.headlineMedium)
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
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Approvals", style = MaterialTheme.typography.headlineMedium)
        Text(
            "propose_write stores a proposal. Approve and reject are the only decisions, and a proposal is never applied by the agent.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = model::toggleMcp) {
                Text(if (state.mcpRunning) "Stop MCP" else "Start MCP")
            }
            if (state.mcpPort != null) {
                Text("POST /mcp  port ${state.mcpPort}", modifier = Modifier.padding(top = 12.dp))
            }
        }
        OutlinedTextField(
            value = state.relayUrl,
            onValueChange = model::setRelayUrl,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Relay URL") },
            placeholder = { Text("https://pocket-memory-relay.example.workers.dev") },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.relayToken,
            onValueChange = model::setRelayToken,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("Phone token") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
        )
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = model::toggleRelay) {
                Text(if (state.relayConnected) "Disconnect relay" else "Connect relay")
            }
            OutlinedButton(onClick = model::uploadSnapshot) { Text("Upload snapshot") }
        }
        Text(
            "The snapshot is AES-GCM ciphertext. The relay stores it and cannot decrypt it.",
            style = MaterialTheme.typography.bodySmall,
        )
        Message(state, model)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.proposals, key = { it.id }) { proposal ->
                ProposalCard(proposal, onApprove = { model.approve(proposal.id) }, onReject = { model.reject(proposal.id) })
            }
        }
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
private fun ProposalCard(proposal: WriteProposal, onApprove: () -> Unit, onReject: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${proposal.status.name.lowercase()}  ${proposal.id}", style = MaterialTheme.typography.labelLarge)
            Text(proposal.statement, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
            if (proposal.reason.isNotBlank()) {
                Text(proposal.reason, style = MaterialTheme.typography.bodySmall)
            }
            Text("Agent ${proposal.agent}  ${proposal.proposedAt}", style = MaterialTheme.typography.bodySmall)
            proposal.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (proposal.status == ProposalStatus.PENDING) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onApprove) { Text("Approve") }
                    OutlinedButton(onClick = onReject) { Text("Reject") }
                }
            }
        }
    }
}

@Composable
private fun Message(state: PocketUiState, model: PocketViewModel) {
    val text = state.message ?: return
    TextButton(onClick = model::clearMessage) { Text(text) }
}

private fun formatLink(rel: GraphRelationship, nodes: List<GraphNode>): String {
    fun name(id: String) = nodes.find { it.id == id }?.name ?: id
    return "${name(rel.fromId)}  —${rel.type}→  ${name(rel.toId)}"
}
