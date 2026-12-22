package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.jpa.OAuthClientEntity
import dev.itayp.tasker.jpa.OAuthClientKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ClientDisplayTest {

    private fun registered(vararg redirectUris: String) = OAuthClientEntity().apply {
        clientId = "mcp_abc"
        kind = OAuthClientKind.DYNAMIC
        this.redirectUris = redirectUris.joinToString("\n")
    }

    private val document = OAuthClientEntity().apply {
        clientId = "https://pages.example/client.json"
        kind = OAuthClientKind.METADATA_DOCUMENT
    }

    @Test
    fun `shows the host the code goes to`() {
        assertThat(ClientDisplay.of(registered(), "https://client.example/callback"))
            .isEqualTo(ClientDisplay("client.example", documentHost = null, localApp = false))
    }

    @Test
    fun `shows a metadata document's host only next to a different redirect host`() {
        assertThat(ClientDisplay.of(document, "https://client.example/callback"))
            .isEqualTo(ClientDisplay("client.example", documentHost = "pages.example", localApp = false))
        assertThat(ClientDisplay.of(document, "https://Pages.example/callback"))
            .isEqualTo(ClientDisplay("pages.example", documentHost = null, localApp = false))
    }

    @ParameterizedTest
    @ValueSource(strings = ["http://localhost:53682/callback", "http://127.0.0.1/callback", "cursor://client.example/callback", "app+x:/callback"])
    fun `shows no host for an app on the device`(redirectUri: String) {
        val local = ClientDisplay(null, null, localApp = true)
        assertThat(ClientDisplay.of(registered(), redirectUri)).isEqualTo(local)
        assertThat(ClientDisplay.of(document, redirectUri)).isEqualTo(local)
    }

    @Test
    fun `a request that leaves out the redirect uses the only registered one`() {
        assertThat(ClientDisplay.of(registered("https://client.example/callback"), null).host).isEqualTo("client.example")
    }
}
