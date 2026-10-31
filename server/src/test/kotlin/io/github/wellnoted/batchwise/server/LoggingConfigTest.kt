package io.github.wellnoted.batchwise.server

import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoggingConfigTest {
    @Test
    fun mcpSdkChatterIsQuietButOurToolFailuresStillLog() {
        val protocol = LoggerFactory.getLogger("io.modelcontextprotocol.kotlin.sdk.shared.Protocol")
        assertFalse(protocol.isInfoEnabled, "SDK per-request INFO logs should be off")
        assertTrue(protocol.isWarnEnabled)
        assertTrue(protocol.isErrorEnabled)
        val tools = LoggerFactory.getLogger("io.github.wellnoted.batchwise.server.mcp.Tools")
        assertTrue(tools.isErrorEnabled)
        assertTrue(tools.isInfoEnabled)
    }
}
