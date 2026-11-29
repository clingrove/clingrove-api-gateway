package com.clingrove.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import com.clingrove.gateway.security.TestJwks;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** Route echo forwards /api/v1/echo/** to ECHO_STUB_URI with path and Authorization unchanged. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class EchoRouteTest {

    private static final AtomicReference<String> seenUri = new AtomicReference<>();
    private static final AtomicReference<String> seenAuth = new AtomicReference<>();

    // Mock downstream: records the request and answers 200.
    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                seenUri.set(req.uri());
                seenAuth.set(req.requestHeaders().get(HttpHeaders.AUTHORIZATION));
                return res.header("Content-Type", "application/json")
                        .sendString(Mono.just("{\"echo\":true}"));
            })
            .bindNow();

    @DynamicPropertySource
    static void echoUri(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
        registry.add("ECHO_STUB_URI", () -> "http://127.0.0.1:" + downstream.port());
    }

    @AfterAll
    static void stopDownstream() {
        downstream.disposeNow();
    }

    @Value("${local.server.port}")
    int serverPort;

    @Test
    void forwardsPathAndAuthorizationUnchanged() {
        String authorization = "Bearer " + TestJwks.validToken();
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build()
                .get().uri("/api/v1/echo/me")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.echo").isEqualTo(true);

        assertThat(seenUri.get()).isEqualTo("/api/v1/echo/me");
        assertThat(seenAuth.get()).isEqualTo(authorization);
    }
}
