package dev.logguard.api

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import javax.sql.DataSource

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = ["logguard.generative-ai.enabled=false"],
)
@Import(ApiStartupWithoutGenerativeAiTest.EmbeddedDataSourceConfiguration::class)
class ApiStartupWithoutGenerativeAiTest {
    @Autowired private lateinit var context: ApplicationContext
    @Autowired private lateinit var provider: GenerativeAiProvider

    @Test
    fun `application starts when generative AI is disabled`() {
        assertThat(context.getBean(LogGuardApiApplication::class.java)).isNotNull
        assertThat(provider.enabled).isFalse()
    }

    @TestConfiguration(proxyBeanMethods = false)
    class EmbeddedDataSourceConfiguration {
        @Bean
        @Primary
        fun dataSource(): DataSource = postgres.postgresDatabase
    }

    companion object {
        private val postgres = EmbeddedPostgres.builder().setPort(0).start()

        @AfterAll
        @JvmStatic
        fun stopPostgres() = postgres.close()
    }
}
