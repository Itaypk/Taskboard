package dev.itayp.tasker.metrics

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.springframework.stereotype.Component

/**
 * `tasker.auth.account.conflict{provider, account}`: one count each time a signed-in user tries to
 * attach a login method (Telegram, Google, or an email address) that already belongs to a
 * *different* account. That's the moment a person finds out they have two accounts, so this is
 * the demand signal for account merging (GitHub issue #252, `docs/ACCOUNT-MERGE.md`).
 *
 * `account` is whether the signed-in account is `claimed` (Settings → Connected accounts) or
 * `unclaimed` (a sandbox trying to save itself into a login its owner already uses).
 *
 * Every series is registered at zero on startup, like [LoginMetrics], so `increase()` sees the first one.
 */
@Component
class AccountConflictMetrics(private val meterRegistry: MeterRegistry) {

    @PostConstruct
    fun bind() {
        PROVIDERS.forEach { provider -> listOf(true, false).forEach { claimed -> counter(provider, claimed) } }
    }

    fun record(provider: LoginProvider, claimed: Boolean) {
        counter(provider, claimed).increment()
    }

    private fun counter(provider: LoginProvider, claimed: Boolean): Counter =
        Counter.builder(NAME)
            .description("Attempts to link a login method that belongs to another account")
            .tag("provider", provider.name.lowercase())
            .tag("account", if (claimed) "claimed" else "unclaimed")
            .register(meterRegistry)

    companion object {
        const val NAME = "tasker.auth.account.conflict"
        private val PROVIDERS = listOf(LoginProvider.TELEGRAM, LoginProvider.GOOGLE, LoginProvider.EMAIL)
    }
}
