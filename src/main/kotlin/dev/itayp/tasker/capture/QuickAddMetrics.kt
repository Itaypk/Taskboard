package dev.itayp.tasker.capture

import dev.itayp.tasker.channel.ChannelType
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.springframework.stereotype.Component

/**
 * `tasker.quickadd.outcome{result, channel}`: how each capture ended, and on which surface it was
 * made. `channel` is a [dev.itayp.tasker.channel.ChannelType.metricTag] for the interactive
 * surfaces (`telegram`, `web`, `whatsapp`, `dev`), or [CHANNEL_EMAIL] for inbound email, which has
 * no conversation channel.
 */
object QuickAddMetrics {
    const val OUTCOME = "tasker.quickadd.outcome"

    /** Inbound email captures (`docs/INBOUND-EMAIL.md`) save without a channel. */
    const val CHANNEL_EMAIL = "email"

    private val INTERACTIVE_RESULTS = listOf("saved", "cancelled", "expired", "not_a_capture", "failed", "rate_limited")

    /**
     * The combinations production can record. The dev consoles are left out: they only exist under
     * the dev profile, and a dev counter created on first use is fine there.
     */
    val EXPECTED: List<Pair<String, String>> = buildList {
        listOf(ChannelType.TELEGRAM, ChannelType.WEB, ChannelType.WHATSAPP).forEach { channel ->
            INTERACTIVE_RESULTS.forEach { add(it to channel.metricTag) }
        }
        add("saved" to CHANNEL_EMAIL)
    }

    fun countOutcome(meterRegistry: MeterRegistry, result: String, channel: String) =
        meterRegistry.counter(OUTCOME, "result", result, "channel", channel).increment()
}

/**
 * Registers [QuickAddMetrics.EXPECTED] at zero on startup, as `LoginMetrics` does: a counter
 * created by its first increment starts at 1, and `increase()` can't see a rise from a sample that
 * doesn't exist, so the first capture of each kind after a deploy would never show.
 */
@Component
class QuickAddMetricsBinder(private val meterRegistry: MeterRegistry) {

    @PostConstruct
    fun bind() {
        QuickAddMetrics.EXPECTED.forEach { (result, channel) -> meterRegistry.counter(QuickAddMetrics.OUTCOME, "result", result, "channel", channel) }
    }
}
