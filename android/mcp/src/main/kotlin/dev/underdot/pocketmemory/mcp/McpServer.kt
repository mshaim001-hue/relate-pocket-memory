package dev.underdot.pocketmemory.mcp

import dev.underdot.pocketmemory.data.GraphStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.util.concurrent.atomic.AtomicReference

/**
 * POST /mcp only. No session header and no auth token in this scaffold.
 * Bind it to a trusted network; the write gate is the approval screen.
 */
class McpServer(store: GraphStore) {
    private val protocol = McpProtocol(store)
    private val running = AtomicReference<EmbeddedServer<*, *>?>(null)

    val isRunning: Boolean get() = running.get() != null

    fun start(port: Int = 8765, host: String = "127.0.0.1"): Int {
        stop()
        val bindPort = if (port == 0) java.net.ServerSocket(0).use { it.localPort } else port
        val server = embeddedServer(CIO, host = host, port = bindPort) {
            routing {
                post("/mcp") {
                    val body = call.receiveText()
                    val response = protocol.handle(body)
                    if (response == null) {
                        call.respondText("", ContentType.Application.Json, HttpStatusCode.Accepted)
                    } else {
                        call.respondText(response, ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            }
        }
        server.start(wait = false)
        running.set(server)
        return bindPort
    }

    fun stop() {
        running.getAndSet(null)?.stop(gracePeriodMillis = 200, timeoutMillis = 1_000)
    }
}
