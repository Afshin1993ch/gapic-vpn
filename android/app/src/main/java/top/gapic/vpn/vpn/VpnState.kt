package top.gapic.vpn.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import top.gapic.vpn.model.ServerItem

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class VpnUiState(
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val activeServer: ServerItem? = null,
    val statusMessage: String = "آماده اتصال",
    val connectedAtMs: Long = 0L,
    val uplinkBps: Long = 0L,
    val downlinkBps: Long = 0L,
    val totalUpBytes: Long = 0L,
    val totalDownBytes: Long = 0L,
    val activeRealPingMs: Long? = null,
    val lastError: String? = null
)

object VpnStateHolder {
    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()

    fun setConnecting(message: String, server: ServerItem? = null) {
        _state.update {
            it.copy(
                status = ConnectionStatus.CONNECTING,
                activeServer = server ?: it.activeServer,
                statusMessage = message,
                lastError = null
            )
        }
    }

    fun setConnected(server: ServerItem, pingMs: Long?) {
        _state.value = VpnUiState(
            status = ConnectionStatus.CONNECTED,
            activeServer = server,
            statusMessage = "متصل به ${server.flag} ${server.name}",
            connectedAtMs = System.currentTimeMillis(),
            activeRealPingMs = pingMs,
            lastError = null
        )
    }

    fun updateTraffic(upDelta: Long, downDelta: Long) {
        _state.update { cur ->
            if (cur.status != ConnectionStatus.CONNECTED) return@update cur
            cur.copy(
                uplinkBps = upDelta,
                downlinkBps = downDelta,
                totalUpBytes = cur.totalUpBytes + upDelta,
                totalDownBytes = cur.totalDownBytes + downDelta
            )
        }
    }

    fun setDisconnected(errorMessage: String? = null) {
        _state.value = VpnUiState(
            status = ConnectionStatus.DISCONNECTED,
            activeServer = null,
            statusMessage = if (errorMessage != null) "اتصال برقرار نشد" else "قطع شده",
            lastError = errorMessage
        )
    }

    fun clearError() {
        _state.update { it.copy(lastError = null) }
    }
}
