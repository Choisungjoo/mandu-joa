package com.example.helloworld.provider.google

import com.example.helloworld.config.GoogleProperties
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.MappingBuilder
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import org.springframework.core.io.ClassPathResource

/**
 * A WireMock server playing Google for the adapter tests (ADR 0006, section 6). Responses come from
 * the fixtures in `src/test/resources/google/`, built from Google's documented resource shapes.
 */
object GoogleFakeServer {

    fun start(): WireMockServer = WireMockServer(options().dynamicPort()).also { it.start() }

    fun fixture(name: String): String = ClassPathResource("google/$name").getContentAsString(Charsets.UTF_8)

    fun json(name: String, status: Int = 200): ResponseDefinitionBuilder =
        aResponse().withStatus(status).withHeader("Content-Type", "application/json; charset=UTF-8").withBody(fixture(name))

    /** Google's error envelope for [status]; 429 carries `Retry-After: 30`, as Google sends it. */
    fun error(status: Int): ResponseDefinitionBuilder =
        json("error-$status.json", status).let { if (status == 429) it.withHeader("Retry-After", "30") else it }

    fun WireMockServer.on(mapping: MappingBuilder, response: ResponseDefinitionBuilder) {
        stubFor(mapping.willReturn(response))
    }

    /** Every URL of the adapter pointed at [server]. */
    fun settings(server: WireMockServer) = GoogleProperties(
        enabled = true,
        clientId = "test-client",
        clientSecret = "test-secret",
        redirectUri = "http://localhost/callback",
        authUri = "${server.baseUrl()}/o/oauth2/v2/auth",
        tokenUri = "${server.baseUrl()}/token",
        revokeUri = "${server.baseUrl()}/revoke",
        accountManagementBaseUrl = server.baseUrl(),
        businessInformationBaseUrl = server.baseUrl(),
        verificationsBaseUrl = server.baseUrl(),
        reviewsBaseUrl = server.baseUrl(),
    )

    /** Spring properties pointing the adapter at [server], for `@DynamicPropertySource`. */
    fun properties(server: WireMockServer): Map<String, String> = mapOf(
        "app.google.enabled" to "true",
        "app.google.client-id" to "test-client",
        "app.google.client-secret" to "test-secret",
        "app.google.token-uri" to "${server.baseUrl()}/token",
        "app.google.revoke-uri" to "${server.baseUrl()}/revoke",
        "app.google.account-management-base-url" to server.baseUrl(),
        "app.google.business-information-base-url" to server.baseUrl(),
        "app.google.verifications-base-url" to server.baseUrl(),
        "app.google.reviews-base-url" to server.baseUrl(),
    )
}
