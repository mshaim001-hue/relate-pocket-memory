package dev.underdot.pocketmemory.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.underdot.pocketmemory.data.GraphNode
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
internal fun GraphScreen(
    state: PocketUiState,
    onSearch: (String) -> Unit,
    onLabel: (String?) -> Unit,
    onOpen: (String) -> Unit,
    onQuery: () -> Unit,
    onConnect: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val labels = state.nodes.flatMap { it.labels }.inLabelOrder()
    val visible = state.nodes.filter { node ->
        (state.label == null || state.label in node.labels) && node.matchesQuery(state.search)
    }
    val groups = visible.groupBy { it.labels.firstOrNull() ?: "Node" }
    val keys = groups.keys.toList().inLabelOrder()

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Pocket Memory — built on Relate",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { OneLine("Query", style = MaterialTheme.typography.bodyLarge) },
                            onClick = {
                                menu = false
                                onQuery()
                            },
                        )
                    }
                }
            }
            OneLine(
                storeLine(state.nodes.size, state.relationships.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RelayStatusChip(state.relayPhase)
                if (state.relayPhase == dev.underdot.pocketmemory.relay.RelayPhase.DISCONNECTED) {
                    androidx.compose.material3.Button(onClick = onConnect) { OneLine("Connect", style = MaterialTheme.typography.labelLarge) }
                }
            }
            OutlinedTextField(
                value = state.search,
                onValueChange = onSearch,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { OneLine("Search", style = MaterialTheme.typography.bodyLarge) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = if (state.search.isEmpty()) {
                    null
                } else {
                    {
                        IconButton(onClick = { onSearch("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
            )
        }
        if (labels.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .testTag("filters")
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PocketChip(
                    selected = state.label == null,
                    text = "All",
                    onClick = { onLabel(null) },
                    modifier = Modifier.testTag("chip-all"),
                )
                labels.forEach { label ->
                    PocketChip(selected = state.label == label, text = label, onClick = { onLabel(label) })
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (visible.isEmpty()) {
                item { Text("None.", modifier = Modifier.padding(top = 8.dp)) }
            }
            keys.forEach { label ->
                item(key = "section-$label") {
                    OneLine(
                        label,
                        modifier = Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = labelLook(label).accent,
                    )
                }
                items(groups.getValue(label), key = { it.id }) { node ->
                    NodeCard(node, links = node.linkCount(state.relationships), onClick = { onOpen(node.id) })
                }
            }
        }
    }
}

@Composable
internal fun DetailScreen(
    state: PocketUiState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val node = state.nodes.find { it.id == state.selectedId }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            if (node != null) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    OneLine(node.displayName(), style = MaterialTheme.typography.titleLarge)
                    OneLine(
                        node.labels.firstOrNull().orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        color = labelLook(node.labels.firstOrNull()).accent,
                    )
                }
            }
        }
        if (node == null) {
            Text("None.", modifier = Modifier.padding(16.dp))
            return
        }
        val links = linkedNodes(node, state)
        val extras = node.properties.filter { (key, value) ->
            key !in setOf("name", "title", "id", "elementId") && value.isNotBlank() && !value.hidesAsId(node.id)
        }
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NeighbourSketch(node, links.map { it.second })
            if (links.isNotEmpty()) {
                links.forEach { (rel, other) ->
                    Surface(
                        onClick = { onOpen(other.id) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Text(
                            relationshipLine(rel, state.nodes),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            extras.forEach { (key, value) ->
                OneLine("$key · $value", style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                node.id,
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun NeighbourSketch(center: GraphNode, neighbours: List<GraphNode>) {
    val scheme = MaterialTheme.colorScheme
    val shown = neighbours.take(8)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(220.dp)
            .semantics { contentDescription = "Neighbours of ${center.displayName()}" },
    ) {
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = 11.dp.toPx()
            color = scheme.onSurface.toArgb()
        }
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = min(size.width, size.height) * 0.32f
        shown.forEachIndexed { index, node ->
            val angle = -Math.PI / 2.0 + index * 2.0 * Math.PI / shown.size.coerceAtLeast(1)
            val x = cx + cos(angle).toFloat() * radius
            val y = cy + sin(angle).toFloat() * radius
            drawLine(
                color = scheme.outline,
                start = Offset(cx, cy),
                end = Offset(x, y),
                strokeWidth = 2.dp.toPx(),
            )
            drawCircle(color = labelLook(node.labels.firstOrNull()).accent, radius = 14.dp.toPx(), center = Offset(x, y))
            drawContext.canvas.nativeCanvas.drawText(node.shortLabel(), x, y + 28.dp.toPx(), paint)
        }
        drawCircle(color = labelLook(center.labels.firstOrNull()).accent, radius = 20.dp.toPx(), center = Offset(cx, cy))
        drawContext.canvas.nativeCanvas.drawText(center.shortLabel(), cx, cy + 36.dp.toPx(), paint)
    }
}
