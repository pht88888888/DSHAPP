package cloud.jiuling.remote.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RemoteLinkStateTest {
    @Test
    fun pairingCanStartAndCancelWithoutLeakingInvitationContents() {
        assertEquals(RemoteLinkState.Pairing, RemoteLinkReducer.reduce(RemoteLinkState.Unpaired, RemoteLinkEvent.PairingStarted))
        assertEquals(RemoteLinkState.Unpaired, RemoteLinkReducer.reduce(RemoteLinkState.Pairing, RemoteLinkEvent.PairingCancelled))
    }

    @Test
    fun connectedStateKeepsOnlyDisplayMetadataAndBoundsIt() {
        val connected = RemoteLinkReducer.reduce(
            RemoteLinkState.Unpaired,
            RemoteLinkEvent.Connected(" 电脑 A ".repeat(20), Int.MAX_VALUE),
        ) as RemoteLinkState.Connected
        assertEquals(80, connected.computerName.length)
        assertEquals(100_000, connected.workspaceCount)
        assertEquals(false, connected.computerName.any(Char::isISOControl))
        assertNotEquals("dsh-link:1:secret", connected.computerName)
    }

    @Test
    fun reconnectPreservesTheLastWorkspaceCount() {
        val connected = RemoteLinkState.Connected("XIAOPAN", 7)
        val offline = RemoteLinkReducer.reduce(connected, RemoteLinkEvent.ConnectionLost)
        assertEquals(RemoteLinkState.Reconnecting("XIAOPAN", 7), offline)
        assertEquals(connected, RemoteLinkReducer.reduce(offline, RemoteLinkEvent.ConnectionRestored))
    }

    @Test
    fun unknownErrorsNeverSurfaceRemoteExceptionText() {
        val state = RemoteLinkReducer.reduce(
            RemoteLinkState.Unpaired,
            RemoteLinkEvent.Failed("remote stack trace with path C:/Users/private"),
        ) as RemoteLinkState.Failed
        assertEquals("连接暂不可用，请检查电脑 DSH 与网络状态", state.message)
    }

    @Test
    fun uncertainMutationsWarnAgainstBlindRetry() {
        val state = RemoteLinkReducer.reduce(
            RemoteLinkState.Unpaired,
            RemoteLinkEvent.Failed("outcome_unknown"),
        ) as RemoteLinkState.Failed
        assertEquals(true, state.message.contains("勿直接重复提交"))
    }
}
