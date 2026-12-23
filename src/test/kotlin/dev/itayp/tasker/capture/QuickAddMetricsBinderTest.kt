package dev.itayp.tasker.capture

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class QuickAddMetricsBinderTest {

    private val registry = SimpleMeterRegistry().also { QuickAddMetricsBinder(it).bind() }

    private fun count(result: String, channel: String): Double? =
        registry.find(QuickAddMetrics.OUTCOME).tags("result", result, "channel", channel).counter()?.count()

    @Test
    fun `production outcomes exist at zero before any capture, so the first one is visible to increase()`() {
        assertThat(count("saved", "telegram")).isEqualTo(0.0)
        assertThat(count("expired", "web")).isEqualTo(0.0)
        assertThat(count("rate_limited", "whatsapp")).isEqualTo(0.0)
        assertThat(count("saved", QuickAddMetrics.CHANNEL_EMAIL)).isEqualTo(0.0)
    }

    @Test
    fun `combinations that can't happen are not pre-registered`() {
        assertThat(count("cancelled", QuickAddMetrics.CHANNEL_EMAIL)).isNull()
        assertThat(count("saved", "dev")).isNull()
    }

    @Test
    fun `counting lands on the pre-registered series`() {
        QuickAddMetrics.countOutcome(registry, "saved", "telegram")

        assertThat(count("saved", "telegram")).isEqualTo(1.0)
        assertThat(registry.find(QuickAddMetrics.OUTCOME).counters()).hasSize(QuickAddMetrics.EXPECTED.size)
    }
}
