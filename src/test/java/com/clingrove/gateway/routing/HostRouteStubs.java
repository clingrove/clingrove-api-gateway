package com.clingrove.gateway.routing;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.clingrove.gateway.security.TestJwks;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.web.reactive.server.WebTestClient;

/** WireMock back ends for the host routes and a client that sends a chosen Host header (CLG-125). */
final class HostRouteStubs {

    static final String APP = "app.localhost";
    static final String PLATFORM = "platform.localhost";
    static final String INTAKE = "intake.localhost";

    final WireMockServer tenantAdmin = stub("tenant-admin");
    final WireMockServer webClinic = stub("web-clinic");
    final WireMockServer webPlatform = stub("web-platform");
    final WireMockServer patient = stub("patient");
    final WireMockServer webIntake = stub("web-intake");

    private static WireMockServer stub(String name) {
        WireMockServer server = new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        server.stubFor(any(anyUrl()).willReturn(aResponse()
                .withHeader("Content-Type", "text/plain")
                .withBody(name)));
        return server;
    }

    void register(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
        registry.add("clingrove.gateway.hosts.app", () -> APP);
        registry.add("clingrove.gateway.hosts.platform", () -> PLATFORM);
        registry.add("clingrove.gateway.hosts.intake", () -> INTAKE);
        registry.add("clingrove.gateway.backends.patient", patient::baseUrl);
        registry.add("clingrove.gateway.backends.tenant-admin", tenantAdmin::baseUrl);
        registry.add("clingrove.gateway.backends.web-clinic", webClinic::baseUrl);
        registry.add("clingrove.gateway.backends.web-platform", webPlatform::baseUrl);
        registry.add("clingrove.gateway.backends.web-intake", webIntake::baseUrl);
    }

    void reset() {
        for (WireMockServer s : List.of(tenantAdmin, webClinic, webPlatform, patient, webIntake)) {
            s.resetRequests();
        }
    }

    void stop() {
        for (WireMockServer s : List.of(tenantAdmin, webClinic, webPlatform, patient, webIntake)) {
            s.stop();
        }
    }

    static WebTestClient.ResponseSpec get(int port, String host, String path, String... roles) {
        return getVia(port, host, path, null, roles);
    }

    /** GET with Host {@code host:port}; a token with {@code roles} unless roles is null. */
    static WebTestClient.ResponseSpec getVia(int port, String host, String path, String forwardedFor,
            String... roles) {
        WebTestClient.RequestHeadersSpec<?> spec = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port).build()
                .get().uri(path)
                .header(HttpHeaders.HOST, host + ":" + port);
        if (roles != null) {
            String token = TestJwks.token(c -> c.claim("roles", List.of(roles)));
            spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (forwardedFor != null) {
            spec = spec.header("X-Forwarded-For", forwardedFor);
        }
        return spec.exchange();
    }

    static String[] anonymous() {
        return null;
    }
}
