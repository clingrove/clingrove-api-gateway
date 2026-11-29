package com.clingrove.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * Token check at the gateway (CLG-101): only valid tokens reach the upstream, with the
 * Authorization header relayed unchanged. Status only here; Problem Details come in CLG-106.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class GatewayTokenCheckTest {

    private static final AtomicInteger hits = new AtomicInteger();
    private static final AtomicReference<String> seenAuth = new AtomicReference<>();

    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                hits.incrementAndGet();
                seenAuth.set(req.requestHeaders().get(HttpHeaders.AUTHORIZATION));
                return res.header("Content-Type", "application/json")
                        .sendString(Mono.just("{\"echo\":true}"));
            })
            .bindNow();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
        registry.add("ECHO_STUB_URI", () -> "http://127.0.0.1:" + downstream.port());
    }

    @AfterAll
    static void stopDownstream() {
        downstream.disposeNow();
    }

    @Value("${local.server.port}")
    int serverPort;

    @BeforeEach
    void reset() {
        hits.set(0);
        seenAuth.set(null);
    }

    @Test
    void validTokenIsForwardedWithAuthorization() {
        String token = TestJwks.validToken();
        call("Bearer " + token).expectStatus().isOk();
        assertThat(hits).hasValue(1);
        assertThat(seenAuth.get()).isEqualTo("Bearer " + token);
    }

    @Test
    void expiredWithinClockSkewIsForwarded() {
        call(bearer(TestJwks.token(c -> c
                .issueTime(Date.from(Instant.now().minusSeconds(300)))
                .expirationTime(Date.from(Instant.now().minusSeconds(10))))))
                .expectStatus().isOk();
    }

    @Test
    void noTokenIs401() {
        call(null).expectStatus().isUnauthorized();
        assertThat(hits).hasValue(0);
    }

    @Test
    void expiredTokenIs401() {
        expect401(TestJwks.token(c -> c
                .issueTime(Date.from(Instant.now().minusSeconds(600)))
                .expirationTime(Date.from(Instant.now().minusSeconds(60)))));
    }

    @Test
    void notYetValidTokenIs401() {
        expect401(TestJwks.token(c -> c.notBeforeTime(Date.from(Instant.now().plusSeconds(120)))));
    }

    @Test
    void wrongIssuerIs401() {
        expect401(TestJwks.token(c -> c.issuer("http://127.0.0.1:8180/realms/other")));
    }

    @Test
    void wrongAudienceIs401() {
        expect401(TestJwks.token(c -> c.audience(List.of("account"))));
    }

    @Test
    void missingAudienceIs401() {
        expect401(TestJwks.token(c -> c.audience((String) null)));
    }

    @Test
    void badSignatureIs401() {
        expect401(TestJwks.tokenWithBadSignature());
    }

    @Test
    void nonApiPathIsOpen() {
        client().get().uri("/").exchange()
                .expectStatus().value(status -> assertThat(status).isNotEqualTo(HttpStatus.UNAUTHORIZED.value()));
    }

    private void expect401(String token) {
        call(bearer(token)).expectStatus().isUnauthorized();
        assertThat(hits).hasValue(0);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private WebTestClient.ResponseSpec call(String authorization) {
        WebTestClient.RequestHeadersSpec<?> request = client().get().uri("/api/v1/echo/me");
        if (authorization != null) {
            request = request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build();
    }
}
