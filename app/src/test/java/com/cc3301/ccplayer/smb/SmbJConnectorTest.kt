package com.cc3301.ccplayer.smb

import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.messages.SMB2Echo
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.smb.SMBBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbJConnectorTest {

    @Test
    fun `关掉 SMB1 多协议协商`() {
        assertFalse(SmbJConnector.smb2OnlyConfig().isUseMultiProtocolNegotiate)
    }

    @Test
    fun `socket 空闲不短于闲置回收窗口，单次读另有上限`() {
        val config = SmbJConnector.smb2OnlyConfig()

        assertEquals(150_000, config.soTimeout)
        assertEquals(8_000L, config.readTimeout)
        assertEquals(8_000L, config.writeTimeout)
        assertEquals(8_000L, config.transactTimeout)
    }

    // 存活确认报文契约：生产 ping 用同一条 SMBJ 构造，传参链只有在真实服务器上才能观察。
    /** 序列化后报文头里的信用额度（第 6、7 字节，小端）。 */
    private fun creditChargeOf(dialect: SMB2Dialect): Int {
        val buffer = SMBBuffer()
        SMB2Echo(dialect).write(buffer)
        val header = buffer.getCompactData()
        return (header[6].toInt() and 0xFF) or ((header[7].toInt() and 0xFF) shl 8)
    }

    @Test
    fun `存活确认报文头带当前会话 ID`() {
        val buffer = SMBBuffer()
        smbAliveCheckRequest(SMB2Dialect.SMB_3_1_1, 0x1234_5678_9ABCL).write(buffer)
        val header = buffer.getCompactData()
        // SMB2 报文头 SessionId 在第 40～47 字节，8 字节小端。
        val sessionId = (0 until 8).fold(0L) { acc, i ->
            acc or ((header[40 + i].toLong() and 0xFF) shl (8 * i))
        }
        assertEquals(0x1234_5678_9ABCL, sessionId)
    }
}
