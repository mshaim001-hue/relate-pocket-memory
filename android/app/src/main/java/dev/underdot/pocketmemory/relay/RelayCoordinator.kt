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

    fun update(phase: RelayPhase, detail: String) {
        stateFlow.value = RelayLink(phase, detail)
    }
}
