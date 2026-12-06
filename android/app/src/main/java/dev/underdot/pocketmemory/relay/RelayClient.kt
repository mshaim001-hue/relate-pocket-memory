package dev.underdot.pocketmemory.relay

import dev.underdot.pocketmemory.data.GraphStore
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.mcp.McpProtocol
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.SecretKey

sealed interface RelayEvent {
    data object Connecting : RelayEvent
    data object Connected : RelayEvent
    data class Disconnected(val detail: String) : RelayEvent
    data class Quiet(val detail: String) : RelayEvent
    data class AuthAsked(val request: AuthRequest) : RelayEvent
    data class AuthCancelled(val id: String) : RelayEvent
}

/**
 * Dials the relay and answers each forwarded JSON-RPC call with [McpProtocol].
 * The phone token is sent as a bearer header and is not written to logs.
 */
class RelayClient(
    private val store: GraphStore,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .build(),
    private val onEvent: (RelayEvent) -> Unit = {},
) {
    private val session = RelaySession(McpProtocol(store))
    private val socket = AtomicReference<WebSocket?>(null)
    private val stopped = AtomicBoolean(true)

    val isConnected: Boolean get() = socket.get() != null && !stopped.get()

    fun start(baseUrl: String, phoneToken: String) {
        stop()
        stopped.set(false)
        onEvent(RelayEvent.Connecting)
        val request = Request.Builder()
            .url(phoneWebSocketUrl(baseUrl))
            .header("Authorization", "Bearer $phoneToken")
            .build()
        val created = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socket.get() !== webSocket) {
                    webSocket.close(1000, "replaced")
                    return
                }
                webSocket.send("""{"type":"hello"}""")
                onEvent(RelayEvent.Connected)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                when (val auth = parseAuthFrame(text, System.currentTimeMillis())) {
                    is AuthFrame.Request -> {
                        onEvent(RelayEvent.AuthAsked(auth.request))
                        return
                    }
                    is AuthFrame.Cancel -> {
                        onEvent(RelayEvent.AuthCancelled(auth.id))
                        return
                    }
                    null -> Unit
                }
                val before = autoApprovedIds()
                val reply = session.onMessage(text) ?: return
                webSocket.send(reply)
                val quiet = store.snapshot().proposals.any { proposal ->
                    proposal.status == ProposalStatus.AUTO_APPROVED &&
                        proposal.error == null &&
                        proposal.id !in before
                }
                if (quiet) onEvent(RelayEvent.Quiet("Auto-approved a similar write."))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(webSocket, "Relay disconnected.")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                finish(webSocket, t.message ?: "Relay connection failed.")
            }
        })
        socket.set(created)
    }

    /** Answers a sign-in request. False if the socket is down; the relay keeps the request until it expires. */
    fun sendAuthDecision(id: String, allow: Boolean): Boolean =
        !stopped.get() && socket.get()?.send(encodeAuthDecision(id, allow)) == true

    /** Agents that hold access. Needs the phone token. Run off the main thread. */
    fun fetchAgents(baseUrl: String, phoneToken: String): List<ConnectedAgent> {
        val request = Request.Builder()
            .url(agentsUrl(baseUrl))
            .header("Authorization", "Bearer $phoneToken")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Could not load agents (${response.code}).")
            return parseAgents(response.body?.string().orEmpty())
        }
    }

    /** Ends every grant of one agent. The agent must ask again, and you answer again. */
    fun revokeAgent(baseUrl: String, phoneToken: String, clientId: String) {
        val request = Request.Builder()
            .url(agentsRevokeUrl(baseUrl))
            .header("Authorization", "Bearer $phoneToken")
            .post(revokeBody(clientId).toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Could not disconnect (${response.code}).")
        }
    }

    /** Close the socket so a network change can reconnect without marking the session stopped. */
    fun drop() {
        val current = socket.getAndSet(null) ?: return
        current.close(1000, "network")
        if (!stopped.get()) onEvent(RelayEvent.Disconnected("Relay disconnected."))
    }

    fun stop() {
        stopped.set(true)
        socket.getAndSet(null)?.close(1000, "stopped")
    }

    private fun finish(webSocket: WebSocket, message: String) {
        if (socket.get() !== webSocket) return
        if (!socket.compareAndSet(webSocket, null)) return
        if (!stopped.get()) onEvent(RelayEvent.Disconnected(message))
    }

    private fun autoApprovedIds(): Set<String> =
        store.snapshot().proposals
            .filter { it.status == ProposalStatus.AUTO_APPROVED && it.error == null }
            .map { it.id }
            .toSet()

    /**
     * Encrypts the Relate file when it exists, otherwise a JSON export of the
     * in-memory graph, and uploads the ciphertext.
     */
    fun uploadSnapshot(baseUrl: String, phoneToken: String, store: GraphStore, rlFile: File?, key: SecretKey): Int {
        val plaintext = if (rlFile != null && rlFile.isFile && rlFile.length() > 0L) {
            rlFile.readBytes()
        } else {
            dev.underdot.pocketmemory.relay.exportPlaintext(store)
        }
        val encrypted = SnapshotCipher.encrypt(plaintext, key)
        val request = Request.Builder()
            .url(snapshotUrl(baseUrl))
            .header("Authorization", "Bearer $phoneToken")
            .header("X-Snapshot-Format", SnapshotCipher.FORMAT)
            .put(encrypted.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("Snapshot upload failed (${response.code}).")
            }
            return response.code
        }
    }
}
