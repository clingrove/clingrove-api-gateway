package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.APP;
import static com.clingrove.gateway.routing.HostRouteStubs.PLATFORM;
import static com.clingrove.gateway.routing.HostRouteStubs.anonymous;
import static com.clingrove.gateway.routing.HostRouteStubs.get;
import static com.clingrove.gateway.routing.HostRouteStubs.getVia;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Platform host IP allow-list (CLG-125). The test client connects from 127.0.0.1, which is not in
 * the allowed range here: the platform host is 404 (not 403), the app host is unaffected.
 */
class PlatformIpAllowListTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();

    @AfterAll
    static void stop() {
        stubs.stop();
    }

    /** No trusted proxy: the TCP peer is the client, X-Forwarded-For is ignored. */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "clingrove.gateway.platform.allowed-cidrs=203.0.113.0/24",
            "clingrove.gateway.platform.trusted-proxies="})
    class DisallowedIp {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            stubs.register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @BeforeEach
        void reset() {
            stubs.reset();
        }

        @Test
        void platformHostFromDisallowedIpIs404() {
            get(port, PLATFORM, "/", anonymous()).expectStatus().isNotFound()
                    .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
            get(port, PLATFORM, "/api/v1/platform/orgs", "SUPER_USER").expectStatus().isNotFound();
            stubs.webPlatform.verify(0, anyRequestedFor(anyUrl()));
            stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
        }

        @Test
        void spoofedForwardedForIsNotTrusted() {
            getVia(port, PLATFORM, "/", "203.0.113.7", anonymous()).expectStatus().isNotFound();
            stubs.webPlatform.verify(0, anyRequestedFor(anyUrl()));
        }

        @Test
        void appHostIsNotAffected() {
            get(port, APP, "/", anonymous()).expectStatus().isOk();
        }
    }

    /** 127.0.0.1 is a trusted proxy: its right-most untrusted X-Forwarded-For entry is the client. */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "clingrove.gateway.platform.allowed-cidrs=203.0.113.0/24",
            "clingrove.gateway.platform.trusted-proxies=127.0.0.1/32"})
    class BehindTrustedProxy {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            stubs.register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @Test
        void allowedClientViaProxyIsServed() {
            getVia(port, PLATFORM, "/", "203.0.113.7", anonymous()).expectStatus().isOk();
        }

        @Test
        void clientSetLeftEntryIsIgnored() {
            getVia(port, PLATFORM, "/", "203.0.113.7, 198.51.100.1", anonymous()).expectStatus().isNotFound();
        }

        @Test
        void proxyWithoutForwardedForIsNotAllowed() {
            get(port, PLATFORM, "/", anonymous()).expectStatus().isNotFound();
        }
    }

    /**
     * CLG-256: the trusted proxy 127.0.0.1 is itself in the allowed range. An invalid
     * X-Forwarded-For entry is still 404; the allow-list never falls back to the proxy address.
     */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "clingrove.gateway.platform.allowed-cidrs=127.0.0.1/32,203.0.113.0/24",
            "clingrove.gateway.platform.trusted-proxies=127.0.0.1/32"})
    class InvalidForwardedForBehindAllowedProxy {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            stubs.register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @BeforeEach
        void reset() {
            stubs.reset();
        }

        @Test
        void invalidEntryIs404() {
            for (String bad : new String[] {"not-an-ip", "localhost", "203.0.113.7:443", "300.1.1.1",
                    "203.0.113.7, garbage"}) {
                getVia(port, PLATFORM, "/", bad, anonymous()).expectStatus().isNotFound()
                        .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
            }
            stubs.webPlatform.verify(0, anyRequestedFor(anyUrl()));
        }

        @Test
        void allowedVisitorAndProxyWithoutHeaderAreServed() {
            getVia(port, PLATFORM, "/", "203.0.113.7", anonymous()).expectStatus().isOk();
            get(port, PLATFORM, "/", anonymous()).expectStatus().isOk();
        }
    }
}
