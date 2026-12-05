package dev.underdot.pocketmemory.relay

import dev.underdot.pocketmemory.data.GraphStore
import dev.underdot.pocketmemory.mcp.McpProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns one phone-socket message into the reply frame, if any.
 * RPC bodies go through [McpProtocol], the same handler the local HTTP server uses.
 */
class RelaySession(private val protocol: McpProtocol) {
    private val json = Json { ignoreUnknownKeys = true }

    fun onMessage(text: String): String? {
        val element = try {
            json.parseToJsonElement(text)
        } catch (_: Exception) {
            return null
        }
        if (element !is JsonObject) return null
        val type = element["type"]?.jsonPrimitive?.contentOrNull ?: return null
        if (type == "welcome" || type == "hello") return null
        if (type != "rpc") return null
        val id = element["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val body = element["body"]?.jsonPrimitive?.contentOrNull ?: return null
        val response = protocol.handle(body).orEmpty()
        return buildJsonObject {
            put("type", JsonPrimitive("rpc_result"))
            put("id", JsonPrimitive(id))
            put("body", JsonPrimitive(response))
        }.toString()
    }
}

/** JSON export used when there is no `.rl` file yet. The phone encrypts this before upload. */
fun exportPlaintext(store: GraphStore): ByteArray {
    val snap = store.snapshot()
    return buildJsonObject {
        put("backend", JsonPrimitive(snap.backend))
        put(
            "nodes",
            JsonArray(snap.nodes.map { node ->
                buildJsonObject {
                    put("id", JsonPrimitive(node.id))
                    put("labels", JsonArray(node.labels.map { JsonPrimitive(it) }))
                    put("name", JsonPrimitive(node.name))
                }
            }),
        )
        put(
            "relationships",
            JsonArray(snap.relationships.map { rel ->
                buildJsonObject {
                    put("type", JsonPrimitive(rel.type))
                    put("from", JsonPrimitive(rel.fromId))
                    put("to", JsonPrimitive(rel.toId))
                }
            }),
        )
    }.toString().encodeToByteArray()
}

/** `https://host` becomes `wss://host/phone`. Rejects userinfo so a token cannot hide in the URL. */
fun phoneWebSocketUrl(base: String): String {
    val trimmed = base.trim().trimEnd('/')
    require(trimmed.isNotEmpty()) { "Relay URL is empty." }
    val withScheme = when {
        trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("http://") -> trimmed
        else -> "https://$trimmed"
    }
    val schemeSep = withScheme.indexOf("://")
    val rest = withScheme.substring(schemeSep + 3)
    require(!rest.contains('@')) { "Relay URL must not include userinfo." }
    val ws = when {
        withScheme.startsWith("https://") -> "wss://${rest}"
        else -> "ws://${rest}"
    }
    return "$ws/phone"
}

fun snapshotUrl(base: String): String {
    val trimmed = base.trim().trimEnd('/')
    val withScheme = when {
        trimmed.startsWith("https://") || trimmed.startsWith("http://") -> trimmed
        else -> "https://$trimmed"
    }
    require(!withScheme.substringAfter("://").contains('@')) { "Relay URL must not include userinfo." }
    return "$withScheme/snapshot"
}
