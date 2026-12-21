package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.jpa.ApiTokenScope
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponseType
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadataClaimNames as Claims
import java.util.function.Consumer

/**
 * Authorization server metadata (RFC 8414) that states only what we do. The library's default also
 * advertises the client credentials, device code and token exchange grants, a JWK set, token
 * introspection, mutual TLS and DPoP, and leaves `none` out of the token endpoint's methods.
 * Clients choose by these: Claude uses a Client ID Metadata Document only if `none` is listed.
 */
object McpAuthorizationServerMetadata : Consumer<OAuth2AuthorizationServerMetadata.Builder> {

    /** Kept from the library's values; every other claim is dropped. */
    private val endpoints = setOf(
        Claims.ISSUER,
        Claims.AUTHORIZATION_ENDPOINT,
        Claims.TOKEN_ENDPOINT,
        Claims.REVOCATION_ENDPOINT,
        Claims.REGISTRATION_ENDPOINT,
    )

    override fun accept(builder: OAuth2AuthorizationServerMetadata.Builder) {
        val none = listOf(ClientAuthenticationMethod.NONE.value)
        builder.claims { claims ->
            claims.keys.retainAll(endpoints)
            claims[Claims.RESPONSE_TYPES_SUPPORTED] = listOf(OAuth2AuthorizationResponseType.CODE.value)
            claims[Claims.GRANT_TYPES_SUPPORTED] = listOf(
                AuthorizationGrantType.AUTHORIZATION_CODE.value,
                AuthorizationGrantType.REFRESH_TOKEN.value,
            )
            claims[Claims.TOKEN_ENDPOINT_AUTH_METHODS_SUPPORTED] = none
            claims[Claims.REVOCATION_ENDPOINT_AUTH_METHODS_SUPPORTED] = none
            claims[Claims.CODE_CHALLENGE_METHODS_SUPPORTED] = listOf("S256")
            claims[Claims.SCOPES_SUPPORTED] = listOf(ApiTokenScope.READ, ApiTokenScope.WRITE, ApiTokenScope.PLAN)
            claims[ISS_PARAMETER_SUPPORTED] = true
            claims[CLIENT_ID_METADATA_DOCUMENT_SUPPORTED] = true
        }
    }

    /** draft-ietf-oauth-client-id-metadata-document, section 8. */
    const val CLIENT_ID_METADATA_DOCUMENT_SUPPORTED = "client_id_metadata_document_supported"

    /** RFC 9207. */
    const val ISS_PARAMETER_SUPPORTED = "authorization_response_iss_parameter_supported"
}
