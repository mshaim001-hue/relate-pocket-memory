package dev.underdot.pocketmemory.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.underdot.pocketmemory.data.ApprovalRule
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.WriteProposal
import dev.underdot.pocketmemory.relay.AuthRequest
import dev.underdot.pocketmemory.relay.ConnectedAgent
import dev.underdot.pocketmemory.relay.RelayPhase

@Composable
internal fun EditScreen(
    state: PocketUiState,
    onBack: () -> Unit,
    onLabel: (String) -> Unit,
    onName: (String) -> Unit,
    onKey: (String) -> Unit,
    onValue: (String) -> Unit,
    onSaveNode: () -> Unit,
    onType: (String) -> Unit,
    onPick: (String) -> Unit,
    onSaveLink: () -> Unit,
) {
    val from = state.nodes.find { it.id == state.relFrom }
    val to = state.nodes.find { it.id == state.relTo }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            OneLine(
                if (state.selectedId == null) "Add" else state.nodes.find { it.id == state.selectedId }?.displayName() ?: "Edit",
                style = MaterialTheme.typography.titleLarge,
            )
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = state.editLabel,
                onValueChange = onLabel,
                modifier = Modifier.fillMaxWidth(),
                label = { OneLine("Label", style = MaterialTheme.typography.bodyLarge) },
                singleLine = true,
            )
            OutlinedTextField(
                value = state.editName,
                onValueChange = onName,
                modifier = Modifier.fillMaxWidth(),
                label = { OneLine("Name", style = MaterialTheme.typography.bodyLarge) },
                singleLine = true,
            )
            OutlinedTextField(
                value = state.editKey,
                onValueChange = onKey,
                modifier = Modifier.fillMaxWidth(),
                label = { OneLine("Property", style = MaterialTheme.typography.bodyLarge) },
                singleLine = true,
            )
            OutlinedTextField(
                value = state.editValue,
                onValueChange = onValue,
                modifier = Modifier.fillMaxWidth(),
                label = { OneLine("Value", style = MaterialTheme.typography.bodyLarge) },
                singleLine = true,
            )
            Button(
                onClick = onSaveNode,
                enabled = state.editName.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { OneLine("Save", style = MaterialTheme.typography.labelLarge) }
            if (state.nodes.isNotEmpty()) {
                OutlinedTextField(
                    value = state.relType,
                    onValueChange = onType,
                    modifier = Modifier.fillMaxWidth(),
                    label = { OneLine("Link", style = MaterialTheme.typography.bodyLarge) },
                    singleLine = true,
                )
                if (from != null) {
                    OneLine(
                        if (to != null) "${from.displayName()} → ${to.displayName()}" else "${from.displayName()} →",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                if (to == null) {
                    OneLine(if (from == null) "From" else "To", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.nodes.forEach { node ->
                        PocketChip(
                            selected = node.id == state.relFrom || node.id == state.relTo,
                            text = node.displayName(),
                            onClick = { onPick(node.id) },
                        )
                    }
                }
                Button(
                    onClick = onSaveLink,
                    enabled = state.relType.isNotBlank() && state.relFrom.isNotBlank() && state.relTo.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { OneLine("Add link", style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable
internal fun QueryScreen(
    state: PocketUiState,
    onBack: () -> Unit,
    onCypher: (String) -> Unit,
    onRun: () -> Unit,
    onPropose: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            OneLine("Query", style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = state.cypher,
                onValueChange = onCypher,
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                label = { OneLine("Cypher", style = MaterialTheme.typography.bodyLarge) },
            )
            Button(onClick = onRun, modifier = Modifier.fillMaxWidth()) {
                OneLine("Run", style = MaterialTheme.typography.labelLarge)
            }
            OutlinedButton(onClick = onPropose, modifier = Modifier.fillMaxWidth()) {
                OneLine("Propose", style = MaterialTheme.typography.labelLarge)
            }
            state.cypherText?.let { text ->
                Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun ApprovalsScreen(
    state: PocketUiState,
    onAllow: (String) -> Unit,
    onAlways: (String) -> Unit,
    onReject: (String) -> Unit,
    onAuthAllow: (String) -> Unit = {},
    onAuthReject: (String) -> Unit = {},
) {
    val pending = state.proposals.filter { it.status == ProposalStatus.PENDING }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Approvals", style = MaterialTheme.typography.titleLarge, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (pending.isEmpty() && state.authRequests.isEmpty()) {
            Text("None.", modifier = Modifier.padding(top = 12.dp))
        }
        LazyColumn(
            Modifier.weight(1f).padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.authRequests, key = { "auth-${it.id}" }) { request ->
                AuthRequestCard(
                    request,
                    onAllow = { onAuthAllow(request.id) },
                    onReject = { onAuthReject(request.id) },
                )
            }
            items(pending, key = { it.id }) { proposal ->
                ProposalCard(
                    proposal,
                    onAllow = { onAllow(proposal.id) },
                    onAlways = { onAlways(proposal.id) },
                    onReject = { onReject(proposal.id) },
                )
            }
        }
    }
}

/** An agent asks to connect. Allow gives it read access and the right to propose writes, never to write. */
@Composable
internal fun AuthRequestCard(
    request: AuthRequest,
    onAllow: () -> Unit,
    onReject: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabelBadge("Agent", Modifier.size(32.dp))
                OneLine("${request.clientName} asks for access", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                "It can read your graph and propose changes. Every change still waits for your Allow.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (request.redirectHost.isNotBlank()) {
                OneLine(
                    "Sign-in returns to ${request.redirectHost}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (request.redirectIsLoopback) {
                Text(
                    "This is an app on your computer. Allow only if you just started it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Button(onClick = onAllow, modifier = Modifier.fillMaxWidth()) {
                OneLine("Allow", style = MaterialTheme.typography.labelLarge)
            }
            TextButton(
                onClick = onReject,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { OneLine("Reject", style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
internal fun ProposalCard(
    proposal: WriteProposal,
    onAllow: () -> Unit,
    onAlways: () -> Unit,
    onReject: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabelBadge("Agent", Modifier.size(32.dp))
                OneLine(
                    proposal.agent.ifBlank { "Agent" },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (proposal.reason.isNotBlank()) {
                Text(proposal.reason, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (proposal.statement.isNotBlank()) {
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Text(
                        proposal.statement,
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            proposal.error?.takeUnless { it == dev.underdot.pocketmemory.data.Provenance.STUB_NOTE }?.let { error ->
                OneLine(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Button(onClick = onAllow, modifier = Modifier.fillMaxWidth()) {
                OneLine("Allow", style = MaterialTheme.typography.labelLarge)
            }
            if (proposal.canRemember) {
                OutlinedButton(onClick = onAlways, modifier = Modifier.fillMaxWidth()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        OneLine("Always allow", style = MaterialTheme.typography.labelLarge)
                        OneLine("for similar writes", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            TextButton(
                onClick = onReject,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { OneLine("Reject", style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
internal fun RulesScreen(state: PocketUiState, onRevoke: (String) -> Unit) {
    val active = state.rules.filter { !it.revoked }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Rules", style = MaterialTheme.typography.titleLarge, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (active.isEmpty()) {
            Text("None.", modifier = Modifier.padding(top = 12.dp))
        }
        LazyColumn(
            Modifier.weight(1f).padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(active, key = { it.id }) { rule ->
                RuleCard(rule, onRevoke = { onRevoke(rule.id) })
            }
        }
    }
}

@Composable
private fun RuleCard(rule: ApprovalRule, onRevoke: () -> Unit) {
    val shape = plainShape(rule.shape)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OneLine(rule.agent.ifBlank { "Agent" }, style = MaterialTheme.typography.titleMedium)
            if (shape.isNotBlank()) {
                OneLine(shape, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (rule.autoApproved == 1) {
                OneLine("Used once", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (rule.autoApproved > 1) {
                OneLine("Used ${rule.autoApproved} times", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onRevoke, modifier = Modifier.fillMaxWidth()) {
                OneLine("Revoke", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun SettingsScreen(
    state: PocketUiState,
    onUrl: (String) -> Unit,
    onToken: (String) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onUpload: () -> Unit,
    onToggleMcp: () -> Unit,
    onAgents: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    val connected = state.relayPhase != RelayPhase.DISCONNECTED
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Settings",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { OneLine("Upload", style = MaterialTheme.typography.bodyLarge) },
                        onClick = {
                            menu = false
                            onUpload()
                        },
                    )
                    DropdownMenuItem(
                        text = { OneLine(if (state.mcpRunning) "Stop agent" else "Agent", style = MaterialTheme.typography.bodyLarge) },
                        onClick = {
                            menu = false
                            onToggleMcp()
                        },
                    )
                }
            }
        }
        RelayStatusChip(state.relayPhase)
        if (state.mcpPort != null) {
            OneLine("Port ${state.mcpPort}", style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedTextField(
            value = state.relayUrl,
            onValueChange = onUrl,
            modifier = Modifier.fillMaxWidth(),
            label = { OneLine("Relay", style = MaterialTheme.typography.bodyLarge) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.relayToken,
            onValueChange = onToken,
            modifier = Modifier.fillMaxWidth(),
            label = { OneLine("Token", style = MaterialTheme.typography.bodyLarge) },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            singleLine = true,
        )
        if (connected && state.relayPhase != RelayPhase.CONNECTING) {
            Button(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                OneLine("Disconnect", style = MaterialTheme.typography.labelLarge)
            }
        } else if (state.relayPhase == RelayPhase.DISCONNECTED) {
            Button(
                onClick = onConnect,
                enabled = state.relayToken.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { OneLine("Connect", style = MaterialTheme.typography.labelLarge) }
        }
        OutlinedButton(
            onClick = onAgents,
            enabled = state.relayToken.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { OneLine("Connected agents", style = MaterialTheme.typography.labelLarge) }
    }
}

@Composable
internal fun AgentsScreen(
    state: PocketUiState,
    onBack: () -> Unit,
    onDisconnect: (String) -> Unit,
    nowMs: Long = System.currentTimeMillis(),
) {
    Column(Modifier.fillMaxSize().padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            OneLine("Connected agents", style = MaterialTheme.typography.titleLarge)
        }
        if (state.agents.isEmpty()) {
            Text(
                if (state.agentsLoading) "Loading…" else "None.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        LazyColumn(
            Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.agents, key = { it.clientId }) { agent ->
                AgentCard(agent, nowMs, onDisconnect = { onDisconnect(agent.clientId) })
            }
        }
    }
}

@Composable
private fun AgentCard(agent: ConnectedAgent, nowMs: Long, onDisconnect: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OneLine(agent.name, style = MaterialTheme.typography.titleMedium)
            OneLine(
                agent.lastUsedAtMs?.let { "Last used ${ago(nowMs - it)}" } ?: "Not used yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                OneLine("Disconnect", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** "just now", "5 min ago", "3 h ago", "2 d ago". */
internal fun ago(elapsedMs: Long): String {
    val minutes = (elapsedMs / 60_000L).coerceAtLeast(0L)
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 60 * 24 -> "${minutes / 60} h ago"
        else -> "${minutes / (60 * 24)} d ago"
    }
}
