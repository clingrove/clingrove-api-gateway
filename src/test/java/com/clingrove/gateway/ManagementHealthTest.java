package com.clingrove.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Actuator only on the management port, with only health and info; the gateway endpoint is off
 * (A8, CLG-107).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class ManagementHealthTest {

    @Value("${local.server.port}")
    int serverPort;

    @Value("${local.management.port}")
    int managementPort;

    @Test
    void healthIsUpOnManagementPort() {
        client(managementPort).get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void healthIsNotOnTrafficPort() {
        client(serverPort).get().uri("/actuator/health")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void gatewayRoutesEndpointIsOff() {
        client(managementPort).get().uri("/actuator/gateway/routes")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void infoIsExposedOnManagementPort() {
        client(managementPort).get().uri("/actuator/info")
                .exchange()
                .expectStatus().isOk();
    }

    private static WebTestClient client(int port) {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
    }
}
