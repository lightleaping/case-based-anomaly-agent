package dev.logguard.loadgen

import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.random.Random

data class FaultSettings(
    val orderFailurePercent: Int = 0,
    val globalDelayMs: Long = 0,
    val inventoryDelayMs: Long = 0,
)

enum class Scenario(
    val description: String,
    val rateMultiplier: Double,
    val faults: FaultSettings,
    val orderWeight: Int = 15,
) {
    S0("normal traffic", 1.0, FaultSettings()),
    S1("order API 500 errors", 1.0, FaultSettings(orderFailurePercent = 60), orderWeight = 60),
    S2("global latency", 1.0, FaultSettings(globalDelayMs = 800)),
    S3("inventory API latency", 1.0, FaultSettings(inventoryDelayMs = 1_200)),
    S4("traffic surge", 5.0, FaultSettings()),
    S5("traffic drop", 0.1, FaultSettings()),
    S6("combined moderate anomaly", 1.2, FaultSettings(10, 150, 250), orderWeight = 25),
}

data class PlannedRequest(
    val sequence: Int,
    val offsetMs: Long,
    val method: String,
    val path: String,
    val body: String? = null,
)

data class RunConfig(
    val baseUrl: String = "http://localhost:8081",
    val scenario: Scenario = Scenario.S0,
    val seed: Long = 20261201,
    val durationSeconds: Int = 60,
    val baseRps: Double = 5.0,
    val output: Path = Path.of("data", "runs", "latest-manifest.json"),
)

data class RunManifest(
    val schemaVersion: String = "loadgen-run/v1",
    val runId: String,
    val scenario: String,
    val scenarioDescription: String,
    val seed: Long,
    val startedAt: Instant,
    val finishedAt: Instant,
    val durationSeconds: Int,
    val requestedRps: Double,
    val plannedRequests: Int,
    val requestPlanSha256: String,
    val completedRequests: Int,
    val statusCounts: Map<Int, Int>,
    val transportFailures: Int,
    val faultSettings: FaultSettings,
)

object RequestPlanner {
    fun plan(config: RunConfig): List<PlannedRequest> {
        require(config.durationSeconds in 1..86_400) { "durationSeconds must be between 1 and 86400" }
        require(config.baseRps > 0.0 && config.baseRps <= 1_000.0) { "baseRps must be in (0,1000]" }
        val effectiveRps = config.baseRps * config.scenario.rateMultiplier
        val count = max(1, (config.durationSeconds * effectiveRps).toInt())
        val intervalMs = 1_000.0 / effectiveRps
        val random = Random(config.seed)
        return List(count) { sequence ->
            val request = chooseRequest(config.scenario, random)
            request.copy(sequence = sequence, offsetMs = (sequence * intervalMs).toLong())
        }
    }

    fun sha256(plan: List<PlannedRequest>): String {
        val canonical = plan.joinToString("\n") {
            "${it.sequence}|${it.offsetMs}|${it.method}|${it.path}|${it.body.orEmpty()}"
        }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun chooseRequest(scenario: Scenario, random: Random): PlannedRequest {
        val roll = random.nextInt(100)
        return when {
            roll < scenario.orderWeight -> PlannedRequest(0, 0, "POST", "/api/orders", """{"productId":${random.nextInt(1, 4)},"quantity":1}""")
            roll < scenario.orderWeight + 20 -> PlannedRequest(0, 0, "GET", "/api/inventory/${random.nextInt(1, 4)}")
            roll < scenario.orderWeight + 55 -> PlannedRequest(0, 0, "GET", "/api/products/${random.nextInt(1, 4)}")
            else -> PlannedRequest(0, 0, "GET", "/api/products")
        }
    }
}

class LoadRunner(private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
    fun run(config: RunConfig): RunManifest {
        val plan = RequestPlanner.plan(config)
        configureFaults(config)
        val startedAt = Instant.now()
        val startNanos = System.nanoTime()
        val pool = Executors.newFixedThreadPool(minOf(32, max(4, (config.baseRps * config.scenario.rateMultiplier).toInt())))
        val responses = try {
            plan.map { planned -> pool.submit(Callable { executeAt(config, planned, startNanos) }) }.map { it.get() }
        } finally {
            pool.shutdownNow()
            resetFaults(config)
        }
        val statusCounts = responses.filterNotNull().groupingBy { it }.eachCount().toSortedMap()
        val finishedAt = Instant.now()
        return RunManifest(
            runId = "${config.scenario.name.lowercase()}-${config.seed}-${startedAt.toEpochMilli()}",
            scenario = config.scenario.name,
            scenarioDescription = config.scenario.description,
            seed = config.seed,
            startedAt = startedAt,
            finishedAt = finishedAt,
            durationSeconds = config.durationSeconds,
            requestedRps = config.baseRps * config.scenario.rateMultiplier,
            plannedRequests = plan.size,
            requestPlanSha256 = RequestPlanner.sha256(plan),
            completedRequests = responses.count { it != null },
            statusCounts = statusCounts,
            transportFailures = responses.count { it == null },
            faultSettings = config.scenario.faults,
        ).also { writeManifest(config.output, it) }
    }

    private fun executeAt(config: RunConfig, planned: PlannedRequest, startNanos: Long): Int? {
        val waitNanos = planned.offsetMs * 1_000_000 - (System.nanoTime() - startNanos)
        if (waitNanos > 0) Thread.sleep(waitNanos / 1_000_000, (waitNanos % 1_000_000).toInt())
        val builder = HttpRequest.newBuilder(URI.create(config.baseUrl + planned.path))
            .timeout(Duration.ofSeconds(15))
            .header("X-Loadgen-Sequence", planned.sequence.toString())
            .header("X-Loadgen-Scenario", config.scenario.name)
        val request = if (planned.method == "POST") builder.header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(planned.body)).build() else builder.GET().build()
        return runCatching { client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() }.getOrNull()
    }

    private fun configureFaults(config: RunConfig) = sendFaults(config.baseUrl, config.scenario.faults)
    private fun resetFaults(config: RunConfig) = runCatching { sendFaults(config.baseUrl, FaultSettings()) }

    private fun sendFaults(baseUrl: String, faults: FaultSettings) {
        val body = mapper.writeValueAsString(faults)
        val request = HttpRequest.newBuilder(URI.create("$baseUrl/internal/faults"))
            .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.discarding())
        check(response.statusCode() in 200..299) { "fault configuration failed: HTTP ${response.statusCode()}" }
    }

    private fun writeManifest(output: Path, manifest: RunManifest) {
        output.parent?.let(Files::createDirectories)
        mapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), manifest)
    }

    companion object {
        private val mapper = jacksonObjectMapper().registerKotlinModule()
            .findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
    }
}

fun main(args: Array<String>) {
    val options = args.mapNotNull { argument ->
        argument.removePrefix("--").split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
    }.toMap()
    val config = RunConfig(
        baseUrl = options["base-url"] ?: "http://localhost:8081",
        scenario = Scenario.valueOf((options["scenario"] ?: "S0").uppercase()),
        seed = options["seed"]?.toLong() ?: 20261201,
        durationSeconds = options["duration-seconds"]?.toInt() ?: 60,
        baseRps = options["base-rps"]?.toDouble() ?: 5.0,
        output = Path.of(options["output"] ?: "data/runs/latest-manifest.json"),
    )
    if (options["plan-only"].toBoolean()) {
        val plan = RequestPlanner.plan(config)
        println("planned ${plan.size} requests, sha256=${RequestPlanner.sha256(plan)}")
        return
    }
    val manifest = LoadRunner().run(config)
    println("completed ${manifest.runId}: ${manifest.completedRequests}/${manifest.plannedRequests}, statuses=${manifest.statusCounts}")
}
