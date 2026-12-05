package dev.underdot.pocketmemory.mcp

import dev.underdot.pocketmemory.data.CypherResult
import dev.underdot.pocketmemory.data.GraphStore
import dev.underdot.pocketmemory.data.ProposalStatus
import dev.underdot.pocketmemory.data.Provenance
import dev.underdot.pocketmemory.data.StatementKind
import dev.underdot.pocketmemory.data.WriteProposal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Streamable-HTTP style JSON-RPC for three tools.
 * [read_cypher] runs only statements classified as READ.
 * [propose_write] records a proposal and does not execute the statement.
 */
class McpProtocol(private val store: GraphStore) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * @return a JSON-RPC response body, or null when [body] is a notification
     * (no id), which the HTTP layer answers with 202.
     */
    fun handle(body: String): String? {
        val element = try {
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            return rpcError(null, -32700, "parse error")
        }
        if (element !is JsonObject) {
            return rpcError(null, -32600, "expected a JSON object")
        }
        val id = element["id"]
        val method = element["method"]?.jsonPrimitive?.contentOrNull
        if (method.isNullOrBlank()) {
            return rpcError(id, -32600, "missing method")
        }
        val params = element["params"] as? JsonObject
        if (id == null || id is JsonNull) {
            return null
        }
        val result = try {
            dispatch(method, params)
        } catch (e: Exception) {
            return rpcError(id, -32603, e.message ?: "internal error")
        }
        if (result == null) {
            return rpcError(id, -32601, "method not found: $method")
        }
        return buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", id)
            put("result", result)
        }.toString()
    }

    private fun dispatch(method: String, params: JsonObject?): JsonObject? = when (method) {
        "initialize" -> initializeResult()
        "ping" -> buildJsonObject { }
        "tools/list" -> buildJsonObject { put("tools", tools()) }
        "tools/call" -> callTool(params)
        "notifications/initialized" -> buildJsonObject { }
        else -> null
    }

    private fun initializeResult(): JsonObject = buildJsonObject {
        put("protocolVersion", JsonPrimitive("2025-03-26"))
        put("capabilities", buildJsonObject { put("tools", buildJsonObject { }) })
        put(
            "serverInfo",
            buildJsonObject {
                put("name", JsonPrimitive("pocket-memory"))
                put("version", JsonPrimitive("0.1.0"))
            },
        )
    }

    private fun tools(): JsonArray = buildJsonArray {
        add(tool("get_schema", "List node labels and relationship types.", emptyInput()))
        add(
            tool(
                "read_cypher",
                "Run a read-only Cypher statement. Writes are refused and not executed.",
                buildJsonObject {
                    put("type", JsonPrimitive("object"))
                    put(
                        "properties",
                        buildJsonObject {
                            put(
                                "query",
                                buildJsonObject {
                                    put("type", JsonPrimitive("string"))
                                    put("description", JsonPrimitive("Read-only Cypher."))
                                },
                            )
                        },
                    )
                    put("required", buildJsonArray { add(JsonPrimitive("query")) })
                },
            ),
        )
        add(
            tool(
                "propose_write",
                "Propose a write. The statement is stored for the owner to approve and is not executed.",
                buildJsonObject {
                    put("type", JsonPrimitive("object"))
                    put(
                        "properties",
                        buildJsonObject {
                            put("statement", buildJsonObject { put("type", JsonPrimitive("string")) })
                            put("reason", buildJsonObject { put("type", JsonPrimitive("string")) })
                            put("agent", buildJsonObject { put("type", JsonPrimitive("string")) })
                        },
                    )
                    put("required", buildJsonArray { add(JsonPrimitive("statement")) })
                },
            ),
        )
    }

    private fun callTool(params: JsonObject?): JsonObject {
        val name = params?.get("name")?.jsonPrimitive?.contentOrNull
            ?: return toolError("missing tool name")
        val arguments = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        return when (name) {
            "get_schema" -> textResult(schemaText())
            "read_cypher" -> readCypher(arguments)
            "propose_write" -> proposeWrite(arguments)
            else -> toolError("unknown tool: $name")
        }
    }

    private fun schemaText(): String {
        val schema = store.schema()
        return buildJsonObject {
            put("backend", JsonPrimitive(store.snapshot().backend))
            put("labels", JsonArray(schema.labels.map { JsonPrimitive(it) }))
            put("relationshipTypes", JsonArray(schema.relationshipTypes.map { JsonPrimitive(it) }))
        }.toString()
    }

    private fun readCypher(arguments: JsonObject): JsonObject {
        val query = arguments.string("query") ?: arguments.string("statement")
            ?: return toolError("query is required")
        val kind = store.classify(query)
        if (kind != StatementKind.READ) {
            return toolError("refused: classify=$kind. The statement was not executed. Use propose_write.")
        }
        val table = try {
            store.readCypher(query)
        } catch (e: Exception) {
            return toolError(e.message ?: "read failed")
        }
        return textResult(table.encode())
    }

    private fun proposeWrite(arguments: JsonObject): JsonObject {
        val statement = arguments.string("statement") ?: arguments.string("query")
            ?: return toolError("statement is required")
        val kind = store.classify(statement)
        if (kind == StatementKind.READ) {
            return toolError("refused: statement is a read. Use read_cypher.")
        }
        val before = contentIds()
        val proposal = store.proposeWrite(
            statement = statement,
            reason = arguments.string("reason").orEmpty(),
            agent = arguments.string("agent") ?: "agent",
        )
        val after = contentIds()
        if (proposal.status == ProposalStatus.PENDING && after != before) {
            return toolError("internal error: propose_write changed the graph")
        }
        return textResult(proposal.encode())
    }

    private fun contentIds(): Set<String> =
        store.snapshot().nodes.filter(Provenance::isContent).map { it.id }.toSet()

    private fun tool(name: String, description: String, input: JsonObject): JsonObject = buildJsonObject {
        put("name", JsonPrimitive(name))
        put("description", JsonPrimitive(description))
        put("inputSchema", input)
    }

    private fun emptyInput(): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("object"))
        put("properties", buildJsonObject { })
    }

    private fun textResult(text: String): JsonObject = buildJsonObject {
        put(
            "content",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", JsonPrimitive("text"))
                        put("text", JsonPrimitive(text))
                    },
                )
            },
        )
        put("isError", JsonPrimitive(false))
    }

    private fun toolError(message: String): JsonObject = buildJsonObject {
        put(
            "content",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", JsonPrimitive("text"))
                        put("text", JsonPrimitive(message))
                    },
                )
            },
        )
        put("isError", JsonPrimitive(true))
    }

    private fun rpcError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", JsonPrimitive("2.0"))
        put("id", id ?: JsonNull)
        put(
            "error",
            buildJsonObject {
                put("code", JsonPrimitive(code))
                put("message", JsonPrimitive(message))
            },
        )
    }.toString()

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun CypherResult.encode(): String = buildJsonObject {
        put("columns", JsonArray(columns.map { JsonPrimitive(it) }))
        put(
            "rows",
            buildJsonArray {
                rows.forEach { row ->
                    add(JsonArray(row.map { JsonPrimitive(it) }))
                }
            },
        )
    }.toString()

    private fun WriteProposal.encode(): String = buildJsonObject {
        val applied = (status == ProposalStatus.APPROVED || status == ProposalStatus.AUTO_APPROVED) && error == null
        put("id", JsonPrimitive(id))
        put("status", JsonPrimitive(status.wire()))
        put("statement", JsonPrimitive(statement))
        put("reason", JsonPrimitive(reason))
        put("agent", JsonPrimitive(agent))
        put("shape", JsonPrimitive(shape))
        put("applied", JsonPrimitive(applied))
        if (ruleId != null) put("ruleId", JsonPrimitive(ruleId))
    }.toString()
}
