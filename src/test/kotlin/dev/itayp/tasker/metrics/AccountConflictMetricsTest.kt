package dev.itayp.tasker.metrics

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AccountConflictMetricsTest {

    private val registry = SimpleMeterRegistry()
    private val metrics = AccountConflictMetrics(registry).also { it.bind() }

    private fun count(provider: String, account: String): Double? =
        registry.find(AccountConflictMetrics.NAME).tags("provider", provider, "account", account).counter()?.count()

    @Test
    fun `every provider and account kind exists at zero before the first conflict`() {
        listOf("telegram", "google", "email").forEach { provider ->
            assertThat(count(provider, "claimed")).isEqualTo(0.0)
            assertThat(count(provider, "unclaimed")).isEqualTo(0.0)
        }
        assertThat(count("demo", "claimed")).isNull()
    }

    @Test
    fun `record increments the tagged counter`() {
        metrics.record(LoginProvider.GOOGLE, claimed = false)

        assertThat(count("google", "unclaimed")).isEqualTo(1.0)
        assertThat(count("google", "claimed")).isEqualTo(0.0)
    }
}
