package dev.underdot.pocketmemory.relay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RelayPhase {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

data class RelayLink(
    val phase: RelayPhase = RelayPhase.DISCONNECTED,
    val detail: String = "Not connected",
)

/** Connection state shared by the foreground service and the UI. */
object RelayCoordinator {
    private val stateFlow = MutableStateFlow(RelayLink())
    val state: StateFlow<RelayLink> = stateFlow.asStateFlow()

    /** Sign-in requests from agents, waiting for Allow or Reject. */
    val auth = AuthInbox()

    @Volatile
    private var decisionSink: ((String, Boolean) -> Boolean)? = null

    /** The service gives the UI a way to answer over the relay socket. */
    fun attachDecisionSink(sink: (String, Boolean) -> Boolean) {
        decisionSink = sink
    }

    fun detachDecisionSink() {
        decisionSink = null
    }

    /** True when the answer went out. The card stays if the socket is down. */
    fun decideAuth(id: String, allow: Boolean): Boolean {
        val sent = decisionSink?.invoke(id, allow) ?: false
        if (sent) auth.remove(id)
        return sent
    }

    fun update(phase: RelayPhase, detail: String) {
        stateFlow.value = RelayLink(phase, detail)
    }
}
