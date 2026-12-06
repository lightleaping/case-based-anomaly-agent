package dev.logguard.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IngestModelsTest {
    private val mapper: ObjectMapper = jacksonObjectMapper().findAndRegisterModules()

    @Test fun `contract example deserializes`() {
        val batch = mapper.readValue<IngestBatchRequest>(javaClass.getResource("/contract-batch.json")!!.readText())
        assertEquals(1, batch.events.size)
        assertEquals("/api/products", batch.events.single().path)
    }
}

