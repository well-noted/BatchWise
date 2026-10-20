package io.github.wellnoted.batchwise.core.cart

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertTrue

/** Signs with a real RSA key, the way the Android Keystore or server signer will, and verifies the result. */
class WalmartIoSigningJvmTest {
    @Test
    fun rsaSha256SignatureVerifies() {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val headers = WalmartIoAuth.headers("consumer-123", "1", 1_700_000_000_000) { bytes ->
            Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(bytes); sign() }
        }
        val ok = Signature.getInstance("SHA256withRSA").run {
            initVerify(keys.public)
            update(WalmartIoAuth.canonical("consumer-123", 1_700_000_000_000, "1").toByteArray())
            verify(Base64.getDecoder().decode(headers.getValue("WM_SEC.AUTH_SIGNATURE")))
        }
        assertTrue(ok)
    }
}
