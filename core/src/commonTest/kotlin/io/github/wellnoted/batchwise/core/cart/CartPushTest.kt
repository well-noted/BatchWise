package io.github.wellnoted.batchwise.core.cart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CartPushTest {
    private val eggs = CartLine("103020312", 2, "Eggs")
    private val salt = CartLine("10448316", 1, "Salt")

    @Test
    fun firstSendIsEverything() {
        assertEquals(listOf(eggs, salt) to emptyList(), CartPushes.delta(listOf(eggs, salt), null))
    }

    @Test
    fun resendOnlyAddsTheDifference() {
        val pushed = CartPush("walmart", "2026-10-19..2026-10-25", "t1", emptyMap()).plus(listOf(eggs, salt), "t1")
        // The list grew: one more carton of eggs and a new jalapeño.
        val jalapeno = CartLine("44391018", 3, "Jalapeño")
        val (add, over) = CartPushes.delta(listOf(eggs.copy(quantity = 3), salt, jalapeno), pushed)
        assertEquals(listOf(eggs.copy(quantity = 1), jalapeno), add)
        assertTrue(over.isEmpty())
        assertEquals(mapOf("103020312" to 3, "10448316" to 1, "44391018" to 3), pushed.plus(add, "t2").quantities)
    }

    @Test
    fun reductionsCantBeSentAndAreReported() {
        val pushed = CartPush("walmart", "k", "t", mapOf("103020312" to 2, "10448316" to 1))
        val (add, over) = CartPushes.delta(listOf(eggs.copy(quantity = 1)), pushed)
        assertTrue(add.isEmpty())
        assertEquals(setOf("103020312" to 1, "10448316" to 1), over.map { it.sku to it.quantity }.toSet())
    }

    @Test
    fun walmartLinksUseTheVerifiedHostAndCarryNotes() {
        val h = WalmartLinkCart().handoff(listOf(eggs)) as CartHandoff.OpenUrls
        assertEquals(listOf("https://affil.walmart.com/cart/addToCart?items=103020312|2"), h.urls)
        assertTrue(h.notes.any { "unavailable" in it })
        val many = WalmartLinkCart().handoff((1..30).map { CartLine("${100000 + it}", 1, "x$it") }) as CartHandoff.OpenUrls
        assertEquals(2, many.urls.size) // 26 per link, the largest size tested
    }

    @Test
    fun walmartIoCanonicalString() {
        assertEquals("abc\n1700000000000\n1\n", WalmartIoAuth.canonical("abc", 1700000000000, "1"))
        val h = WalmartIoAuth.headers("abc", "1", 1700000000000) { byteArrayOf(1, 2, 3) }
        assertEquals("AQID", h["WM_SEC.AUTH_SIGNATURE"])
        assertEquals("1700000000000", h["WM_CONSUMER.INTIMESTAMP"])
    }
}
