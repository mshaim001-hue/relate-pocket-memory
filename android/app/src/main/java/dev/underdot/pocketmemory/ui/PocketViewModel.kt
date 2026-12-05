package dev.underdot.pocketmemory.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.underdot.pocketmemory.PocketApplication
import dev.underdot.pocketmemory.data.ApprovalRule
import dev.underdot.pocketmemory.data.CypherResult
import dev.underdot.pocketmemory.data.GraphNode
import dev.underdot.pocketmemory.data.GraphRelationship
import dev.underdot.pocketmemory.data.GraphStore
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.Provenance
import dev.underdot.pocketmemory.data.StatementKind
import dev.underdot.pocketmemory.data.WriteProposal
import dev.underdot.pocketmemory.mcp.McpServer
import dev.underdot.pocketmemory.relay.DeviceSnapshotKey
import dev.underdot.pocketmemory.relay.RelayClient
import dev.underdot.pocketmemory.relay.RelayCoordinator
import dev.underdot.pocketmemory.relay.RelayPhase
import dev.underdot.pocketmemory.relay.RelayService
import dev.underdot.pocketmemory.relay.RelaySettingsStore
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
    val relayUrl: String = RelaySettingsStore.DEFAULT_URL,
    val relayToken: String = "",
    val relayConnected: Boolean = false,
    val relayPhase: RelayPhase = RelayPhase.DISCONNECTED,
    val relayDetail: String = "Not connected",
    val rules: List<ApprovalRule> = emptyList(),
    val message: String? = null,
    val notice: String? = null,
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
    private val settings = RelaySettingsStore(app)
    private val seenAuto = mutableSetOf<String>()
    private val _state = MutableStateFlow(PocketUiState())
    val state: StateFlow<PocketUiState> = _state.asStateFlow()

    init {
        val saved = settings.read()
        _state.update { it.copy(relayUrl = saved.url, relayToken = saved.token) }
        viewModelScope.launch {
            store.updates.collect { reload() }
        }
        viewModelScope.launch {
            RelayCoordinator.state.collect { link ->
                _state.update {
                    it.copy(
                        relayPhase = link.phase,
                        relayDetail = link.detail,
                        relayConnected = link.phase == RelayPhase.CONNECTED,
                    )
                }
            }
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
            val hits = runCatching { store.search(query) }.getOrElse { emptyList() }.filter(Provenance::isContent)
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

    fun approve(id: String) = decide(id, Decision.ALLOW)

    fun allowSimilar(id: String) = decide(id, Decision.ALWAYS)

    fun reject(id: String) = decide(id, Decision.REJECT)

    fun setRelayUrl(value: String) {
        _state.update { it.copy(relayUrl = value) }
    }

    fun setRelayToken(value: String) {
        _state.update { it.copy(relayToken = value) }
    }

    fun saveRelay() {
        val url = _state.value.relayUrl.trim().ifBlank { RelaySettingsStore.DEFAULT_URL }
        val wrote = runCatching { settings.write(url, _state.value.relayToken, settings.read().wanted) }
        _state.update {
            it.copy(
                relayUrl = url,
                message = if (wrote.isSuccess) {
                    "Saved the relay settings on this phone."
                } else {
                    "Could not store the token in encrypted preferences."
                },
            )
        }
    }

    fun connectRelay() {
        val url = _state.value.relayUrl.trim().ifBlank { RelaySettingsStore.DEFAULT_URL }
        val token = _state.value.relayToken
        if (token.isBlank()) {
            _state.update { it.copy(message = "Phone token is required.") }
            return
        }
        val wrote = runCatching { settings.write(url, token, wanted = true) }
        if (wrote.isFailure) {
            _state.update { it.copy(message = "Could not store the token in encrypted preferences.") }
            return
        }
        _state.update { it.copy(relayUrl = url, relayPhase = RelayPhase.CONNECTING, relayDetail = "Connecting…") }
        val app = getApplication<Application>()
        ContextCompat.startForegroundService(
            app,
            Intent(app, RelayService::class.java).setAction(RelayService.ACTION_CONNECT),
        )
    }

    fun disconnectRelay() {
        val url = _state.value.relayUrl.trim().ifBlank { RelaySettingsStore.DEFAULT_URL }
        runCatching { settings.write(url, _state.value.relayToken, wanted = false) }
        val app = getApplication<Application>()
        app.startService(Intent(app, RelayService::class.java).setAction(RelayService.ACTION_DISCONNECT))
        _state.update {
            it.copy(relayConnected = false, relayPhase = RelayPhase.DISCONNECTED, relayDetail = "Not connected")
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
                RelayClient(store).uploadSnapshot(url, token, store, file, DeviceSnapshotKey.getOrCreate())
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

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }

    fun revokeRule(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { store.revokeRule(id) }
            _state.update {
                it.copy(message = result.fold(
                    onSuccess = { "Rule revoked. Similar writes will wait for you again." },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    override fun onCleared() {
        server.stop()
    }

    private fun decide(id: String, decision: Decision) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                when (decision) {
                    Decision.ALLOW -> store.approve(id)
                    Decision.ALWAYS -> store.allowSimilar(id)
                    Decision.REJECT -> store.reject(id)
                }
            }
            _state.update {
                it.copy(message = result.fold(
                    onSuccess = { proposal ->
                        val extra = proposal.error?.let { err -> " $err" }.orEmpty()
                        "${proposal.status.wire()} ${proposal.id}.$extra"
                    },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    private fun reload() {
        val snap = store.snapshot()
        val content = snap.nodes.filter(Provenance::isContent)
        val label = _state.value.label
        val nodes = if (label == null) content else content.filter { label in it.labels }
        val freshAuto = snap.proposals.filter { proposal ->
            proposal.status == ProposalStatus.AUTO_APPROVED && proposal.error == null && proposal.id !in seenAuto
        }
        seenAuto.addAll(snap.proposals.filter { it.status == ProposalStatus.AUTO_APPROVED }.map { it.id })
        _state.update {
            it.copy(
                backend = snap.backend,
                backendDetail = snap.backendDetail,
                nodes = nodes,
                relationships = snap.relationships.filter { rel ->
                    content.any { it.id == rel.fromId } && content.any { it.id == rel.toId }
                },
                proposals = snap.proposals,
                rules = snap.rules,
                hits = if (it.search.isBlank()) nodes else it.hits.filter(Provenance::isContent),
                notice = if (freshAuto.isNotEmpty()) "Auto-approved a similar write." else it.notice,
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

private enum class Decision { ALLOW, ALWAYS, REJECT }
