package dev.logguard.shop

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ShopControllerTest {
    @Test fun `seed catalog is stable`() {
        val products = ShopController().products()
        assertEquals(listOf(1L, 2L, 3L), products.map { it.id })
    }
}

