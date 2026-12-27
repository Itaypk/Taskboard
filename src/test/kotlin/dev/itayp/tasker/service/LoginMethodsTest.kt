package dev.itayp.tasker.service

import dev.itayp.tasker.config.AuthProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class LoginMethodsTest {

    private fun methods(hasUsers: Boolean, listed: Boolean) = LoginMethods(
        telegramAuthProperties = mock(),
        googleAuthProperties = mock(),
        emailProperties = mock(),
        localLoginService = mock { on { enabled } doReturn hasUsers },
        authProperties = AuthProperties(local = AuthProperties.LocalUsers(listed = listed)),
        registrationPolicy = mock(),
    )

    @Test
    fun `password login is listed by default, once there are local users`() {
        assertThat(AuthProperties().local.listed).isTrue()
        assertThat(methods(hasUsers = true, listed = true).passwordListed).isTrue()
        assertThat(methods(hasUsers = false, listed = true).passwordListed).isFalse()
    }

    @Test
    fun `unlisted password login still works but isn't advertised`() {
        val methods = methods(hasUsers = true, listed = false)
        assertThat(methods.password).isTrue()
        assertThat(methods.passwordListed).isFalse()
    }
}
