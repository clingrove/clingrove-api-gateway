package com.clingrove.gateway.headers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.clingrove.gateway.security.TestJwks;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * Request and response headers (CLG-103) with a mock downstream; HSTS off by default. CSP allows
 * the configured Keycloak origin (application.yml default) for connect-src and frame-src (CLG-144).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class GatewayHeadersTest {

    private static final String CSP = "default-src 'self'; img-src 'self' data: blob:; connect-src 'self' http://127.0.0.1:8180; "
            + "frame-src 'self' http://127.0.0.1:8180; frame-ancestors 'none'; object-src 'none'; "
            + "base-uri 'self'";

    private static final AtomicReference<io.netty.handler.codec.http.HttpHeaders> seen =
            new AtomicReference<>();

    // Mock downstream: records the request headers and tries to weaken the security headers.
    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                seen.set(req.requestHeaders().copy());
                return res.header("Content-Type", "application/json")
                        .header("Cache-Control", "max-age=3600")
                        .header("X-Frame-Options", "SAMEORIGIN")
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

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build();
    }

    @Test
    void clientOrgAndForwardedHeadersNeverReachDownstream() {
        client().get().uri("/api/v1/echo/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestJwks.validToken())
                .header("X-Clingrove-Org-Id", "11111111-1111-1111-1111-111111111111")
                .header("X-Forwarded-For", "6.6.6.6")
                .header("X-Forwarded-Host", "evil.example")
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Port", "8443")
                .header("Forwarded", "for=6.6.6.6;host=evil.example;proto=https")
                .exchange()
                .expectStatus().isOk();

        var headers = seen.get();
        assertThat(headers.contains("X-Clingrove-Org-Id")).isFalse();
        assertThat(headers.contains("Forwarded")).isFalse();
        // Forwarded headers reflect the real client connection, one value each.
        assertThat(headers.getAll("X-Forwarded-For")).containsExactly("127.0.0.1");
        assertThat(headers.getAll("X-Forwarded-Host")).containsExactly("127.0.0.1:" + serverPort);
        assertThat(headers.getAll("X-Forwarded-Proto")).containsExactly("http");
        assertThat(headers.getAll("X-Forwarded-Port")).containsExactly(String.valueOf(serverPort));
    }

    @Test
    void routedResponseHasSecurityHeadersOverridingDownstream() {
        client().get().uri("/api/v1/echo/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestJwks.validToken())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Content-Security-Policy", CSP)
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer")
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectHeader().doesNotExist("Strict-Transport-Security");
    }

    @Test
    void rejectedApiResponseHasSecurityHeaders() {
        client().get().uri("/api/v1/echo/me")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("Content-Security-Policy", CSP)
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer")
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectHeader().doesNotExist("Strict-Transport-Security");
    }

    @Test
    void nonApiResponseHasNoCacheControl() {
        client().get().uri("/index.html")
                .exchange()
                .expectHeader().valueEquals("Content-Security-Policy", CSP)
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer")
                .expectHeader().doesNotExist(HttpHeaders.CACHE_CONTROL);
    }
}
