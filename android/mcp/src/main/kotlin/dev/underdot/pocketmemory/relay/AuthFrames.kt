package dev.underdot.pocketmemory.relay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * An agent asks to sign in. The relay holds the browser on a "confirm on your
 * phone" page until this is answered. [deadlineMs] is on this phone's clock:
 * the relay sends time left, not a timestamp, so a wrong clock cannot keep a
 * card alive past the relay's five minutes.
 */
data class AuthRequest(
    val id: String,
    val clientName: String,
    val clientDomain: String?,
    val redirectHost: String,
    val redirectIsLoopback: Boolean,
    val deadlineMs: Long,
)

sealed interface AuthFrame {
    data class Request(val request: AuthRequest) : AuthFrame
    data class Cancel(val id: String) : AuthFrame
}

private val frameJson = Json { ignoreUnknownKeys = true }

/** Reads `auth_request` and `auth_cancel`. Anything else, including malformed text, is null. */
fun parseAuthFrame(text: String, nowMs: Long): AuthFrame? {
    val obj = try {
        frameJson.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return null
    val id = obj.string("id") ?: return null
    return when (obj.string("type")) {
        "auth_request" -> {
            val left = (obj["expiresInMs"] as? JsonPrimitive)?.longOrNull ?: return null
            AuthFrame.Request(
                AuthRequest(
                    id = id,
                    clientName = obj.string("clientName")?.ifBlank { null } ?: "An agent",
                    clientDomain = obj.string("clientDomain"),
                    redirectHost = obj.string("redirectHost").orEmpty(),
                    redirectIsLoopback = (obj["redirectIsLoopback"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    deadlineMs = nowMs + left.coerceIn(0L, 10 * 60 * 1000L),
                ),
            )
        }
        "auth_cancel" -> AuthFrame.Cancel(id)
        else -> null
    }
}

fun encodeAuthDecision(id: String, allow: Boolean): String = buildJsonObject {
    put("type", JsonPrimitive("auth_decision"))
    put("id", JsonPrimitive(id))
    put("decision", JsonPrimitive(if (allow) "allow" else "deny"))
}.toString()

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/**
 * Sign-in requests waiting for an answer. Same id twice (the relay resends on
 * reconnect) replaces the card instead of adding a second one.
 */
class AuthInbox(private val clock: () -> Long = System::currentTimeMillis) {
    private val flow = MutableStateFlow<List<AuthRequest>>(emptyList())
    val pending: StateFlow<List<AuthRequest>> = flow.asStateFlow()

    fun add(request: AuthRequest) {
        flow.update { current ->
            (current.filterNot { it.id == request.id } + request).filter { it.deadlineMs > clock() }
        }
    }

    fun remove(id: String) {
        flow.update { current -> current.filterNot { it.id == id } }
    }

    /** Drops cards whose time is up. Call it on a timer while the screen is open. */
    fun prune() {
        val now = clock()
        flow.update { current -> if (current.any { it.deadlineMs <= now }) current.filter { it.deadlineMs > now } else current }
    }
}

/** One agent that holds access, as the relay's `GET /agents` reports it. */
data class ConnectedAgent(
    val clientId: String,
    val name: String,
    val connectedAtMs: Long,
    val lastUsedAtMs: Long?,
)

fun parseAgents(body: String): List<ConnectedAgent> {
    val root = try {
        frameJson.parseToJsonElement(body) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return emptyList()
    val list = root["agents"] as? JsonArray ?: return emptyList()
    return list.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val clientId = obj.string("clientId") ?: return@mapNotNull null
        ConnectedAgent(
            clientId = clientId,
            name = obj.string("name")?.ifBlank { null } ?: clientId,
            connectedAtMs = (obj["connectedAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
            lastUsedAtMs = (obj["lastUsedAt"] as? JsonPrimitive)?.longOrNull,
        )
    }
}

fun agentsUrl(base: String): String = relayHttpBase(base) + "/agents"

fun agentsRevokeUrl(base: String): String = relayHttpBase(base) + "/agents/revoke"

fun revokeBody(clientId: String): String = buildJsonObject { put("clientId", JsonPrimitive(clientId)) }.toString()

private fun relayHttpBase(base: String): String {
    val trimmed = base.trim().trimEnd('/')
    require(trimmed.isNotEmpty()) { "Relay URL is empty." }
    val withScheme = if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) trimmed else "https://$trimmed"
    require(!withScheme.substringAfter("://").contains('@')) { "Relay URL must not include userinfo." }
    return withScheme
}
