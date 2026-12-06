package dev.logguard.shop

import org.springframework.context.annotation.Profile
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

data class Product(val id: Long, val name: String, val price: Int, val stock: Int)
data class OrderRequest(val productId: Long, val quantity: Int)
data class FaultSettings(val orderFailurePercent: Int = 0, val globalDelayMs: Long = 0, val inventoryDelayMs: Long = 0)

@RestController
class ShopController {
    private val products = listOf(
        Product(1, "Mechanical Keyboard", 89000, 25),
        Product(2, "USB-C Hub", 49000, 42),
        Product(3, "Monitor Arm", 69000, 12),
    )
    @Volatile private var faults = FaultSettings()
    private val orderSequence = AtomicInteger()

    @GetMapping("/api/products")
    fun products(): List<Product> { delay(faults.globalDelayMs); return products }

    @GetMapping("/api/products/{id}")
    fun product(@PathVariable id: Long): Product {
        delay(faults.globalDelayMs)
        return products.firstOrNull { it.id == id } ?: throw NotFound()
    }

    @GetMapping("/api/inventory/{id}")
    fun inventory(@PathVariable id: Long): Map<String, Any> {
        delay(faults.globalDelayMs + faults.inventoryDelayMs)
        val product = products.firstOrNull { it.id == id } ?: throw NotFound()
        return mapOf("productId" to id, "stock" to product.stock)
    }

    @PostMapping("/api/orders")
    fun order(@RequestBody request: OrderRequest): Map<String, Any> {
        delay(faults.globalDelayMs)
        require(request.quantity in 1..10)
        products.firstOrNull { it.id == request.productId } ?: throw NotFound()
        val deterministicRoll = orderSequence.getAndIncrement() % 100
        if (deterministicRoll < faults.orderFailurePercent) throw InjectedFailure()
        return mapOf("orderId" to "order-${orderSequence.get()}", "status" to "accepted")
    }

    fun configure(@RequestBody next: FaultSettings): FaultSettings {
        require(next.orderFailurePercent in 0..100 && next.globalDelayMs in 0..10_000 && next.inventoryDelayMs in 0..10_000)
        faults = next
        orderSequence.set(0)
        return faults
    }

    private fun delay(ms: Long) { if (ms > 0) Thread.sleep(ms) }
}

@Profile("dev")
@RestController
class FaultController(private val shop: ShopController) {
    @PutMapping("/internal/faults")
    fun configure(@RequestBody next: FaultSettings) = shop.configure(next)
}

@ResponseStatus(HttpStatus.NOT_FOUND)
class NotFound : RuntimeException()

@ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
class InjectedFailure : RuntimeException("development fault injection")

