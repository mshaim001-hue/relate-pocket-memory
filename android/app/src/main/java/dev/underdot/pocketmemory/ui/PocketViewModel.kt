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
import dev.underdot.pocketmemory.relay.AuthRequest
import dev.underdot.pocketmemory.relay.ConnectedAgent
import dev.underdot.pocketmemory.relay.DeviceSnapshotKey
import dev.underdot.pocketmemory.relay.RelayClient
import dev.underdot.pocketmemory.relay.RelayCoordinator
import dev.underdot.pocketmemory.relay.RelayPhase
import dev.underdot.pocketmemory.relay.RelayService
import dev.underdot.pocketmemory.relay.RelaySettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    val authRequests: List<AuthRequest> = emptyList(),
    val agents: List<ConnectedAgent> = emptyList(),
    val agentsLoading: Boolean = false,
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
        if (saved.canReconnect() && RelayCoordinator.state.value.phase == RelayPhase.DISCONNECTED) {
            _state.update { it.copy(relayPhase = RelayPhase.CONNECTING, relayDetail = "Connecting…") }
            runCatching { startRelay() }
        }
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
        viewModelScope.launch {
            RelayCoordinator.auth.pending.collect { waiting ->
                _state.update { it.copy(authRequests = waiting) }
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                RelayCoordinator.auth.prune()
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
                store.proposeWrite(statement, "From this phone", "owner")
            }
            _state.update {
                it.copy(message = proposal.fold(
                    onSuccess = { "Waiting for your approval." },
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
                    onSuccess = { "Saved." },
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
                    onSuccess = { "Saved." },
                    onFailure = { err -> err.message },
                ))
            }
            reload()
        }
    }

    fun beginAdd() {
        _state.update {
            it.copy(
                selectedId = null,
                editLabel = "Post",
                editName = "",
                editKey = "",
                editValue = "",
                relType = "ABOUT",
                relFrom = "",
                relTo = "",
            )
        }
    }

    fun pickEndpoint(id: String) {
        _state.update { current ->
            when {
                current.relFrom == id -> current.copy(relFrom = "")
                current.relTo == id -> current.copy(relTo = "")
                current.relFrom.isBlank() -> current.copy(relFrom = id)
                else -> current.copy(relTo = id)
            }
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

    fun allowAuth(id: String) = answerAuth(id, allow = true)
    fun rejectAuth(id: String) = answerAuth(id, allow = false)

    private fun answerAuth(id: String, allow: Boolean) {
        val sent = RelayCoordinator.decideAuth(id, allow)
        _state.update {
            it.copy(
                message = when {
                    !sent -> "Not connected to the relay. Connect, then answer again."
                    allow -> "Agent allowed."
                    else -> "Agent rejected."
                },
            )
        }
    }

    /** Reads the agent list from the relay with the phone token. */
    fun loadAgents() {
        val url = _state.value.relayUrl.trim()
        val token = _state.value.relayToken
        if (url.isEmpty() || token.isEmpty()) {
            _state.update { it.copy(message = "Add the relay and token first.") }
            return
        }
        _state.update { it.copy(agentsLoading = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = runCatching { RelayClient(store).fetchAgents(url, token) }
            _state.update {
                it.copy(
                    agentsLoading = false,
                    agents = loaded.getOrDefault(it.agents),
                    message = loaded.exceptionOrNull()?.message ?: it.message,
                )
            }
        }
    }

    /** Ends that agent's access. It has to ask again and you answer again. */
    fun disconnectAgent(clientId: String) {
        val url = _state.value.relayUrl.trim()
        val token = _state.value.relayToken
        viewModelScope.launch(Dispatchers.IO) {
            val done = runCatching { RelayClient(store).revokeAgent(url, token, clientId) }
            _state.update {
                it.copy(message = done.fold(onSuccess = { "Disconnected." }, onFailure = { err -> err.message }))
            }
            if (done.isSuccess) loadAgents()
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
                message = if (wrote.isSuccess) "Saved." else "Could not save.",
            )
        }
    }

    fun connectRelay() {
        val url = _state.value.relayUrl.trim().ifBlank { RelaySettingsStore.DEFAULT_URL }
        val token = _state.value.relayToken
        if (token.isBlank()) {
            _state.update { it.copy(message = "Add a token first.") }
            return
        }
        val wrote = runCatching { settings.write(url, token, wanted = true) }
        if (wrote.isFailure) {
            _state.update { it.copy(message = "Could not save.") }
            return
        }
        _state.update { it.copy(relayUrl = url, relayPhase = RelayPhase.CONNECTING, relayDetail = "Connecting…") }
        startRelay()
    }

    private fun startRelay() {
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
            _state.update { it.copy(message = "Add the relay and token first.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val uploaded = runCatching {
                val file = File(getApplication<Application>().filesDir, "pocket.rl")
                RelayClient(store).uploadSnapshot(url, token, store, file, DeviceSnapshotKey.getOrCreate())
            }
            _state.update {
                it.copy(message = uploaded.fold(
                    onSuccess = { "Uploaded." },
                    onFailure = { err -> err.message },
                ))
            }
        }
    }

    fun toggleMcp() {
        viewModelScope.launch(Dispatchers.IO) {
            if (server.isRunning) {
                server.stop()
                _state.update { it.copy(mcpRunning = false, mcpPort = null, message = "Stopped.") }
            } else {
                val port = runCatching { server.start(port = 8765, host = "0.0.0.0") }
                _state.update {
                    port.fold(
                        onSuccess = { bound ->
                            it.copy(
                                mcpRunning = true,
                                mcpPort = bound,
                                message = "On.",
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
                    onSuccess = { "Revoked." },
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
                        proposal.error?.takeUnless { it == Provenance.STUB_NOTE } ?: when (proposal.status) {
                            ProposalStatus.APPROVED, ProposalStatus.AUTO_APPROVED -> "Allowed."
                            ProposalStatus.REJECTED -> "Rejected."
                            ProposalStatus.PENDING -> "Waiting."
                        }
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
        val freshAuto = snap.proposals.filter { proposal ->
            proposal.status == ProposalStatus.AUTO_APPROVED && proposal.error == null && proposal.id !in seenAuto
        }
        seenAuto.addAll(snap.proposals.filter { it.status == ProposalStatus.AUTO_APPROVED }.map { it.id })
        _state.update {
            it.copy(
                backend = snap.backend,
                backendDetail = snap.backendDetail,
                nodes = content,
                relationships = snap.relationships.filter { rel ->
                    content.any { node -> node.id == rel.fromId } && content.any { node -> node.id == rel.toId }
                },
                proposals = snap.proposals,
                rules = snap.rules,
                hits = if (it.search.isBlank()) content else it.hits.filter(Provenance::isContent),
                message = if (freshAuto.isNotEmpty() && it.message == null) "Similar write allowed." else it.message,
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

fun PocketUiState.pendingCount(): Int =
    proposals.count { it.status == ProposalStatus.PENDING } + authRequests.size

private enum class Decision { ALLOW, ALWAYS, REJECT }
