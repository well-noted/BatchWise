package io.github.wellnoted.batchwise.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerUrlTest {
    @Test fun addsHttpWhenThereIsNoScheme() =
        assertEquals("http://surface-studio.tailfdd689.ts.net:8484", normalizeServerUrl(" surface-studio.tailfdd689.ts.net:8484/ "))

    @Test fun keepsAFullUrl() = assertEquals("https://nas.ts.net", normalizeServerUrl("https://nas.ts.net/"))

    @Test fun rejectsNonsense() {
        assertNull(normalizeServerUrl(""))
        assertNull(normalizeServerUrl("ftp://host"))
    }
}
