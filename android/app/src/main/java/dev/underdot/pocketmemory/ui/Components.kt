package dev.underdot.pocketmemory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.underdot.pocketmemory.data.GraphNode
import dev.underdot.pocketmemory.data.GraphRelationship
import dev.underdot.pocketmemory.relay.RelayPhase

@Composable
internal fun OneLine(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelSmall,
    color: Color = Color.Unspecified,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun PocketChip(selected: Boolean, text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        label = { OneLine(text, style = MaterialTheme.typography.labelLarge) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

@Composable
internal fun RelayStatusChip(phase: RelayPhase, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (label, container, dot) = when (phase) {
        RelayPhase.DISCONNECTED -> Triple("Offline", scheme.errorContainer, scheme.error)
        RelayPhase.CONNECTING -> Triple("Connecting", scheme.tertiaryContainer, scheme.tertiary)
        RelayPhase.CONNECTED -> Triple("Connected to relay", scheme.primaryContainer, scheme.primary)
    }
    Surface(modifier = modifier, shape = CircleShape, color = container) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            OneLine(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun NodeCard(node: GraphNode, links: Int, onClick: () -> Unit) {
    val label = node.labels.firstOrNull().orEmpty()
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LabelBadge(label)
            Column(Modifier.padding(start = 12.dp)) {
                OneLine(node.displayName(), style = MaterialTheme.typography.titleMedium)
                OneLine(
                    linkSubtitle(label.ifBlank { "Node" }, links),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun LabelBadge(label: String, modifier: Modifier = Modifier.size(40.dp)) {
    val look = labelLook(label)
    Box(
        modifier.clip(CircleShape).background(look.accent.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(look.icon, contentDescription = null, tint = look.accent)
    }
}

internal fun storeLine(nodes: Int, relationships: Int): String {
    val nodeWord = if (nodes == 1) "node" else "nodes"
    val relWord = if (relationships == 1) "relationship" else "relationships"
    return "pocket.rl · $nodes $nodeWord · $relationships $relWord"
}

internal fun linkSubtitle(label: String, count: Int): String {
    val word = if (count == 1) "link" else "links"
    return "$label · $count $word"
}

internal fun GraphNode.linkCount(relationships: List<GraphRelationship>): Int =
    relationships.count { it.fromId == id || it.toId == id }

internal fun GraphNode.matchesQuery(query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    if (displayName().contains(needle, ignoreCase = true)) return true
    if (labels.any { it.contains(needle, ignoreCase = true) }) return true
    return properties.any { (key, value) ->
        key != "id" && !value.hidesAsId(id) && value.contains(needle, ignoreCase = true)
    }
}

internal fun String.hidesAsId(id: String): Boolean =
    this == id || "rl-id" in this || startsWith("/data/") || Regex("^\\d+:").containsMatchIn(this)

internal fun relationshipLine(rel: GraphRelationship, nodes: List<GraphNode>): String {
    fun name(id: String) = nodes.find { it.id == id }?.displayName() ?: "Unknown"
    return "${name(rel.fromId)} — ${rel.type} → ${name(rel.toId)}"
}

internal fun linkedNodes(focus: GraphNode, state: PocketUiState): List<Pair<GraphRelationship, GraphNode>> =
    state.relationships.mapNotNull { rel ->
        val otherId = when (focus.id) {
            rel.fromId -> rel.toId
            rel.toId -> rel.fromId
            else -> null
        } ?: return@mapNotNull null
        val other = state.nodes.find { it.id == otherId } ?: return@mapNotNull null
        rel to other
    }

internal fun plainShape(shape: String): String {
    if (!shape.contains("ops:")) return ""
    val parts = shape.removePrefix("schema|").split('|').associate { piece ->
        piece.substringBefore(':') to piece.substringAfter(':', "")
    }
    val ops = parts["ops"].orEmpty().split(',').filter { it.isNotBlank() }
        .joinToString(", ") { it.lowercase().replace('_', ' ') }
    return listOf(ops, parts["labels"].orEmpty(), parts["rels"].orEmpty())
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

internal fun GraphNode.shortLabel(): String {
    val name = displayName()
    return if (name.length <= 16) name else name.take(15) + "…"
}
