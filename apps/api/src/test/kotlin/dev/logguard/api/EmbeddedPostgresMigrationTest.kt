package dev.logguard.api

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate

class EmbeddedPostgresMigrationTest {
    @Test
    fun `all migrations apply to a clean PostgreSQL database`() {
        EmbeddedPostgres.builder().setPort(0).start().use { postgres ->
            val dataSource = postgres.postgresDatabase
            val result = Flyway.configure().dataSource(dataSource).load().migrate()
            val jdbc = JdbcTemplate(dataSource)

            assertThat(result.migrationsExecuted).isEqualTo(7)
            assertThat(result.targetSchemaVersion.toString()).isEqualTo("7")
            assertThat(jdbc.queryForObject("SELECT count(*) FROM sites", Int::class.java)!!).isEqualTo(1)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM incident_reports", Int::class.java)!!).isZero()
        }
    }
}
