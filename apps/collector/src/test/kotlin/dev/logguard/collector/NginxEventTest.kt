package dev.logguard.collector

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class NginxEventTest {
    @Test fun `normalization converts seconds and strips query`() {
        val event = NginxEvent(
            UUID.fromString("9cfb7258-f04b-4db5-8581-fd95ab4dd342"),
            "2026-11-30T13:30:00Z", "GET", "/api/products?token=secret", 200, 0.0174,
        ).normalized()
        assertEquals("/api/products", event.path)
        assertEquals(17.4, event.durationMs, 0.0001)
    }
}
