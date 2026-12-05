package dev.underdot.pocketmemory.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.underdot.pocketmemory.PocketApplication
import dev.underdot.pocketmemory.relay.DeviceSnapshotKey
import dev.underdot.pocketmemory.relay.RelayClient
import dev.underdot.pocketmemory.data.CypherResult
import dev.underdot.pocketmemory.data.GraphNode
import dev.underdot.pocketmemory.data.GraphRelationship
import dev.underdot.pocketmemory.data.GraphStore
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.StatementKind
import dev.underdot.pocketmemory.data.WriteProposal
import dev.underdot.pocketmemory.mcp.McpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class PocketUiState(
    val backend: String = "",
    val backendDetail: String = "",
    val nodes: List<GraphNode> = emptyList(),
    val relationships: List<GraphRelationship> = emptyList(),
    val proposals: List<WriteProposal> = emptyList(),
    val label: String? = null,
    val selectedId: String? = null,
    val search: String = "",
    val hits: List<GraphNode> = emptyList(),
    val cypher: String = "MATCH (n) RETURN n",
    val cypherText: String? = null,
    val mcpRunning: Boolean = false,
    val mcpPort: Int? = null,
    val relayUrl: String = "",
    val relayToken: String = "",
    val relayConnected: Boolean = false,
    val message: String? = null,
    val editLabel: String = "Post",
    val editName: String = "",
    val editKey: String = "",
    val editValue: String = "",
    val relType: String = "ABOUT",
    val relFrom: String = "",
    val relTo: String = "",
)

class PocketViewModel(app: Application) : AndroidViewModel(app) {
    private val store: GraphStore = (app as PocketApplication).store
    private val server = McpServer(store)
    private val relay = RelayClient(store) { status ->
        viewModelScope.launch {
            _state.update { it.copy(message = status, relayConnected = status.startsWith("Relay connected")) }
        }
    }
    private val _state = MutableStateFlow(PocketUiState())
    val state: StateFlow<PocketUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            store.updates.collect { reload() }
        }
        reload()
    }

    fun selectLabel(label: String?) {
        _state.update { it.copy(label = label) }
    }

    fun selectNode(id: String?) {
        _state.update { it.copy(selectedId = id) }
    }

    fun setSearch(value: String) {
        _state.update { it.copy(search = value) }
    }

    fun runSearch() {
        val query = _state.value.search
        viewModelScope.launch(Dispatchers.IO) {
            val hits = runCatching { store.search(query) }.getOrElse { emptyList() }
            _state.update { it.copy(hits = hits, message = null) }
        }
    }

    fun setCypher(value: String) {
        _state.update { it.copy(cypher = value) }
    }

    fun runCypher() {
        val statement = _state.value.cypher
        viewModelScope.launch(Dispatchers.IO) {
            val kind = runCatching { store.classify(statement) }.getOrElse { err ->
                _state.update { it.copy(cypherText = err.message) }
                return@launch
            }
            if (kind != StatementKind.READ) {
                _state.update {
                    it.copy(cypherText = "Refused ($kind). Nothing was executed. Send it as a proposal instead.")
                }
                return@launch
            }
            val result = runCatching { store.readCypher(statement) }
            _state.update {
                it.copy(cypherText = result.fold(onSuccess = ::formatTable, onFailure = { err -> err.message }))
            }
        }
    }

    fun proposeCypher() {
        val statement = _state.value.cypher.trim()
        if (statement.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val proposal = runCatching {
                store.proposeWrite(statement, "Proposed from the search screen", "owner")
            }
            _state.update {
                it.copy(message = proposal.fold(
                    onSuccess = { created -> "Proposal ${created.id} is pending. The statement was not executed." },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    fun setEdit(label: String? = null, name: String? = null, key: String? = null, value: String? = null) {
        _state.update {
            it.copy(
                editLabel = label ?: it.editLabel,
                editName = name ?: it.editName,
                editKey = key ?: it.editKey,
                editValue = value ?: it.editValue,
            )
        }
    }

    fun setRel(type: String? = null, from: String? = null, to: String? = null) {
        _state.update {
            it.copy(
                relType = type ?: it.relType,
                relFrom = from ?: it.relFrom,
                relTo = to ?: it.relTo,
            )
        }
    }

    fun saveNode() {
        val current = _state.value
        val properties = buildMap {
            put("name", current.editName.trim())
            if (current.editKey.isNotBlank()) put(current.editKey.trim(), current.editValue)
        }
        val selected = current.selectedId
        viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching {
                store.upsertNode(
                    GraphNode(
                        id = selected.orEmpty(),
                        labels = listOf(current.editLabel.trim().ifEmpty { "Node" }),
                        properties = properties,
                    ),
                )
            }
            _state.update {
                it.copy(message = saved.fold(
                    onSuccess = { node -> "Saved ${node.labels.firstOrNull() ?: "node"} ${node.name}." },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    fun saveRelationship() {
        val current = _state.value
        viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching {
                store.upsertRelationship(
                    GraphRelationship(
                        id = "",
                        type = current.relType.trim(),
                        fromId = current.relFrom.trim(),
                        toId = current.relTo.trim(),
                    ),
                )
            }
            _state.update {
                it.copy(message = saved.fold(
                    onSuccess = { rel -> "Saved ${rel.type}." },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    fun loadSelectedIntoEditor() {
        val id = _state.value.selectedId ?: return
        val node = _state.value.nodes.find { it.id == id } ?: return
        _state.update {
            it.copy(
                editLabel = node.labels.firstOrNull() ?: "Node",
                editName = node.properties["name"].orEmpty(),
            )
        }
    }

    fun approve(id: String) = decide(id, approve = true)

    fun reject(id: String) = decide(id, approve = false)

    fun setRelayUrl(value: String) {
        _state.update { it.copy(relayUrl = value) }
    }

    fun setRelayToken(value: String) {
        _state.update { it.copy(relayToken = value) }
    }

    fun toggleRelay() {
        if (_state.value.relayConnected) {
            relay.stop()
            _state.update { it.copy(relayConnected = false, message = "Relay stopped.") }
            return
        }
        val url = _state.value.relayUrl.trim()
        val token = _state.value.relayToken
        if (url.isEmpty() || token.isEmpty()) {
            _state.update { it.copy(message = "Relay URL and phone token are required.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val started = runCatching { relay.start(url, token) }
            if (started.isFailure) {
                _state.update { it.copy(message = started.exceptionOrNull()?.message) }
            }
        }
    }

    fun uploadSnapshot() {
        val url = _state.value.relayUrl.trim()
        val token = _state.value.relayToken
        if (url.isEmpty() || token.isEmpty()) {
            _state.update { it.copy(message = "Relay URL and phone token are required.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val uploaded = runCatching {
                val file = File(getApplication<Application>().filesDir, "pocket.rl")
                relay.uploadSnapshot(url, token, store, file, DeviceSnapshotKey.getOrCreate())
            }
            _state.update {
                it.copy(message = uploaded.fold(
                    onSuccess = { code -> "Encrypted snapshot uploaded ($code). The relay cannot read it." },
                    onFailure = { err -> err.message },
                ))
            }
        }
    }

    fun toggleMcp() {
        viewModelScope.launch(Dispatchers.IO) {
            if (server.isRunning) {
                server.stop()
                _state.update { it.copy(mcpRunning = false, mcpPort = null, message = "MCP server stopped.") }
            } else {
                val port = runCatching { server.start(port = 8765, host = "0.0.0.0") }
                _state.update {
                    port.fold(
                        onSuccess = { bound ->
                            it.copy(
                                mcpRunning = true,
                                mcpPort = bound,
                                message = "MCP listening on port $bound. No token yet; use a trusted network.",
                            )
                        },
                        onFailure = { err -> it.copy(message = err.message) },
                    )
                }
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        relay.stop()
        server.stop()
    }

    private fun decide(id: String, approve: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { if (approve) store.approve(id) else store.reject(id) }
            _state.update {
                it.copy(message = result.fold(
                    onSuccess = { proposal ->
                        val extra = proposal.error?.let { err -> " $err" }.orEmpty()
                        "${proposal.status.name.lowercase()} ${proposal.id}.$extra"
                    },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    private fun reload() {
        val snap = store.snapshot()
        val label = _state.value.label
        val nodes = if (label == null) snap.nodes else snap.nodes.filter { label in it.labels }
        _state.update {
            it.copy(
                backend = snap.backend,
                backendDetail = snap.backendDetail,
                nodes = nodes,
                relationships = snap.relationships,
                proposals = snap.proposals,
                hits = if (it.search.isBlank()) nodes else it.hits,
            )
        }
    }

    private fun formatTable(result: CypherResult): String {
        if (result.rows.isEmpty()) return result.columns.joinToString(" | ").ifEmpty { "No rows." }
        val header = result.columns.joinToString(" | ")
        val body = result.rows.joinToString("\n") { row -> row.joinToString(" | ") }
        return "$header\n$body"
    }
}

fun PocketUiState.pendingCount(): Int = proposals.count { it.status == ProposalStatus.PENDING }
