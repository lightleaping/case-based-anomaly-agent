package dev.logguard.api

import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

@RestController
@RequestMapping("/api/v1")
class IngestController(private val service: IngestService, private val realtime: RealtimeMetrics) {
    @PostMapping("/ingest/batches")
    fun ingest(
        @RequestHeader("Authorization", required = false) authorization: String?,
        @Valid @RequestBody batch: IngestBatchRequest,
    ): IngestBatchResponse {
        val token = authorization?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")
        if (!service.authenticate(token)) throw UnauthorizedException()
        return service.ingest(batch)
    }

    @GetMapping("/overview")
    fun overview(@RequestParam(defaultValue = "60") @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(1440) minutes: Int) =
        service.overview(minutes)

    @CrossOrigin(origins = ["http://localhost:3000"])
    @GetMapping("/events", produces = ["text/event-stream"])
    fun events(): SseEmitter = realtime.subscribe()
}

@ResponseStatus(HttpStatus.UNAUTHORIZED)
class UnauthorizedException : RuntimeException("invalid_ingest_key")

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun badRequest(error: IllegalArgumentException) = mapOf("code" to "invalid_request", "message" to (error.message ?: "Invalid request"))
}

