package cloud.jiuling.remote.link

sealed interface RemoteLinkState {
    data object Unpaired : RemoteLinkState
    data object Pairing : RemoteLinkState
    data class Connected(val computerName: String, val workspaceCount: Int) : RemoteLinkState
    data class Reconnecting(val computerName: String, val workspaceCount: Int) : RemoteLinkState
    data class Failed(val message: String) : RemoteLinkState
}

sealed interface RemoteLinkEvent {
    data object PairingStarted : RemoteLinkEvent
    data object PairingCancelled : RemoteLinkEvent
    data class Connected(val computerName: String, val workspaceCount: Int) : RemoteLinkEvent
    data object ConnectionLost : RemoteLinkEvent
    data object ConnectionRestored : RemoteLinkEvent
    data class Disconnected(val revoked: Boolean) : RemoteLinkEvent
    data class Failed(val publicCode: String) : RemoteLinkEvent
}

/** Pure UI projection; transport details and secrets never enter the rendered state. */
object RemoteLinkReducer {
    fun reduce(state: RemoteLinkState, event: RemoteLinkEvent): RemoteLinkState = when (event) {
        RemoteLinkEvent.PairingStarted -> if (state is RemoteLinkState.Unpaired || state is RemoteLinkState.Failed) {
            RemoteLinkState.Pairing
        } else state

        RemoteLinkEvent.PairingCancelled -> if (state is RemoteLinkState.Pairing) {
            RemoteLinkState.Unpaired
        } else state

        is RemoteLinkEvent.Connected -> RemoteLinkState.Connected(
            computerName = event.computerName.filterNot(Char::isISOControl).trim().take(80).ifBlank { "电脑 DSH" },
            workspaceCount = event.workspaceCount.coerceIn(0, 100_000),
        )

        RemoteLinkEvent.ConnectionLost -> when (state) {
            is RemoteLinkState.Connected -> RemoteLinkState.Reconnecting(state.computerName, state.workspaceCount)
            else -> state
        }

        RemoteLinkEvent.ConnectionRestored -> when (state) {
            is RemoteLinkState.Reconnecting -> RemoteLinkState.Connected(state.computerName, state.workspaceCount)
            else -> state
        }

        is RemoteLinkEvent.Disconnected -> if (event.revoked) RemoteLinkState.Failed("电脑已撤销此设备的连接，请重新配对")
            else RemoteLinkState.Unpaired

        is RemoteLinkEvent.Failed -> RemoteLinkState.Failed(publicMessage(event.publicCode))
    }

    private fun publicMessage(code: String): String = when (code) {
        "offline" -> "电脑暂时离线，连接恢复后可重试"
        "account_required" -> "电脑端需要登录啾灵互联账号"
        "account_inactive" -> "电脑端的中继服务暂不可用"
        "expired" -> "邀请已失效，请在电脑上重新生成"
        "forbidden" -> "电脑端未授权访问此工作区或会话"
        "unconfirmed", "outcome_unknown" -> "操作结果暂未确认，请先检查电脑上的会话，勿直接重复提交"
        else -> "连接暂不可用，请检查电脑 DSH 与网络状态"
    }
}
