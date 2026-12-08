package com.travel.travelapp.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.travel.travelapp.exception.BadRequestException;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class TurnstileVerifierTest {

    private static final String SITE_URL = "https://narayantravels.duckdns.org";

    private MockRestServiceServer server;
    private TurnstileVerifier verifier;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        verifier = new TurnstileVerifier(builder, true, "site-key", "secret-key", "", SITE_URL);
    }

    @Test
    void acceptsSuccessForOurHostname() {
        server.expect(requestTo(TurnstileVerifier.SITEVERIFY_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formDataContains(java.util.Map.of(
                        "secret", "secret-key", "response", "token-123", "remoteip", "203.0.113.5")))
                .andRespond(withSuccess("""
                        {"success":true,"challenge_ts":"2026-12-09T10:00:00Z",
                         "hostname":"narayantravels.duckdns.org","error-codes":[],"action":"","cdata":""}
                        """, MediaType.APPLICATION_JSON));

        assertThatCode(() -> verifier.verify("token-123", "203.0.113.5")).doesNotThrowAnyException();
        server.verify();
    }

    @Test
    void rejectsSuccessFalse() {
        server.expect(requestTo(TurnstileVerifier.SITEVERIFY_URL))
                .andRespond(withSuccess("{\"success\":false,\"error-codes\":[\"invalid-input-response\"]}",
                        MediaType.APPLICATION_JSON));

        assertFailsClosed();
    }

    @Test
    void rejectsAnotherHostname() {
        // Cloudflare's test keys answer with hostname example.com, which is not ours.
        server.expect(requestTo(TurnstileVerifier.SITEVERIFY_URL))
                .andRespond(withSuccess("{\"success\":true,\"hostname\":\"example.com\",\"error-codes\":[]}",
                        MediaType.APPLICATION_JSON));

        assertFailsClosed();
    }

    @Test
    void rejectsServerError() {
        server.expect(requestTo(TurnstileVerifier.SITEVERIFY_URL)).andRespond(withServerError());

        assertFailsClosed();
    }

    @Test
    void rejectsTimeout() {
        server.expect(requestTo(TurnstileVerifier.SITEVERIFY_URL))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertFailsClosed();
    }

    @Test
    void rejectsMissingOrOversizedTokenWithoutCallingCloudflare() {
        assertThatThrownBy(() -> verifier.verify(null, "203.0.113.5")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> verifier.verify("x".repeat(2049), "203.0.113.5")).isInstanceOf(BadRequestException.class);
        server.verify();
    }

    @Test
    void isOffWhenDisabledOrKeysMissing() {
        TurnstileVerifier disabled = new TurnstileVerifier(RestClient.builder(), false, "site-key", "secret-key", "", SITE_URL);
        TurnstileVerifier noSecret = new TurnstileVerifier(RestClient.builder(), true, "site-key", "", "", SITE_URL);

        assertThat(disabled.isActive()).isFalse();
        assertThat(disabled.publicSiteKey()).isEmpty();
        assertThat(noSecret.isActive()).isFalse();
        assertThatCode(() -> noSecret.verify(null, null)).doesNotThrowAnyException();
        assertThat(verifier.publicSiteKey()).isEqualTo("site-key");
    }

    private void assertFailsClosed() {
        assertThatThrownBy(() -> verifier.verify("token-123", "203.0.113.5"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TurnstileVerifier.FAILURE_MESSAGE);
        server.verify();
    }
}
