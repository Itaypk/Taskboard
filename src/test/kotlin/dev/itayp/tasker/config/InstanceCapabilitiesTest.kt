package dev.itayp.tasker.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class InstanceCapabilitiesTest {

    @ParameterizedTest
    @ValueSource(strings = ["http://localhost:8080", "http://app.localhost", "http://127.0.0.1:8080", "http://[::1]:8080", "http://0.0.0.0", "not a url"])
    fun `loopback base URLs can't serve a calendar feed`(baseUrl: String) {
        assertThat(InstanceCapabilities.isLoopback(baseUrl)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(strings = ["https://tasks.example.com", "http://192.168.1.20:8080", "http://nas.lan"])
    fun `other base URLs can`(baseUrl: String) {
        assertThat(InstanceCapabilities.isLoopback(baseUrl)).isFalse()
    }
}
