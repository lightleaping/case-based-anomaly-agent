package dev.logguard.collector

import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileCollectorIntegrationTest {
    private val mapper = jacksonObjectMapper().findAndRegisterModules()
        .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)

    @Test
    fun `failed batch is retried with stable id and checkpoint advances only after success`() {
        val directory = Files.createTempDirectory("logguard-collector-retry-")
        val log = directory.resolve("access.log")
        val checkpoint = directory.resolve("checkpoint.json")
        writeEvents(log, 600)
        val calls = AtomicInteger()
        val batchIds = mutableListOf<UUID>()
        val eventIds = ConcurrentHashMap.newKeySet<UUID>()
        val server = server { body ->
            val batch = mapper.readValue<Batch>(body)
            synchronized(batchIds) { batchIds += batch.batchId }
            batch.events.forEach { eventIds += it.eventId }
            if (calls.incrementAndGet() == 2) 503 else 202
        }
        try {
            val collector = FileCollector(log, checkpoint, url(server), "test-key")
            assertFailsWith<IllegalStateException> { collector.pollOnce() }
            assertTrue(Files.notExists(checkpoint), "실패한 전송은 체크포인트를 전진시키면 안 된다")
            assertEquals(600, collector.pollOnce())
            assertEquals(0, collector.pollOnce())
            assertEquals(batchIds[0], batchIds[2], "재시도 배치는 동일한 idempotency ID를 사용해야 한다")
            assertEquals(600, eventIds.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `truncated rotation resumes from beginning of replacement file`() {
        val directory = Files.createTempDirectory("logguard-collector-rotation-")
        val log = directory.resolve("access.log")
        val checkpoint = directory.resolve("checkpoint.json")
        val received = mutableListOf<UUID>()
        val server = server { body ->
            val batch = mapper.readValue<Batch>(body)
            synchronized(received) { received += batch.events.map { it.eventId } }
            202
        }
        try {
            writeEvents(log, 3, prefix = "before")
            val collector = FileCollector(log, checkpoint, url(server), "test-key")
            assertEquals(3, collector.pollOnce())
            writeEvents(log, 1, prefix = "after")
            assertEquals(1, collector.pollOnce())
            assertEquals(4, received.distinct().size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `one hundred thousand events are delivered without loss or duplicate identity`() {
        val directory = Files.createTempDirectory("logguard-collector-100k-")
        val log = directory.resolve("access.log")
        val checkpoint = directory.resolve("checkpoint.json")
        writeEvents(log, 100_000, prefix = "scale")
        val requests = AtomicInteger()
        val eventIds = ConcurrentHashMap.newKeySet<UUID>()
        val server = server { body ->
            val batch = mapper.readValue<Batch>(body)
            requests.incrementAndGet()
            batch.events.forEach { eventIds += it.eventId }
            202
        }
        try {
            val collector = FileCollector(log, checkpoint, url(server), "test-key")
            assertEquals(100_000, collector.pollOnce())
            assertEquals(0, collector.pollOnce())
            assertEquals(200, requests.get())
            assertEquals(100_000, eventIds.size)
        } finally {
            server.stop(0)
        }
    }

    private fun writeEvents(path: Path, count: Int, prefix: String = "event") {
        Files.newBufferedWriter(path).use { writer ->
            repeat(count) { index ->
                val id = UUID.nameUUIDFromBytes("$prefix-$index".toByteArray())
                val event = NginxEvent(id, Instant.parse("2026-11-30T13:30:00Z").toString(), "GET",
                    "/api/products?secret=removed", 200, 0.015, requestId = "$prefix-$index")
                writer.append(mapper.writeValueAsString(event)).append('\n')
            }
        }
    }

    private fun server(responder: (String) -> Int): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api/v1/ingest/batches") { exchange ->
            val body = exchange.requestBody.bufferedReader().use { it.readText() }
            val status = responder(body)
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
        }
        start()
    }

    private fun url(server: HttpServer) = "http://127.0.0.1:${server.address.port}"
}
