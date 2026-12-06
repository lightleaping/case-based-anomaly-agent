package dev.logguard.api

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class ExternalEvaluationImportRequest(
    @field:NotBlank val sourceReference: String,
    @field:NotBlank val sourceLicense: String,
    @field:NotBlank val detectorKey: String,
    @field:NotBlank val detectorVersion: String,
    val occurredAt: Instant,
    val observed: Double,
    val threshold: Double,
    val isAnomaly: Boolean,
    val injectedFault: Boolean = true,
)

data class ExternalEvaluationImportResult(val incidentId: UUID, val signalId: UUID)

@Service
class ExternalEvaluationImportService(
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper,
    @Value("\${logguard.site-id}") private val siteId: UUID,
) {
    @Transactional
    fun import(request: ExternalEvaluationImportRequest): ExternalEvaluationImportResult {
        require(request.sourceReference.length <= 512) { "source_reference_too_long" }
        require(request.sourceLicense.length <= 64) { "source_license_too_long" }
        val evidence = objectMapper.writeValueAsString(mapOf(
            "source_reference" to request.sourceReference,
            "score" to request.observed,
            "threshold" to request.threshold,
            "note" to "Ground-truth labels are intentionally excluded from detector evidence.",
        ))
        val signalId = jdbc.queryForObject(
            """INSERT INTO detection_signals(site_id,detector_key,detector_version,bucket_start,observed,threshold,severity,reason,evidence)
               VALUES (?,?,?,?,?,?,?,? ,CAST(? AS jsonb))
               ON CONFLICT(site_id,detector_key,detector_version,bucket_start) DO UPDATE SET
                 observed=excluded.observed,threshold=excluded.threshold,severity=excluded.severity,reason=excluded.reason,evidence=excluded.evidence
               RETURNING id""",
            UUID::class.java, siteId, request.detectorKey.take(128), request.detectorVersion.take(64),
            Timestamp.from(request.occurredAt), request.observed, request.threshold,
            if (request.isAnomaly) "warning" else "info", "외부 평가 모델 점수와 임계값 비교", evidence,
        )!!
        val incidentId = jdbc.queryForObject(
            """INSERT INTO incidents(site_id,title,type,severity,status,opened_at,last_signal_at,
                    source_kind,source_reference,source_license,injected_fault)
               VALUES (?,?,'external_evaluation',?,'open',?,?,'external_evaluation',?,?,?) RETURNING id""",
            UUID::class.java, siteId, "GAIA 외부 평가 사례", if (request.isAnomaly) "warning" else "info",
            Timestamp.from(request.occurredAt), Timestamp.from(request.occurredAt),
            request.sourceReference, request.sourceLicense, request.injectedFault,
        )!!
        jdbc.update("INSERT INTO incident_signals(incident_id,signal_id) VALUES (?,?)", incidentId, signalId)
        jdbc.update(
            "INSERT INTO incident_status_history(incident_id,from_status,to_status,changed_by,changed_at) VALUES (?,NULL,'open','external-evaluation-import',?)",
            incidentId, Timestamp.from(request.occurredAt),
        )
        return ExternalEvaluationImportResult(incidentId, signalId)
    }
}

@RestController
@RequestMapping("/api/v1/external-evaluation/incidents")
class ExternalEvaluationImportController(private val service: ExternalEvaluationImportService) {
    @PostMapping fun import(@Valid @RequestBody request: ExternalEvaluationImportRequest) = service.import(request)
}
