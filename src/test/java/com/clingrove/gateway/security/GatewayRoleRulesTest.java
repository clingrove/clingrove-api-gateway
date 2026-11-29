package com.clingrove.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** Role rules per route (CLG-102) with the echo rules from application.yml. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class GatewayRoleRulesTest {

    private static final AtomicInteger hits = new AtomicInteger();

    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                hits.incrementAndGet();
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
    }

    @Test
    void allowedRoleIsForwarded() {
        call(HttpMethod.GET, "/api/v1/echo/doctor-only", "DOCTOR").expectStatus().isOk();
        assertThat(hits).hasValue(1);
    }

    @Test
    void anyListedRoleIsForwarded() {
        call(HttpMethod.GET, "/api/v1/echo/me", "LAB").expectStatus().isOk();
        assertThat(hits).hasValue(1);
    }

    @Test
    void wrongRoleIs403() {
        call(HttpMethod.GET, "/api/v1/echo/doctor-only", "NURSE").expectStatus().isForbidden();
        assertThat(hits).hasValue(0);
    }

    @Test
    void noRolesIs403() {
        call(HttpMethod.GET, "/api/v1/echo/me").expectStatus().isForbidden();
        assertThat(hits).hasValue(0);
    }

    @Test
    void pathWithoutRuleIs403() {
        call(HttpMethod.GET, "/api/v1/unknown", "DOCTOR").expectStatus().isForbidden();
        assertThat(hits).hasValue(0);
    }

    @Test
    void methodWithoutRuleIs403() {
        call(HttpMethod.POST, "/api/v1/echo/me", "DOCTOR").expectStatus().isForbidden();
        assertThat(hits).hasValue(0);
    }

    @Test
    void noTokenIsStill401() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build()
                .get().uri("/api/v1/unknown").exchange()
                .expectStatus().isUnauthorized();
    }

    private WebTestClient.ResponseSpec call(HttpMethod method, String uri, String... roles) {
        String token = TestJwks.token(c -> c.claim("roles", List.of(roles)));
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build()
                .method(method).uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
    }
}
