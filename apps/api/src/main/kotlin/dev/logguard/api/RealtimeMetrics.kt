package dev.logguard.api

import org.springframework.stereotype.Service
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Service
class RealtimeMetrics {
    private val clients = ConcurrentHashMap<UUID, SseEmitter>()

    fun subscribe(): SseEmitter {
        val id = UUID.randomUUID()
        val emitter = SseEmitter(0L)
        clients[id] = emitter
        emitter.onCompletion { clients.remove(id) }
        emitter.onTimeout { clients.remove(id) }
        emitter.onError { clients.remove(id) }
        sendTo(id, emitter, "connected", mapOf("stream" to "metrics/v1"))
        return emitter
    }

    fun publish(point: OverviewPoint) {
        clients.forEach { (id, emitter) -> sendTo(id, emitter, "metric", point) }
    }

    fun heartbeat() {
        clients.forEach { (id, emitter) -> sendTo(id, emitter, "heartbeat", mapOf("ok" to true)) }
    }

    fun clientCount(): Int = clients.size

    private fun sendTo(id: UUID, emitter: SseEmitter, event: String, data: Any) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data))
        } catch (_: IOException) {
            clients.remove(id)
            emitter.complete()
        } catch (_: IllegalStateException) {
            clients.remove(id)
        }
    }
}

