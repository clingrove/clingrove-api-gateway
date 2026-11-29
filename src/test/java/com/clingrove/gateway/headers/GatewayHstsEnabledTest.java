package com.clingrove.gateway.headers;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.clingrove.gateway.security.TestJwks;

/** HSTS is sent when clingrove.gateway.hsts.enabled=true (CLG-103). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "clingrove.gateway.hsts.enabled=true"})
class GatewayHstsEnabledTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
    }

    @Value("${local.server.port}")
    int serverPort;

    @Test
    void hstsPresentWhenEnabled() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build()
                .get().uri("/api/v1/echo/me")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("Strict-Transport-Security", GatewayResponseHeadersWriter.HSTS);
    }
}
