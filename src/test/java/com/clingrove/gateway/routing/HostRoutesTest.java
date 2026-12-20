package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.APP;
import static com.clingrove.gateway.routing.HostRouteStubs.PLATFORM;
import static com.clingrove.gateway.routing.HostRouteStubs.anonymous;
import static com.clingrove.gateway.routing.HostRouteStubs.get;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import com.clingrove.gateway.security.TestJwks;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/** Host-based routes (CLG-125; LLD-TA-01 §10.1): one test per route table row plus cross-host cases. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "clingrove.gateway.platform.allowed-cidrs=127.0.0.1/32,::1/128"})
class HostRoutesTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        stubs.register(registry);
    }

    @AfterAll
    static void stop() {
        stubs.stop();
    }

    @Value("${local.server.port}")
    int port;

    @BeforeEach
    void reset() {
        stubs.reset();
    }

    // --- app host ---

    @Test
    void appAdminApiWithOrgAdminGoesToTenantAdmin() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .get().uri("/api/v1/admin/centers?page=1")
                .header(HttpHeaders.HOST, APP + ":" + port)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestJwks.token(
                        c -> c.claim("roles", List.of("ORG_ADMIN"))))
                .header("X-Clingrove-Org-Id", "11111111-1111-1111-1111-111111111111")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("tenant-admin");
        // Existing filters apply: client org header stripped, correlation ID and token relayed.
        stubs.tenantAdmin.verify(1, getRequestedFor(urlEqualTo("/api/v1/admin/centers?page=1"))
                .withHeader("X-Clingrove-Org-Id", absent())
                .withHeader("X-Correlation-Id", matching(".+"))
                .withHeader("Authorization", matching("Bearer .+")));
    }

    @Test
    void appAdminApiWithoutTokenIs401() {
        get(port, APP, "/api/v1/admin/centers", anonymous()).expectStatus().isUnauthorized();
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void superUserOnAdminApiIs403() {
        get(port, APP, "/api/v1/admin/centers", "SUPER_USER").expectStatus().isForbidden();
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void appWebIsServedByWebClinicWithoutAuth() {
        get(port, APP, "/", anonymous()).expectStatus().isOk().expectBody(String.class).isEqualTo("web-clinic");
        get(port, APP, "/patients/42", anonymous()).expectStatus().isOk()
                .expectBody(String.class).isEqualTo("web-clinic");
        stubs.webPlatform.verify(0, anyRequestedFor(anyUrl()));
        stubs.webIntake.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void platformApiOnAppHostIs404() {
        get(port, APP, "/api/v1/platform/orgs", "SUPER_USER").expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
        get(port, APP, "/api/v1/platform/orgs", anonymous()).expectStatus().isNotFound();
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
    }

    // --- platform host ---

    @Test
    void platformApiWithSuperUserGoesToTenantAdmin() {
        get(port, PLATFORM, "/api/v1/platform/orgs", "SUPER_USER").expectStatus().isOk()
                .expectBody(String.class).isEqualTo("tenant-admin");
        stubs.tenantAdmin.verify(1, getRequestedFor(urlEqualTo("/api/v1/platform/orgs")));
    }

    @Test
    void orgAdminOnPlatformApiIs403() {
        get(port, PLATFORM, "/api/v1/platform/orgs", "ORG_ADMIN").expectStatus().isForbidden();
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void platformApiWithoutTokenIs401() {
        get(port, PLATFORM, "/api/v1/platform/orgs", anonymous()).expectStatus().isUnauthorized();
    }

    @Test
    void adminApiOnPlatformHostIs404() {
        get(port, PLATFORM, "/api/v1/admin/centers", "ORG_ADMIN").expectStatus().isNotFound();
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void platformWebIsServedByWebPlatformWithoutAuth() {
        get(port, PLATFORM, "/", anonymous()).expectStatus().isOk()
                .expectBody(String.class).isEqualTo("web-platform");
        stubs.webClinic.verify(0, anyRequestedFor(anyUrl()));
    }
}
