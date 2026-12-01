package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.service.UserSettingsService
import dev.itayp.tasker.util.CapabilityTokens
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DailyDigestUnsubscribeServiceTest {

    private val repository: DailyDigestRepository = mock()
    private val userSettingsService: UserSettingsService = mock()
    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val service = DailyDigestUnsubscribeService(repository, userSettingsService, Clock.fixed(now, ZoneOffset.UTC))
    private val userId = UUID.randomUUID()
    private val token = CapabilityTokens.generate()

    private fun givenDigestSent(at: Instant) {
        whenever(repository.findByUnsubscribeTokenHash(CapabilityTokens.hash(token))).thenReturn(
            DailyDigestEntity().apply { id = UUID.randomUUID(); userId = this@DailyDigestUnsubscribeServiceTest.userId; sentAt = at },
        )
    }

    @Test
    fun `a valid token turns the digest off`() {
        givenDigestSent(now.minusSeconds(3600))

        assertTrue(service.unsubscribe(token))
        verify(userSettingsService).disableDailyDigest(userId)
    }

    @Test
    fun `an unknown token changes nothing`() {
        assertFalse(service.unsubscribe(token))
        verify(userSettingsService, never()).disableDailyDigest(any())
    }

    @Test
    fun `a token past its lifetime changes nothing`() {
        givenDigestSent(now.minus(DailyDigestUnsubscribeService.TOKEN_LIFETIME).minusSeconds(1))

        assertFalse(service.unsubscribe(token))
        verify(userSettingsService, never()).disableDailyDigest(any())
    }

    @Test
    fun `a blank token isn't looked up`() {
        assertFalse(service.unsubscribe(""))
        verify(repository, never()).findByUnsubscribeTokenHash(any())
    }
}
