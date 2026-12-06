package dev.logguard.collector

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Duration
import java.nio.charset.StandardCharsets
import java.util.UUID

@JsonIgnoreProperties(ignoreUnknown = false)
data class CollectedEvent(
    val eventId: UUID, val occurredAt: String, val method: String, val path: String,
    val status: Int, val durationMs: Double, val bytesSent: Long? = null,
    val clientIpHash: String? = null, val userAgent: String? = null,
    val requestId: String? = null, val upstream: String? = null,
)
@JsonIgnoreProperties(ignoreUnknown = false)
data class NginxEvent(
    val eventId: UUID, val occurredAt: String, val method: String, val path: String,
    val status: Int, val durationSeconds: Double, val bytesSent: Long? = null,
    val userAgent: String? = null, val requestId: String? = null, val upstream: String? = null,
) {
    fun normalized() = CollectedEvent(
        eventId, occurredAt, method, path.substringBefore('?'), status,
        durationSeconds * 1000.0, bytesSent, userAgent = userAgent?.take(512),
        requestId = requestId?.take(128), upstream = upstream?.take(128),
    )
}
data class Batch(val batchId: UUID, val collectorId: String, val collectorVersion: String, val events: List<CollectedEvent>)
data class Checkpoint(val offset: Long = 0, val fileIdentity: String? = null)

class FileCollector(
    private val logPath: Path,
    private val checkpointPath: Path,
    private val apiUrl: String,
    private val ingestKey: String,
) {
    private val mapper = jacksonObjectMapper().findAndRegisterModules().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    fun pollOnce(): Int {
        if (!Files.exists(logPath)) return 0
        val attributes = Files.readAttributes(logPath, BasicFileAttributes::class.java)
        val fileKey = attributes.fileKey()?.toString()
        val checkpoint = readCheckpoint()
        val rotated = checkpoint.fileIdentity != null && fileKey != null && checkpoint.fileIdentity != fileKey
        val truncated = attributes.size() < checkpoint.offset
        val offset = if (rotated || truncated) 0L else checkpoint.offset
        val bytes = Files.readAllBytes(logPath)
        if (offset >= bytes.size) return 0
        val remaining = bytes.copyOfRange(offset.toInt(), bytes.size).toString(Charsets.UTF_8)
        val completeLength = remaining.lastIndexOf('\n').let { if (it < 0) 0 else it + 1 }
        if (completeLength == 0) return 0
        val complete = remaining.substring(0, completeLength)
        val events = complete.lineSequence().filter { it.isNotBlank() }.map { mapper.readValue<NginxEvent>(it).normalized() }.toList()
        events.chunked(500).forEach { send(it) }
        writeCheckpoint(offset + complete.toByteArray().size, fileKey)
        return events.size
    }

    private fun send(events: List<CollectedEvent>) {
        val identity = events.joinToString("|") { it.eventId.toString() }
        val batchId = UUID.nameUUIDFromBytes(identity.toByteArray(StandardCharsets.UTF_8))
        val body = mapper.writeValueAsString(Batch(batchId, "shop-nginx-01", "0.1.0", events))
        val request = HttpRequest.newBuilder(URI.create("$apiUrl/api/v1/ingest/batches"))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
            .header("Authorization", "Bearer $ingestKey").POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) { "ingest failed (${response.statusCode()}): ${response.body()}" }
    }

    private fun readCheckpoint(): Checkpoint =
        if (Files.exists(checkpointPath)) mapper.readValue(checkpointPath.toFile()) else Checkpoint()
    private fun writeCheckpoint(offset: Long, fileKey: String?) {
        checkpointPath.parent?.let(Files::createDirectories)
        val temp = checkpointPath.resolveSibling("${checkpointPath.fileName}.tmp")
        Files.writeString(temp, mapper.writeValueAsString(Checkpoint(offset, fileKey)), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
        Files.move(temp, checkpointPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }
}

fun main() {
    val collector = FileCollector(
        Path.of(System.getenv("LOG_PATH") ?: "/var/log/nginx/access.log"),
        Path.of(System.getenv("CHECKPOINT_PATH") ?: "/data/checkpoint.json"),
        System.getenv("LOGGUARD_API_URL") ?: "http://localhost:8080",
        System.getenv("INGEST_KEY") ?: error("INGEST_KEY is required"),
    )
    while (true) {
        try { collector.pollOnce() } catch (error: Exception) {
            System.err.println("collector retry: ${error::class.qualifiedName}: ${error.message ?: error.cause?.message ?: "no message"}")
        }
        Thread.sleep(1_000)
    }
}

